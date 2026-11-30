package sharebridge_test

import (
	"bytes"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"goshare/sharebridge"

	"github.com/jlaffaye/ftp"
)

type recordingClientLogListener struct {
	mu   sync.Mutex
	logs []string
}

func (r *recordingClientLogListener) OnClientLog(msg string) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.logs = append(r.logs, msg)
}

func (r *recordingClientLogListener) snapshot() []string {
	r.mu.Lock()
	defer r.mu.Unlock()
	out := make([]string, len(r.logs))
	copy(out, r.logs)
	return out
}

type recordingWebdavListener struct {
	mu   sync.Mutex
	logs []string
}

func (r *recordingWebdavListener) OnWebdavLog(msg string) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.logs = append(r.logs, msg)
}

func (r *recordingWebdavListener) snapshot() []string {
	r.mu.Lock()
	defer r.mu.Unlock()
	out := make([]string, len(r.logs))
	copy(out, r.logs)
	return out
}

func TestLoggingConciseVsVerbose_SFTPAndClient(t *testing.T) {
	tempDir := t.TempDir()
	if err := os.WriteFile(filepath.Join(tempDir, "hello.txt"), []byte("hi"), 0644); err != nil {
		t.Fatal(err)
	}

	port := getFreePort(t)
	server := sharebridge.NewSftpServer()
	srvListener := &mockSftpListener{}
	server.SetEventListener(srvListener)
	if err := server.Start(tempDir, port, "alice", "secret", false); err != nil {
		t.Fatalf("start sftp: %v", err)
	}
	defer func() { _ = server.Stop() }()
	time.Sleep(50 * time.Millisecond)

	client := sharebridge.NewClient()
	cliListener := &recordingClientLogListener{}
	client.SetLogListener(cliListener)

	if err := client.ConnectWithProtocol("sftp", "127.0.0.1", port, "", 5); err != nil {
		t.Fatalf("connect: %v", err)
	}
	if err := client.Login("alice", "secret"); err != nil {
		t.Fatalf("login: %v", err)
	}
	if _, err := client.ListFilesJSON(""); err != nil {
		t.Fatalf("list: %v", err)
	}
	if err := client.MakeDir("docs"); err != nil {
		t.Fatalf("mkdir: %v", err)
	}
	if err := client.Disconnect(); err != nil {
		t.Fatalf("disconnect: %v", err)
	}

	cliLogs := strings.Join(cliListener.snapshot(), "\n")
	for _, want := range []string{
		"[VERBOSE] [SFTP] Probing TCP",
		"[VERBOSE] [SFTP] SSH authenticated",
		"[VERBOSE] [SFTP] Listed",
		"[VERBOSE] [SFTP] MakeDir",
		"[VERBOSE] [SFTP] Closed SSH transport",
	} {
		if !strings.Contains(cliLogs, want) {
			t.Fatalf("expected client verbose log %q, got:\n%s", want, cliLogs)
		}
	}

	srvListener.mu.Lock()
	srvLogs := append([]string(nil), srvListener.logs...)
	srvListener.mu.Unlock()

	var conciseSrv, verboseSrv []string
	for _, l := range srvLogs {
		if strings.Contains(l, "[VERBOSE]") {
			verboseSrv = append(verboseSrv, l)
		} else {
			conciseSrv = append(conciseSrv, l)
		}
	}
	conciseJoined := strings.Join(conciseSrv, "\n")
	verboseJoined := strings.Join(verboseSrv, "\n")

	if !strings.Contains(conciseJoined, "🚀 [SFTP] Server listening") {
		t.Fatalf("expected concise server start log, got:\n%s", conciseJoined)
	}
	if !strings.Contains(conciseJoined, "✅ [SFTP AUTH]") {
		t.Fatalf("expected concise auth log, got:\n%s", conciseJoined)
	}
	if !strings.Contains(conciseJoined, "📁 [SFTP] Created directory") {
		t.Fatalf("expected concise mkdir log, got:\n%s", conciseJoined)
	}
	if strings.Contains(conciseJoined, "SFTP HANDSHAKE") || strings.Contains(conciseJoined, "SFTP LIST") {
		t.Fatalf("expected handshake/list noise filtered from concise logs, got:\n%s", conciseJoined)
	}
	if !strings.Contains(verboseJoined, "[SFTP LIST]") {
		t.Fatalf("expected directory list in verbose logs, got:\n%s", verboseJoined)
	}
}

