package sharebridge_test

import (
	"bytes"
	"fmt"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"sync"
	"testing"
	"time"

	"goshare/sharebridge"
)

type mockSftpListener struct {
	mu   sync.Mutex
	logs []string
}

func (m *mockSftpListener) OnSftpLog(message string) {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.logs = append(m.logs, message)
}

func getFreePort(t *testing.T) int {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatalf("failed to find free port: %v", err)
	}
	port := ln.Addr().(*net.TCPAddr).Port
	_ = ln.Close()
	return port
}

func TestSFTPServerLifecycleAndClient(t *testing.T) {
	tempDir, err := os.MkdirTemp("", "sftp_test_*")
	if err != nil {
		t.Fatalf("failed to create temp dir: %v", err)
	}
	defer os.RemoveAll(tempDir)

	testFile := filepath.Join(tempDir, "existing.txt")
	if err := os.WriteFile(testFile, []byte("sftp test content"), 0644); err != nil {
		t.Fatalf("failed to write existing test file: %v", err)
	}

	port := getFreePort(t)
	server := sharebridge.NewSftpServer()
	listener := &mockSftpListener{}
	server.SetEventListener(listener)

	username := "testuser"
	password := "testpass123"

	err = server.Start(tempDir, port, username, password, false)
	if err != nil {
		t.Fatalf("failed to start SFTP server: %v", err)
	}
	defer func() {
		_ = server.Stop()
	}()

	if !server.IsRunning() {
		t.Fatalf("expected server.IsRunning() == true")
	}

	time.Sleep(100 * time.Millisecond)

	// Test Client Connect & Login
	client := sharebridge.NewClient()
	err = client.ConnectWithProtocol("sftp", "127.0.0.1", port, "", 5)
	if err != nil {
		t.Fatalf("client.ConnectWithProtocol failed: %v", err)
	}

	// Bad login
	err = client.Login("testuser", "wrongpassword")
	if err == nil {
		t.Fatalf("expected login failure with wrong password, but succeeded")
	}

	// Good login
	err = client.Login(username, password)
	if err != nil {
		t.Fatalf("client.Login failed: %v", err)
	}

	if !client.IsConnected() {
		t.Fatalf("expected client.IsConnected() == true")
	}

	// List files
	listJSON, err := client.ListFilesJSON("")
	if err != nil {
		t.Fatalf("client.ListFilesJSON failed: %v", err)
	}
	if !bytes.Contains([]byte(listJSON), []byte("existing.txt")) {
		t.Fatalf("expected 'existing.txt' in list json, got: %s", listJSON)
	}

	// Create directory
	newDir := "test_subfolder"
	err = client.MakeDir(newDir)
	if err != nil {
		t.Fatalf("client.MakeDir failed: %v", err)
	}

	// Change directory
	err = client.ChangeDir(newDir)
	if err != nil {
		t.Fatalf("client.ChangeDir failed: %v", err)
	}

	// Upload file
	uploadSrc, err := os.CreateTemp("", "sftp_upload_src_*")
	if err != nil {
		t.Fatalf("failed to create upload src: %v", err)
	}
	defer os.Remove(uploadSrc.Name())
	uploadedData := []byte("hello sftp upload data")
	_, _ = uploadSrc.Write(uploadedData)
	_ = uploadSrc.Close()

	err = client.UploadFile(uploadSrc.Name(), "uploaded.dat")
	if err != nil {
		t.Fatalf("client.UploadFile failed: %v", err)
	}

	// List in subfolder
	subListJSON, err := client.ListFilesJSON("")
	if err != nil {
		t.Fatalf("client.ListFilesJSON in subfolder failed: %v", err)
	}
	if !bytes.Contains([]byte(subListJSON), []byte("uploaded.dat")) {
		t.Fatalf("expected 'uploaded.dat' in subfolder list, got: %s", subListJSON)
	}

	// Download file
	downloadDest, err := os.CreateTemp("", "sftp_download_dest_*")
	if err != nil {
		t.Fatalf("failed to create download dest: %v", err)
	}
	destPath := downloadDest.Name()
	_ = downloadDest.Close()
	defer os.Remove(destPath)

	err = client.DownloadFile("uploaded.dat", destPath)
	if err != nil {
		t.Fatalf("client.DownloadFile failed: %v", err)
	}
	downloadedData, err := os.ReadFile(destPath)
	if err != nil {
		t.Fatalf("failed to read downloaded file: %v", err)
	}
	if !bytes.Equal(downloadedData, uploadedData) {
		t.Fatalf("downloaded data mismatch: got %q, want %q", string(downloadedData), string(uploadedData))
	}

	// Delete file
	err = client.DeleteFile("uploaded.dat")
	if err != nil {
		t.Fatalf("client.DeleteFile failed: %v", err)
	}

	// Parent dir and delete folder
	err = client.ChangeDirToParent()
	if err != nil {
		t.Fatalf("client.ChangeDirToParent failed: %v", err)
	}

	err = client.DeleteDir(newDir)
	if err != nil {
		t.Fatalf("client.DeleteDir failed: %v", err)
	}

	// Disconnect client
	err = client.Disconnect()
	if err != nil {
		t.Fatalf("client.Disconnect failed: %v", err)
	}

	// Stop server
	err = server.Stop()
	if err != nil {
		t.Fatalf("server.Stop failed: %v", err)
	}
	if server.IsRunning() {
		t.Fatalf("expected server.IsRunning() == false after Stop")
	}
}

