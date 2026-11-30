package sharebridge

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"path"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"github.com/cloudsoda/go-smb2"
)

func (c *Client) connectSMB(shareOrPath string, timeoutSeconds int) error {
	if c.port <= 0 {
		c.port = 4450
	}
	c.initialShare = strings.Trim(strings.TrimSpace(shareOrPath), "\\/")
	c.shareName = c.initialShare
	// Test TCP reachability early
	addr := net.JoinHostPort(c.host, strconv.Itoa(c.port))
	c.logVerbose(fmt.Sprintf("[SMB] Probing TCP %s (initial share: %q)...", addr, c.initialShare))
	tcpTest, err := net.DialTimeout("tcp", addr, time.Duration(timeoutSeconds)*time.Second)
	if err != nil {
		return fmt.Errorf("SMB dial failed to %s: %w", addr, err)
	}
	_ = tcpTest.Close()
	c.logVerbose(fmt.Sprintf("[SMB] TCP reachable at %s", addr))
	return nil
}

func (c *Client) loginSMB(username, password string) error {
	addr := net.JoinHostPort(c.host, strconv.Itoa(c.port))

	domain := ""
	user := username
	if strings.Contains(user, "\\") {
		parts := strings.SplitN(user, "\\", 2)
		domain = parts[0]
		user = parts[1]
	}

	dialer := &smb2.Dialer{
		Initiator: &smb2.NTLMInitiator{
			User:     user,
			Password: password,
			Domain:   domain,
		},
	}

	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()

	c.logVerbose(fmt.Sprintf("[SMB] Negotiating SMB2/3 & NTLM session at %s (user: %q, domain: %q)...", addr, user, domain))
	session, err := dialer.Dial(ctx, addr)
	if err != nil {
		return fmt.Errorf("SMB session negotiation failed: %w", err)
	}
	c.smbSession = session

	if c.initialShare != "" {
		c.logVerbose(fmt.Sprintf("[SMB] SMB session OK; mounting initial share %q...", c.initialShare))
		share, err := session.Mount(c.initialShare)
		if err != nil {
			return fmt.Errorf("SMB mount share %q failed: %w", c.initialShare, err)
		}
		c.smbShare = share
		c.shareName = c.initialShare
		c.currentPath = "/"
		c.logVerbose(fmt.Sprintf("[SMB] Mounted share %q", c.shareName))
	} else {
		// No share specified: do not mount any share yet.
		// At root "/", ListFilesJSON will discover and show all available shares.
		c.smbShare = nil
		c.shareName = ""
		c.currentPath = "/"
		c.logVerbose("[SMB] SMB session OK; no initial share set (will enumerate shares at /)")
	}
	return nil
}

func (c *Client) closeSMB() {
	if c.smbShare != nil {
		_ = c.smbShare.Umount()
		c.smbShare = nil
		c.logVerbose("[SMB] Unmounted tree share")
	}
	if c.smbSession != nil {
		_ = c.smbSession.Logoff()
		c.smbSession = nil
		c.logVerbose("[SMB] Sent SMB2 LOGOFF")
	}
}

func (c *Client) isConnectedSMB() bool {
	return c.smbShare != nil && c.smbSession != nil && c.smbSession.Echo() == nil
}

func (c *Client) getCurrentDirSMB() (string, error) {
	if c.smbSession == nil {
		return "", errors.New("SMB client not connected")
	}
	if c.smbShare == nil {
		return "/", nil
	}
	if c.initialShare == "" {
		if c.currentPath == "/" || c.currentPath == "" {
			return "/" + c.shareName, nil
		}
		return path.Clean("/" + c.shareName + "/" + c.currentPath), nil
	}
	return c.currentPath, nil
}