func TestLoggingConciseVsVerbose_WebDAVAndUI(t *testing.T) {
	tempDir := t.TempDir()
	port := getFreePort(t)

	rec := &recordingWebdavListener{}
	sharebridge.SetWebDAVEventListener(rec)
	defer sharebridge.SetWebDAVEventListener(nil)

	if err := sharebridge.StartWebDAVServer(tempDir, port, "", "", false); err != nil {
		t.Fatalf("start webdav: %v", err)
	}
	defer sharebridge.StopWebDAVServer()

	base := "http://127.0.0.1:" + itoaPort(port)
	var resp *http.Response
	var err error
	for i := 0; i < 20; i++ {
		resp, err = http.Get(base + "/")
		if err == nil {
			break
		}
		time.Sleep(25 * time.Millisecond)
	}
	if err != nil {
		t.Fatalf("GET /: %v", err)
	}
	_ = resp.Body.Close()

	// Web UI mkdir action should produce concise log
	form := url.Values{"action": {"mkdir"}, "dirname": {"ui_folder"}}
	postResp, err := http.PostForm(base+"/?action=mkdir", form)
	if err != nil {
		t.Fatalf("POST mkdir: %v", err)
	}
	_ = postResp.Body.Close()

	logs := strings.Join(rec.snapshot(), "\n")
	if !strings.Contains(logs, "🚀 [WebDAV] Server started") {
		t.Fatalf("expected concise WebDAV start log, got:\n%s", logs)
	}
	if !strings.Contains(logs, "📁 [WebDAV] Created directory") {
		t.Fatalf("expected concise Web UI mkdir log, got:\n%s", logs)
	}
	if !strings.Contains(logs, "[VERBOSE] 🌐 [WebDAV UI]") {
		t.Fatalf("expected verbose tag on Web UI GET, got:\n%s", logs)
	}
}

func itoaPort(p int) string {
	if p == 0 {
		return "0"
	}
	var buf [16]byte
	i := len(buf)
	for p > 0 {
		i--
		buf[i] = byte('0' + p%10)
		p /= 10
	}
	return string(buf[i:])
}

type recordingFtpTransferListener struct {
	mu     sync.Mutex
	events []string
}

func (r *recordingFtpTransferListener) OnStatusChanged(bool, string) {}
func (r *recordingFtpTransferListener) OnClientConnected(string)     {}
func (r *recordingFtpTransferListener) OnClientDisconnected(string)  {}
func (r *recordingFtpTransferListener) OnLogError(string)            {}
func (r *recordingFtpTransferListener) OnTransferEvent(ev string) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.events = append(r.events, ev)
}
func (r *recordingFtpTransferListener) snapshot() []string {
	r.mu.Lock()
	defer r.mu.Unlock()
	out := make([]string, len(r.events))
	copy(out, r.events)
	return out
}

func TestFTPInterruptedTransferLogsWarning(t *testing.T) {
	tempDir := t.TempDir()
	largeData := bytes.Repeat([]byte("A"), 8*1024*1024)
	if err := os.WriteFile(filepath.Join(tempDir, "large.bin"), largeData, 0644); err != nil {
		t.Fatal(err)
	}

	port := getFreePort(t)
	listener := &recordingFtpTransferListener{}
	if err := sharebridge.StartServerAdvanced(
		tempDir, port, "alice", "secret", false, false, false,
		64, 30, 10, port+1, port+10, false, false, listener,
	); err != nil {
		t.Fatalf("StartServerAdvanced: %v", err)
	}
	defer func() { _ = sharebridge.StopServer() }()
	time.Sleep(150 * time.Millisecond)

	c, err := ftp.Dial(fmt.Sprintf("127.0.0.1:%d", port), ftp.DialWithTimeout(5*time.Second))
	if err != nil {
		t.Fatalf("ftp.Dial: %v", err)
	}
	defer func() { _ = c.Quit() }()

	if err := c.Login("alice", "secret"); err != nil {
		t.Fatalf("Login: %v", err)
	}

	resp, err := c.Retr("large.bin")
	if err != nil {
		t.Fatalf("Retr: %v", err)
	}
	buf := make([]byte, 4096)
	_, _ = io.ReadFull(resp, buf)
	// Close early before EOF so server WriteTo hits a broken pipe / reset
	_ = resp.Close()

	deadline := time.Now().Add(2 * time.Second)
	for time.Now().Before(deadline) {
		joined := strings.Join(listener.snapshot(), "\n")
		if strings.Contains(joined, "⚠️ [FTP] File download") || strings.Contains(joined, "✅ [FTP] File download") {
			break
		}
		time.Sleep(25 * time.Millisecond)
	}

	joined := strings.Join(listener.snapshot(), "\n")
	if strings.Contains(joined, "✅ [FTP] File download") {
		t.Fatalf("expected aborted transfer NOT to log completed, got:\n%s", joined)
	}
	if !strings.Contains(joined, "⚠️ [FTP] File download") || !strings.Contains(joined, "interrupted after") {
		t.Fatalf("expected interrupted warning log, got:\n%s", joined)
	}
}