func TestSFTPServerReadOnly(t *testing.T) {
	tempDir, err := os.MkdirTemp("", "sftp_ro_test_*")
	if err != nil {
		t.Fatalf("failed to create temp dir: %v", err)
	}
	defer os.RemoveAll(tempDir)

	port := getFreePort(t)
	server := sharebridge.NewSftpServer()
	err = server.Start(tempDir, port, "user", "pass", true)
	if err != nil {
		t.Fatalf("failed to start read-only SFTP server: %v", err)
	}
	defer func() { _ = server.Stop() }()

	time.Sleep(100 * time.Millisecond)

	client := sharebridge.NewClient()
	if err := client.ConnectWithProtocol("sftp", "127.0.0.1", port, "", 5); err != nil {
		t.Fatalf("connect failed: %v", err)
	}
	if err := client.Login("user", "pass"); err != nil {
		t.Fatalf("login failed: %v", err)
	}
	defer func() { _ = client.Disconnect() }()

	// Creating directory should fail in read-only mode
	err = client.MakeDir("forbidden_dir")
	if err == nil {
		t.Fatalf("expected MakeDir to fail in read-only mode, but succeeded")
	}
	t.Logf("MakeDir failed as expected in read-only mode: %v", err)
}

func TestPackageLevelSFTPFunctions(t *testing.T) {
	tempDir, err := os.MkdirTemp("", "sftp_pkg_test_*")
	if err != nil {
		t.Fatalf("failed to create temp dir: %v", err)
	}
	defer os.RemoveAll(tempDir)

	port := getFreePort(t)
	err = sharebridge.StartSFTPServer(tempDir, port, "admin", "admin123", false)
	if err != nil {
		t.Fatalf("StartSFTPServer failed: %v", err)
	}
	defer func() {
		_ = sharebridge.StopSFTPServer()
	}()

	if !sharebridge.IsSFTPServerRunning() {
		t.Fatalf("expected sharebridge.IsSFTPServerRunning() == true")
	}

	if p := sharebridge.GetSFTPServerPort(); p != port {
		t.Fatalf("expected port %d, got %d", port, p)
	}

	cnt := sharebridge.GetSFTPActiveClientsCount()
	if cnt != 0 {
		t.Fatalf("expected active clients count 0, got %d", cnt)
	}

	err = sharebridge.StopSFTPServer()
	if err != nil {
		t.Fatalf("StopSFTPServer failed: %v", err)
	}
	if sharebridge.IsSFTPServerRunning() {
		t.Fatalf("expected sharebridge.IsSFTPServerRunning() == false after stop")
	}
}

func TestOpenSSHClientHandshake(t *testing.T) {
	if _, err := exec.LookPath("ssh"); err != nil {
		t.Skip("ssh not found, skipping OpenSSH integration test")
	}
	tempDir, err := os.MkdirTemp("", "sftp_ssh_test_*")
	if err != nil {
		t.Fatalf("failed temp dir: %v", err)
	}
	defer os.RemoveAll(tempDir)

	port := getFreePort(t)
	server := sharebridge.NewSftpServer()
	listener := &mockSftpListener{}
	server.SetEventListener(listener)

	err = server.Start(tempDir, port, "admin", "123456", false)
	if err != nil {
		t.Fatalf("failed to start: %v", err)
	}
	defer server.Stop()

	time.Sleep(100 * time.Millisecond)

	cmd := exec.Command("ssh", "-v", "-p", fmt.Sprintf("%d", port), "-o", "StrictHostKeyChecking=no", "-o", "UserKnownHostsFile=/dev/null", "-o", "BatchMode=yes", "admin@127.0.0.1")
	out, _ := cmd.CombinedOutput()
	t.Logf("ssh output:\n%s", string(out))
	listener.mu.Lock()
	logsCopy := append([]string(nil), listener.logs...)
	listener.mu.Unlock()
	for _, l := range logsCopy {
		t.Logf("server log: %s", l)
	}
}

