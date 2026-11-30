package sharebridge

import (
	"archive/zip"
	"bytes"
	"crypto/tls"
	"encoding/json"
	"fmt"
	"io"
	"mime/multipart"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"
)

type mockWebdavListener struct {
	mu   sync.Mutex
	logs []string
}

func (m *mockWebdavListener) OnWebdavLog(msg string) {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.logs = append(m.logs, msg)
}

func (m *mockWebdavListener) logCount() int {
	m.mu.Lock()
	defer m.mu.Unlock()
	return len(m.logs)
}

func TestWebdavServerLifecycle(t *testing.T) {
	tempDir, err := os.MkdirTemp("", "webdav_srv_test_*")
	if err != nil {
		t.Fatalf("Failed to create temp dir: %v", err)
	}
	defer os.RemoveAll(tempDir)

	testFile := filepath.Join(tempDir, "test.txt")
	_ = os.WriteFile(testFile, []byte("Hello WebDAV World"), 0644)

	listener := &mockWebdavListener{}
	SetWebDAVEventListener(listener)

	port := 18080
	user := "testuser"
	pass := "secret123"

	err = StartWebDAVServer(tempDir, port, user, pass, false)
	if err != nil {
		t.Fatalf("StartWebDAVServer failed: %v", err)
	}
	defer StopWebDAVServer()

	if !IsWebDAVServerRunning() {
		t.Fatalf("Expected IsWebDAVServerRunning() to be true")
	}

	time.Sleep(50 * time.Millisecond)

	// 1. Test GET /test.txt without credentials -> 401
	client := &http.Client{Timeout: 2 * time.Second}
	urlStr := fmt.Sprintf("http://127.0.0.1:%d/test.txt", port)

	resp, err := client.Get(urlStr)
	if err != nil {
		t.Fatalf("Failed GET %s: %v", urlStr, err)
	}
	if resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("Expected 401 Unauthorized, got %d", resp.StatusCode)
	}
	resp.Body.Close()

	// 2. Test GET /test.txt with Basic Auth -> 200 OK
	req, _ := http.NewRequest(http.MethodGet, urlStr, nil)
	req.SetBasicAuth(user, pass)
	resp, err = client.Do(req)
	if err != nil {
		t.Fatalf("Failed authenticated GET: %v", err)
	}
	defer resp.Body.Close()

	if resp.StatusCode != http.StatusOK {
		t.Fatalf("Expected 200 OK, got %d", resp.StatusCode)
	}
	body, _ := io.ReadAll(resp.Body)
	if string(body) != "Hello WebDAV World" {
		t.Fatalf("Expected 'Hello WebDAV World', got %q", string(body))
	}

	// 3. Stop server
	err = StopWebDAVServer()
	if err != nil {
		t.Fatalf("StopWebDAVServer failed: %v", err)
	}

	if IsWebDAVServerRunning() {
		t.Fatalf("Expected IsWebDAVServerRunning() to be false after stop")
	}

	t.Logf("WebDAV Server tested successfully with %d log entries received", listener.logCount())
}

func TestWebdavHTTPSLifecycle(t *testing.T) {
	tempDir, err := os.MkdirTemp("", "webdav_https_test_*")
	if err != nil {
		t.Fatalf("Failed to create temp dir: %v", err)
	}
	defer os.RemoveAll(tempDir)

	testFile := filepath.Join(tempDir, "https_test.txt")
	_ = os.WriteFile(testFile, []byte("Hello Encrypted WebDAV"), 0644)

	port := 18083
	user := "admin"
	pass := "secret"

	err = StartWebDAVServerAdvanced(tempDir, port, user, pass, false, true)
	if err != nil {
		t.Fatalf("StartWebDAVServerAdvanced with HTTPS failed: %v", err)
	}
	defer StopWebDAVServer()

	if !IsWebDAVServerRunning() {
		t.Fatalf("Expected IsWebDAVServerRunning() to be true")
	}
	if !IsWebDAVServerHTTPS() {
		t.Fatalf("Expected IsWebDAVServerHTTPS() to be true")
	}

	time.Sleep(50 * time.Millisecond)

	tr := &http.Transport{
		TLSClientConfig: &tls.Config{InsecureSkipVerify: true},
	}
	client := &http.Client{Transport: tr, Timeout: 3 * time.Second}

	urlStr := fmt.Sprintf("https://127.0.0.1:%d/https_test.txt", port)
	req, _ := http.NewRequest(http.MethodGet, urlStr, nil)
	req.SetBasicAuth(user, pass)

	resp, err := client.Do(req)
	if err != nil {
		t.Fatalf("HTTPS GET failed: %v", err)
	}
	defer resp.Body.Close()

	if resp.StatusCode != http.StatusOK {
		t.Fatalf("Expected 200 OK, got %d", resp.StatusCode)
	}
	data, _ := io.ReadAll(resp.Body)
	if string(data) != "Hello Encrypted WebDAV" {
		t.Fatalf("Unexpected content: %s", string(data))
	}

	_ = StopWebDAVServer()
}

