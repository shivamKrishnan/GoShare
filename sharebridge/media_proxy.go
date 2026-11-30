package sharebridge

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"path"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"github.com/jlaffaye/ftp"
)

func generateProxyToken() string {
	b := make([]byte, 16)
	if _, err := rand.Read(b); err != nil {
		return fmt.Sprintf("%d", time.Now().UnixNano())
	}
	return hex.EncodeToString(b)
}

// StartMediaProxy ensures the loopback HTTP range proxy is running and returns its base URL.
func (c *Client) StartMediaProxy() (string, error) {
	c.proxyMu.Lock()
	defer c.proxyMu.Unlock()

	if c.proxyServer != nil && c.proxyPort > 0 && c.proxyToken != "" {
		return fmt.Sprintf("http://127.0.0.1:%d", c.proxyPort), nil
	}

	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return "", fmt.Errorf("failed to bind local media proxy: %w", err)
	}

	tcpAddr, ok := ln.Addr().(*net.TCPAddr)
	if !ok {
		_ = ln.Close()
		return "", errors.New("unexpected proxy listener address type")
	}

	token := generateProxyToken()
	mux := http.NewServeMux()
	mux.HandleFunc("/stream", c.handleStreamRequest)

	srv := &http.Server{
		Handler:           mux,
		ReadHeaderTimeout: 15 * time.Second,
	}

	c.proxyListener = ln
	c.proxyServer = srv
	c.proxyPort = tcpAddr.Port
	c.proxyToken = token

	go func() {
		if serveErr := srv.Serve(ln); serveErr != nil && !errors.Is(serveErr, http.ErrServerClosed) {
			c.logVerbose(fmt.Sprintf("[PROXY] HTTP media proxy exited: %v", serveErr))
		}
	}()

	c.logVerbose(fmt.Sprintf("[PROXY] Started loopback HTTP range proxy on 127.0.0.1:%d", c.proxyPort))
	return fmt.Sprintf("http://127.0.0.1:%d", c.proxyPort), nil
}

// StopMediaProxy shuts down the loopback HTTP range proxy if active.
func (c *Client) StopMediaProxy() {
	c.proxyMu.Lock()
	srv := c.proxyServer
	ln := c.proxyListener
	c.proxyServer = nil
	c.proxyListener = nil
	c.proxyPort = 0
	c.proxyToken = ""
	c.proxyMu.Unlock()

	if srv != nil {
		ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
		_ = srv.Shutdown(ctx)
		cancel()
	}
	if ln != nil {
		_ = ln.Close()
	}
}

// GetStreamURL returns a local HTTP URL suitable for streaming or seeking remote media files.
func (c *Client) GetStreamURL(remotePath string) (string, error) {
	c.mu.Lock()
	if c.protocol == "" {
		c.mu.Unlock()
		return "", errors.New("client not connected")
	}
	resolved := c.resolvePath(remotePath)
	c.mu.Unlock()

	baseURL, err := c.StartMediaProxy()
	if err != nil {
		return "", err
	}

	c.proxyMu.Lock()
	token := c.proxyToken
	c.proxyMu.Unlock()

	if token == "" {
		return "", errors.New("media proxy token unavailable")
	}

	return fmt.Sprintf("%s/stream?token=%s&path=%s", baseURL, url.QueryEscape(token), url.QueryEscape(resolved)), nil
}