func TestAllHostKeyAlgorithmsNegotiation(t *testing.T) {
	if _, err := exec.LookPath("ssh"); err != nil {
		t.Skip("ssh not found, skipping OpenSSH integration test")
	}
	tempDir, err := os.MkdirTemp("", "sftp_algo_test_*")
	if err != nil {
		t.Fatalf("failed temp dir: %v", err)
	}
	defer os.RemoveAll(tempDir)

	port := getFreePort(t)
	server := sharebridge.NewSftpServer()
	listener := &mockSftpListener{}
	server.SetEventListener(listener)

	err = server.Start(tempDir, port, "admin", "123456", false)
	if err != nil {
		t.Fatalf("failed to start: %v", err)
	}
	defer server.Stop()

	time.Sleep(100 * time.Millisecond)

	algorithms := []string{
		"ssh-ed25519",
		"ecdsa-sha2-nistp256",
		"rsa-sha2-512",
		"rsa-sha2-256",
	}

	for _, algo := range algorithms {
		cmd := exec.Command("ssh", "-v", "-p", fmt.Sprintf("%d", port),
			"-o", "StrictHostKeyChecking=no",
			"-o", "UserKnownHostsFile=/dev/null",
			"-o", "BatchMode=yes",
			"-o", fmt.Sprintf("HostKeyAlgorithms=%s", algo),
			"admin@127.0.0.1")
		out, _ := cmd.CombinedOutput()
		outStr := string(out)
		if bytes.Contains(out, []byte("no matching host key type found")) {
			t.Fatalf("Failed to negotiate host key algorithm %s:\n%s", algo, outStr)
		}
		if !bytes.Contains(out, []byte("Server host key: "+algo)) && !bytes.Contains(out, []byte("Server host key: ssh-rsa")) {
			t.Fatalf("Expected %s in server host key, got:\n%s", algo, outStr)
		}
		t.Logf("Algorithm %s negotiated successfully!", algo)
	}
}

func TestSFTPServerRootPathListingAndSandbox(t *testing.T) {
	tempDir, err := os.MkdirTemp("", "sftp_root_test_*")
	if err != nil {
		t.Fatalf("failed to create temp dir: %v", err)
	}
	defer os.RemoveAll(tempDir)

	// Create root file and subfolder with file
	rootFile := filepath.Join(tempDir, "root_file.txt")
	if err := os.WriteFile(rootFile, []byte("root file content"), 0644); err != nil {
		t.Fatalf("failed to write root_file.txt: %v", err)
	}
	subDirPath := filepath.Join(tempDir, "sub_dir")
	if err := os.Mkdir(subDirPath, 0755); err != nil {
		t.Fatalf("failed to create sub_dir: %v", err)
	}
	subFile := filepath.Join(subDirPath, "sub_file.txt")
	if err := os.WriteFile(subFile, []byte("sub file content"), 0644); err != nil {
		t.Fatalf("failed to write sub_file.txt: %v", err)
	}

	port := getFreePort(t)
	server := sharebridge.NewSftpServer()
	err = server.Start(tempDir, port, "user", "pass", false)
	if err != nil {
		t.Fatalf("failed to start SFTP server: %v", err)
	}
	defer func() { _ = server.Stop() }()

	time.Sleep(100 * time.Millisecond)

	client := sharebridge.NewClient()
	if err := client.ConnectWithProtocol("sftp", "127.0.0.1", port, "", 5); err != nil {
		t.Fatalf("connect failed: %v", err)
	}
	if err := client.Login("user", "pass"); err != nil {
		t.Fatalf("login failed: %v", err)
	}
	defer func() { _ = client.Disconnect() }()

	// 1. Explicitly list "/" (what Kodi and Dolphin request)
	listRoot, err := client.ListFilesJSON("/")
	if err != nil {
		t.Fatalf("failed to list root '/': %v", err)
	}
	if !bytes.Contains([]byte(listRoot), []byte("root_file.txt")) {
		t.Fatalf("expected 'root_file.txt' in root listing, got: %s", listRoot)
	}
	if !bytes.Contains([]byte(listRoot), []byte("sub_dir")) {
		t.Fatalf("expected 'sub_dir' in root listing, got: %s", listRoot)
	}

	// 2. List subfolder "/sub_dir"
	listSub, err := client.ListFilesJSON("/sub_dir")
	if err != nil {
		t.Fatalf("failed to list subfolder '/sub_dir': %v", err)
	}
	if !bytes.Contains([]byte(listSub), []byte("sub_file.txt")) {
		t.Fatalf("expected 'sub_file.txt' in '/sub_dir' listing, got: %s", listSub)
	}

	// 3. Verify Sandbox: traversal attempts cannot escape the root directory
	listEscape, err := client.ListFilesJSON("/../../../../etc")
	if err == nil && bytes.Contains([]byte(listEscape), []byte("passwd")) {
		t.Fatalf("CRITICAL: Path traversal escaped sandbox! Host /etc leaked: %s", listEscape)
	}
	t.Logf("Sandbox verified: traversal attempt safely handled")
}

