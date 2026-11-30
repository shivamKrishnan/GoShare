package sharebridge

import (
	"context"
	"errors"
	"fmt"
	"io"
	"os"
	"path"
	"time"

	"github.com/jlaffaye/ftp"
)

func (c *Client) connectFTP(timeoutSeconds int) error {
	if c.port <= 0 {
		c.port = 21
	}
	addr := fmt.Sprintf("%s:%d", c.host, c.port)
	c.logVerbose(fmt.Sprintf("[FTP] Dialing %s (timeout: %ds, MLSD disabled)...", addr, timeoutSeconds))
	conn, err := ftp.Dial(
		addr,
		ftp.DialWithTimeout(time.Duration(timeoutSeconds)*time.Second),
		ftp.DialWithDisabledMLSD(true),
	)
	if err != nil {
		return fmt.Errorf("FTP connect error to %s: %w", addr, err)
	}
	c.ftpConn = conn
	c.logVerbose(fmt.Sprintf("[FTP] TCP control connection opened to %s", addr))
	return nil
}

func (c *Client) loginFTP(username, password string) error {
	if c.ftpConn == nil {
		return errors.New("FTP client not connected")
	}
	c.logVerbose(fmt.Sprintf("[FTP] Sending USER/PASS for %q...", username))
	if err := c.ftpConn.Login(username, password); err != nil {
		return fmt.Errorf("FTP login failed for user %q: %w", username, err)
	}
	if pwd, err := c.ftpConn.CurrentDir(); err == nil && pwd != "" {
		c.currentPath = pwd
	}
	c.logVerbose(fmt.Sprintf("[FTP] Auth OK; initial PWD: %q", c.currentPath))
	return nil
}

func (c *Client) closeFTP() {
	if c.ftpConn != nil {
		_ = c.ftpConn.Quit()
		c.ftpConn = nil
		c.logVerbose("[FTP] Sent QUIT and closed control connection")
	}
}

func (c *Client) isConnectedFTP() bool {
	return c.ftpConn != nil && c.ftpConn.NoOp() == nil
}

func (c *Client) getCurrentDirFTP() (string, error) {
	if c.ftpConn != nil {
		if pwd, err := c.ftpConn.CurrentDir(); err == nil && pwd != "" {
			c.currentPath = pwd
		}
	}
	return c.currentPath, nil
}

func (c *Client) changeDirFTP(targetPath, newPath string) error {
	if c.ftpConn == nil {
		return errors.New("FTP client not connected")
	}
	if err := c.ftpConn.ChangeDir(targetPath); err != nil {
		return err
	}
	if pwd, err := c.ftpConn.CurrentDir(); err == nil && pwd != "" {
		c.currentPath = pwd
	} else {
		c.currentPath = newPath
	}
	return nil
}

func (c *Client) changeDirToParentFTP() error {
	if c.ftpConn == nil {
		return errors.New("FTP client not connected")
	}
	if err := c.ftpConn.ChangeDirToParent(); err != nil {
		return err
	}
	if pwd, err := c.ftpConn.CurrentDir(); err == nil && pwd != "" {
		c.currentPath = pwd
	} else {
		c.currentPath = path.Dir(c.currentPath)
	}
	return nil
}

func (c *Client) makeDirFTP(dirName string) error {
	if c.ftpConn == nil {
		return errors.New("FTP client not connected")
	}
	return c.ftpConn.MakeDir(dirName)
}

func (c *Client) deleteFileFTP(fileName string) error {
	if c.ftpConn == nil {
		return errors.New("FTP client not connected")
	}
	return c.ftpConn.Delete(fileName)
}

func (c *Client) deleteDirFTP(dirName string) error {
	if c.ftpConn == nil {
		return errors.New("FTP client not connected")
	}
	return c.ftpConn.RemoveDir(dirName)
}

func (c *Client) renameFTP(oldPath, newPath string) error {
	if c.ftpConn == nil {
		return errors.New("FTP client not connected")
	}
	return c.ftpConn.Rename(oldPath, newPath)
}