func TestWebdavClientAgainstOurServer(t *testing.T) {
	tempDir, err := os.MkdirTemp("", "webdav_srv_client_*")
	if err != nil {
		t.Fatalf("Failed to create temp dir: %v", err)
	}
	defer os.RemoveAll(tempDir)

	testFile := filepath.Join(tempDir, "sample.txt")
	_ = os.WriteFile(testFile, []byte("Client WebDAV Test"), 0644)

	port := 18082
	user := "admin"
	pass := "123456"

	err = StartWebDAVServer(tempDir, port, user, pass, false)
	if err != nil {
		t.Fatalf("StartWebDAVServer failed: %v", err)
	}
	defer StopWebDAVServer()

	time.Sleep(50 * time.Millisecond)

	// Now connect unified Client
	client := NewClient()
	err = client.ConnectWithProtocol("webdav", "127.0.0.1", port, "/", 10)
	if err != nil {
		t.Fatalf("Unified Client failed to connect to WebDAV: %v", err)
	}
	defer client.Disconnect()

	err = client.Login(user, pass)
	if err != nil {
		t.Fatalf("Unified Client login failed: %v", err)
	}

	// List files
	listJson, err := client.ListFilesJSON("/")
	if err != nil {
		t.Fatalf("Client ListFilesJSON failed: %v", err)
	}
	if !strings.Contains(listJson, "sample.txt") {
		t.Fatalf("Expected sample.txt in list json, got: %s", listJson)
	}

	// Mkdir
	err = client.MakeDir("/test_new_dir")
	if err != nil {
		t.Fatalf("Client MakeDir failed: %v", err)
	}

	// Rename file
	err = client.Rename("/sample.txt", "/sample_renamed.txt")
	if err != nil {
		t.Fatalf("Client Rename failed: %v", err)
	}
	if _, err := os.Stat(filepath.Join(tempDir, "sample_renamed.txt")); os.IsNotExist(err) {
		t.Fatalf("File sample_renamed.txt does not exist on disk after rename!")
	}

	// Delete
	err = client.DeleteFile("/sample_renamed.txt")
	if err != nil {
		t.Fatalf("Client DeleteFile failed: %v", err)
	}
}

func TestWebdavWebUIUploadAndActions(t *testing.T) {
	tempDir, err := os.MkdirTemp("", "webdav_srv_ui_*")
	if err != nil {
		t.Fatalf("Failed to create temp dir: %v", err)
	}
	defer os.RemoveAll(tempDir)

	port := 18084
	user := "admin"
	pass := "123456"

	err = StartWebDAVServer(tempDir, port, user, pass, false)
	if err != nil {
		t.Fatalf("StartWebDAVServer failed: %v", err)
	}
	defer StopWebDAVServer()

	time.Sleep(50 * time.Millisecond)

	client := &http.Client{Timeout: 3 * time.Second}

	// 1. Test HTML UI rendering on GET /
	req, _ := http.NewRequest(http.MethodGet, fmt.Sprintf("http://127.0.0.1:%d/", port), nil)
	req.SetBasicAuth(user, pass)
	resp, err := client.Do(req)
	if err != nil {
		t.Fatalf("Failed to get UI: %v", err)
	}
	defer resp.Body.Close()

	if resp.StatusCode != http.StatusOK {
		t.Fatalf("Expected 200 OK for Web UI, got %d", resp.StatusCode)
	}
	uiHtml, _ := io.ReadAll(resp.Body)
	if !strings.Contains(string(uiHtml), "GoShare Storage") {
		t.Fatalf("Expected 'GoShare Storage' in UI HTML, got: %s", string(uiHtml))
	}
	if !strings.Contains(string(uiHtml), "document.getElementById('file-input').click()") {
		t.Fatalf("Expected properly quoted file-input click handler in UI HTML")
	}

	// 2. Test Multipart Upload action (?action=upload)
	var body bytes.Buffer
	writer := multipart.NewWriter(&body)
	part, err := writer.CreateFormFile("files", "uploaded_via_webui.txt")
	if err != nil {
		t.Fatalf("Failed to create form file: %v", err)
	}
	_, _ = part.Write([]byte("Content uploaded from browser form"))
	_ = writer.Close()

	uploadURL := fmt.Sprintf("http://127.0.0.1:%d/?action=upload", port)
	req, _ = http.NewRequest(http.MethodPost, uploadURL, &body)
	req.Header.Set("Content-Type", writer.FormDataContentType())
	req.Header.Set("X-Requested-With", "XMLHttpRequest")
	req.SetBasicAuth(user, pass)

	resp, err = client.Do(req)
	if err != nil {
		t.Fatalf("Upload failed: %v", err)
	}
	defer resp.Body.Close()

	if resp.StatusCode != http.StatusOK {
		t.Fatalf("Expected 200 OK from AJAX upload, got %d", resp.StatusCode)
	}

	// Verify file was written to disk
	uploadedFilePath := filepath.Join(tempDir, "uploaded_via_webui.txt")
	content, err := os.ReadFile(uploadedFilePath)
	if err != nil {
		t.Fatalf("Uploaded file missing from disk: %v", err)
	}
	if string(content) != "Content uploaded from browser form" {
		t.Fatalf("Unexpected uploaded file content: %s", string(content))
	}

	// 3. Test Mkdir action (?action=mkdir)
	mkdirURL := fmt.Sprintf("http://127.0.0.1:%d/?action=mkdir", port)
	req, _ = http.NewRequest(http.MethodPost, mkdirURL, strings.NewReader("dirname=my_web_folder"))
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	req.Header.Set("X-Requested-With", "XMLHttpRequest")
	req.SetBasicAuth(user, pass)

	resp, err = client.Do(req)
	if err != nil {
		t.Fatalf("Mkdir failed: %v", err)
	}
	defer resp.Body.Close()

	if resp.StatusCode != http.StatusOK {
		t.Fatalf("Expected 200 OK from AJAX mkdir, got %d", resp.StatusCode)
	}

	// Verify directory exists on disk
	dirPath := filepath.Join(tempDir, "my_web_folder")
	fi, err := os.Stat(dirPath)
	if err != nil || !fi.IsDir() {
		t.Fatalf("Created directory missing from disk: %v", err)
	}

	// 4. Test Delete action (?action=delete)
	deleteURL := fmt.Sprintf("http://127.0.0.1:%d/?action=delete", port)
	req, _ = http.NewRequest(http.MethodPost, deleteURL, strings.NewReader("target=uploaded_via_webui.txt"))
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	req.Header.Set("X-Requested-With", "XMLHttpRequest")
	req.SetBasicAuth(user, pass)

	resp, err = client.Do(req)
	if err != nil {
		t.Fatalf("Delete failed: %v", err)
	}
	defer resp.Body.Close()

	if resp.StatusCode != http.StatusOK {
		t.Fatalf("Expected 200 OK from AJAX delete, got %d", resp.StatusCode)
	}

	// Verify file was deleted from disk
	if _, err := os.Stat(uploadedFilePath); !os.IsNotExist(err) {
		t.Fatalf("File still exists on disk after delete!")
	}
}

