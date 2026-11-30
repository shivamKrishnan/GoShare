package sharebridge_test

import (
	"context"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"testing"

	"goshare/sharebridge"
	"golang.org/x/net/webdav"
)

func startTestWebDAVServer(t *testing.T, prefix string) (int, string, func()) {
	tempDir, err := os.MkdirTemp("", "wd_test_*")
	if err != nil {
		t.Fatalf("failed to create temp dir: %v", err)
	}

	_ = os.WriteFile(filepath.Join(tempDir, "hello.txt"), []byte("hello webdav"), 0644)
	subDir := filepath.Join(tempDir, "subfolder")
	_ = os.MkdirAll(subDir, 0755)
	_ = os.WriteFile(filepath.Join(subDir, "world.txt"), []byte("world webdav"), 0644)

	davHandler := &webdav.Handler{
		Prefix:     prefix,
		FileSystem: webdav.Dir(tempDir),
		LockSystem: webdav.NewMemLS(),
	}

	mux := http.NewServeMux()
	pattern := "/"
	if prefix != "" {
		pattern = prefix + "/"
	}
	mux.Handle(pattern, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		u, p, ok := r.BasicAuth()
		if !ok || u != "testuser" || p != "testpass" {
			w.Header().Set("WWW-Authenticate", `Basic realm="test"`)
			http.Error(w, "Unauthorized", http.StatusUnauthorized)
			return
		}
		davHandler.ServeHTTP(w, r)
	}))

	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("failed to listen: %v", err)
	}
	port := ln.Addr().(*net.TCPAddr).Port

	srv := &http.Server{Handler: mux}
	go srv.Serve(ln)

	cleanup := func() {
		_ = srv.Shutdown(context.Background())
		_ = os.RemoveAll(tempDir)
	}

	return port, tempDir, cleanup
}

func TestWebDAVRootMount(t *testing.T) {
	port, _, cleanup := startTestWebDAVServer(t, "")
	defer cleanup()

	client := sharebridge.NewClient()
	err := client.ConnectWithProtocol("webdav", "127.0.0.1", port, "", 5)
	if err != nil {
		t.Fatalf("Connect error: %v", err)
	}

	err = client.Login("testuser", "testpass")
	if err != nil {
		t.Fatalf("Login error: %v", err)
	}

	listJSON, err := client.ListFilesJSON("")
	if err != nil {
		t.Fatalf("ListFilesJSON error: %v", err)
	}
	t.Logf("ListFilesJSON result: %s", listJSON)
}

func TestWebDAVSubpathMount(t *testing.T) {
	port, _, cleanup := startTestWebDAVServer(t, "/webdav")
	defer cleanup()

	// Case A: shareOrPath specified as "/webdav"
	client := sharebridge.NewClient()
	err := client.ConnectWithProtocol("webdav", "127.0.0.1", port, "/webdav", 5)
	if err != nil {
		t.Fatalf("Connect error: %v", err)
	}

	err = client.Login("testuser", "testpass")
	if err != nil {
		t.Fatalf("Login error: %v", err)
	}

	listJSON, err := client.ListFilesJSON("")
	if err != nil {
		t.Fatalf("ListFilesJSON error: %v", err)
	}
	t.Logf("ListFilesJSON(/webdav) result: %s", listJSON)
}

func TestWebDAVSubpathAutoDiscovery(t *testing.T) {
	port, _, cleanup := startTestWebDAVServer(t, "/webdav")
	defer cleanup()

	// Server has WebDAV at /webdav, but client specifies "" (omitted)
	client := sharebridge.NewClient()
	err := client.ConnectWithProtocol("webdav", "127.0.0.1", port, "", 5)
	if err != nil {
		t.Fatalf("Connect error: %v", err)
	}

	err = client.Login("testuser", "testpass")
	if err != nil {
		t.Fatalf("Login error (auto-discovery should have succeeded): %v", err)
	}

	activeSubpath := client.GetShareOrPath()
	if activeSubpath != "/webdav" {
		t.Fatalf("Expected discovered subpath /webdav, got %q", activeSubpath)
	}

	listJSON, err := client.ListFilesJSON("")
	if err != nil {
		t.Fatalf("ListFilesJSON error: %v", err)
	}
	t.Logf("Auto-discovered subpath %q successfully! List: %s", activeSubpath, listJSON)
}

func TestWebDAVPort8080To8081AutoSwitch(t *testing.T) {
	dummyLn, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("dummy listen err: %v", err)
	}
	dummyPort := dummyLn.Addr().(*net.TCPAddr).Port
	dummySrv := &http.Server{
		Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if r.Method == "OPTIONS" {
				w.WriteHeader(http.StatusOK)
				return
			}
			http.NotFound(w, r)
		}),
	}
	go dummySrv.Serve(dummyLn)
	defer dummySrv.Shutdown(context.Background())

	client := sharebridge.NewClient()
	err = client.ConnectWithProtocol("webdav", "127.0.0.1", dummyPort, "", 5)
	if err != nil {
		t.Fatalf("Connect error: %v", err)
	}

	err = client.Login("testuser", "testpass")
	if err == nil {
		t.Fatal("Expected error connecting to dummy server, got nil")
	}
	t.Logf("Expected informative error received: %v", err)
}

