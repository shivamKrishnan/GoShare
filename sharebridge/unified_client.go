package sharebridge

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"path"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"github.com/cloudsoda/go-smb2"
	"github.com/jlaffaye/ftp"
	"github.com/pkg/sftp"
	"github.com/studio-b12/gowebdav"
	"golang.org/x/crypto/ssh"
)

// Supported protocol identifiers
const (
	ProtocolFTP    = "ftp"
	ProtocolSMB    = "smb"
	ProtocolWebDAV = "webdav"
	ProtocolSFTP   = "sftp"
)

// FileEntry represents a file or directory item returned by ListFiles.
type FileEntry struct {
	Name     string `json:"name"`
	Type     string `json:"type"` // "file" or "dir"
	Size     int64  `json:"size"`
	Modified int64  `json:"modified"` // Unix timestamp in seconds
}

// Client is the multi-protocol client managing FTP, SMB, WebDAV, and SFTP sessions.
// It is fully compatible with Gomobile (struct methods with basic types, strings, ints).
// ClientProgressListener receives callbacks about file transfer progress.
type ClientProgressListener interface {
	OnProgress(bytesTransferred int64, totalBytes int64)
}

// ClientLogListener receives live protocol & transfer trace logs from the multi-protocol Client.
type ClientLogListener interface {
	OnClientLog(message string)
}

// ErrTransferCanceled is returned when an active transfer is paused or canceled by the user.
var ErrTransferCanceled = errors.New("transfer canceled")

type progressWriter struct {
	writer     io.Writer
	listener   ClientProgressListener
	total      int64
	current    int64
	lastUpdate time.Time
	ctx        context.Context
}

func (pw *progressWriter) Write(p []byte) (int, error) {
	if pw.ctx != nil && pw.ctx.Err() != nil {
		return 0, ErrTransferCanceled
	}
	n, err := pw.writer.Write(p)
	if n > 0 {
		pw.current += int64(n)
		if pw.listener != nil {
			now := time.Now()
			if now.Sub(pw.lastUpdate) >= 100*time.Millisecond || (pw.total > 0 && pw.current >= pw.total) {
				pw.lastUpdate = now
				pw.listener.OnProgress(pw.current, pw.total)
			}
		}
	}
	return n, err
}

type progressReader struct {
	reader     io.Reader
	listener   ClientProgressListener
	total      int64
	current    int64
	lastUpdate time.Time
	ctx        context.Context
}

func (pr *progressReader) Read(p []byte) (int, error) {
	if pr.ctx != nil && pr.ctx.Err() != nil {
		return 0, ErrTransferCanceled
	}
	n, err := pr.reader.Read(p)
	if n > 0 {
		pr.current += int64(n)
		if pr.listener != nil {
			now := time.Now()
			if now.Sub(pr.lastUpdate) >= 100*time.Millisecond || (pr.total > 0 && pr.current >= pr.total) {
				pr.lastUpdate = now
				pr.listener.OnProgress(pr.current, pr.total)
			}
		}
	}
	return n, err
}

type Client struct {
	initialShare     string
	progressListener ClientProgressListener
	logMu            sync.RWMutex
	logListener      ClientLogListener
	mu               sync.Mutex
	protocol         string
	host             string
	port             int
	username         string
	password         string
	shareName        string // SMB share name (e.g. "share", "c$")
	webdavPath       string // WebDAV base path (e.g. "/webdav", "/remote.php/webdav")
	webdavScheme     string // "http" or "https"
	currentPath      string // Unified virtual current path (starts with "/")

	// Underlying protocol clients
	ftpConn      *ftp.ServerConn
	smbSession   *smb2.Session
	smbShare     *smb2.Share
	webdavClient *gowebdav.Client
	sshClient    *ssh.Client
	sftpClient   *sftp.Client

	// Active transfer cancellation state (never guarded by c.mu so CancelTransfer never blocks)
	transferMu           sync.Mutex
	activeTransferCancel context.CancelFunc
	activeTransferCloser io.Closer

	// Loopback HTTP range proxy for media streaming/preview
	proxyMu       sync.Mutex
	proxyServer   *http.Server
	proxyListener net.Listener
	proxyPort     int
	proxyToken    string
}

