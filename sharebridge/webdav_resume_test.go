package sharebridge

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/jlaffaye/ftp"
)

func TestWebdavWebUIChunkedUploadPauseResumeAndCancel(t *testing.T) {
	tempDir, err := os.MkdirTemp("", "webdav_resume_test_*")
	if err != nil {
		t.Fatalf("MkdirTemp: %v", err)
	}
	defer os.RemoveAll(tempDir)

	port := 18094
	user := "admin"
	pass := "secret"

	if err := StartWebDAVServer(tempDir, port, user, pass, false); err != nil {
		t.Fatalf("StartWebDAVServer: %v", err)
	}
	defer StopWebDAVServer()

	time.Sleep(50 * time.Millisecond)

	client := &http.Client{Timeout: 5 * time.Second}
	baseURL := fmt.Sprintf("http://127.0.0.1:%d", port)

	payload := bytes.Repeat([]byte("0123456789ABCDEF"), 1024) // 16 KB
	split := 6144
	chunk1 := payload[:split]
	chunk2 := payload[split:]

	// 1. Initial upload_status should report exists=false, offset=0
	reqStatus, _ := http.NewRequest(http.MethodGet, baseURL+"/?action=upload_status&path=nested/resume_test.bin", nil)
	reqStatus.SetBasicAuth(user, pass)
	respStatus, err := client.Do(reqStatus)
	if err != nil {
		t.Fatalf("GET upload_status: %v", err)
	}
	var statusBody struct {
		Exists bool  `json:"exists"`
		Offset int64 `json:"offset"`
	}
	_ = json.NewDecoder(respStatus.Body).Decode(&statusBody)
	_ = respStatus.Body.Close()
	if statusBody.Exists || statusBody.Offset != 0 {
		t.Fatalf("Expected exists=false offset=0 initially, got %+v", statusBody)
	}

	// 2. Upload first chunk (offset 0, not final)
	chunkURL1 := fmt.Sprintf("%s/?action=upload_chunk&path=nested/resume_test.bin&offset=0&total=%d", baseURL, len(payload))
	req1, _ := http.NewRequest(http.MethodPost, chunkURL1, bytes.NewReader(chunk1))
	req1.SetBasicAuth(user, pass)
	resp1, err := client.Do(req1)
	if err != nil {
		t.Fatalf("POST upload_chunk 1: %v", err)
	}
	if resp1.StatusCode != http.StatusOK {
		b, _ := io.ReadAll(resp1.Body)
		_ = resp1.Body.Close()
		t.Fatalf("Expected 200 for chunk 1, got %d: %s", resp1.StatusCode, string(b))
	}
	var chunk1Res struct {
		Status    string `json:"status"`
		Completed bool   `json:"completed"`
		Offset    int64  `json:"offset"`
	}
	_ = json.NewDecoder(resp1.Body).Decode(&chunk1Res)
	_ = resp1.Body.Close()
	if chunk1Res.Completed || chunk1Res.Offset != int64(split) {
		t.Fatalf("Unexpected chunk 1 response: %+v", chunk1Res)
	}

	// 3. Verify upload_status reports offset == split and .goshare.part is hidden from UI/JSON listings
	reqStatus2, _ := http.NewRequest(http.MethodGet, baseURL+"/?action=upload_status&path=nested/resume_test.bin", nil)
	reqStatus2.SetBasicAuth(user, pass)
	respStatus2, err := client.Do(reqStatus2)
	if err != nil {
		t.Fatalf("GET upload_status 2: %v", err)
	}
	_ = json.NewDecoder(respStatus2.Body).Decode(&statusBody)
	_ = respStatus2.Body.Close()
	if !statusBody.Exists || statusBody.Offset != int64(split) {
		t.Fatalf("Expected exists=true offset=%d, got %+v", split, statusBody)
	}

	reqList, _ := http.NewRequest(http.MethodGet, baseURL+"/nested/?ajax=1", nil)
	reqList.SetBasicAuth(user, pass)
	respList, err := client.Do(reqList)
	if err != nil {
		t.Fatalf("GET /nested/?ajax=1: %v", err)
	}
	listBytes, _ := io.ReadAll(respList.Body)
	_ = respList.Body.Close()
	if strings.Contains(string(listBytes), ".goshare.part") {
		t.Fatalf("Expected .goshare.part to be hidden from directory JSON listing, got: %s", string(listBytes))
	}

	// 4. Offset mismatch beyond disk size should return 409 Conflict with currentOffset
	badChunkURL := fmt.Sprintf("%s/?action=upload_chunk&path=nested/resume_test.bin&offset=%d&total=%d", baseURL, split+1024, len(payload))
	reqBad, _ := http.NewRequest(http.MethodPost, badChunkURL, bytes.NewReader([]byte("bad")))
	reqBad.SetBasicAuth(user, pass)
	respBad, err := client.Do(reqBad)
	if err != nil {
		t.Fatalf("POST bad offset: %v", err)
	}
	if respBad.StatusCode != http.StatusConflict {
		_ = respBad.Body.Close()
		t.Fatalf("Expected 409 Conflict for offset mismatch, got %d", respBad.StatusCode)
	}
	var conflictRes struct {
		Status        string `json:"status"`
		CurrentOffset int64  `json:"currentOffset"`
	}
	_ = json.NewDecoder(respBad.Body).Decode(&conflictRes)
	_ = respBad.Body.Close()
	if conflictRes.CurrentOffset != int64(split) {
		t.Fatalf("Expected currentOffset=%d on 409 conflict, got %+v", split, conflictRes)
	}

	// 5. Resume with second chunk (offset=split, final=1) -> finalizes file
	chunkURL2 := fmt.Sprintf("%s/?action=upload_chunk&path=nested/resume_test.bin&offset=%d&total=%d&final=1", baseURL, split, len(payload))
	req2, _ := http.NewRequest(http.MethodPost, chunkURL2, bytes.NewReader(chunk2))
	req2.SetBasicAuth(user, pass)
	resp2, err := client.Do(req2)
	if err != nil {
		t.Fatalf("POST upload_chunk 2: %v", err)
	}
	if resp2.StatusCode != http.StatusOK {
		b, _ := io.ReadAll(resp2.Body)
		_ = resp2.Body.Close()
		t.Fatalf("Expected 200 for chunk 2, got %d: %s", resp2.StatusCode, string(b))
	}
	var chunk2Res struct {
		Status    string `json:"status"`
		Completed bool   `json:"completed"`
		Offset    int64  `json:"offset"`
	}
	_ = json.NewDecoder(resp2.Body).Decode(&chunk2Res)
	_ = resp2.Body.Close()
	if !chunk2Res.Completed || chunk2Res.Offset != int64(len(payload)) {
		t.Fatalf("Expected completed=true offset=%d, got %+v", len(payload), chunk2Res)
	}

	// Verify final file bytes match payload and .goshare.part is gone
	finalPath := filepath.Join(tempDir, "nested", "resume_test.bin")
	gotBytes, err := os.ReadFile(finalPath)
	if err != nil {
		t.Fatalf("Read finalized file: %v", err)
	}
	if !bytes.Equal(gotBytes, payload) {
		t.Fatalf("Finalized file content mismatch (got %d bytes, want %d bytes)", len(gotBytes), len(payload))
	}
	if _, err := os.Stat(finalPath + uploadPartSuffix); !os.IsNotExist(err) {
		t.Fatalf("Expected .goshare.part to be removed after finalization")
	}

	// 6. Test Range download resume on ?download=1 endpoint
	reqRange, _ := http.NewRequest(http.MethodGet, baseURL+"/nested/resume_test.bin?download=1", nil)
	reqRange.SetBasicAuth(user, pass)
	reqRange.Header.Set("Range", fmt.Sprintf("bytes=%d-", split))
	respRange, err := client.Do(reqRange)
	if err != nil {
		t.Fatalf("GET Range download: %v", err)
	}
	rangeBytes, _ := io.ReadAll(respRange.Body)
	_ = respRange.Body.Close()
	if respRange.StatusCode != http.StatusPartialContent {
		t.Fatalf("Expected 206 Partial Content for download resume, got %d", respRange.StatusCode)
	}
	if !bytes.Equal(rangeBytes, chunk2) {
		t.Fatalf("Range download bytes mismatch: got %d, want %d", len(rangeBytes), len(chunk2))
	}

	// 7. Test upload_cancel cleans up .goshare.part
	cancelChunkURL := fmt.Sprintf("%s/?action=upload_chunk&path=cancelled.bin&offset=0&total=5000", baseURL)
	reqC1, _ := http.NewRequest(http.MethodPost, cancelChunkURL, bytes.NewReader([]byte("partial")))
	reqC1.SetBasicAuth(user, pass)
	respC1, err := client.Do(reqC1)
	if err != nil {
		t.Fatalf("POST partial before cancel: %v", err)
	}
	_ = respC1.Body.Close()
	partFile := filepath.Join(tempDir, "cancelled.bin"+uploadPartSuffix)
	if _, err := os.Stat(partFile); err != nil {
		t.Fatalf("Expected part file before cancel: %v", err)
	}

	reqCancel, _ := http.NewRequest(http.MethodPost, baseURL+"/?action=upload_cancel&path=cancelled.bin", nil)
	reqCancel.SetBasicAuth(user, pass)
	respCancel, err := client.Do(reqCancel)
	if err != nil {
		t.Fatalf("POST upload_cancel: %v", err)
	}
	_ = respCancel.Body.Close()
	if respCancel.StatusCode != http.StatusOK {
		t.Fatalf("Expected 200 OK for upload_cancel, got %d", respCancel.StatusCode)
	}
	if _, err := os.Stat(partFile); !os.IsNotExist(err) {
		t.Fatalf("Expected part file removed after upload_cancel")
	}

	// 8. Test 0-byte upload finalization
	zeroURL := fmt.Sprintf("%s/?action=upload_chunk&path=empty.txt&offset=0&total=0&final=1", baseURL)
	reqZ, _ := http.NewRequest(http.MethodPost, zeroURL, nil)
	reqZ.SetBasicAuth(user, pass)
	respZ, err := client.Do(reqZ)
	if err != nil {
		t.Fatalf("POST 0-byte upload: %v", err)
	}
	_ = respZ.Body.Close()
	if respZ.StatusCode != http.StatusOK {
		t.Fatalf("Expected 200 OK for 0-byte upload, got %d", respZ.StatusCode)
	}
	emptyInfo, err := os.Stat(filepath.Join(tempDir, "empty.txt"))
	if err != nil || emptyInfo.Size() != 0 {
		t.Fatalf("Expected empty.txt with 0 bytes, err=%v", err)
	}
}

