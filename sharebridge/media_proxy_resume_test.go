package sharebridge_test

import (
	"encoding/json"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"goshare/sharebridge"
)

func TestMediaProxyWebDAVRangeAndPreview(t *testing.T) {
	port, tempDir, cleanup := startTestWebDAVServer(t, "")
	defer cleanup()

	sampleContent := "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ"
	samplePath := filepath.Join(tempDir, "sample.mp4")
	if err := os.WriteFile(samplePath, []byte(sampleContent), 0644); err != nil {
		t.Fatalf("write sample: %v", err)
	}

	client := sharebridge.NewClient()
	defer client.Disconnect()

	if err := client.ConnectWithProtocol("webdav", "127.0.0.1", port, "", 5); err != nil {
		t.Fatalf("connect: %v", err)
	}
	if err := client.Login("testuser", "testpass"); err != nil {
		t.Fatalf("login: %v", err)
	}

	// 1. Test RemoteStatJSON
	statJSON, err := client.RemoteStatJSON("sample.mp4")
	if err != nil {
		t.Fatalf("RemoteStatJSON error: %v", err)
	}
	var stat struct {
		Exists bool  `json:"exists"`
		IsDir  bool  `json:"isDir"`
		Size   int64 `json:"size"`
	}
	if err := json.Unmarshal([]byte(statJSON), &stat); err != nil {
		t.Fatalf("unmarshal stat: %v", err)
	}
	if !stat.Exists || stat.IsDir || stat.Size != int64(len(sampleContent)) {
		t.Fatalf("unexpected stat: %+v", stat)
	}

	// 2. Test ReadPreviewTextJSON truncation
	previewJSON, err := client.ReadPreviewTextJSON("sample.mp4", 10)
	if err != nil {
		t.Fatalf("ReadPreviewTextJSON error: %v", err)
	}
	var preview struct {
		Content   string `json:"content"`
		TotalSize int64  `json:"totalSize"`
		Truncated bool   `json:"truncated"`
	}
	if err := json.Unmarshal([]byte(previewJSON), &preview); err != nil {
		t.Fatalf("unmarshal preview: %v", err)
	}
	if preview.Content != "0123456789" || !preview.Truncated || preview.TotalSize != int64(len(sampleContent)) {
		t.Fatalf("unexpected preview: %+v", preview)
	}

	// 3. Test MediaProxy streaming + Range request + invalid token rejection
	streamURL, err := client.GetStreamURL("sample.mp4")
	if err != nil {
		t.Fatalf("GetStreamURL error: %v", err)
	}

	badTokenURL := strings.Replace(streamURL, "token=", "token=bad", 1)
	badResp, err := http.Get(badTokenURL)
	if err != nil {
		t.Fatalf("bad token request failed: %v", err)
	}
	_ = badResp.Body.Close()
	if badResp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401 for bad token, got %d", badResp.StatusCode)
	}

	req, err := http.NewRequest(http.MethodGet, streamURL, nil)
	if err != nil {
		t.Fatalf("new request: %v", err)
	}
	req.Header.Set("Range", "bytes=10-15")
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatalf("range GET failed: %v", err)
	}
	defer resp.Body.Close()
	body, _ := io.ReadAll(resp.Body)
	if resp.StatusCode != http.StatusPartialContent {
		t.Fatalf("expected 206 Partial Content, got %d", resp.StatusCode)
	}
	if string(body) != "ABCDEF" {
		t.Fatalf("expected ABCDEF, got %q", string(body))
	}

	// 4. Test DownloadFileFrom resume
	localOut := filepath.Join(t.TempDir(), "resumed.mp4")
	if err := os.WriteFile(localOut, []byte("0123456789"), 0644); err != nil {
		t.Fatalf("write partial local: %v", err)
	}
	if err := client.DownloadFileFrom("sample.mp4", localOut, 10); err != nil {
		t.Fatalf("DownloadFileFrom error: %v", err)
	}
	got, err := os.ReadFile(localOut)
	if err != nil {
		t.Fatalf("read resumed local: %v", err)
	}
	if string(got) != sampleContent {
		t.Fatalf("expected resumed content %q, got %q", sampleContent, string(got))
	}
}