func (c *Client) handleStreamRequest(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet && r.Method != http.MethodHead {
		http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		return
	}

	c.proxyMu.Lock()
	expectedToken := c.proxyToken
	c.proxyMu.Unlock()

	if expectedToken == "" || r.URL.Query().Get("token") != expectedToken {
		http.Error(w, "Unauthorized", http.StatusUnauthorized)
		return
	}

	rawPath := r.URL.Query().Get("path")
	if strings.TrimSpace(rawPath) == "" {
		http.Error(w, "Missing path parameter", http.StatusBadRequest)
		return
	}

	c.mu.Lock()
	proto := c.protocol
	host := c.host
	port := c.port
	username := c.username
	password := c.password
	webdavScheme := c.webdavScheme
	webdavPath := c.webdavPath
	sftpClient := c.sftpClient
	smbShare := c.smbShare
	resolved := c.resolvePath(rawPath)
	var smbRelPath string
	var smbResolveErr error
	if proto == ProtocolSMB {
		smbRelPath, smbResolveErr = c.resolveSMBPathLocked(resolved, true)
		smbShare = c.smbShare
	}
	wdRelPath := ""
	if proto == ProtocolWebDAV {
		wdRelPath = c.toWebDAVPath(resolved)
	}
	c.mu.Unlock()

	mimeType := detectMediaMimeType(resolved)
	fileName := path.Base(resolved)
	w.Header().Set("Content-Type", mimeType)
	w.Header().Set("Accept-Ranges", "bytes")
	w.Header().Set("Content-Disposition", fmt.Sprintf(`inline; filename="%s"`, strings.ReplaceAll(fileName, `"`, "_")))
	w.Header().Set("Cache-Control", "no-store")

	switch proto {
	case ProtocolSMB:
		if smbResolveErr != nil {
			http.Error(w, smbResolveErr.Error(), http.StatusBadRequest)
			return
		}
		if smbShare == nil {
			http.Error(w, "SMB share not mounted", http.StatusServiceUnavailable)
			return
		}
		f, err := smbShare.Open(smbRelPath)
		if err != nil {
			http.Error(w, fmt.Sprintf("Failed to open SMB file: %v", err), http.StatusNotFound)
			return
		}
		defer f.Close()

		st, err := f.Stat()
		if err != nil {
			http.Error(w, fmt.Sprintf("Failed to stat SMB file: %v", err), http.StatusInternalServerError)
			return
		}
		if st.IsDir() {
			http.Error(w, "Cannot stream directory", http.StatusBadRequest)
			return
		}
		serveReadSeekerRange(w, r, f, st.Size())

	case ProtocolSFTP:
		if sftpClient == nil {
			http.Error(w, "SFTP client not connected", http.StatusServiceUnavailable)
			return
		}
		f, err := sftpClient.Open(resolved)
		if err != nil {
			http.Error(w, fmt.Sprintf("Failed to open SFTP file: %v", err), http.StatusNotFound)
			return
		}
		defer f.Close()

		st, err := f.Stat()
		if err != nil {
			http.Error(w, fmt.Sprintf("Failed to stat SFTP file: %v", err), http.StatusInternalServerError)
			return
		}
		if st.IsDir() {
			http.Error(w, "Cannot stream directory", http.StatusBadRequest)
			return
		}
		serveReadSeekerRange(w, r, f, st.Size())

	case ProtocolWebDAV:
		if host == "" {
			http.Error(w, "WebDAV client not connected", http.StatusServiceUnavailable)
			return
		}
		c.serveWebDAVRange(w, r, webdavScheme, host, port, webdavPath, wdRelPath, username, password)

	case ProtocolFTP:
		if host == "" {
			http.Error(w, "FTP client not connected", http.StatusServiceUnavailable)
			return
		}
		c.serveFTPRange(w, r, host, port, username, password, resolved)

	default:
		http.Error(w, "Unsupported protocol", http.StatusBadRequest)
	}
}

