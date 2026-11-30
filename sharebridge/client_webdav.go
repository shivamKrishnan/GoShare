package sharebridge

import (
	"context"
	"crypto/tls"
	"encoding/base64"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"path"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/studio-b12/gowebdav"
)

func (c *Client) connectWebDAV(shareOrPath string) error {
	cleanHost := c.host
	scheme := "http"
	if strings.HasPrefix(strings.ToLower(cleanHost), "https://") {
		scheme = "https"
		cleanHost = strings.TrimPrefix(cleanHost, "https://")
		if c.port <= 0 {
			c.port = 443
		}
	} else if strings.HasPrefix(strings.ToLower(cleanHost), "http://") {
		cleanHost = strings.TrimPrefix(cleanHost, "http://")
	}
	if idx := strings.Index(cleanHost, "/"); idx != -1 {
		if shareOrPath == "" {
			shareOrPath = cleanHost[idx:]
		}
		cleanHost = cleanHost[:idx]
	}
	if strings.Contains(cleanHost, ":") {
		parts := strings.Split(cleanHost, ":")
		cleanHost = parts[0]
		if p, err := strconv.Atoi(parts[1]); err == nil && p > 0 {
			c.port = p
		}
	}
	if c.port <= 0 {
		if scheme == "https" {
			c.port = 443
		} else {
			c.port = 8080
		}
	}
	c.host = cleanHost
	c.webdavScheme = scheme
	c.webdavPath = strings.TrimSpace(shareOrPath)
	c.logVerbose(fmt.Sprintf("[WebDAV] Target configured: %s://%s:%d%s", c.webdavScheme, c.host, c.port, c.webdavPath))
	return nil
}

