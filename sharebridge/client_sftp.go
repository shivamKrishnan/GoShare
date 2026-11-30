package sharebridge

import (
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"strconv"
	"strings"
	"time"

	"github.com/pkg/sftp"
	"golang.org/x/crypto/ssh"
)

func (c *Client) connectSFTP(timeoutSeconds int) error {
	if c.port <= 0 {
		c.port = 22
	}
	addr := net.JoinHostPort(c.host, strconv.Itoa(c.port))
	c.logVerbose(fmt.Sprintf("[SFTP] Probing TCP %s...", addr))
	tcpTest, err := net.DialTimeout("tcp", addr, time.Duration(timeoutSeconds)*time.Second)
	if err != nil {
		return fmt.Errorf("SFTP/SSH dial failed to %s: %w", addr, err)
	}
	_ = tcpTest.Close()
	c.logVerbose(fmt.Sprintf("[SFTP] TCP reachable at %s", addr))
	return nil
}

func (c *Client) loginSFTP(username, password string) error {
	addr := net.JoinHostPort(c.host, strconv.Itoa(c.port))

	var authMethods []ssh.AuthMethod
	if password != "" {
		authMethods = append(authMethods, ssh.Password(password))
		// Also support keyboard-interactive for servers requiring it
		authMethods = append(authMethods, ssh.KeyboardInteractive(func(user, instruction string, questions []string, echos []bool) ([]string, error) {
			answers := make([]string, len(questions))
			for i := range answers {
				answers[i] = password
			}
			return answers, nil
		}))
	} else {
		authMethods = append(authMethods, ssh.Password(""))
		authMethods = append(authMethods, ssh.KeyboardInteractive(func(user, instruction string, questions []string, echos []bool) ([]string, error) {
			return make([]string, len(questions)), nil
		}))
	}

	effectiveUser := strings.TrimSpace(username)
	if effectiveUser == "" {
		effectiveUser = "anonymous"
	}

	sshConfig := &ssh.ClientConfig{
		User:            effectiveUser,
		Auth:            authMethods,
		HostKeyCallback: ssh.InsecureIgnoreHostKey(),
		Timeout:         15 * time.Second,
		Config: ssh.Config{
			Ciphers: []string{
				"aes128-gcm@openssh.com",
				"aes256-gcm@openssh.com",
				"chacha20-poly1305@openssh.com",
				"aes128-ctr",
				"aes192-ctr",
				"aes256-ctr",
				"aes128-cbc",
				"3des-cbc",
			},
			KeyExchanges: []string{
				"mlkem768x25519-sha256",
				"curve25519-sha256",
				"curve25519-sha256@libssh.org",
				"ecdh-sha2-nistp256",
				"ecdh-sha2-nistp384",
				"ecdh-sha2-nistp521",
				"diffie-hellman-group14-sha256",
				"diffie-hellman-group14-sha1",
				"diffie-hellman-group-exchange-sha256",
				"diffie-hellman-group-exchange-sha1",
				"diffie-hellman-group1-sha1",
			},
			MACs: []string{
				"hmac-sha2-256-etm@openssh.com",
				"hmac-sha2-512-etm@openssh.com",
				"hmac-sha2-256",
				"hmac-sha2-512",
				"hmac-sha1",
				"hmac-sha1-96",
			},
		},
	}

	c.logVerbose(fmt.Sprintf("[SFTP] Starting SSH handshake & auth (%s@%s)...", effectiveUser, addr))
	sshClient, err := ssh.Dial("tcp", addr, sshConfig)
	if err != nil {
		return fmt.Errorf("SFTP/SSH authentication failed for %s@%s: %w", username, addr, err)
	}
	c.sshClient = sshClient
	c.logVerbose(fmt.Sprintf("[SFTP] SSH authenticated (server: %s); opening SFTP subsystem...", string(sshClient.ServerVersion())))

	sftpClient, err := sftp.NewClient(sshClient)
	if err != nil {
		_ = sshClient.Close()
		c.sshClient = nil
		return fmt.Errorf("SFTP subsystem initialization failed: %w", err)
	}
	c.sftpClient = sftpClient

	// Get initial working directory (typically user home directory)
	if wd, err := sftpClient.Getwd(); err == nil && wd != "" {
		c.currentPath = wd
	} else {
		c.currentPath = "/"
	}
	c.logVerbose(fmt.Sprintf("[SFTP] SFTP subsystem ready (initial path: %q)", c.currentPath))
	return nil
}

func (c *Client) closeSFTP() {
	if c.sftpClient != nil {
		_ = c.sftpClient.Close()
		c.sftpClient = nil
		c.logVerbose("[SFTP] Closed SFTP subsystem")
	}
	if c.sshClient != nil {
		_ = c.sshClient.Close()
		c.sshClient = nil
		c.logVerbose("[SFTP] Closed SSH transport")
	}
}

func (c *Client) isConnectedSFTP() bool {
	return c.sftpClient != nil && c.sshClient != nil
}