func serveReadSeekerRange(w http.ResponseWriter, r *http.Request, rs io.ReadSeeker, totalSize int64) {
	if totalSize <= 0 {
		w.Header().Set("Content-Length", "0")
		w.WriteHeader(http.StatusOK)
		return
	}

	rangeHeader := strings.TrimSpace(r.Header.Get("Range"))
	start, end, hasRange, err := parseHTTPRange(rangeHeader, totalSize)
	if err != nil {
		w.Header().Set("Content-Range", fmt.Sprintf("bytes */%d", totalSize))
		http.Error(w, err.Error(), http.StatusRequestedRangeNotSatisfiable)
		return
	}

	length := end - start + 1
	if start > 0 {
		if _, seekErr := rs.Seek(start, io.SeekStart); seekErr != nil {
			http.Error(w, fmt.Sprintf("Seek failed: %v", seekErr), http.StatusInternalServerError)
			return
		}
	}

	w.Header().Set("Content-Length", strconv.FormatInt(length, 10))
	if hasRange {
		w.Header().Set("Content-Range", fmt.Sprintf("bytes %d-%d/%d", start, end, totalSize))
		w.WriteHeader(http.StatusPartialContent)
	} else {
		w.WriteHeader(http.StatusOK)
	}

	if r.Method == http.MethodHead {
		return
	}

	buf := make([]byte, 128*1024)
	_, _ = copyWithContext(r.Context(), w, io.LimitReader(rs, length), buf)
}

func (c *Client) serveWebDAVRange(
	w http.ResponseWriter,
	r *http.Request,
	scheme, host string,
	port int,
	baseSubpath, relPath, username, password string,
) {
	targetURL := buildWebDAVResourceURL(scheme, host, port, baseSubpath, relPath)
	req, err := http.NewRequestWithContext(r.Context(), r.Method, targetURL, nil)
	if err != nil {
		http.Error(w, err.Error(), http.StatusInternalServerError)
		return
	}
	if username != "" {
		req.SetBasicAuth(username, password)
	}
	if rng := r.Header.Get("Range"); rng != "" {
		req.Header.Set("Range", rng)
	}

	httpClient := &http.Client{
		Transport: newWebDAVTransport(),
		Timeout:   0,
	}
	resp, err := httpClient.Do(req)
	if err != nil {
		if !errors.Is(err, context.Canceled) {
			http.Error(w, fmt.Sprintf("WebDAV upstream error: %v", err), http.StatusBadGateway)
		}
		return
	}
	defer resp.Body.Close()

	if ct := resp.Header.Get("Content-Type"); ct != "" && ct != "application/octet-stream" {
		w.Header().Set("Content-Type", ct)
	}
	if cl := resp.Header.Get("Content-Length"); cl != "" {
		w.Header().Set("Content-Length", cl)
	}
	if cr := resp.Header.Get("Content-Range"); cr != "" {
		w.Header().Set("Content-Range", cr)
	}
	if ar := resp.Header.Get("Accept-Ranges"); ar != "" {
		w.Header().Set("Accept-Ranges", ar)
	}

	w.WriteHeader(resp.StatusCode)
	if r.Method == http.MethodHead {
		return
	}
	buf := make([]byte, 128*1024)
	_, _ = copyWithContext(r.Context(), w, resp.Body, buf)
}