func (c *Client) loginWebDAV(username, password string) error {
	scheme := c.webdavScheme
	if scheme == "" {
		scheme = "http"
		if c.port == 443 || strings.HasPrefix(strings.ToLower(c.host), "https://") {
			scheme = "https"
		}
	}

	rawHost := c.host
	rawHost = strings.TrimPrefix(rawHost, "https://")
	rawHost = strings.TrimPrefix(rawHost, "http://")
	if idx := strings.Index(rawHost, "/"); idx != -1 {
		if c.webdavPath == "" {
			c.webdavPath = rawHost[idx:]
		}
		rawHost = rawHost[:idx]
	}

	hostOnly := rawHost
	portNum := c.port
	if strings.Contains(rawHost, ":") {
		parts := strings.Split(rawHost, ":")
		hostOnly = parts[0]
		if p, err := strconv.Atoi(parts[1]); err == nil && p > 0 {
			portNum = p
		}
	}
	if portNum <= 0 {
		if scheme == "https" {
			portNum = 443
		} else {
			portNum = 8080
		}
	}

	// 1. If user explicitly specified a subpath, test that exact subpath first
	userSubpath := strings.TrimSpace(c.webdavPath)
	if userSubpath != "" && userSubpath != "/" {
		wdClient, subUri := createWebDAVClient(scheme, hostOnly, portNum, userSubpath, username, password)
		c.logVerbose(fmt.Sprintf("[WebDAV] Probing PROPFIND %s...", subUri))
		testErr := testWebDAVEndpoint(wdClient)
		if testErr == nil {
			wdClient.SetTimeout(0) // Remove timeout so file body streaming is not interrupted
			c.webdavClient = wdClient
			c.webdavPath = "/" + strings.Trim(userSubpath, "/")
			c.port = portNum
			c.currentPath = "/"
			c.logVerbose(fmt.Sprintf("[WebDAV] Connected at %s", subUri))
			return nil
		}
		c.logVerbose(fmt.Sprintf("[WebDAV] Subpath %s probe failed: %v", subUri, testErr))
		if strings.Contains(testErr.Error(), "401") {
			return fmt.Errorf("WebDAV authentication failed: 401 Unauthorized (invalid username or password)")
		}
	}

	// 2. Test root "/" on specified port
	wdClient, baseUri := createWebDAVClient(scheme, hostOnly, portNum, "/", username, password)
	c.logVerbose(fmt.Sprintf("[WebDAV] Probing PROPFIND %s/...", baseUri))
	rootErr := testWebDAVEndpoint(wdClient)
	if rootErr == nil {
		wdClient.SetTimeout(0) // Remove timeout so file body streaming is not interrupted
		c.webdavClient = wdClient
		c.webdavPath = "/"
		c.port = portNum
		c.currentPath = "/"
		c.logVerbose(fmt.Sprintf("[WebDAV] Connected at %s/", baseUri))
		return nil
	}
	c.logVerbose(fmt.Sprintf("[WebDAV] Root %s/ probe returned: %v; starting auto-discovery...", baseUri, rootErr))
	if strings.Contains(rootErr.Error(), "401") {
		return fmt.Errorf("WebDAV authentication failed: 401 Unauthorized (invalid username or password)")
	}

	// 3. Root returned 404/405 or connection failed -> Auto-probe candidate paths and alternate ports
	candidates := []string{
		"/",
		"/webdav",
		"/dav",
		"/remote.php/webdav",
		"/files",
		"/share",
		"/media",
		"/storage",
		"/content",
	}
	if userSubpath != "" && userSubpath != "/" {
		candidates = append([]string{"/" + strings.Trim(userSubpath, "/")}, candidates...)
	}
	if username != "" {
		candidates = append([]string{"/remote.php/dav/files/" + username}, candidates...)
	}

	// Candidate ports to probe
	candPorts := []int{portNum}
	for _, ap := range []int{8080, 8081, 80, 8443, 443} {
		found := false
		for _, p := range candPorts {
			if p == ap {
				found = true
				break
			}
		}
		if !found {
			candPorts = append(candPorts, ap)
		}
	}

	type probeResult struct {
		subpath string
		port    int
		client  *gowebdav.Client
		err     error
	}

	probeChan := make(chan probeResult, len(candidates)*len(candPorts)+4)
	var wg sync.WaitGroup

	for _, p := range candPorts {
		for _, cand := range candidates {
			if p == portNum && cand == "/" {
				continue
			}
			wg.Add(1)
			go func(prt int, sp string) {
				defer wg.Done()
				clScheme := scheme
				if prt == 443 || prt == 8443 {
					clScheme = "https"
				}
				cl, _ := createWebDAVClient(clScheme, hostOnly, prt, sp, username, password)
				err := testWebDAVEndpoint(cl)
				if err == nil || strings.Contains(err.Error(), "401") {
					probeChan <- probeResult{subpath: sp, port: prt, client: cl, err: err}
				}
			}(p, cand)
		}
	}

	wg.Wait()
	close(probeChan)

	// Check if any probe succeeded
	for res := range probeChan {
		if res.err == nil {
			res.client.SetTimeout(0) // Remove timeout so file body streaming is not interrupted
			c.webdavClient = res.client
			c.webdavPath = res.subpath
			c.port = res.port
			c.currentPath = "/"
			c.logVerbose(fmt.Sprintf("[WebDAV] Auto-discovered endpoint %s:%d%s", hostOnly, res.port, res.subpath))
			return nil
		}
		if strings.Contains(res.err.Error(), "401") {
			return fmt.Errorf("WebDAV authentication failed at discovered endpoint %s:%d%s: 401 Unauthorized (invalid credentials)", hostOnly, res.port, res.subpath)
		}
	}

	// 4. Probing could not find an active WebDAV endpoint
	return fmt.Errorf("WebDAV endpoint not found (PROPFIND returned 404 on %s). If your server hosts WebDAV under a subpath (e.g. /webdav, /dav, or /remote.php/webdav), please specify it in 'WebDAV Subpath', or check if your WebDAV server uses a different port (e.g. 8080)", baseUri)
}

func (c *Client) closeWebDAV() {
	if c.webdavClient != nil {
		c.webdavClient = nil
		c.logVerbose("[WebDAV] Released client session")
	}
}

func (c *Client) isConnectedWebDAV() bool {
	return c.webdavClient != nil
}

func (c *Client) changeDirWebDAV(targetPath, newPath string) error {
	if c.webdavClient == nil {
		return errors.New("WebDAV client not connected")
	}
	wdPath := c.toWebDAVPath(newPath)
	stat, err := c.webdavClient.Stat(wdPath)
	if err != nil && wdPath != "/" {
		return fmt.Errorf("directory not found: %w", err)
	}
	if stat != nil && !stat.IsDir() {
		return fmt.Errorf("%q is not a directory", targetPath)
	}
	c.currentPath = newPath
	return nil
}