func (c *Client) listFilesFTP(targetPath string) ([]FileEntry, error) {
	if c.ftpConn == nil {
		return nil, errors.New("FTP client not connected")
	}
	ftpItems, err := c.ftpConn.List(targetPath)
	if err != nil {
		return nil, fmt.Errorf("failed to list FTP directory %q: %w", targetPath, err)
	}
	var entries []FileEntry
	for _, item := range ftpItems {
		if item == nil || item.Name == "" || item.Name == "." || item.Name == ".." {
			continue
		}
		itemType := "file"
		if item.Type == ftp.EntryTypeFolder {
			itemType = "dir"
		}
		entries = append(entries, FileEntry{
			Name:     item.Name,
			Type:     itemType,
			Size:     int64(item.Size),
			Modified: item.Time.Unix(),
		})
	}
	return entries, nil
}

func (c *Client) remoteStatFTP(remotePath, resolved string) (remoteStatResult, error) {
	res := remoteStatResult{Exists: false}
	if c.ftpConn == nil {
		return res, errors.New("FTP client not connected")
	}
	if sz, err := c.ftpConn.FileSize(remotePath); err == nil && sz >= 0 {
		res.Exists = true
		res.Size = sz
		return res, nil
	}
	parent := path.Dir(resolved)
	base := path.Base(resolved)
	if entries, listErr := c.ftpConn.List(parent); listErr == nil {
		for _, e := range entries {
			if e != nil && e.Name == base {
				res.Exists = true
				res.IsDir = e.Type == ftp.EntryTypeFolder
				res.Size = int64(e.Size)
				res.Modified = e.Time.Unix()
				break
			}
		}
	}
	return res, nil
}

func (c *Client) uploadFromFTP(
	ctx context.Context,
	file *os.File,
	pr *progressReader,
	remoteFilePath string,
	resumeFrom int64,
) error {
	if c.ftpConn == nil {
		return errors.New("FTP client not connected")
	}
	if resumeFrom > 0 {
		err := c.ftpConn.StorFrom(remoteFilePath, pr, uint64(resumeFrom))
		if err != nil && ctx.Err() == nil {
			c.logVerbose(fmt.Sprintf("[FTP] StorFrom offset %d unsupported (%v); restarting from byte 0", resumeFrom, err))
			_, _ = file.Seek(0, io.SeekStart)
			pr.current = 0
			return c.ftpConn.Stor(remoteFilePath, pr)
		}
		return err
	}
	return c.ftpConn.Stor(remoteFilePath, pr)
}

func (c *Client) remoteSizeFTP(remoteFilePath string) int64 {
	if c.ftpConn == nil {
		return -1
	}
	if sz, err := c.ftpConn.FileSize(remoteFilePath); err == nil && sz > 0 {
		return sz
	}
	return -1
}

func (c *Client) downloadFromFTP(
	ctx context.Context,
	pw *progressWriter,
	remoteFilePath string,
	resumeFrom int64,
	resetLocalToZero func() error,
	buf []byte,
) error {
	if c.ftpConn == nil {
		return errors.New("FTP client not connected")
	}
	var resp *ftp.Response
	var retrErr error
	if resumeFrom > 0 {
		resp, retrErr = c.ftpConn.RetrFrom(remoteFilePath, uint64(resumeFrom))
		if retrErr != nil && ctx.Err() == nil {
			c.logVerbose(fmt.Sprintf("[FTP] RetrFrom offset %d unsupported (%v); restarting from byte 0", resumeFrom, retrErr))
			if rErr := resetLocalToZero(); rErr != nil {
				return rErr
			}
			resp, retrErr = c.ftpConn.Retr(remoteFilePath)
		}
	} else {
		resp, retrErr = c.ftpConn.Retr(remoteFilePath)
	}
	if retrErr != nil {
		return fmt.Errorf("failed to download FTP file %q: %w", remoteFilePath, retrErr)
	}
	c.setActiveTransferCloser(resp)
	defer resp.Close()
	_, err := io.CopyBuffer(pw, resp, buf)
	return err
}