func (c *Client) changeDirSMB(targetPath, newPath string) error {
	if c.smbSession == nil {
		return errors.New("SMB client not connected")
	}
	norm := strings.ReplaceAll(strings.TrimSpace(targetPath), "\\", "/")
	isAbs := strings.HasPrefix(norm, "/")
	if c.smbShare == nil {
		if isAbs {
			cleanAbs := path.Clean(norm)
			if cleanAbs == "/" {
				c.currentPath = "/"
				return nil
			}
			if err := c.ensureSMBShareMounted(cleanAbs); err != nil {
				return err
			}
			if c.smbShare == nil {
				return fmt.Errorf("SMB share not found for %q", targetPath)
			}
			sub := strings.ReplaceAll(c.toSMBPath(cleanAbs), "\\", "/")
			if sub != "" {
				stat, err := c.smbShare.Stat(filepath.FromSlash(sub))
				if err != nil {
					return fmt.Errorf("directory not found: %w", err)
				}
				if !stat.IsDir() {
					return fmt.Errorf("%q is not a directory", targetPath)
				}
				c.currentPath = "/" + strings.TrimPrefix(sub, "/")
			}
			return nil
		}
		targetShare := strings.Trim(norm, "/")
		if targetShare == "" || targetShare == "." {
			return nil
		}
		share, err := c.smbSession.Mount(targetShare)
		if err != nil {
			return fmt.Errorf("SMB mount share %q failed: %w", targetShare, err)
		}
		c.smbShare = share
		c.shareName = targetShare
		c.currentPath = "/"
		return nil
	}
	if targetPath == ".." {
		return c.changeDirToParentLocked()
	}
	if isAbs && c.initialShare == "" {
		cleanAbs := path.Clean(norm)
		if cleanAbs == "/" {
			_ = c.smbShare.Umount()
			c.smbShare = nil
			c.shareName = ""
			c.currentPath = "/"
			return nil
		}
		if err := c.ensureSMBShareMounted(cleanAbs); err != nil {
			return err
		}
		sub := strings.ReplaceAll(c.toSMBPath(cleanAbs), "\\", "/")
		if sub != "" {
			stat, err := c.smbShare.Stat(filepath.FromSlash(sub))
			if err != nil {
				return fmt.Errorf("directory not found: %w", err)
			}
			if !stat.IsDir() {
				return fmt.Errorf("%q is not a directory", targetPath)
			}
		}
		c.currentPath = "/" + strings.TrimPrefix(sub, "/")
		return nil
	}

	// Relative navigation inside the mounted share (or direct-share absolute path):
	// Do NOT strip c.shareName, so a subfolder named identically to the share works properly.
	rel := newPath
	if !isAbs {
		rel = path.Clean(path.Join(c.currentPath, norm))
	} else {
		rel = path.Clean(norm)
	}
	smbPath := toSMBPath(rel)
	if smbPath != "" {
		stat, err := c.smbShare.Stat(smbPath)
		if err != nil {
			return fmt.Errorf("directory not found: %w", err)
		}
		if !stat.IsDir() {
			return fmt.Errorf("%q is not a directory", targetPath)
		}
	}
	c.currentPath = "/" + strings.TrimPrefix(path.Clean("/"+rel), "/")
	return nil
}

func (c *Client) changeDirToParentSMB() error {
	if c.smbSession == nil {
		return errors.New("SMB client not connected")
	}
	if c.initialShare == "" && c.smbShare != nil && (c.currentPath == "/" || c.currentPath == "") {
		_ = c.smbShare.Umount()
		c.smbShare = nil
		c.shareName = ""
		c.currentPath = "/"
		return nil
	}
	parent := path.Dir(c.currentPath)
	if parent == "." || parent == "" {
		parent = "/"
	}
	c.currentPath = parent
	return nil
}

func (c *Client) makeDirSMB(dirName string) error {
	smbPath, err := c.resolveSMBPathLocked(dirName, true)
	if err != nil {
		return err
	}
	if c.smbShare == nil {
		return errors.New("please select a shared folder first")
	}
	return c.smbShare.Mkdir(smbPath, 0755)
}

func (c *Client) deleteFileSMB(fileName string) error {
	smbPath, err := c.resolveSMBPathLocked(fileName, true)
	if err != nil {
		return err
	}
	if c.smbShare == nil {
		return errors.New("cannot delete from SMB root; please select a shared folder")
	}
	return c.smbShare.Remove(smbPath)
}

func (c *Client) deleteDirSMB(dirName string) error {
	smbPath, err := c.resolveSMBPathLocked(dirName, true)
	if err != nil {
		return err
	}
	if c.smbShare == nil {
		return errors.New("cannot delete from SMB root; please select a shared folder")
	}
	return c.smbShare.RemoveAll(smbPath)
}

func (c *Client) renameSMB(oldPath, newPath string) error {
	smbOld, err := c.resolveSMBPathLocked(oldPath, true)
	if err != nil {
		return err
	}
	if c.smbShare == nil {
		return errors.New("cannot rename in SMB root; please select a shared folder")
	}
	smbNew, err := c.resolveSMBPathLocked(newPath, false)
	if err != nil {
		return err
	}
	return c.smbShare.Rename(smbOld, smbNew)
}