func (c *Client) serveFTPRange(
	w http.ResponseWriter,
	r *http.Request,
	host string,
	port int,
	username, password, remotePath string,
) {
	addr := fmt.Sprintf("%s:%d", host, port)
	conn, err := ftp.Dial(
		addr,
		ftp.DialWithTimeout(15*time.Second),
		ftp.DialWithDisabledMLSD(true),
	)
	if err != nil {
		http.Error(w, fmt.Sprintf("FTP stream dial error: %v", err), http.StatusBadGateway)
		return
	}
	defer func() {
		_ = conn.Quit()
	}()

	if err := conn.Login(username, password); err != nil {
		http.Error(w, fmt.Sprintf("FTP stream login failed: %v", err), http.StatusUnauthorized)
		return
	}

	totalSize, sizeErr := conn.FileSize(remotePath)
	if sizeErr != nil || totalSize < 0 {
		// Fallback to parent directory listing size lookup
		if entries, listErr := conn.List(path.Dir(remotePath)); listErr == nil {
			base := path.Base(remotePath)
			for _, e := range entries {
				if e != nil && e.Name == base {
					totalSize = int64(e.Size)
					sizeErr = nil
					break
				}
			}
		}
	}

	rangeHeader := strings.TrimSpace(r.Header.Get("Range"))
	if totalSize == 0 && sizeErr == nil {
		w.Header().Set("Content-Length", "0")
		w.WriteHeader(http.StatusOK)
		return
	}

	var start int64
	var end int64 = -1
	hasRange := false
	if sizeErr == nil && totalSize > 0 {
		var parseErr error
		start, end, hasRange, parseErr = parseHTTPRange(rangeHeader, totalSize)
		if parseErr != nil {
			w.Header().Set("Content-Range", fmt.Sprintf("bytes */%d", totalSize))
			http.Error(w, parseErr.Error(), http.StatusRequestedRangeNotSatisfiable)
			return
		}
	}

	if r.Method == http.MethodHead {
		if sizeErr == nil && totalSize > 0 {
			length := end - start + 1
			w.Header().Set("Content-Length", strconv.FormatInt(length, 10))
			if hasRange {
				w.Header().Set("Content-Range", fmt.Sprintf("bytes %d-%d/%d", start, end, totalSize))
				w.WriteHeader(http.StatusPartialContent)
			} else {
				w.WriteHeader(http.StatusOK)
			}
		} else {
			w.WriteHeader(http.StatusOK)
		}
		return
	}

	var resp *ftp.Response
	var retrErr error
	if hasRange && start > 0 {
		resp, retrErr = conn.RetrFrom(remotePath, uint64(start))
		if retrErr != nil {
			// Server may not support REST; fall back to full stream from byte 0
			start = 0
			hasRange = false
			if sizeErr == nil && totalSize > 0 {
				end = totalSize - 1
			}
			resp, retrErr = conn.Retr(remotePath)
		}
	} else {
		resp, retrErr = conn.Retr(remotePath)
	}
	if retrErr != nil {
		http.Error(w, fmt.Sprintf("FTP retrieve failed: %v", retrErr), http.StatusNotFound)
		return
	}

	// Ensure connection closes immediately if HTTP client cancels (e.g. player scrub)
	doneWatch := make(chan struct{})
	go func() {
		select {
		case <-r.Context().Done():
			_ = resp.Close()
			_ = conn.Quit()
		case <-doneWatch:
		}
	}()
	defer func() {
		close(doneWatch)
		_ = resp.Close()
	}()

	if sizeErr == nil && totalSize > 0 {
		length := end - start + 1
		w.Header().Set("Content-Length", strconv.FormatInt(length, 10))
		if hasRange {
			w.Header().Set("Content-Range", fmt.Sprintf("bytes %d-%d/%d", start, end, totalSize))
			w.WriteHeader(http.StatusPartialContent)
		} else {
			w.WriteHeader(http.StatusOK)
		}
		buf := make([]byte, 128*1024)
		_, _ = copyWithContext(r.Context(), w, io.LimitReader(resp, length), buf)
	} else {
		w.WriteHeader(http.StatusOK)
		buf := make([]byte, 128*1024)
		_, _ = copyWithContext(r.Context(), w, resp, buf)
	}
}

func parseHTTPRange(rangeHeader string, totalSize int64) (start int64, end int64, hasRange bool, err error) {
	if rangeHeader == "" {
		return 0, totalSize - 1, false, nil
	}
	if !strings.HasPrefix(strings.ToLower(rangeHeader), "bytes=") {
		return 0, 0, false, errors.New("invalid range unit")
	}
	spec := strings.TrimSpace(rangeHeader[len("bytes="):])
	if comma := strings.Index(spec, ","); comma != -1 {
		spec = strings.TrimSpace(spec[:comma])
	}
	parts := strings.SplitN(spec, "-", 2)
	if len(parts) != 2 {
		return 0, 0, false, errors.New("malformed range header")
	}
	startStr := strings.TrimSpace(parts[0])
	endStr := strings.TrimSpace(parts[1])

	if startStr == "" {
		if endStr == "" {
			return 0, 0, false, errors.New("empty range")
		}
		suffix, convErr := strconv.ParseInt(endStr, 10, 64)
		if convErr != nil || suffix <= 0 {
			return 0, 0, false, errors.New("invalid suffix range")
		}
		if suffix >= totalSize {
			start = 0
		} else {
			start = totalSize - suffix
		}
		end = totalSize - 1
		return start, end, true, nil
	}

	var convErr error
	start, convErr = strconv.ParseInt(startStr, 10, 64)
	if convErr != nil || start < 0 || start >= totalSize {
		return 0, 0, false, errors.New("range start out of bounds")
	}

	if endStr == "" {
		end = totalSize - 1
	} else {
		end, convErr = strconv.ParseInt(endStr, 10, 64)
		if convErr != nil || end < start {
			return 0, 0, false, errors.New("range end out of bounds")
		}
		if end >= totalSize {
			end = totalSize - 1
		}
	}
	return start, end, true, nil
}