func TestWebdavWebUIReadOnly(t *testing.T) {
	tempDir, err := os.MkdirTemp("", "webdav_srv_ro_*")
	if err != nil {
		t.Fatalf("Failed to create temp dir: %v", err)
	}
	defer os.RemoveAll(tempDir)

	port := 18085
	user := "admin"
	pass := "123456"

	// Start in Read-Only mode
	err = StartWebDAVServer(tempDir, port, user, pass, true)
	if err != nil {
		t.Fatalf("StartWebDAVServer failed: %v", err)
	}
	defer StopWebDAVServer()

	time.Sleep(50 * time.Millisecond)

	client := &http.Client{Timeout: 3 * time.Second}

	// Upload should be forbidden in Read-Only mode
	var body bytes.Buffer
	writer := multipart.NewWriter(&body)
	part, _ := writer.CreateFormFile("files", "forbidden.txt")
	_, _ = part.Write([]byte("Should not write"))
	_ = writer.Close()

	uploadURL := fmt.Sprintf("http://127.0.0.1:%d/?action=upload", port)
	req, _ := http.NewRequest(http.MethodPost, uploadURL, &body)
	req.Header.Set("Content-Type", writer.FormDataContentType())
	req.SetBasicAuth(user, pass)

	resp, err := client.Do(req)
	if err != nil {
		t.Fatalf("Upload failed: %v", err)
	}
	resp.Body.Close()

	if resp.StatusCode != http.StatusForbidden {
		t.Fatalf("Expected 403 Forbidden in read-only mode, got %d", resp.StatusCode)
	}

	// Verify file was NOT created
	if _, err := os.Stat(filepath.Join(tempDir, "forbidden.txt")); !os.IsNotExist(err) {
		t.Fatalf("forbidden.txt was created in read-only mode!")
	}
}

func TestWebdavMediaStreamingAndRangeSupport(t *testing.T) {
	tempDir, err := os.MkdirTemp("", "webdav_stream_test_*")
	if err != nil {
		t.Fatalf("Failed to create temp dir: %v", err)
	}
	defer os.RemoveAll(tempDir)

	// Create 1 MB dummy video file
	videoData := make([]byte, 1024*1024)
	for i := range videoData {
		videoData[i] = byte(i % 256)
	}
	videoPath := filepath.Join(tempDir, "sample_video.mp4")
	if err := os.WriteFile(videoPath, videoData, 0644); err != nil {
		t.Fatalf("Failed to create test video file: %v", err)
	}

	// Create dummy audio file
	audioPath := filepath.Join(tempDir, "sample_audio.mp3")
	if err := os.WriteFile(audioPath, []byte("ID3FakeAudioDataStream"), 0644); err != nil {
		t.Fatalf("Failed to create test audio file: %v", err)
	}

	port := 18086
	user := "streamer"
	pass := "pass123"

	err = StartWebDAVServer(tempDir, port, user, pass, false)
	if err != nil {
		t.Fatalf("StartWebDAVServer failed: %v", err)
	}
	defer StopWebDAVServer()

	time.Sleep(50 * time.Millisecond)

	client := &http.Client{Timeout: 3 * time.Second}
	videoURL := fmt.Sprintf("http://127.0.0.1:%d/sample_video.mp4", port)

	// 1. Initial Range request: Range: bytes=0-1023 (simulate video player loading first chunk)
	req, _ := http.NewRequest(http.MethodGet, videoURL, nil)
	req.SetBasicAuth(user, pass)
	req.Header.Set("Range", "bytes=0-1023")

	resp, err := client.Do(req)
	if err != nil {
		t.Fatalf("Range request failed: %v", err)
	}
	defer resp.Body.Close()

	if resp.StatusCode != http.StatusPartialContent {
		t.Fatalf("Expected HTTP 206 Partial Content, got %d", resp.StatusCode)
	}
	if ct := resp.Header.Get("Content-Type"); ct != "video/mp4" {
		t.Errorf("Expected Content-Type 'video/mp4', got %q", ct)
	}
	if ar := resp.Header.Get("Accept-Ranges"); ar != "bytes" {
		t.Errorf("Expected Accept-Ranges 'bytes', got %q", ar)
	}
	if cr := resp.Header.Get("Content-Range"); cr != "bytes 0-1023/1048576" {
		t.Errorf("Expected Content-Range 'bytes 0-1023/1048576', got %q", cr)
	}
	if cd := resp.Header.Get("Content-Disposition"); !strings.HasPrefix(cd, "inline") {
		t.Errorf("Expected Content-Disposition to start with 'inline', got %q", cd)
	}

	chunk, _ := io.ReadAll(resp.Body)
	if len(chunk) != 1024 {
		t.Fatalf("Expected 1024 bytes in range chunk, got %d", len(chunk))
	}
	if !bytes.Equal(chunk, videoData[:1024]) {
		t.Fatalf("Range chunk data does not match original bytes")
	}

	// 2. Seeking Range request: Range: bytes=524288-1048575 (seek to 512KB to the end)
	reqSeek, _ := http.NewRequest(http.MethodGet, videoURL, nil)
	reqSeek.SetBasicAuth(user, pass)
	reqSeek.Header.Set("Range", "bytes=524288-1048575")

	respSeek, err := client.Do(reqSeek)
	if err != nil {
		t.Fatalf("Seek request failed: %v", err)
	}
	defer respSeek.Body.Close()

	if respSeek.StatusCode != http.StatusPartialContent {
		t.Fatalf("Expected HTTP 206 Partial Content on seek, got %d", respSeek.StatusCode)
	}
	if cr := respSeek.Header.Get("Content-Range"); cr != "bytes 524288-1048575/1048576" {
		t.Errorf("Expected Content-Range 'bytes 524288-1048575/1048576', got %q", cr)
	}
	seekChunk, _ := io.ReadAll(respSeek.Body)
	if len(seekChunk) != 524288 {
		t.Fatalf("Expected 524288 bytes on seek, got %d", len(seekChunk))
	}
	if !bytes.Equal(seekChunk, videoData[524288:1048576]) {
		t.Fatalf("Seek chunk data does not match original bytes")
	}

	// 3. Audio file streaming: test audio MIME type and inline disposition
	audioURL := fmt.Sprintf("http://127.0.0.1:%d/sample_audio.mp3", port)
	reqAudio, _ := http.NewRequest(http.MethodGet, audioURL, nil)
	reqAudio.SetBasicAuth(user, pass)

	respAudio, err := client.Do(reqAudio)
	if err != nil {
		t.Fatalf("Audio request failed: %v", err)
	}
	defer respAudio.Body.Close()

	if respAudio.StatusCode != http.StatusOK {
		t.Fatalf("Expected HTTP 200 OK for audio, got %d", respAudio.StatusCode)
	}
	if ct := respAudio.Header.Get("Content-Type"); ct != "audio/mpeg" {
		t.Errorf("Expected Content-Type 'audio/mpeg', got %q", ct)
	}

	// 4. Direct download query (?download=1) -> Content-Disposition: attachment
	reqDownload, _ := http.NewRequest(http.MethodGet, videoURL+"?download=1", nil)
	reqDownload.SetBasicAuth(user, pass)

	respDownload, err := client.Do(reqDownload)
	if err != nil {
		t.Fatalf("Download query request failed: %v", err)
	}
	defer respDownload.Body.Close()

	if cd := respDownload.Header.Get("Content-Disposition"); !strings.HasPrefix(cd, "attachment") {
		t.Errorf("Expected Content-Disposition to start with 'attachment', got %q", cd)
	}
}