func (c *Client) listFilesSMB(targetPath string) ([]FileEntry, error) {
	if c.smbSession == nil {
		return nil, errors.New("SMB client not connected")
	}
	var entries []FileEntry
	normTarget := strings.ReplaceAll(strings.TrimSpace(targetPath), "\\", "/")
	if c.smbShare == nil || (c.initialShare == "" && normTarget == "/") {
		if normTarget != "" && normTarget != "/" && normTarget != "." {
			_, _ = c.resolveSMBPathLocked(targetPath, true)
		}
	}
	if c.smbShare == nil || (c.initialShare == "" && normTarget == "/") {
		shares, err := c.smbSession.ListSharenames()
		if err != nil {
			return nil, fmt.Errorf("failed to list SMB shares: %w", err)
		}
		for _, sh := range shares {
			upper := strings.ToUpper(sh)
			if upper == "" || upper == "IPC$" || upper == "PRINT$" || strings.HasSuffix(upper, "$") {
				continue
			}
			entries = append(entries, FileEntry{
				Name:     sh,
				Type:     "dir",
				Size:     0,
				Modified: time.Now().Unix(),
			})
		}
		return entries, nil
	}
	smbPath, pathErr := c.resolveSMBPathLocked(targetPath, c.initialShare == "")
	if pathErr != nil {
		return nil, fmt.Errorf("failed to resolve SMB directory %q: %w", targetPath, pathErr)
	}
	infos, err := c.smbShare.ReadDir(smbPath)
	if err != nil {
		return nil, fmt.Errorf("failed to list SMB directory %q: %w", smbPath, err)
	}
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

func (c *Client) remoteStatSMB(remotePath string) (remoteStatResult, error) {
	res := remoteStatResult{Exists: false}
	if c.smbShare == nil {
		return res, errors.New("please select a shared folder first")
	}
	smbPath, smbErr := c.resolveSMBPathLocked(remotePath, true)
	if smbErr != nil {
		return res, smbErr
	}
	if st, err := c.smbShare.Stat(smbPath); err == nil {
		res.Exists = true
		res.IsDir = st.IsDir()
		res.Size = st.Size()
		res.Modified = st.ModTime().Unix()
	} else if !errors.Is(err, os.ErrNotExist) && !strings.Contains(strings.ToLower(err.Error()), "not found") && !strings.Contains(strings.ToLower(err.Error()), "object name not found") && !strings.Contains(strings.ToLower(err.Error()), "cannot find") {
		return res, err
	}
	return res, nil
}

func (c *Client) uploadFromSMB(
	file *os.File,
	pr *progressReader,
	remoteFilePath string,
	resumeFrom int64,
) error {
	smbPath, smbErr := c.resolveSMBPathLocked(remoteFilePath, true)
	if smbErr != nil {
		return smbErr
	}
	if c.smbShare == nil {
		return errors.New("please select a shared folder first")
	}
	var remoteFile *smb2.File
	var createErr error
	if resumeFrom > 0 {
		remoteFile, createErr = c.smbShare.OpenFile(smbPath, os.O_WRONLY|os.O_CREATE, 0644)
		if createErr == nil {
			if _, seekErr := remoteFile.Seek(resumeFrom, io.SeekStart); seekErr != nil {
				_ = remoteFile.Close()
				remoteFile, createErr = c.smbShare.Create(smbPath)
				_, _ = file.Seek(0, io.SeekStart)
				pr.current = 0
			}
		}
	} else {
		remoteFile, createErr = c.smbShare.Create(smbPath)
	}
	if createErr != nil {
		return fmt.Errorf("failed to open SMB remote file %q: %w", smbPath, createErr)
	}
	c.setActiveTransferCloser(remoteFile)
	defer remoteFile.Close()

	buf := make([]byte, 128*1024)
	_, err := io.CopyBuffer(remoteFile, pr, buf)
	return err
}

func (c *Client) remoteSizeSMB(remoteFilePath string) int64 {
	if smbPath, smbErr := c.resolveSMBPathLocked(remoteFilePath, true); smbErr == nil && c.smbShare != nil {
		if st, stErr := c.smbShare.Stat(smbPath); stErr == nil && st.Size() > 0 {
			return st.Size()
		}
	}
	return -1
}

func (c *Client) downloadFromSMB(
	pw *progressWriter,
	remoteFilePath string,
	resumeFrom int64,
	resetLocalToZero func() error,
	buf []byte,
) error {
	smbPath, smbErr := c.resolveSMBPathLocked(remoteFilePath, true)
	if smbErr != nil {
		return smbErr
	}
	if c.smbShare == nil {
		return errors.New("please select a shared folder first")
	}
	remoteFile, openErr := c.smbShare.Open(smbPath)
	if openErr != nil {
		return fmt.Errorf("failed to open remote SMB file %q: %w", smbPath, openErr)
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

// resolveSMBPathLocked maps a remote path (relative to c.currentPath, or an absolute virtual path)
// to the relative path inside the mounted SMB share.
// Crucial: when c.initialShare != "" or when input is relative, the mounted share name is NEVER
// stripped, allowing navigation into folders named identically to the share (e.g. /share/share).
func (c *Client) resolveSMBPathLocked(input string, allowMount bool) (string, error) {
	trimmed := strings.TrimSpace(input)
	norm := strings.ReplaceAll(trimmed, "\\", "/")
	isAbs := strings.HasPrefix(norm, "/")

	if c.smbShare == nil {
		if !allowMount {
			return "", errors.New("please select a shared folder first")
		}
		virt := c.resolvePath(trimmed)
		if err := c.ensureSMBShareMounted(virt); err != nil {
			return "", err
		}
		if c.smbShare == nil {
			return "", errors.New("please select a shared folder first")
		}
		return c.toSMBPath(virt), nil
	}

	if isAbs {
		cleanAbs := path.Clean(norm)
		if c.initialShare == "" {
			if allowMount {
				if err := c.ensureSMBShareMounted(cleanAbs); err != nil {
					return "", err
				}
			}
			return c.toSMBPath(cleanAbs), nil
		}
		return toSMBPath(cleanAbs), nil
	}

	rel := path.Clean(path.Join(c.currentPath, norm))
	return toSMBPath(rel), nil
}

// ensureSMBShareMounted checks if virtualPath contains an SMB share name.
// If the share is not currently mounted, or if a different share is referenced, it mounts the correct share.
func (c *Client) ensureSMBShareMounted(virtualPath string) error {
	if c.smbSession == nil {
		return errors.New("SMB client not connected")
	}

	clean := path.Clean("/" + strings.ReplaceAll(virtualPath, "\\", "/"))
	clean = strings.TrimPrefix(clean, "/")
	if clean == "" || clean == "." {
		return nil
	}

	parts := strings.Split(clean, "/")
	targetShare := parts[0]

	// Already mounted to this share
	if c.smbShare != nil && strings.EqualFold(c.shareName, targetShare) {
		return nil
	}

	// Check if targetShare is a valid share name on the server
	shares, err := c.smbSession.ListSharenames()
	if err != nil {
		return nil
	}

	matchedShare := ""
	for _, sh := range shares {
		if strings.EqualFold(sh, targetShare) {
			matchedShare = sh
			break
		}
	}

	if matchedShare == "" {
		// Not a share name; it is likely a subfolder under the current share
		return nil
	}

	// Mount new share
	if c.smbShare != nil {
		c.logVerbose(fmt.Sprintf("[SMB] Switching share: unmounting %q -> %q", c.shareName, matchedShare))
		_ = c.smbShare.Umount()
		c.smbShare = nil
	} else {
		c.logVerbose(fmt.Sprintf("[SMB] Auto-mounting share %q", matchedShare))
	}

	share, err := c.smbSession.Mount(matchedShare)
	if err != nil {
		return fmt.Errorf("failed to mount SMB share %q: %w", matchedShare, err)
	}

	c.smbShare = share
	c.shareName = matchedShare
	c.currentPath = "/"
	return nil
}

// toSMBPath converts a canonical virtual path to an SMB relative path suitable for smbShare operations.
func (c *Client) toSMBPath(virtualPath string) string {
	clean := path.Clean("/" + strings.ReplaceAll(virtualPath, "\\", "/"))
	clean = strings.TrimPrefix(clean, "/")
	if clean == "" || clean == "." {
		return ""
	}

	// If the path begins with the mounted share name, strip it so it is relative to the share root.
	if c.shareName != "" {
		if strings.EqualFold(clean, c.shareName) {
			return ""
		}
		prefix := c.shareName + "/"
		if len(clean) > len(prefix) && strings.EqualFold(clean[:len(prefix)], prefix) {
			clean = clean[len(prefix):]
		}
	}

	if clean == "" || clean == "." {
		return ""
	}
	return filepath.FromSlash(clean)
}

func toSMBPath(virtualPath string) string {
	clean := path.Clean("/" + virtualPath)
	clean = strings.TrimPrefix(clean, "/")
	if clean == "" || clean == "." {
		return ""
	}
	return filepath.FromSlash(clean)
}

// DownloadPathForTest exports internal SMB path resolution for unit tests.
func (c *Client) DownloadPathForTest(virtualPath string) string {
	c.mu.Lock()
	defer c.mu.Unlock()
	if p, err := c.resolveSMBPathLocked(virtualPath, false); err == nil {
		return p
	}
	resolved := c.resolvePath(virtualPath)
	return c.toSMBPath(resolved)
}