func copyWithContext(ctx context.Context, dst io.Writer, src io.Reader, buf []byte) (int64, error) {
	var written int64
	for {
		if ctx.Err() != nil {
			return written, ctx.Err()
		}
		nr, er := src.Read(buf)
		if nr > 0 {
			nw, ew := dst.Write(buf[:nr])
			if nw > 0 {
				written += int64(nw)
			}
			if ew != nil {
				return written, ew
			}
			if nr != nw {
				return written, io.ErrShortWrite
			}
		}
		if er != nil {
			if er == io.EOF {
				return written, nil
			}
			return written, er
		}
	}
}

func detectMediaMimeType(remotePath string) string {
	ext := strings.ToLower(filepath.Ext(remotePath))
	switch ext {
	// Video
	case ".mp4", ".m4v":
		return "video/mp4"
	case ".mkv":
		return "video/x-matroska"
	case ".webm":
		return "video/webm"
	case ".avi":
		return "video/x-msvideo"
	case ".mov":
		return "video/quicktime"
	case ".ts", ".m2ts":
		return "video/mp2t"
	case ".flv":
		return "video/x-flv"
	case ".3gp":
		return "video/3gpp"
	case ".wmv":
		return "video/x-ms-wmv"
	// Audio
	case ".mp3":
		return "audio/mpeg"
	case ".flac":
		return "audio/flac"
	case ".wav":
		return "audio/wav"
	case ".ogg", ".oga":
		return "audio/ogg"
	case ".opus":
		return "audio/opus"
	case ".m4a":
		return "audio/mp4"
	case ".aac":
		return "audio/aac"
	case ".wma":
		return "audio/x-ms-wma"
	// Images
	case ".jpg", ".jpeg":
		return "image/jpeg"
	case ".png":
		return "image/png"
	case ".webp":
		return "image/webp"
	case ".gif":
		return "image/gif"
	case ".bmp":
		return "image/bmp"
	case ".svg":
		return "image/svg+xml"
	// Documents / Text
	case ".txt", ".log", ".md", ".csv", ".kt", ".java", ".go", ".py", ".js", ".ts2", ".sh", ".yaml", ".yml", ".toml", ".ini", ".conf":
		return "text/plain; charset=utf-8"
	case ".json":
		return "application/json"
	case ".xml":
		return "application/xml"
	case ".html", ".htm":
		return "text/html; charset=utf-8"
	case ".pdf":
		return "application/pdf"
	default:
		return "application/octet-stream"
	}
}