func TestWebDAVFaviconAndAuthChallengeLogging(t *testing.T) {
	tempDir := t.TempDir()
	port := getFreePort(t)

	rec := &recordingWebdavListener{}
	sharebridge.SetWebDAVEventListener(rec)
	defer sharebridge.SetWebDAVEventListener(nil)

	if err := sharebridge.StartWebDAVServer(tempDir, port, "alice", "secret", false); err != nil {
		t.Fatalf("StartWebDAVServer: %v", err)
	}
	defer sharebridge.StopWebDAVServer()

	base := "http://127.0.0.1:" + itoaPort(port)
	client := &http.Client{Timeout: 3 * time.Second}

	// 1. Wait for server + unauthenticated GET / (initial browser auth prompt)
	var resp *http.Response
	var err error
	for i := 0; i < 20; i++ {
		resp, err = client.Get(base + "/")
		if err == nil {
			break
		}
		time.Sleep(25 * time.Millisecond)
	}
	if err != nil {
		t.Fatalf("GET /: %v", err)
	}
	_ = resp.Body.Close()
	if resp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401 for missing creds, got %d", resp.StatusCode)
	}

	// 2. Wrong credentials -> 401 + concise invalid credentials log
	badReq, _ := http.NewRequest(http.MethodGet, base+"/", nil)
	badReq.SetBasicAuth("alice", "wrong")
	badResp, err := client.Do(badReq)
	if err != nil {
		t.Fatalf("GET / bad creds: %v", err)
	}
	_ = badResp.Body.Close()
	if badResp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401 for bad creds, got %d", badResp.StatusCode)
	}

	// 3. Valid credentials GET / -> 200 OK with inline favicon link
	okReq, _ := http.NewRequest(http.MethodGet, base+"/", nil)
	okReq.SetBasicAuth("alice", "secret")
	okResp, err := client.Do(okReq)
	if err != nil {
		t.Fatalf("GET / ok creds: %v", err)
	}
	body, _ := io.ReadAll(okResp.Body)
	_ = okResp.Body.Close()
	if okResp.StatusCode != http.StatusOK {
		t.Fatalf("expected 200 OK for valid creds, got %d", okResp.StatusCode)
	}
	if !strings.Contains(string(body), `<link rel="icon" type="image/svg+xml"`) {
		t.Fatalf("expected inline SVG favicon link in HTML response")
	}

	// 4. GET /favicon.ico with valid creds when no file exists -> 200 OK SVG, no 404 log
	favReq, _ := http.NewRequest(http.MethodGet, base+"/favicon.ico", nil)
	favReq.SetBasicAuth("alice", "secret")
	favResp, err := client.Do(favReq)
	if err != nil {
		t.Fatalf("GET /favicon.ico: %v", err)
	}
	_ = favResp.Body.Close()
	if favResp.StatusCode != http.StatusOK {
		t.Fatalf("expected 200 OK for /favicon.ico, got %d", favResp.StatusCode)
	}
	if !strings.Contains(favResp.Header.Get("Content-Type"), "image/svg+xml") {
		t.Fatalf("expected image/svg+xml for /favicon.ico, got %q", favResp.Header.Get("Content-Type"))
	}

	logs := strings.Join(rec.snapshot(), "\n")
	if !strings.Contains(logs, "[VERBOSE] 🔐 [WebDAV] Auth challenge sent") {
		t.Fatalf("expected verbose auth challenge log, got:\n%s", logs)
	}
	if !strings.Contains(logs, "🔒 [WebDAV] 401 Invalid credentials") {
		t.Fatalf("expected concise 401 invalid credentials log, got:\n%s", logs)
	}
	if strings.Contains(logs, "no such file or directory") || strings.Contains(logs, "⚠️ [WebDAV] GET /favicon.ico") {
		t.Fatalf("unexpected 404 warning for /favicon.ico, got:\n%s", logs)
	}
}