// recursiveListener reproduces the exact Android WebdavServerService callback pattern:
// inside OnWebdavLog, calling GetWebDAVActiveClientsCount(), IsWebDAVServerRunning(), GetWebDAVServerPort()
type recursiveListener struct {
	called chan struct{}
}

func (r *recursiveListener) OnWebdavLog(msg string) {
	_ = GetWebDAVActiveClientsCount()
	_ = IsWebDAVServerRunning()
	_ = GetWebDAVServerPort()
	select {
	case r.called <- struct{}{}:
	default:
	}
}

func TestWebdavNoDeadlockOnLogCallback(t *testing.T) {
	tempDir, err := os.MkdirTemp("", "webdav_deadlock_test_*")
	if err != nil {
		t.Fatalf("Failed to create temp dir: %v", err)
	}
	defer os.RemoveAll(tempDir)

	listener := &recursiveListener{called: make(chan struct{}, 10)}
	SetWebDAVEventListener(listener)
	defer SetWebDAVEventListener(nil)

	port := 18099
	err = StartWebDAVServer(tempDir, port, "user", "pass", false)
	if err != nil {
		t.Fatalf("StartWebDAVServer failed: %v", err)
	}
	defer StopWebDAVServer()

	select {
	case <-listener.called:
		// Succeeded without deadlock!
	case <-time.After(2 * time.Second):
		t.Fatalf("Timed out waiting for OnWebdavLog callback - potential deadlock")
	}

	if !IsWebDAVServerRunning() {
		t.Fatalf("Expected server to be running")
	}
}