func (c *Client) makeDirWebDAV(targetPath string) error {
	if c.webdavClient == nil {
		return errors.New("WebDAV client not connected")
	}
	return c.webdavClient.Mkdir(c.toWebDAVPath(targetPath), 0755)
}

func (c *Client) deleteFileWebDAV(targetPath string) error {
	if c.webdavClient == nil {
		return errors.New("WebDAV client not connected")
	}
	return c.webdavClient.Remove(c.toWebDAVPath(targetPath))
}

func (c *Client) deleteDirWebDAV(targetPath string) error {
	if c.webdavClient == nil {
		return errors.New("WebDAV client not connected")
	}
	return c.webdavClient.RemoveAll(c.toWebDAVPath(targetPath))
}

func (c *Client) renameWebDAV(resolvedOld, resolvedNew string) error {
	if c.webdavClient == nil {
		return errors.New("WebDAV client not connected")
	}
	c.webdavClient.SetTimeout(0)
	wdOld := c.toWebDAVPath(resolvedOld)
	wdNew := c.toWebDAVPath(resolvedNew)
	return c.webdavClient.Rename(wdOld, wdNew, false)
}

func (c *Client) listFilesWebDAV(targetPath string) ([]FileEntry, error) {
	if c.webdavClient == nil {
		return nil, errors.New("WebDAV client not connected")
	}
	resolved := c.resolvePath(targetPath)
	wdPath := c.toWebDAVPath(resolved)
	infos, err := c.webdavClient.ReadDir(wdPath)
	if err != nil {
		if wdPath == "/" && (strings.Contains(err.Error(), "404") || strings.Contains(err.Error(), "PROPFIND")) {
			return nil, fmt.Errorf("failed to list WebDAV root directory: %w. The server at %s:%d does not host WebDAV at %q. Please verify the WebDAV Subpath or Port", err, c.host, c.port, c.webdavPath)
		}
		return nil, fmt.Errorf("failed to list WebDAV directory %q: %w", wdPath, err)
	}
	var entries []FileEntry
	for _, info := range infos {
		if info == nil {
			continue
		}
		name := info.Name()
		if name == "" || name == "." || name == ".." {
			continue
		}
		itemType := "file"
		if info.IsDir() {
			itemType = "dir"
		}
		entries = append(entries, FileEntry{
			Name:     name,
			Type:     itemType,
			Size:     info.Size(),
			Modified: info.ModTime().Unix(),
		})
	}
	return entries, nil
}

func (c *Client) remoteStatWebDAV(resolved string) (remoteStatResult, error) {
	res := remoteStatResult{Exists: false}
	if c.webdavClient == nil {
		return res, errors.New("WebDAV client not connected")
	}
	wdPath := c.toWebDAVPath(resolved)
	if st, err := c.webdavClient.Stat(wdPath); err == nil {
		res.Exists = true
		res.IsDir = st.IsDir()
		res.Size = st.Size()
		res.Modified = st.ModTime().Unix()
	} else if !errors.Is(err, os.ErrNotExist) && !strings.Contains(err.Error(), "404") {
		return res, err
	}
	return res, nil
}

func (c *Client) uploadFromWebDAV(
	file *os.File,
	pr *progressReader,
	resolvedRemote string,
	fileSize, resumeFrom int64,
) error {
	if c.webdavClient == nil {
		return errors.New("WebDAV client not connected")
	}
	if resumeFrom > 0 {
		c.logVerbose("[WebDAV] Partial PUT resume not supported; restarting upload from byte 0")
		_, _ = file.Seek(0, io.SeekStart)
		pr.current = 0
	}
	c.webdavClient.SetTimeout(0)
	wdPath := c.toWebDAVPath(resolvedRemote)
	return c.webdavClient.WriteStreamWithLength(wdPath, pr, fileSize, 0644)
}

func (c *Client) remoteSizeWebDAV(resolvedRemote string) int64 {
	if c.webdavClient == nil {
		return -1
	}
	c.webdavClient.SetTimeout(0)
	wdPath := c.toWebDAVPath(resolvedRemote)
	if st, stErr := c.webdavClient.Stat(wdPath); stErr == nil && st.Size() > 0 {
		return st.Size()
	}
	return -1
}

