package smbbridge

import (
	"fmt"
	"io"
	"net"
	"os"
	"path/filepath"
	"testing"
	"time"
)

func TestServerLifecycle(t *testing.T) {
	tempDir, err := os.MkdirTemp("", "smb_test_*")
	if err != nil {
		t.Fatalf("Failed to create temp dir: %v", err)
	}
	defer os.RemoveAll(tempDir)

	testFile := filepath.Join(tempDir, "test.txt")
	if err := os.WriteFile(testFile, []byte("smb test content"), 0644); err != nil {
		t.Fatalf("Failed to write test file: %v", err)
	}

	const testPort = 4455
	const username = "testuser"
	const password = "password123"

	// 1. Initial state
	if IsServerRunning() {
		t.Fatalf("Server should not be running initially")
	}

	// 2. Start server
	SetShareName("customdocs")
	if err := StartServer(testPort, tempDir, username, password); err != nil {
		t.Fatalf("StartServer failed: %v", err)
	}

	if !IsServerRunning() {
		t.Fatalf("IsServerRunning should return true after StartServer")
	}

	// 3. Starting again should return an error
	if err := StartServer(testPort, tempDir, username, password); err == nil {
		t.Fatalf("Starting an already running server should fail")
	}

	// 4. Rapid Stop + Start must not let old ServeListener goroutine mark new server stopped
	if err := StopServer(); err != nil {
		t.Fatalf("StopServer failed: %v", err)
	}
	if err := StartServer(testPort, tempDir, username, password); err != nil {
		t.Fatalf("Rapid restart failed: %v", err)
	}
	time.Sleep(50 * time.Millisecond)
	if !IsServerRunning() {
		t.Fatalf("IsServerRunning should remain true after rapid restart")
	}

	// 5. Stop server cleanly
	if err := StopServer(); err != nil {
		t.Fatalf("StopServer failed: %v", err)
	}

	if IsServerRunning() {
		t.Fatalf("IsServerRunning should return false after StopServer")
	}

	// 6. Stopping again should be idempotent
	if err := StopServer(); err != nil {
		t.Fatalf("Subsequent StopServer calls should be idempotent without error: %v", err)
	}
}

func TestMultiListenerAcceptAndClose(t *testing.T) {
	ln1, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("Listen 1 failed: %v", err)
	}
	ln2, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		_ = ln1.Close()
		t.Fatalf("Listen 2 failed: %v", err)
	}

	ml := newMultiListener(ln1, ln2)
	if ml.Addr().String() != ln1.Addr().String() {
		t.Fatalf("expected Addr %v, got %v", ln1.Addr(), ml.Addr())
	}

	acceptErrCh := make(chan error, 1)
	go func() {
		for i := 0; i < 2; i++ {
			c, err := ml.Accept()
			if err != nil {
				acceptErrCh <- err
				return
			}
			_, _ = c.Write([]byte("ok"))
			_ = c.Close()
		}
		acceptErrCh <- nil
	}()

	for _, addr := range []string{ln1.Addr().String(), ln2.Addr().String()} {
		conn, err := net.DialTimeout("tcp4", addr, 2*time.Second)
		if err != nil {
			t.Fatalf("Dial %s failed: %v", addr, err)
		}
		buf := make([]byte, 2)
		if _, err := io.ReadFull(conn, buf); err != nil || string(buf) != "ok" {
			_ = conn.Close()
			t.Fatalf("Read from %s failed: buf=%q err=%v", addr, string(buf), err)
		}
		_ = conn.Close()
	}

	if err := <-acceptErrCh; err != nil {
		t.Fatalf("Accept loop error: %v", err)
	}

	if err := ml.Close(); err != nil {
		t.Fatalf("multiListener.Close failed: %v", err)
	}
	if _, err := ml.Accept(); err == nil {
		t.Fatalf("expected Accept after Close to fail")
	}
	// Idempotent second close
	if err := ml.Close(); err != nil {
		t.Fatalf("second multiListener.Close should succeed, got %v", err)
	}
	for _, addr := range []string{ln1.Addr().String(), ln2.Addr().String()} {
		if conn, err := net.DialTimeout("tcp4", addr, 200*time.Millisecond); err == nil {
			_ = conn.Close()
			t.Fatalf("expected listener %s to be closed", addr)
		}
	}
}

func TestVirtualFSReadDirPagination(t *testing.T) {
	tempDir, err := os.MkdirTemp("", "smb_vfs_readdir_*")
	if err != nil {
		t.Fatalf("MkdirTemp failed: %v", err)
	}
	defer os.RemoveAll(tempDir)

	const totalFiles = 160
	for i := 0; i < totalFiles; i++ {
		p := filepath.Join(tempDir, fmt.Sprintf("file_%03d.txt", i))
		if err := os.WriteFile(p, []byte("x"), 0644); err != nil {
			t.Fatalf("WriteFile %s failed: %v", p, err)
		}
	}

	fs := newVirtualFS(tempDir)
	h, err := fs.OpenDir(".")
	if err != nil {
		t.Fatalf("OpenDir failed: %v", err)
	}
	defer func() {
		_ = fs.Close(h)
	}()

	seen := make(map[string]bool)
	for {
		entries, err := fs.ReadDir(h, 0, 64)
		for _, e := range entries {
			seen[e.Name] = true
		}
		if err == io.EOF {
			break
		}
		if err != nil {
			t.Fatalf("ReadDir failed: %v", err)
		}
		if len(entries) == 0 {
			t.Fatalf("ReadDir returned 0 entries without io.EOF")
		}
	}

	if !seen["."] || !seen[".."] {
		t.Fatalf("expected '.' and '..' entries in first batch")
	}
	for i := 0; i < totalFiles; i++ {
		name := fmt.Sprintf("file_%03d.txt", i)
		if !seen[name] {
			t.Fatalf("missing directory entry %s (saw %d unique entries)", name, len(seen))
		}
	}
}