func TestWebdavClampedChunkStreamingAndSubtitles(t *testing.T) {
	tempDir, err := os.MkdirTemp("", "webdav_chunk_test_*")
	if err != nil {
		t.Fatalf("Failed to create temp dir: %v", err)
	}
	defer os.RemoveAll(tempDir)

	// Create a large 10 MB simulated video file
	videoFile := filepath.Join(tempDir, "avatar.mp4")
	data := make([]byte, 10*1024*1024)
	copy(data, []byte("SIMULATED_VIDEO_DATA_FOR_AVATAR_STREAMING"))
	if err := os.WriteFile(videoFile, data, 0644); err != nil {
		t.Fatalf("Failed to write mock video: %v", err)
	}

	// Create an SRT subtitle file
	srtFile := filepath.Join(tempDir, "avatar.en.srt")
	srtContent := `1
00:00:01,234 --> 00:00:04,567
Hello from Pandora!

2
00:00:05,000 --> 00:00:08,000
I see you.
`
	if err := os.WriteFile(srtFile, []byte(srtContent), 0644); err != nil {
		t.Fatalf("Failed to write mock srt: %v", err)
	}

	port := 18092
	if err := StartWebDAVServer(tempDir, port, "", "", false); err != nil {
		t.Fatalf("StartWebDAVServer failed: %v", err)
	}
	defer StopWebDAVServer()

	client := &http.Client{Timeout: 3 * time.Second}

	// 1. Test Clamped Chunk Range request (Range: bytes=0-)
	req, _ := http.NewRequest(http.MethodGet, fmt.Sprintf("http://127.0.0.1:%d/avatar.mp4", port), nil)
	req.Header.Set("Range", "bytes=0-")
	resp, err := client.Do(req)
	if err != nil {
		t.Fatalf("Failed Range request: %v", err)
	}
	defer resp.Body.Close()

	if resp.StatusCode != http.StatusPartialContent {
		t.Fatalf("Expected HTTP 206 Partial Content, got %d", resp.StatusCode)
	}

	contentRange := resp.Header.Get("Content-Range")
	expectedChunk := int64(3 * 1024 * 1024) // 3MB clamped chunk
	expectedRange := fmt.Sprintf("bytes 0-%d/%d", expectedChunk-1, 10*1024*1024)
	if contentRange != expectedRange {
		t.Fatalf("Expected Content-Range %q, got %q", expectedRange, contentRange)
	}
	if resp.ContentLength != expectedChunk {
		t.Fatalf("Expected Content-Length %d, got %d", expectedChunk, resp.ContentLength)
	}

	// 2. Test Seeking chunk (Range: bytes=5000000-)
	seekReq, _ := http.NewRequest(http.MethodGet, fmt.Sprintf("http://127.0.0.1:%d/avatar.mp4", port), nil)
	seekReq.Header.Set("Range", "bytes=5000000-")
	seekResp, err := client.Do(seekReq)
	if err != nil {
		t.Fatalf("Failed Seek Range request: %v", err)
	}
	defer seekResp.Body.Close()

	if seekResp.StatusCode != http.StatusPartialContent {
		t.Fatalf("Expected HTTP 206 on seek, got %d", seekResp.StatusCode)
	}
	seekRange := seekResp.Header.Get("Content-Range")
	expectedSeekRange := fmt.Sprintf("bytes 5000000-%d/%d", 5000000+expectedChunk-1, 10*1024*1024)
	if seekRange != expectedSeekRange {
		t.Fatalf("Expected Content-Range %q on seek, got %q", expectedSeekRange, seekRange)
	}

	// 3. Test Subtitle Discovery endpoint (?action=subtitles)
	subListReq, _ := http.NewRequest(http.MethodGet, fmt.Sprintf("http://127.0.0.1:%d/avatar.mp4?action=subtitles", port), nil)
	subListResp, err := client.Do(subListReq)
	if err != nil {
		t.Fatalf("Failed subtitle list request: %v", err)
	}
	defer subListResp.Body.Close()

	subBody, _ := io.ReadAll(subListResp.Body)
	if !strings.Contains(string(subBody), "avatar.en.srt") {
		t.Fatalf("Expected subtitle list to contain avatar.en.srt, got %s", string(subBody))
	}

	// 4. Test on-the-fly SRT to WebVTT conversion (?action=vtt)
	vttReq, _ := http.NewRequest(http.MethodGet, fmt.Sprintf("http://127.0.0.1:%d/avatar.en.srt?action=vtt", port), nil)
	vttResp, err := client.Do(vttReq)
	if err != nil {
		t.Fatalf("Failed VTT conversion request: %v", err)
	}
	defer vttResp.Body.Close()

	if vttResp.StatusCode != http.StatusOK {
		t.Fatalf("Expected 200 OK for VTT, got %d", vttResp.StatusCode)
	}
	if !strings.Contains(vttResp.Header.Get("Content-Type"), "text/vtt") {
		t.Fatalf("Expected text/vtt Content-Type, got %s", vttResp.Header.Get("Content-Type"))
	}
	vttBody, _ := io.ReadAll(vttResp.Body)
	vttStr := string(vttBody)
	if !strings.HasPrefix(vttStr, "WEBVTT") {
		t.Fatalf("Expected WEBVTT header, got %s", vttStr)
	}
	if !strings.Contains(vttStr, "00:00:01.234 --> 00:00:04.567") {
		t.Fatalf("Expected converted timestamp with periods, got %s", vttStr)
	}
}