// NewClient creates a new multi-protocol Client.
func NewClient() *Client {
	return &Client{
		protocol:    ProtocolFTP,
		currentPath: "/",
	}
}

// SetProgressListener sets the listener for transfer progress events.
func (c *Client) SetProgressListener(listener ClientProgressListener) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.progressListener = listener
}

// SetLogListener sets the listener for client protocol & I/O trace logs.
func (c *Client) SetLogListener(listener ClientLogListener) {
	c.logMu.Lock()
	c.logListener = listener
	c.logMu.Unlock()
}

func (c *Client) logEvent(msg string) {
	c.logMu.RLock()
	l := c.logListener
	c.logMu.RUnlock()
	if l != nil {
		l.OnClientLog(msg)
	}
}

func (c *Client) logVerbose(msg string) {
	c.logEvent("[VERBOSE] " + msg)
}

// Connect dials the specified server using the standard FTP protocol (backwards compatibility).
func (c *Client) Connect(host string, port int, timeoutSeconds int) error {
	return c.ConnectWithProtocol(ProtocolFTP, host, port, "", timeoutSeconds)
}

// ConnectWithProtocol dials the specified server using the given protocol ("ftp", "smb", "webdav", "sftp").
// - protocol: "ftp", "smb", "webdav", or "sftp"
// - host: hostname, IP address, or URL (for webdav)
// - port: port number (e.g. 21, 445, 4450, 80, 443, 8080, 22, 2222)
// - shareOrPath: for SMB this is the share name (e.g. "share"); for WebDAV this is the root path (e.g. "/webdav")
// - timeoutSeconds: connection timeout
func (c *Client) ConnectWithProtocol(protocol string, host string, port int, shareOrPath string, timeoutSeconds int) error {
	c.mu.Lock()
	defer c.mu.Unlock()

	c.closeInternal()

	if timeoutSeconds <= 0 {
		timeoutSeconds = 15
	}

	proto := strings.ToLower(strings.TrimSpace(protocol))
	if proto == "" {
		proto = ProtocolFTP
	}

	c.protocol = proto
	c.host = strings.TrimSpace(host)
	c.port = port
	c.currentPath = "/"

	switch proto {
	case ProtocolFTP:
		return c.connectFTP(timeoutSeconds)
	case ProtocolSMB:
		return c.connectSMB(shareOrPath, timeoutSeconds)
	case ProtocolSFTP:
		return c.connectSFTP(timeoutSeconds)
	case ProtocolWebDAV:
		return c.connectWebDAV(shareOrPath)
	default:
		return fmt.Errorf("unsupported protocol: %s (supported: ftp, smb, webdav, sftp)", proto)
	}
}

// Login authenticates with the remote server.
func (c *Client) Login(username, password string) error {
	c.mu.Lock()
	defer c.mu.Unlock()

	c.username = username
	c.password = password

	switch c.protocol {
	case ProtocolFTP:
		return c.loginFTP(username, password)
	case ProtocolSFTP:
		return c.loginSFTP(username, password)
	case ProtocolSMB:
		return c.loginSMB(username, password)
	case ProtocolWebDAV:
		return c.loginWebDAV(username, password)
	default:
		return errors.New("not connected to a valid protocol")
	}
}

// Disconnect terminates the remote session.
func (c *Client) Disconnect() error {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.closeInternal()
	return nil
}

// CancelTransfer aborts any currently running UploadFile/DownloadFile transfer immediately.
func (c *Client) CancelTransfer() {
	c.transferMu.Lock()
	cancel := c.activeTransferCancel
	closer := c.activeTransferCloser
	c.transferMu.Unlock()
	if cancel != nil {
		cancel()
	}
	if closer != nil {
		_ = closer.Close()
	}
}

func (c *Client) setActiveTransfer(cancel context.CancelFunc, closer io.Closer) {
	c.transferMu.Lock()
	c.activeTransferCancel = cancel
	c.activeTransferCloser = closer
	c.transferMu.Unlock()
}