func TestFTPServerExistingRootDirectory(t *testing.T) {
	tempDir, err := os.MkdirTemp("", "ftp_existing_root_*")
	if err != nil {
		t.Fatalf("MkdirTemp: %v", err)
	}
	defer os.RemoveAll(tempDir)

	if err := os.WriteFile(filepath.Join(tempDir, "root_item.txt"), []byte("ok"), 0644); err != nil {
		t.Fatal(err)
	}

	port := 19121
	if err := StartServerAdvanced(
		tempDir, port, "user", "pass", false, false, false,
		64, 30, 10, port+1, port+10, false, false, nil,
	); err != nil {
		t.Fatalf("StartServerAdvanced on existing dir: %v", err)
	}
	defer func() { _ = StopServer() }()

	time.Sleep(100 * time.Millisecond)

	c, err := ftp.Dial(fmt.Sprintf("127.0.0.1:%d", port), ftp.DialWithTimeout(3*time.Second))
	if err != nil {
		t.Fatalf("ftp.Dial: %v", err)
	}
	defer func() { _ = c.Quit() }()

	if err := c.Login("user", "pass"); err != nil {
		t.Fatalf("Login: %v", err)
	}
	entries, err := c.List("/")
	if err != nil {
		t.Fatalf("List(/): %v", err)
	}
	found := false
	for _, e := range entries {
		if e.Name == "root_item.txt" {
			found = true
			break
		}
	}
	if !found {
		t.Fatalf("Expected root_item.txt in FTP root listing, got %v", entries)
	}
}