func TestLibsshCurlSFTP(t *testing.T) {
	if _, err := exec.LookPath("curl"); err != nil {
		t.Skip("curl not found, skipping curl SFTP integration test")
	}
	tempDir, err := os.MkdirTemp("", "sftp_curl_test_*")
	if err != nil {
		t.Fatalf("failed to create temp dir: %v", err)
	}
	defer os.RemoveAll(tempDir)

	rootFile := filepath.Join(tempDir, "hello_curl.txt")
	if err := os.WriteFile(rootFile, []byte("curl libssh test data"), 0644); err != nil {
		t.Fatalf("failed to write hello_curl.txt: %v", err)
	}

	port := getFreePort(t)
	server := sharebridge.NewSftpServer()
	listener := &mockSftpListener{}
	server.SetEventListener(listener)

	err = server.Start(tempDir, port, "testuser", "testpass123", false)
	if err != nil {
		t.Fatalf("failed to start SFTP server: %v", err)
	}
	defer func() { _ = server.Stop() }()

	time.Sleep(100 * time.Millisecond)

	// Test curl (libssh) fetching directory listing
	cmd := exec.Command("curl", "-v", "-k", "-u", "testuser:testpass123", fmt.Sprintf("sftp://127.0.0.1:%d/", port))
	out, err := cmd.CombinedOutput()
	t.Logf("curl output:\n%s", string(out))
	listener.mu.Lock()
	logsCopy := append([]string(nil), listener.logs...)
	listener.mu.Unlock()
	for _, l := range logsCopy {
		t.Logf("server log: %s", l)
	}
	if err != nil {
		t.Fatalf("curl sftp failed: %v", err)
	}
	if !bytes.Contains(out, []byte("hello_curl.txt")) {
		t.Fatalf("expected 'hello_curl.txt' in curl output")
	}
}