func TestWebdavFolderZipAndFileList(t *testing.T) {
	tempDir, err := os.MkdirTemp("", "webdav_folder_test_*")
	if err != nil {
		t.Fatalf("Failed to create temp dir: %v", err)
	}
	defer os.RemoveAll(tempDir)

	subFolder := filepath.Join(tempDir, "album")
	if err := os.MkdirAll(subFolder, 0755); err != nil {
		t.Fatalf("Failed to create subfolder: %v", err)
	}
	file1 := filepath.Join(subFolder, "photo1.jpg")
	file2 := filepath.Join(subFolder, "photo2.png")
	_ = os.WriteFile(file1, []byte("JPEG_MOCK_DATA"), 0644)
	_ = os.WriteFile(file2, []byte("PNG_MOCK_DATA"), 0644)

	port := 18093
	if err := StartWebDAVServer(tempDir, port, "", "", false); err != nil {
		t.Fatalf("StartWebDAVServer failed: %v", err)
	}
	defer StopWebDAVServer()

	client := &http.Client{Timeout: 3 * time.Second}

	// 1. Test ?action=zip on folder
	zipReq, _ := http.NewRequest(http.MethodGet, fmt.Sprintf("http://127.0.0.1:%d/album?action=zip", port), nil)
	zipResp, err := client.Do(zipReq)
	if err != nil {
		t.Fatalf("Failed zip request: %v", err)
	}
	defer zipResp.Body.Close()

	if zipResp.StatusCode != http.StatusOK {
		t.Fatalf("Expected HTTP 200 OK for zip, got %d", zipResp.StatusCode)
	}
	if zipResp.Header.Get("Content-Type") != "application/zip" {
		t.Fatalf("Expected application/zip Content-Type, got %s", zipResp.Header.Get("Content-Type"))
	}
	zipBytes, err := io.ReadAll(zipResp.Body)
	if err != nil || len(zipBytes) < 50 {
		t.Fatalf("Zip response too small or failed read: %v, len=%d", err, len(zipBytes))
	}

	// 2. Test ?action=folder_files for one-by-one listing
	listReq, _ := http.NewRequest(http.MethodGet, fmt.Sprintf("http://127.0.0.1:%d/album?action=folder_files", port), nil)
	listResp, err := client.Do(listReq)
	if err != nil {
		t.Fatalf("Failed folder_files request: %v", err)
	}
	defer listResp.Body.Close()

	if listResp.StatusCode != http.StatusOK {
		t.Fatalf("Expected HTTP 200 OK for folder_files, got %d", listResp.StatusCode)
	}
	listBytes, _ := io.ReadAll(listResp.Body)
	listStr := string(listBytes)
	if !strings.Contains(listStr, "photo1.jpg") || !strings.Contains(listStr, "photo2.png") {
		t.Fatalf("Expected files in folder_files JSON, got %s", listStr)
	}

	// 3. Test ?ajax=1 on folder for in-page SPA directory navigation
	ajaxReq, _ := http.NewRequest(http.MethodGet, fmt.Sprintf("http://127.0.0.1:%d/album/?ajax=1", port), nil)
	ajaxResp, err := client.Do(ajaxReq)
	if err != nil {
		t.Fatalf("Failed ajax directory request: %v", err)
	}
	defer ajaxResp.Body.Close()

	if ajaxResp.StatusCode != http.StatusOK {
		t.Fatalf("Expected HTTP 200 OK for ajax directory, got %d", ajaxResp.StatusCode)
	}
	if !strings.Contains(ajaxResp.Header.Get("Content-Type"), "application/json") {
		t.Fatalf("Expected application/json Content-Type, got %s", ajaxResp.Header.Get("Content-Type"))
	}
	ajaxBytes, _ := io.ReadAll(ajaxResp.Body)
	ajaxStr := string(ajaxBytes)
	if !strings.Contains(ajaxStr, "photo1.jpg") || !strings.Contains(ajaxStr, "breadcrumbs") {
		t.Fatalf("Expected pageData JSON with items and breadcrumbs, got %s", ajaxStr)
	}
}