func (c *Client) changeDirSFTP(targetPath, newPath string) error {
	if c.sftpClient == nil {
		return errors.New("SFTP client not connected")
	}
	stat, err := c.sftpClient.Stat(newPath)
	if err != nil {
		return fmt.Errorf("directory not found: %w", err)
	}
	if !stat.IsDir() {
		return fmt.Errorf("%q is not a directory", targetPath)
	}
	c.currentPath = newPath
	return nil
}

func (c *Client) makeDirSFTP(targetPath string) error {
	if c.sftpClient == nil {
		return errors.New("SFTP client not connected")
	}
	return c.sftpClient.Mkdir(targetPath)
}

func (c *Client) deleteFileSFTP(targetPath string) error {
	if c.sftpClient == nil {
		return errors.New("SFTP client not connected")
	}
	return c.sftpClient.Remove(targetPath)
}

func (c *Client) deleteDirSFTP(targetPath string) error {
	if c.sftpClient == nil {
		return errors.New("SFTP client not connected")
	}
	return c.sftpClient.RemoveDirectory(targetPath)
}

func (c *Client) renameSFTP(resolvedOld, resolvedNew string) error {
	if c.sftpClient == nil {
		return errors.New("SFTP client not connected")
	}
	return c.sftpClient.Rename(resolvedOld, resolvedNew)
}

func (c *Client) listFilesSFTP(targetPath string) ([]FileEntry, error) {
	if c.sftpClient == nil {
		return nil, errors.New("SFTP client not connected")
	}
	resolved := c.resolvePath(targetPath)
	infos, err := c.sftpClient.ReadDir(resolved)
	if err != nil {
		return nil, fmt.Errorf("failed to list SFTP directory %q: %w", resolved, err)
	}
	var entries []FileEntry
	for _, info := range infos {
		if info == nil || info.Name() == "" || info.Name() == "." || info.Name() == ".." {
			continue
		}
		itemType := "file"
		if info.IsDir() {
			itemType = "dir"
		}
		entries = append(entries, FileEntry{
			Name:     info.Name(),
			Type:     itemType,
			Size:     info.Size(),
			Modified: info.ModTime().Unix(),
		})
	}
	return entries, nil
}

func (c *Client) remoteStatSFTP(resolved string) (remoteStatResult, error) {
	res := remoteStatResult{Exists: false}
	if c.sftpClient == nil {
		return res, errors.New("SFTP client not connected")
	}
	if st, err := c.sftpClient.Stat(resolved); err == nil {
		res.Exists = true
		res.IsDir = st.IsDir()
		res.Size = st.Size()
		res.Modified = st.ModTime().Unix()
	} else if !errors.Is(err, os.ErrNotExist) && !strings.Contains(strings.ToLower(err.Error()), "not exist") {
		return res, err
	}
	return res, nil
}

func (c *Client) uploadFromSFTP(
	file *os.File,
	pr *progressReader,
	resolvedRemote string,
	resumeFrom int64,
) error {
	if c.sftpClient == nil {
		return errors.New("SFTP client not connected")
	}
	var remoteFile *sftp.File
	var createErr error
	if resumeFrom > 0 {
		remoteFile, createErr = c.sftpClient.OpenFile(resolvedRemote, os.O_WRONLY|os.O_CREATE)
		if createErr == nil {
			if _, seekErr := remoteFile.Seek(resumeFrom, io.SeekStart); seekErr != nil {
				_ = remoteFile.Close()
				remoteFile, createErr = c.sftpClient.Create(resolvedRemote)
				_, _ = file.Seek(0, io.SeekStart)
				pr.current = 0
			}
		}
	} else {
		remoteFile, createErr = c.sftpClient.Create(resolvedRemote)
	}
	if createErr != nil {
		return fmt.Errorf("failed to open SFTP remote file %q: %w", resolvedRemote, createErr)
	}
	c.setActiveTransferCloser(remoteFile)
	defer remoteFile.Close()

	buf := make([]byte, 128*1024)
	_, err := io.CopyBuffer(remoteFile, pr, buf)
	return err
}

func (c *Client) remoteSizeSFTP(resolvedRemote string) int64 {
	if c.sftpClient == nil {
		return -1
	}
	if st, stErr := c.sftpClient.Stat(resolvedRemote); stErr == nil && st.Size() > 0 {
		return st.Size()
	}
	return -1
}

func (c *Client) downloadFromSFTP(
	pw *progressWriter,
	resolvedRemote string,
	resumeFrom int64,
	resetLocalToZero func() error,
	buf []byte,
) error {
	if c.sftpClient == nil {
		return errors.New("SFTP client not connected")
	}
	remoteFile, openErr := c.sftpClient.Open(resolvedRemote)
	if openErr != nil {
		return fmt.Errorf("failed to open remote SFTP file %q: %w", resolvedRemote, openErr)
	}
	c.setActiveTransferCloser(remoteFile)
	defer remoteFile.Close()
	if resumeFrom > 0 {
		if _, seekErr := remoteFile.Seek(resumeFrom, io.SeekStart); seekErr != nil {
			if rErr := resetLocalToZero(); rErr != nil {
				return rErr
			}
			_, _ = remoteFile.Seek(0, io.SeekStart)
		}
	}
	_, err := io.CopyBuffer(pw, remoteFile, buf)
	return err
}