func TestWebDAVInvalidCredentials(t *testing.T) {
	port, _, cleanup := startTestWebDAVServer(t, "")
	defer cleanup()

	client := sharebridge.NewClient()
	_ = client.ConnectWithProtocol("webdav", "127.0.0.1", port, "", 5)
	err := client.Login("wronguser", "wrongpass")
	if err == nil {
		t.Fatal("Expected 401 error, got nil")
	}
	t.Logf("Expected 401 error received: %v", err)
}

type testProgressListener struct {
	calls []struct {
		transferred int64
		total       int64
	}
}

func (l *testProgressListener) OnProgress(bytesTransferred int64, totalBytes int64) {
	l.calls = append(l.calls, struct {
		transferred int64
		total       int64
	}{bytesTransferred, totalBytes})
}

func TestClientProgressReporting(t *testing.T) {
	port, _, cleanup := startTestWebDAVServer(t, "")
	defer cleanup()

	client := sharebridge.NewClient()
	err := client.ConnectWithProtocol("webdav", "127.0.0.1", port, "", 5)
	if err != nil {
		t.Fatalf("Connect failed: %v", err)
	}
	err = client.Login("testuser", "testpass")
	if err != nil {
		t.Fatalf("Login failed: %v", err)
	}

	listener := &testProgressListener{}
	client.SetProgressListener(listener)

	// Create a temp file to upload
	tmpUpload, err := os.CreateTemp("", "client_upload_*.bin")
	if err != nil {
		t.Fatalf("create temp upload failed: %v", err)
	}
	defer os.Remove(tmpUpload.Name())
	uploadData := make([]byte, 256*1024) // 256 KB
	for i := range uploadData {
		uploadData[i] = byte(i % 256)
	}
	_, _ = tmpUpload.Write(uploadData)
	_ = tmpUpload.Close()

	// Upload with progress
	err = client.UploadFile(tmpUpload.Name(), "uploaded.bin")
	if err != nil {
		t.Fatalf("UploadFile failed: %v", err)
	}

	if len(listener.calls) == 0 {
		t.Fatalf("Expected progress calls during upload, got 0")
	}
	lastCall := listener.calls[len(listener.calls)-1]
	if lastCall.transferred != int64(len(uploadData)) || lastCall.total != int64(len(uploadData)) {
		t.Errorf("Last upload progress call mismatch: got (%d, %d), expected (%d, %d)",
			lastCall.transferred, lastCall.total, len(uploadData), len(uploadData))
	}

	// Download with progress
	tmpDownload, err := os.CreateTemp("", "client_download_*.bin")
	if err != nil {
		t.Fatalf("create temp download failed: %v", err)
	}
	downloadPath := tmpDownload.Name()
	_ = tmpDownload.Close()
	_ = os.Remove(downloadPath)
	defer os.Remove(downloadPath)

	downloadListener := &testProgressListener{}
	client.SetProgressListener(downloadListener)

	err = client.DownloadFile("uploaded.bin", downloadPath)
	if err != nil {
		t.Fatalf("DownloadFile failed: %v", err)
	}

	if len(downloadListener.calls) == 0 {
		t.Fatalf("Expected progress calls during download, got 0")
	}
	lastDlCall := downloadListener.calls[len(downloadListener.calls)-1]
	if lastDlCall.transferred != int64(len(uploadData)) || lastDlCall.total != int64(len(uploadData)) {
		t.Errorf("Last download progress call mismatch: got (%d, %d), expected (%d, %d)",
			lastDlCall.transferred, lastDlCall.total, len(uploadData), len(uploadData))
	}
	t.Logf("Progress test passed! Upload calls: %d, Download calls: %d",
		len(listener.calls), len(downloadListener.calls))
}

func TestSMBPathResolution(t *testing.T) {
	client := sharebridge.NewClient()
	_ = client.ConnectWithProtocol("smb", "127.0.0.1", 445, "share", 5)

	testCases := []struct {
		input    string
		expected string
	}{
		{"share/Manga/Spy x Family (Digital) (1r0n)/Spy x Family v01.cbz", filepath.FromSlash("Manga/Spy x Family (Digital) (1r0n)/Spy x Family v01.cbz")},
		{"/share/Manga/Spy x Family (Digital) (1r0n)/Spy x Family v01.cbz", filepath.FromSlash("Manga/Spy x Family (Digital) (1r0n)/Spy x Family v01.cbz")},
		{"/share", ""},
		{"share", ""},
		{"/share/", ""},
		{"/Manga/chapter1.txt", filepath.FromSlash("Manga/chapter1.txt")},
		{"chapter1.txt", "chapter1.txt"},
		{"/", ""},
		{"", ""},
	}

	for _, tc := range testCases {
		resolved := client.DownloadPathForTest(tc.input)
		if resolved != tc.expected {
			t.Errorf("toSMBPath(%q) = %q; expected %q", tc.input, resolved, tc.expected)
		}
	}
}