func TestWebdavMultiSelectZipAndBatchDelete(t *testing.T) {
	tempDir, err := os.MkdirTemp("", "webdav_multiselect_test_*")
	if err != nil {
		t.Fatalf("Failed to create temp dir: %v", err)
	}
	defer os.RemoveAll(tempDir)

	if err := os.MkdirAll(filepath.Join(tempDir, "folderA", "deep"), 0755); err != nil {
		t.Fatalf("Failed to create folderA tree: %v", err)
	}
	if err := os.MkdirAll(filepath.Join(tempDir, "folderB"), 0755); err != nil {
		t.Fatalf("Failed to create folderB: %v", err)
	}
	_ = os.WriteFile(filepath.Join(tempDir, "doc1.txt"), []byte("Alpha content"), 0644)
	_ = os.WriteFile(filepath.Join(tempDir, "doc2.txt"), []byte("Beta content"), 0644)
	_ = os.WriteFile(filepath.Join(tempDir, "ignore.goshare.part"), []byte("incomplete"), 0644)
	_ = os.WriteFile(filepath.Join(tempDir, "folderA", "nested.txt"), []byte("Nested inside folderA"), 0644)
	_ = os.WriteFile(filepath.Join(tempDir, "folderA", "deep", "leaf.txt"), []byte("Deep leaf"), 0644)
	_ = os.WriteFile(filepath.Join(tempDir, "folderA", "partial.goshare.part"), []byte("incomplete nested"), 0644)
	_ = os.WriteFile(filepath.Join(tempDir, "folderB", "stay.txt"), []byte("Should remain"), 0644)

	client := &http.Client{Timeout: 3 * time.Second}

	// Phase 1: Read-Only server verifies zip_selected is permitted while delete_batch is forbidden
	roPort := 18094
	if err := StartWebDAVServer(tempDir, roPort, "", "", true); err != nil {
		t.Fatalf("StartWebDAVServer (RO) failed: %v", err)
	}
	time.Sleep(50 * time.Millisecond)

	// POST ?action=zip_selected with JSON items + traversal attempt
	zipPayload := `{"items":["doc1.txt","folderA","../secret","ignore.goshare.part"]}`
	zipReq, _ := http.NewRequest(http.MethodPost, fmt.Sprintf("http://127.0.0.1:%d/?action=zip_selected", roPort), strings.NewReader(zipPayload))
	zipReq.Header.Set("Content-Type", "application/json")
	zipResp, err := client.Do(zipReq)
	if err != nil {
		StopWebDAVServer()
		t.Fatalf("POST zip_selected failed: %v", err)
	}
	zipBytes, _ := io.ReadAll(zipResp.Body)
	zipResp.Body.Close()
	if zipResp.StatusCode != http.StatusOK {
		StopWebDAVServer()
		t.Fatalf("Expected 200 OK for zip_selected in Read-Only mode, got %d (%s)", zipResp.StatusCode, string(zipBytes))
	}

	zr, err := zip.NewReader(bytes.NewReader(zipBytes), int64(len(zipBytes)))
	if err != nil {
		StopWebDAVServer()
		t.Fatalf("Invalid ZIP returned by zip_selected: %v", err)
	}
	zipContents := make(map[string]string)
	for _, f := range zr.File {
		rc, err := f.Open()
		if err != nil {
			StopWebDAVServer()
			t.Fatalf("Failed opening ZIP entry %s: %v", f.Name, err)
		}
		b, _ := io.ReadAll(rc)
		rc.Close()
		zipContents[f.Name] = string(b)
	}

	if zipContents["doc1.txt"] != "Alpha content" {
		StopWebDAVServer()
		t.Fatalf("Expected doc1.txt in ZIP, got entries: %v", zipContents)
	}
	if zipContents["folderA/nested.txt"] != "Nested inside folderA" {
		StopWebDAVServer()
		t.Fatalf("Expected folderA/nested.txt in ZIP, got entries: %v", zipContents)
	}
	if zipContents["folderA/deep/leaf.txt"] != "Deep leaf" {
		StopWebDAVServer()
		t.Fatalf("Expected folderA/deep/leaf.txt in ZIP, got entries: %v", zipContents)
	}
	for name := range zipContents {
		if strings.HasSuffix(name, ".goshare.part") || strings.Contains(name, "doc2.txt") || strings.Contains(name, "stay.txt") || strings.Contains(name, "..") {
			StopWebDAVServer()
			t.Fatalf("Unexpected entry in ZIP archive: %q", name)
		}
	}

	// Traversal-only selection must be rejected with 400 Bad Request
	badZipReq, _ := http.NewRequest(http.MethodPost, fmt.Sprintf("http://127.0.0.1:%d/?action=zip_selected", roPort), strings.NewReader(`{"items":["../etc/passwd","foo/bar"]}`))
	badZipReq.Header.Set("Content-Type", "application/json")
	badZipResp, err := client.Do(badZipReq)
	if err != nil {
		StopWebDAVServer()
		t.Fatalf("Traversal zip_selected request error: %v", err)
	}
	badZipResp.Body.Close()
	if badZipResp.StatusCode != http.StatusBadRequest {
		StopWebDAVServer()
		t.Fatalf("Expected 400 Bad Request for invalid selection, got %d", badZipResp.StatusCode)
	}

	// delete_batch must return 403 Forbidden in Read-Only mode
	roDelReq, _ := http.NewRequest(http.MethodPost, fmt.Sprintf("http://127.0.0.1:%d/?action=delete_batch", roPort), strings.NewReader(`{"targets":["doc1.txt"]}`))
	roDelReq.Header.Set("Content-Type", "application/json")
	roDelResp, err := client.Do(roDelReq)
	if err != nil {
		StopWebDAVServer()
		t.Fatalf("RO delete_batch request failed: %v", err)
	}
	roDelResp.Body.Close()
	if roDelResp.StatusCode != http.StatusForbidden {
		StopWebDAVServer()
		t.Fatalf("Expected 403 Forbidden for delete_batch in Read-Only mode, got %d", roDelResp.StatusCode)
	}
	_ = StopWebDAVServer()

	// Phase 2: Read/Write server verifies HTML elements, GET zip_selected, and delete_batch
	rwPort := 18095
	if err := StartWebDAVServer(tempDir, rwPort, "", "", false); err != nil {
		t.Fatalf("StartWebDAVServer (RW) failed: %v", err)
	}
	defer StopWebDAVServer()
	time.Sleep(50 * time.Millisecond)

	uiResp, err := client.Get(fmt.Sprintf("http://127.0.0.1:%d/", rwPort))
	if err != nil {
		t.Fatalf("Failed GET UI: %v", err)
	}
	uiBodyBytes, _ := io.ReadAll(uiResp.Body)
	uiResp.Body.Close()
	uiStr := string(uiBodyBytes)
	for _, needle := range []string{`id="selection-bar"`, `id="select-all-checkbox"`, `row-select-checkbox`, `cancelCurrentUploadBatch`} {
		if !strings.Contains(uiStr, needle) {
			t.Fatalf("Expected UI HTML to contain %q", needle)
		}
	}

	// GET ?action=zip_selected&item=doc1.txt&item=doc2.txt
	getZipResp, err := client.Get(fmt.Sprintf("http://127.0.0.1:%d/?action=zip_selected&item=doc1.txt&item=doc2.txt", rwPort))
	if err != nil {
		t.Fatalf("GET zip_selected failed: %v", err)
	}
	getZipBytes, _ := io.ReadAll(getZipResp.Body)
	getZipResp.Body.Close()
	if getZipResp.StatusCode != http.StatusOK {
		t.Fatalf("Expected 200 OK from GET zip_selected, got %d", getZipResp.StatusCode)
	}
	gzr, err := zip.NewReader(bytes.NewReader(getZipBytes), int64(len(getZipBytes)))
	if err != nil || len(gzr.File) != 2 {
		t.Fatalf("Expected 2 files in GET zip_selected archive, got err=%v count=%d", err, len(getZipBytes))
	}

	// POST ?action=delete_batch
	delReq, _ := http.NewRequest(http.MethodPost, fmt.Sprintf("http://127.0.0.1:%d/?action=delete_batch", rwPort), strings.NewReader(`{"targets":["doc1.txt","folderA","../outside"]}`))
	delReq.Header.Set("Content-Type", "application/json")
	delReq.Header.Set("X-Requested-With", "XMLHttpRequest")
	delResp, err := client.Do(delReq)
	if err != nil {
		t.Fatalf("POST delete_batch failed: %v", err)
	}
	delBody, _ := io.ReadAll(delResp.Body)
	delResp.Body.Close()
	if delResp.StatusCode != http.StatusOK {
		t.Fatalf("Expected 200 OK from delete_batch, got %d (%s)", delResp.StatusCode, string(delBody))
	}
	var delResult struct {
		Status  string `json:"status"`
		Deleted int    `json:"deleted"`
	}
	if err := json.Unmarshal(delBody, &delResult); err != nil {
		t.Fatalf("Invalid JSON from delete_batch: %v (%s)", err, string(delBody))
	}
	if delResult.Status != "ok" || delResult.Deleted != 2 {
		t.Fatalf("Expected deleted=2, got status=%s deleted=%d", delResult.Status, delResult.Deleted)
	}

	if _, err := os.Stat(filepath.Join(tempDir, "doc1.txt")); !os.IsNotExist(err) {
		t.Fatalf("Expected doc1.txt to be deleted")
	}
	if _, err := os.Stat(filepath.Join(tempDir, "folderA")); !os.IsNotExist(err) {
		t.Fatalf("Expected folderA to be deleted")
	}
	if _, err := os.Stat(filepath.Join(tempDir, "doc2.txt")); err != nil {
		t.Fatalf("Expected doc2.txt to remain on disk: %v", err)
	}
	if _, err := os.Stat(filepath.Join(tempDir, "folderB", "stay.txt")); err != nil {
		t.Fatalf("Expected folderB/stay.txt to remain on disk: %v", err)
	}
}