func (c *Client) downloadFromWebDAV(
	ctx context.Context,
	pw *progressWriter,
	resolvedRemote string,
	total, resumeFrom int64,
	resetLocalToZero func() error,
	buf []byte,
) error {
	if c.webdavClient == nil {
		return errors.New("WebDAV client not connected")
	}
	c.webdavClient.SetTimeout(0)
	wdPath := c.toWebDAVPath(resolvedRemote)
	if resumeFrom > 0 {
		targetURL := buildWebDAVResourceURL(c.webdavScheme, c.host, c.port, c.webdavPath, wdPath)
		req, reqErr := http.NewRequestWithContext(ctx, http.MethodGet, targetURL, nil)
		if reqErr != nil {
			return reqErr
		}
		if c.username != "" {
			req.SetBasicAuth(c.username, c.password)
		}
		req.Header.Set("Range", fmt.Sprintf("bytes=%d-", resumeFrom))
		httpClient := &http.Client{Transport: newWebDAVTransport(), Timeout: 0}
		resp, doErr := httpClient.Do(req)
		if doErr != nil {
			return fmt.Errorf("failed to resume remote WebDAV file %q: %w", wdPath, doErr)
		}
		c.setActiveTransferCloser(resp.Body)
		defer resp.Body.Close()
		if resp.StatusCode == http.StatusRequestedRangeNotSatisfiable {
			// File already fully downloaded or size mismatch; verify via restart if unknown
			if total > 0 && resumeFrom >= total {
				return nil
			}
			return fmt.Errorf("WebDAV range resume rejected (416)")
		}
		if resp.StatusCode == http.StatusOK {
			c.logVerbose("[WebDAV] Server returned 200 OK instead of 206; restarting from byte 0")
			if rErr := resetLocalToZero(); rErr != nil {
				return rErr
			}
		} else if resp.StatusCode != http.StatusPartialContent {
			return fmt.Errorf("failed to resume remote WebDAV file %q: HTTP %d", wdPath, resp.StatusCode)
		}
		_, err := io.CopyBuffer(pw, resp.Body, buf)
		return err
	}

	rc, readErr := c.webdavClient.ReadStream(wdPath)
	if readErr != nil {
		return fmt.Errorf("failed to read remote WebDAV file %q: %w", wdPath, readErr)
	}
	c.setActiveTransferCloser(rc)
	defer rc.Close()
	_, err := io.CopyBuffer(pw, rc, buf)
	return err
}

// toWebDAVPath converts a canonical virtual path to a WebDAV path, avoiding duplicate subpaths.
func (c *Client) toWebDAVPath(virtualPath string) string {
	clean := path.Clean("/" + strings.ReplaceAll(virtualPath, "\\", "/"))
	if c.webdavPath != "" && c.webdavPath != "/" {
		sub := "/" + strings.Trim(c.webdavPath, "/")
		if strings.EqualFold(clean, sub) {
			return "/"
		}
		prefix := sub + "/"
		if len(clean) > len(prefix) && strings.EqualFold(clean[:len(prefix)], prefix) {
			clean = "/" + clean[len(prefix):]
		}
	}
	if clean == "" {
		return "/"
	}
	return clean
}

func toWebDAVPath(virtualPath string) string {
	clean := path.Clean("/" + virtualPath)
	if clean == "" {
		return "/"
	}
	return clean
}

func createWebDAVClient(scheme, host string, port int, subpath string, username, password string) (*gowebdav.Client, string) {
	hostPort := host
	if !strings.Contains(host, ":") && port > 0 {
		if (scheme == "http" && port != 80) || (scheme == "https" && port != 443) {
			hostPort = fmt.Sprintf("%s:%d", host, port)
		}
	}
	baseUri := fmt.Sprintf("%s://%s", scheme, hostPort)
	cleanSub := "/" + strings.Trim(subpath, "/")
	if cleanSub != "/" {
		baseUri += cleanSub
	}
	wdClient := gowebdav.NewClient(baseUri, username, password)
	if username != "" {
		authHeader := "Basic " + base64.StdEncoding.EncodeToString([]byte(username+":"+password))
		wdClient.SetHeader("Authorization", authHeader)
	}
	// Timeout used during discovery/probing; explicitly set to 0 once connection is established
	wdClient.SetTimeout(8 * time.Second)
	tr := newWebDAVTransport()
	wdClient.SetTransport(tr)
	return wdClient, baseUri
}

func testWebDAVEndpoint(client *gowebdav.Client) error {
	_, err := client.ReadDir("/")
	return err
}

func insecureTLSConfig() *tls.Config {
	return &tls.Config{InsecureSkipVerify: true}
}