func (c *Client) setActiveTransferCloser(closer io.Closer) {
	c.transferMu.Lock()
	c.activeTransferCloser = closer
	c.transferMu.Unlock()
}

func (c *Client) clearActiveTransfer() {
	c.transferMu.Lock()
	c.activeTransferCancel = nil
	c.activeTransferCloser = nil
	c.transferMu.Unlock()
}

func (c *Client) closeInternal() {
	c.CancelTransfer()
	c.StopMediaProxy()
	c.closeFTP()
	c.closeSFTP()
	c.closeSMB()
	c.closeWebDAV()
	c.currentPath = "/"
	c.shareName = ""
	c.initialShare = ""
	c.progressListener = nil
}

// IsConnected checks whether the connection is currently live.
func (c *Client) IsConnected() bool {
	c.mu.Lock()
	defer c.mu.Unlock()

	switch c.protocol {
	case ProtocolFTP:
		return c.isConnectedFTP()
	case ProtocolSFTP:
		return c.isConnectedSFTP()
	case ProtocolSMB:
		return c.isConnectedSMB()
	case ProtocolWebDAV:
		return c.isConnectedWebDAV()
	default:
		return false
	}
}

// GetCurrentDir returns the normalized current working directory.
func (c *Client) GetCurrentDir() (string, error) {
	c.mu.Lock()
	defer c.mu.Unlock()

	switch c.protocol {
	case ProtocolFTP:
		return c.getCurrentDirFTP()
	case ProtocolSMB:
		return c.getCurrentDirSMB()
	default:
		return c.currentPath, nil
	}
}

// ChangeDir changes the remote directory.
func (c *Client) ChangeDir(targetPath string) error {
	c.mu.Lock()
	defer c.mu.Unlock()

	targetPath = strings.TrimSpace(targetPath)
	if targetPath == "" || targetPath == "." {
		return nil
	}

	newPath := c.resolvePath(targetPath)
	c.logVerbose(fmt.Sprintf("[%s] ChangeDir %q -> %q", strings.ToUpper(c.protocol), targetPath, newPath))

	switch c.protocol {
	case ProtocolFTP:
		return c.changeDirFTP(targetPath, newPath)
	case ProtocolSFTP:
		return c.changeDirSFTP(targetPath, newPath)
	case ProtocolSMB:
		return c.changeDirSMB(targetPath, newPath)
	case ProtocolWebDAV:
		return c.changeDirWebDAV(targetPath, newPath)
	default:
		return errors.New("not connected")
	}
}

// ChangeDirToParent navigates to the parent directory.
func (c *Client) ChangeDirToParent() error {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.changeDirToParentLocked()
}

func (c *Client) changeDirToParentLocked() error {
	switch c.protocol {
	case ProtocolFTP:
		return c.changeDirToParentFTP()
	case ProtocolSMB:
		return c.changeDirToParentSMB()
	case ProtocolWebDAV, ProtocolSFTP:
		parent := path.Dir(c.currentPath)
		if parent == "." || parent == "" {
			parent = "/"
		}
		c.currentPath = parent
		return nil
	default:
		return errors.New("not connected")
	}
}

// MakeDir creates a new directory under the remote path.
func (c *Client) MakeDir(dirName string) error {
	c.mu.Lock()
	defer c.mu.Unlock()

	targetPath := c.resolvePath(dirName)
	c.logVerbose(fmt.Sprintf("[%s] MakeDir %q", strings.ToUpper(c.protocol), targetPath))

	switch c.protocol {
	case ProtocolFTP:
		return c.makeDirFTP(dirName)
	case ProtocolSFTP:
		return c.makeDirSFTP(targetPath)
	case ProtocolSMB:
		return c.makeDirSMB(dirName)
	case ProtocolWebDAV:
		return c.makeDirWebDAV(targetPath)
	default:
		return errors.New("not connected")
	}
}