func TestWebdavSpecialCharactersInFilenamesAndURLs(t *testing.T) {
	tempDir, err := os.MkdirTemp("", "webdav_special_chars_*")
	if err != nil {
		t.Fatalf("Failed to create temp dir: %v", err)
	}
	defer os.RemoveAll(tempDir)

	folderName := "The Longest Day In Chang'an"
	folderPath := filepath.Join(tempDir, folderName)
	if err := os.MkdirAll(folderPath, 0755); err != nil {
		t.Fatalf("Failed to create folder: %v", err)
	}
	fileName1 := "The.Longest.Day.In.Chang'an.S01E01.720p.WEB-HD.mkv"
	fileName2 := "episode #2 & trailer.txt"
	if err := os.WriteFile(filepath.Join(folderPath, fileName1), []byte("mkv-bytes"), 0644); err != nil {
		t.Fatalf("Failed to write file1: %v", err)
	}
	if err := os.WriteFile(filepath.Join(folderPath, fileName2), []byte("txt-bytes"), 0644); err != nil {
		t.Fatalf("Failed to write file2: %v", err)
	}

	port := 18096
	if err := StartWebDAVServer(tempDir, port, "", "", false); err != nil {
		t.Fatalf("StartWebDAVServer failed: %v", err)
	}
	defer StopWebDAVServer()
	time.Sleep(50 * time.Millisecond)

	client := &http.Client{Timeout: 3 * time.Second}

	// 1. AJAX directory JSON should return properly escaped item URLs
	ajaxURL := fmt.Sprintf("http://127.0.0.1:%d/The%%20Longest%%20Day%%20In%%20Chang%%27an/?ajax=1", port)
	resp, err := client.Get(ajaxURL)
	if err != nil {
		t.Fatalf("GET ajax failed: %v", err)
	}
	ajaxBody, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("Expected 200 OK for ajax dir, got %d", resp.StatusCode)
	}

	var pd struct {
		CurrentPath string `json:"currentPath"`
		CurrentURL  string `json:"currentUrl"`
		Items       []struct {
			Name string `json:"name"`
			URL  string `json:"url"`
		} `json:"items"`
	}
	if err := json.Unmarshal(ajaxBody, &pd); err != nil {
		t.Fatalf("Invalid ajax JSON: %v (%s)", err, string(ajaxBody))
	}
	if len(pd.Items) != 2 {
		t.Fatalf("Expected 2 items in folder, got %d", len(pd.Items))
	}

	// 2. Download each returned item URL with ?download=1 (including apostrophe and #)
	for _, item := range pd.Items {
		dlResp, err := client.Get(fmt.Sprintf("http://127.0.0.1:%d%s?download=1", port, item.URL))
		if err != nil {
			t.Fatalf("Download %q (%q) failed: %v", item.Name, item.URL, err)
		}
		dlBytes, _ := io.ReadAll(dlResp.Body)
		dlResp.Body.Close()
		if dlResp.StatusCode != http.StatusOK {
			t.Fatalf("Expected 200 OK downloading %q (%q), got %d", item.Name, item.URL, dlResp.StatusCode)
		}
		if item.Name == fileName1 && string(dlBytes) != "mkv-bytes" {
			t.Fatalf("Unexpected bytes for %q: %q", item.Name, string(dlBytes))
		}
		if item.Name == fileName2 && string(dlBytes) != "txt-bytes" {
			t.Fatalf("Unexpected bytes for %q: %q", item.Name, string(dlBytes))
		}
	}

	// 3. Verify SSR HTML contains safe downloadRowFile(this)
	ssrResp, err := client.Get(fmt.Sprintf("http://127.0.0.1:%d%s", port, pd.CurrentURL))
	if err != nil {
		t.Fatalf("SSR GET failed: %v", err)
	}
	ssrBytes, _ := io.ReadAll(ssrResp.Body)
	ssrResp.Body.Close()
	ssrHTML := string(ssrBytes)
	if !strings.Contains(ssrHTML, `onclick="downloadRowFile(this)"`) {
		t.Fatalf("Expected safe downloadRowFile(this) handler in SSR HTML")
	}
}