// ReadPreviewTextJSON downloads up to maxBytes of a remote file for instant in-app text/code preview.
func (c *Client) ReadPreviewTextJSON(remotePath string, maxBytes int64) (string, error) {
	if maxBytes <= 0 {
		maxBytes = 256 * 1024
	}
	c.mu.Lock()
	defer c.mu.Unlock()

	resolved := c.resolvePath(remotePath)
	var rc io.ReadCloser
	var totalSize int64 = -1

	switch c.protocol {
	case ProtocolFTP:
		if c.ftpConn == nil {
			return "", errors.New("FTP client not connected")
		}
		if sz, err := c.ftpConn.FileSize(remotePath); err == nil {
			totalSize = sz
		}
		resp, err := c.ftpConn.Retr(remotePath)
		if err != nil {
			return "", fmt.Errorf("failed to preview FTP file %q: %w", remotePath, err)
		}
		rc = resp

	case ProtocolSFTP:
		if c.sftpClient == nil {
			return "", errors.New("SFTP client not connected")
		}
		f, err := c.sftpClient.Open(resolved)
		if err != nil {
			return "", fmt.Errorf("failed to preview SFTP file %q: %w", resolved, err)
		}
		if st, stErr := f.Stat(); stErr == nil {
			totalSize = st.Size()
		}
		rc = f

	case ProtocolSMB:
		smbPath, err := c.resolveSMBPathLocked(remotePath, true)
		if err != nil {
			return "", err
		}
		if c.smbShare == nil {
			return "", errors.New("please select a shared folder first")
		}
		f, err := c.smbShare.Open(smbPath)
		if err != nil {
			return "", fmt.Errorf("failed to preview SMB file %q: %w", smbPath, err)
		}
		if st, stErr := f.Stat(); stErr == nil {
			totalSize = st.Size()
		}
		rc = f

	case ProtocolWebDAV:
		if c.webdavClient == nil {
			return "", errors.New("WebDAV client not connected")
		}
		wdPath := c.toWebDAVPath(resolved)
		if st, stErr := c.webdavClient.Stat(wdPath); stErr == nil {
			totalSize = st.Size()
		}
		r, err := c.webdavClient.ReadStreamRange(wdPath, 0, maxBytes+1)
		if err != nil {
			r, err = c.webdavClient.ReadStream(wdPath)
			if err != nil {
				return "", fmt.Errorf("failed to preview WebDAV file %q: %w", wdPath, err)
			}
		}
		rc = r

	default:
		return "", errors.New("not connected")
	}
	defer rc.Close()

	data, err := io.ReadAll(io.LimitReader(rc, maxBytes+1))
	if err != nil {
		return "", err
	}
	truncated := int64(len(data)) > maxBytes
	if truncated {
		data = data[:maxBytes]
	}
	if totalSize < 0 {
		totalSize = int64(len(data))
	}

	return marshalPreviewPayload(string(data), totalSize, truncated)
}

func newWebDAVTransport() *http.Transport {
	return &http.Transport{
		TLSClientConfig: insecureTLSConfig(),
		Proxy:           http.ProxyFromEnvironment,
		DialContext: (&net.Dialer{
			Timeout:   15 * time.Second,
			KeepAlive: 30 * time.Second,
		}).DialContext,
		ForceAttemptHTTP2:     true,
		MaxIdleConns:          100,
		IdleConnTimeout:       90 * time.Second,
		TLSHandshakeTimeout:   10 * time.Second,
		ExpectContinueTimeout: 1 * time.Second,
		ResponseHeaderTimeout: 60 * time.Second,
	}
}

func buildWebDAVResourceURL(scheme, host string, port int, subpath, relPath string) string {
	if scheme == "" {
		scheme = "http"
	}
	hostPort := host
	if !strings.Contains(host, ":") && port > 0 {
		if (scheme == "http" && port != 80) || (scheme == "https" && port != 443) {
			hostPort = fmt.Sprintf("%s:%d", host, port)
		}
	}
	base := fmt.Sprintf("%s://%s", scheme, hostPort)
	cleanSub := "/" + strings.Trim(subpath, "/")
	if cleanSub != "/" {
		base += cleanSub
	}
	cleanRel := "/" + strings.TrimLeft(relPath, "/")
	if cleanRel == "/" {
		return base + "/"
	}
	segs := strings.Split(strings.TrimPrefix(cleanRel, "/"), "/")
	for i, s := range segs {
		segs[i] = url.PathEscape(s)
	}
	return base + "/" + strings.Join(segs, "/")
}