// DeleteFile deletes a remote file.
func (c *Client) DeleteFile(fileName string) error {
	c.mu.Lock()
	defer c.mu.Unlock()

	targetPath := c.resolvePath(fileName)
	c.logVerbose(fmt.Sprintf("[%s] DeleteFile %q", strings.ToUpper(c.protocol), targetPath))

	switch c.protocol {
	case ProtocolFTP:
		return c.deleteFileFTP(fileName)
	case ProtocolSFTP:
		return c.deleteFileSFTP(targetPath)
	case ProtocolSMB:
		return c.deleteFileSMB(fileName)
	case ProtocolWebDAV:
		return c.deleteFileWebDAV(targetPath)
	default:
		return errors.New("not connected")
	}
}

// DeleteDir removes a remote directory.
func (c *Client) DeleteDir(dirName string) error {
	c.mu.Lock()
	defer c.mu.Unlock()

	targetPath := c.resolvePath(dirName)
	c.logVerbose(fmt.Sprintf("[%s] DeleteDir %q", strings.ToUpper(c.protocol), targetPath))

	switch c.protocol {
	case ProtocolFTP:
		return c.deleteDirFTP(dirName)
	case ProtocolSFTP:
		return c.deleteDirSFTP(targetPath)
	case ProtocolSMB:
		return c.deleteDirSMB(dirName)
	case ProtocolWebDAV:
		return c.deleteDirWebDAV(targetPath)
	default:
		return errors.New("not connected")
	}
}

// Rename renames an existing file or directory on the remote server.
func (c *Client) Rename(oldPath, newPath string) error {
	c.mu.Lock()
	defer c.mu.Unlock()

	resolvedOld := c.resolvePath(oldPath)
	resolvedNew := c.resolvePath(newPath)
	c.logVerbose(fmt.Sprintf("[%s] Rename %q -> %q", strings.ToUpper(c.protocol), resolvedOld, resolvedNew))

	switch c.protocol {
	case ProtocolFTP:
		return c.renameFTP(oldPath, newPath)
	case ProtocolSFTP:
		return c.renameSFTP(resolvedOld, resolvedNew)
	case ProtocolSMB:
		return c.renameSMB(oldPath, newPath)
	case ProtocolWebDAV:
		return c.renameWebDAV(resolvedOld, resolvedNew)
	default:
		return errors.New("not connected")
	}
}

// ListFilesJSON returns the list of directory entries in JSON format.
func (c *Client) ListFilesJSON(targetPath string) (string, error) {
	c.mu.Lock()
	defer c.mu.Unlock()

	listStart := time.Now()
	var (
		entries []FileEntry
		err     error
	)

	switch c.protocol {
	case ProtocolFTP:
		entries, err = c.listFilesFTP(targetPath)
	case ProtocolSFTP:
		entries, err = c.listFilesSFTP(targetPath)
	case ProtocolSMB:
		entries, err = c.listFilesSMB(targetPath)
	case ProtocolWebDAV:
		entries, err = c.listFilesWebDAV(targetPath)
	default:
		return "", errors.New("not connected")
	}

	if err != nil {
		return "", err
	}
	if entries == nil {
		entries = []FileEntry{}
	}

	c.logVerbose(fmt.Sprintf("[%s] Listed %q (%d entries in %dms)", strings.ToUpper(c.protocol), targetPath, len(entries), time.Since(listStart).Milliseconds()))

	data, err := json.Marshal(entries)
	if err != nil {
		return "", fmt.Errorf("JSON encoding failed: %w", err)
	}
	return string(data), nil
}

type remoteStatResult struct {
	Exists   bool  `json:"exists"`
	IsDir    bool  `json:"isDir"`
	Size     int64 `json:"size"`
	Modified int64 `json:"modified"`
}

type previewTextPayload struct {
	Content   string `json:"content"`
	TotalSize int64  `json:"totalSize"`
	Truncated bool   `json:"truncated"`
}

func marshalPreviewPayload(content string, totalSize int64, truncated bool) (string, error) {
	data, err := json.Marshal(previewTextPayload{
		Content:   content,
		TotalSize: totalSize,
		Truncated: truncated,
	})
	if err != nil {
		return "", err
	}
	return string(data), nil
}