func TestKodiLibsshDirectFlow(t *testing.T) {
	if _, err := exec.LookPath("python3"); err != nil {
		t.Skip("python3 not found, skipping Kodi libssh integration test")
	}
	if err := exec.Command("python3", "-c", `import ctypes; ctypes.CDLL("libssh.so.4")`).Run(); err != nil {
		t.Skipf("libssh.so.4 not available (%v), skipping Kodi libssh integration test", err)
	}
	tempDir, err := os.MkdirTemp("", "sftp_kodi_test_*")
	if err != nil {
		t.Fatalf("failed to create temp dir: %v", err)
	}
	defer os.RemoveAll(tempDir)

	port := getFreePort(t)
	server := sharebridge.NewSftpServer()
	listener := &mockSftpListener{}
	server.SetEventListener(listener)

	err = server.Start(tempDir, port, "kodiuser", "kodipass", false)
	if err != nil {
		t.Fatalf("failed to start: %v", err)
	}
	defer server.Stop()

	time.Sleep(100 * time.Millisecond)

	pyScript := fmt.Sprintf(`
import ctypes, sys

lib = ctypes.CDLL("libssh.so.4")
lib.ssh_new.restype = ctypes.c_void_p
lib.ssh_options_set.argtypes = [ctypes.c_void_p, ctypes.c_int, ctypes.c_void_p]
lib.ssh_options_set.restype = ctypes.c_int
lib.ssh_connect.argtypes = [ctypes.c_void_p]
lib.ssh_connect.restype = ctypes.c_int
lib.ssh_is_server_known.argtypes = [ctypes.c_void_p]
lib.ssh_is_server_known.restype = ctypes.c_int
lib.ssh_write_knownhost.argtypes = [ctypes.c_void_p]
lib.ssh_write_knownhost.restype = ctypes.c_int
lib.ssh_userauth_none.argtypes = [ctypes.c_void_p, ctypes.c_char_p]
lib.ssh_userauth_none.restype = ctypes.c_int
lib.ssh_userauth_list.argtypes = [ctypes.c_void_p, ctypes.c_char_p]
lib.ssh_userauth_list.restype = ctypes.c_int
lib.ssh_userauth_password.argtypes = [ctypes.c_void_p, ctypes.c_char_p, ctypes.c_char_p]
lib.ssh_userauth_password.restype = ctypes.c_int
lib.ssh_get_error.argtypes = [ctypes.c_void_p]
lib.ssh_get_error.restype = ctypes.c_char_p
lib.ssh_disconnect.argtypes = [ctypes.c_void_p]
lib.ssh_free.argtypes = [ctypes.c_void_p]

SSH_OPTIONS_HOST = 0
SSH_OPTIONS_PORT = 1
SSH_OPTIONS_USER = 4
SSH_OPTIONS_LOG_VERBOSITY = 13

session = lib.ssh_new()
lib.ssh_options_set(session, SSH_OPTIONS_HOST, ctypes.cast(ctypes.c_char_p(b"127.0.0.1"), ctypes.c_void_p))
p = ctypes.c_uint(%d)
lib.ssh_options_set(session, SSH_OPTIONS_PORT, ctypes.cast(ctypes.byref(p), ctypes.c_void_p))
lib.ssh_options_set(session, SSH_OPTIONS_USER, ctypes.cast(ctypes.c_char_p(b"kodiuser"), ctypes.c_void_p))
v = ctypes.c_int(3)
lib.ssh_options_set(session, SSH_OPTIONS_LOG_VERBOSITY, ctypes.cast(ctypes.byref(v), ctypes.c_void_p))

# 1. ssh_connect
rc = lib.ssh_connect(session)
if rc != 0:
    err = lib.ssh_get_error(session)
    print("FAILED ssh_connect:", err.decode() if err else "")
    sys.exit(1)
print("ssh_connect SUCCESS")

# 2. VerifyKnownHost
known = lib.ssh_is_server_known(session)
print("ssh_is_server_known:", known)
# If not known (SSH_SERVER_NOT_KNOWN = 1 or SSH_SERVER_FILE_NOT_FOUND = 4):
if known in (1, 4):
    lib.ssh_write_knownhost(session)

# 3. ssh_userauth_none
no_auth = lib.ssh_userauth_none(session, None)
print("ssh_userauth_none:", no_auth)

# 4. ssh_userauth_list
methods = lib.ssh_userauth_list(session, None)
print("ssh_userauth_list:", methods)

# 5. ssh_userauth_password (SSH_AUTH_METHOD_PASSWORD = 1)
pw_auth = lib.ssh_userauth_password(session, b"kodiuser", b"kodipass")
print("ssh_userauth_password:", pw_auth)
if pw_auth != 0: # SSH_AUTH_SUCCESS is 0
    err = lib.ssh_get_error(session)
    print("FAILED ssh_userauth_password:", err.decode() if err else "")
    sys.exit(2)
print("AUTHENTICATION SUCCESSFUL")
lib.ssh_disconnect(session)
lib.ssh_free(session)
`, port)

	cmd := exec.Command("python3", "-c", pyScript)
	out, err := cmd.CombinedOutput()
	t.Logf("Python libssh Kodi output:\n%s", string(out))
	listener.mu.Lock()
	logsCopy := append([]string(nil), listener.logs...)
	listener.mu.Unlock()
	for _, l := range logsCopy {
		t.Logf("server log: %s", l)
	}
	if err != nil {
		t.Fatalf("Kodi libssh flow failed: %v\nOutput: %s", err, string(out))
	}
}