// RemoteStatJSON inspects a remote path and returns JSON {"exists":bool,"isDir":bool,"size":int64,"modified":int64}.
func (c *Client) RemoteStatJSON(remotePath string) (string, error) {
	c.mu.Lock()
	defer c.mu.Unlock()

	resolved := c.resolvePath(remotePath)
	var (
		res remoteStatResult
		err error
	)

	switch c.protocol {
	case ProtocolFTP:
		res, err = c.remoteStatFTP(remotePath, resolved)
	case ProtocolSFTP:
		res, err = c.remoteStatSFTP(resolved)
	case ProtocolSMB:
		res, err = c.remoteStatSMB(remotePath)
	case ProtocolWebDAV:
		res, err = c.remoteStatWebDAV(resolved)
	default:
		return "", errors.New("not connected")
	}

	if err != nil {
		return "", err
	}
	b, err := json.Marshal(res)
	if err != nil {
		return "", err
	}
	return string(b), nil
}

// UploadFile uploads localFilePath to remoteFilePath.
func (c *Client) UploadFile(localFilePath, remoteFilePath string) error {
	return c.UploadFileFrom(localFilePath, remoteFilePath, 0)
}

// UploadFileFrom uploads localFilePath to remoteFilePath starting at resumeFrom bytes when supported.
func (c *Client) UploadFileFrom(localFilePath, remoteFilePath string, resumeFrom int64) error {
	c.mu.Lock()
	defer c.mu.Unlock()

	file, err := os.Open(localFilePath)
	if err != nil {
		return fmt.Errorf("failed to open local file %q: %w", localFilePath, err)
	}
	defer file.Close()

	stat, err := file.Stat()
	if err != nil {
		return err
	}
	fileSize := stat.Size()
	if resumeFrom < 0 || resumeFrom >= fileSize {
		if resumeFrom >= fileSize && fileSize > 0 {
			if c.progressListener != nil {
				c.progressListener.OnProgress(fileSize, fileSize)
			}
			return nil
		}
		resumeFrom = 0
	}
	if resumeFrom > 0 {
		if _, seekErr := file.Seek(resumeFrom, io.SeekStart); seekErr != nil {
			resumeFrom = 0
			_, _ = file.Seek(0, io.SeekStart)
		}
	}

	ctx, cancel := context.WithCancel(context.Background())
	c.setActiveTransfer(cancel, nil)
	defer func() {
		cancel()
		c.clearActiveTransfer()
	}()

	listener := c.progressListener
	if listener != nil {
		listener.OnProgress(resumeFrom, fileSize)
	}

	pr := &progressReader{
		reader:     file,
		listener:   listener,
		total:      fileSize,
		current:    resumeFrom,
		lastUpdate: time.Now(),
		ctx:        ctx,
	}

	resolvedRemote := c.resolvePath(remoteFilePath)
	c.logVerbose(fmt.Sprintf("[%s] Uploading %s (%d bytes, offset=%d) -> %s", strings.ToUpper(c.protocol), localFilePath, fileSize, resumeFrom, resolvedRemote))

	switch c.protocol {
	case ProtocolFTP:
		err = c.uploadFromFTP(ctx, file, pr, remoteFilePath, resumeFrom)
	case ProtocolSFTP:
		err = c.uploadFromSFTP(file, pr, resolvedRemote, resumeFrom)
	case ProtocolSMB:
		err = c.uploadFromSMB(file, pr, remoteFilePath, resumeFrom)
	case ProtocolWebDAV:
		err = c.uploadFromWebDAV(file, pr, resolvedRemote, fileSize, resumeFrom)
	default:
		return errors.New("not connected")
	}

	if ctx.Err() != nil {
		return ErrTransferCanceled
	}
	if err == nil && listener != nil {
		listener.OnProgress(fileSize, fileSize)
	}
	return err
}

// DownloadFile downloads remoteFilePath and writes it to localFilePath.
func (c *Client) DownloadFile(remoteFilePath, localFilePath string) error {
	return c.DownloadFileFrom(remoteFilePath, localFilePath, 0)
}

// DownloadFileFrom downloads remoteFilePath starting at resumeFrom bytes and writes/appends to localFilePath.
func (c *Client) DownloadFileFrom(remoteFilePath, localFilePath string, resumeFrom int64) error {
	c.mu.Lock()
	defer c.mu.Unlock()

	resolvedRemote := c.resolvePath(remoteFilePath)

	destDir := filepath.Dir(localFilePath)
	if err := os.MkdirAll(destDir, 0755); err != nil {
		return fmt.Errorf("failed to create local directory %q: %w", destDir, err)
	}

	if resumeFrom < 0 {
		resumeFrom = 0
	}

	flags := os.O_WRONLY | os.O_CREATE
	if resumeFrom > 0 {
		flags |= os.O_APPEND
	} else {
		flags |= os.O_TRUNC
	}
	outFile, err := os.OpenFile(localFilePath, flags, 0644)
	if err != nil {
		return fmt.Errorf("failed to open destination file %q: %w", localFilePath, err)
	}
	defer outFile.Close()

	// Determine remote total size if available
	var total int64 = -1
	switch c.protocol {
	case ProtocolFTP:
		total = c.remoteSizeFTP(remoteFilePath)
	case ProtocolSFTP:
		total = c.remoteSizeSFTP(resolvedRemote)
	case ProtocolSMB:
		total = c.remoteSizeSMB(remoteFilePath)
	case ProtocolWebDAV:
		total = c.remoteSizeWebDAV(resolvedRemote)
	}

	if total > 0 && resumeFrom >= total {
		if c.progressListener != nil {
			c.progressListener.OnProgress(total, total)
		}
		return nil
	}

	ctx, cancel := context.WithCancel(context.Background())
	c.setActiveTransfer(cancel, nil)
	defer func() {
		cancel()
		c.clearActiveTransfer()
	}()

	listener := c.progressListener
	if listener != nil {
		listener.OnProgress(resumeFrom, total)
	}

	pw := &progressWriter{
		writer:     outFile,
		listener:   listener,
		total:      total,
		current:    resumeFrom,
		lastUpdate: time.Now(),
		ctx:        ctx,
	}

	resetLocalToZero := func() error {
		if truncErr := outFile.Truncate(0); truncErr != nil {
			return truncErr
		}
		if _, seekErr := outFile.Seek(0, io.SeekStart); seekErr != nil {
			return seekErr
		}
		resumeFrom = 0
		pw.current = 0
		return nil
	}

	buf := make([]byte, 128*1024)
	c.logVerbose(fmt.Sprintf("[%s] Downloading %s (expected: %d bytes, offset=%d) -> %s", strings.ToUpper(c.protocol), resolvedRemote, total, resumeFrom, localFilePath))

	switch c.protocol {
	case ProtocolFTP:
		err = c.downloadFromFTP(ctx, pw, remoteFilePath, resumeFrom, resetLocalToZero, buf)
	case ProtocolSFTP:
		err = c.downloadFromSFTP(pw, resolvedRemote, resumeFrom, resetLocalToZero, buf)
	case ProtocolSMB:
		err = c.downloadFromSMB(pw, remoteFilePath, resumeFrom, resetLocalToZero, buf)
	case ProtocolWebDAV:
		err = c.downloadFromWebDAV(ctx, pw, resolvedRemote, total, resumeFrom, resetLocalToZero, buf)
	default:
		return errors.New("not connected")
	}

	if ctx.Err() != nil {
		return ErrTransferCanceled
	}
	if err == nil && listener != nil {
		if total > 0 {
			listener.OnProgress(total, total)
		} else {
			listener.OnProgress(pw.current, pw.current)
		}
	}
	return err
}

// resolvePath computes the canonical virtual path from the current directory and input path.
func (c *Client) resolvePath(input string) string {
	input = strings.TrimSpace(input)
	if input == "" {
		return c.currentPath
	}
	input = strings.ReplaceAll(input, "\\", "/")
	if strings.HasPrefix(input, "/") {
		return path.Clean(input)
	}
	return path.Clean(path.Join(c.currentPath, input))
}

// GetShareOrPath returns the current active share (for SMB) or subpath (for WebDAV).
func (c *Client) GetShareOrPath() string {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.protocol == ProtocolSMB {
		return c.shareName
	}
	if c.protocol == ProtocolWebDAV {
		return c.webdavPath
	}
	return ""
}

// GetPort returns the active connection port.
func (c *Client) GetPort() int {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.port
}
