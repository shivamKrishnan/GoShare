package sharebridge_test

import (
	"crypto/tls"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"goshare/sharebridge"

	"github.com/jlaffaye/ftp"
)

type mockListener struct {
	mu        sync.Mutex
	started   bool
	connected bool
	events    []string
}

func (m *mockListener) OnStatusChanged(running bool, message string) {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.started = running
}
func (m *mockListener) OnClientConnected(remoteAddr string) {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.connected = true
}
func (m *mockListener) OnClientDisconnected(remoteAddr string) {}
func (m *mockListener) OnTransferEvent(event string) {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.events = append(m.events, event)
}
func (m *mockListener) OnLogError(errMessage string) {}

func waitForNoClients() {
	deadline := time.Now().Add(1 * time.Second)
	for time.Now().Before(deadline) {
		if sharebridge.GetActiveClientsCount() == 0 {
			return
		}
		time.Sleep(10 * time.Millisecond)
	}
}

func TestFTPBridgeLifecycle(t *testing.T) {
	tempDir, err := os.MkdirTemp("", "ftp_test_root_*")
	if err != nil {
		t.Fatalf("failed to create temp dir: %v", err)
	}
	defer os.RemoveAll(tempDir)

	listener := &mockListener{}
	port := 2821
	user := "android"
	pass := "secret123"

	// 1. Test port validation <= 1024
	if err := sharebridge.StartServer(tempDir, 21, user, pass, false, listener); err == nil {
		t.Fatal("expected error starting server on privileged port 21, got nil")
	}

	// 2. Start server on port 2821
	if err := sharebridge.StartServer(tempDir, port, user, pass, false, listener); err != nil {
		t.Fatalf("failed to start server: %v", err)
	}
	defer sharebridge.StopServer()

	if !sharebridge.IsServerRunning() {
		t.Fatal("expected server to be running")
	}

	time.Sleep(250 * time.Millisecond)

	// 3. Test wrong credentials on separate client connection
	badClient := sharebridge.NewClient()
	if err := badClient.Connect("127.0.0.1", port, 5); err != nil {
		t.Fatalf("failed to connect badClient: %v", err)
	}
	if err := badClient.Login("wrong", "credentials"); err == nil {
		t.Fatal("expected login to fail with invalid credentials")
	}
	_ = badClient.Disconnect()
	waitForNoClients()

	// 4. Connect valid client
	client := sharebridge.NewClient()
	if err := client.Connect("127.0.0.1", port, 5); err != nil {
		t.Fatalf("failed to connect client: %v", err)
	}
	defer func() {
		_ = client.Disconnect()
		waitForNoClients()
	}()

	// 5. Login with correct credentials
	if err := client.Login(user, pass); err != nil {
		t.Fatalf("failed to login: %v", err)
	}

	// 6. Test file upload
	localUploadDir, err := os.MkdirTemp("", "ftp_test_local_*")
	if err != nil {
		t.Fatalf("failed to create local temp dir: %v", err)
	}
	defer os.RemoveAll(localUploadDir)

	testContent := "Hello from Android Go FTP Bridge!"
	localFilePath := filepath.Join(localUploadDir, "hello.txt")
	if err := os.WriteFile(localFilePath, []byte(testContent), 0644); err != nil {
		t.Fatalf("failed to write local test file: %v", err)
	}

	if err := client.UploadFile(localFilePath, "remote_hello.txt"); err != nil {
		t.Fatalf("failed to upload file: %v", err)
	}

	// 7. Test directory listing
	listJSON, err := client.ListFilesJSON("")
	if err != nil {
		t.Fatalf("failed to list files: %v", err)
	}

	var entries []sharebridge.FileEntry
	if err := json.Unmarshal([]byte(listJSON), &entries); err != nil {
		t.Fatalf("failed to parse JSON file list: %v (raw: %s)", err, listJSON)
	}

	foundFile := false
	for _, e := range entries {
		if e.Name == "remote_hello.txt" && e.Type == "file" && e.Size == int64(len(testContent)) {
			foundFile = true
			break
		}
	}
	if !foundFile {
		t.Fatalf("uploaded file not found in file list: %s", listJSON)
	}

	// 8. Test file download
	downloadDest := filepath.Join(localUploadDir, "downloaded.txt")
	if err := client.DownloadFile("remote_hello.txt", downloadDest); err != nil {
		t.Fatalf("failed to download file: %v", err)
	}

	downloadedBytes, err := os.ReadFile(downloadDest)
	if err != nil {
		t.Fatalf("failed to read downloaded file: %v", err)
	}
	if string(downloadedBytes) != testContent {
		t.Fatalf("downloaded content mismatch: expected %q, got %q", testContent, string(downloadedBytes))
	}

	// 9. Test directory creation & navigation
	if err := client.MakeDir("test_folder"); err != nil {
		t.Fatalf("failed to make directory: %v", err)
	}
	if err := client.ChangeDir("test_folder"); err != nil {
		t.Fatalf("failed to change directory: %v", err)
	}
	currDir, err := client.GetCurrentDir()
	if err != nil {
		t.Fatalf("failed to get current dir: %v", err)
	}
	if currDir != "/test_folder" && currDir != "test_folder" {
		t.Logf("current dir is %q", currDir)
	}

	if err := client.ChangeDirToParent(); err != nil {
		t.Fatalf("failed to change to parent: %v", err)
	}

	// 10. Test deletion
	if err := client.DeleteFile("remote_hello.txt"); err != nil {
		t.Fatalf("failed to delete file: %v", err)
	}
	if err := client.DeleteDir("test_folder"); err != nil {
		t.Fatalf("failed to delete dir: %v", err)
	}

	// 11. Disconnect and stop
	if err := client.Disconnect(); err != nil {
		t.Fatalf("failed to disconnect: %v", err)
	}
	waitForNoClients()
	if err := sharebridge.StopServer(); err != nil {
		t.Fatalf("failed to stop server: %v", err)
	}

	if sharebridge.IsServerRunning() {
		t.Fatal("server should not be running after stop")
	}
}

func TestFTPBridgeReadOnly(t *testing.T) {
	tempDir, err := os.MkdirTemp("", "ftp_ro_root_*")
	if err != nil {
		t.Fatalf("failed to create temp dir: %v", err)
	}
	defer os.RemoveAll(tempDir)

	port := 2822
	// Start server in ReadOnly mode
	if err := sharebridge.StartServer(tempDir, port, "", "", true, nil); err != nil {
		t.Fatalf("failed to start RO server: %v", err)
	}
	defer sharebridge.StopServer()

	time.Sleep(250 * time.Millisecond)

	roClient := sharebridge.NewClient()
	if err := roClient.Connect("127.0.0.1", port, 5); err != nil {
		t.Fatalf("failed to connect: %v", err)
	}
	defer func() {
		_ = roClient.Disconnect()
		waitForNoClients()
	}()

	// Anonymous login
	if err := roClient.Login("anonymous", "guest"); err != nil {
		t.Fatalf("failed anonymous login: %v", err)
	}

	// Attempt write in ReadOnly mode - should fail
	if err := roClient.MakeDir("forbidden_dir"); err == nil {
		t.Fatal("expected MakeDir to fail in read-only mode, but succeeded")
	}
}

func TestFTPBridgeAdvanced(t *testing.T) {
	tempDir, err := os.MkdirTemp("", "ftp_adv_root_*")
	if err != nil {
		t.Fatalf("failed to create temp dir: %v", err)
	}
	defer os.RemoveAll(tempDir)

	listener := &mockListener{}
	port := 2823
	// Start server with anonymousAllowed=true, 256KB buffer, custom timeouts, passive port range, deflateCompression=true
	err = sharebridge.StartServerAdvanced(
		tempDir,
		port,
		"admin",
		"pass123",
		false,
		true,    // anonymousAllowed
		true,    // enableFTPS
		256,     // 256 KB buffer
		60,      // 60s idle timeout
		15,      // 15s connection timeout
		port+1,  // 2824 pasv start
		port+10, // 2833 pasv end
		true,    // disableMLSD
		true,    // deflateCompression
		listener,
	)
	if err != nil {
		t.Fatalf("failed to start advanced server: %v", err)
	}
	defer sharebridge.StopServer()

	time.Sleep(250 * time.Millisecond)

	// Test anonymous access when anonymousAllowed=true
	anonClient := sharebridge.NewClient()
	if err := anonClient.Connect("127.0.0.1", port, 5); err != nil {
		t.Fatalf("failed to connect anonClient: %v", err)
	}
	if err := anonClient.Login("anonymous", ""); err != nil {
		t.Fatalf("expected anonymous login to succeed when allowed: %v", err)
	}
	_ = anonClient.Disconnect()
	waitForNoClients()

	client := sharebridge.NewClient()
	if err := client.Connect("127.0.0.1", port, 5); err != nil {
		t.Fatalf("failed to connect client: %v", err)
	}
	defer func() {
		_ = client.Disconnect()
		waitForNoClients()
	}()

	if err := client.Login("admin", "pass123"); err != nil {
		t.Fatalf("failed to login: %v", err)
	}

	// Verify connected clients tracking
	clientsJSON := sharebridge.GetConnectedClientsJSON()
	var clients []sharebridge.ConnectedClientInfo
	if err := json.Unmarshal([]byte(clientsJSON), &clients); err != nil {
		t.Fatalf("failed to parse connected clients JSON %q: %v", clientsJSON, err)
	}
	if len(clients) != 1 {
		t.Fatalf("expected 1 connected client, got %d (raw: %s)", len(clients), clientsJSON)
	}
	if clients[0].IP != "127.0.0.1" {
		t.Fatalf("expected client IP 127.0.0.1, got %q", clients[0].IP)
	}
	if clients[0].User != "admin" {
		t.Fatalf("expected client user admin, got %q", clients[0].User)
	}

	// Upload a 512KB payload to verify multi-chunk buffered transfer
	uploadData := strings.Repeat("0123456789ABCDEF", 32*1024) // 512 KB
	localFile := filepath.Join(tempDir, "source_512k.dat")
	if err := os.WriteFile(localFile, []byte(uploadData), 0644); err != nil {
		t.Fatalf("failed to write local file: %v", err)
	}

	if err := client.UploadFile(localFile, "uploaded_512k.dat"); err != nil {
		t.Fatalf("failed to upload: %v", err)
	}

	downloadDest := filepath.Join(tempDir, "dest_512k.dat")
	if err := client.DownloadFile("uploaded_512k.dat", downloadDest); err != nil {
		t.Fatalf("failed to download: %v", err)
	}

	readBytes, err := os.ReadFile(downloadDest)
	if err != nil {
		t.Fatalf("failed to read dest: %v", err)
	}
	if len(readBytes) != len(uploadData) {
		t.Fatalf("byte count mismatch: expected %d, got %d", len(uploadData), len(readBytes))
	}
}

func TestFTPSExplicitTLS(t *testing.T) {
	tempDir, err := os.MkdirTemp("", "ftps_test_root_*")
	if err != nil {
		t.Fatalf("failed to create temp dir: %v", err)
	}
	defer os.RemoveAll(tempDir)

	listener := &mockListener{}
	port := 2825
	user := "admin"
	pass := "ftpspass"

	err = sharebridge.StartServerAdvanced(
		tempDir,
		port,
		user,
		pass,
		false,
		false, // anonymousAllowed
		true,  // enableFTPS
		128,
		60,
		15,
		port+1,
		port+10,
		false,
		false,
		listener,
	)
	if err != nil {
		t.Fatalf("failed to start FTPS server: %v", err)
	}
	defer sharebridge.StopServer()

	time.Sleep(250 * time.Millisecond)

	// Connect with Explicit TLS (same as FileZilla does)
	tlsConfig := &tls.Config{
		InsecureSkipVerify: true,
	}

	c, err := ftp.Dial(
		fmt.Sprintf("127.0.0.1:%d", port),
		ftp.DialWithTimeout(5*time.Second),
		ftp.DialWithExplicitTLS(tlsConfig),
	)
	if err != nil {
		t.Fatalf("failed to dial FTPS with explicit TLS: %v", err)
	}
	defer func() {
		_ = c.Quit()
		waitForNoClients()
	}()

	if err := c.Login(user, pass); err != nil {
		t.Fatalf("failed to login over FTPS: %v", err)
	}

	// Write a file over encrypted FTPS
	fileContent := "Secure FTPS data transfer test"
	if err := c.Stor("secret.txt", strings.NewReader(fileContent)); err != nil {
		t.Fatalf("failed to store file over FTPS: %v", err)
	}

	// Verify file exists in directory
	entries, err := c.List("")
	if err != nil {
		t.Fatalf("failed to list directory over FTPS: %v", err)
	}
	found := false
	for _, e := range entries {
		if e.Name == "secret.txt" {
			found = true
			break
		}
	}
	if !found {
		t.Fatalf("stored file not found in FTPS directory list")
	}
}

func TestPlainFTPFallbackWhenTLSDisabled(t *testing.T) {
	tempDir, err := os.MkdirTemp("", "ftp_plain_test_*")
	if err != nil {
		t.Fatalf("failed to create temp dir: %v", err)
	}
	defer os.RemoveAll(tempDir)

	listener := &mockListener{}
	port := 2826
	user := "admin"
	pass := "plainpass"

	// Start with enableFTPS = false
	err = sharebridge.StartServerAdvanced(
		tempDir,
		port,
		user,
		pass,
		false,
		false, // anonymousAllowed
		false, // enableFTPS = false
		128,
		60,
		15,
		port+1,
		port+10,
		true,
		false,
		listener,
	)
	if err != nil {
		t.Fatalf("failed to start plain server: %v", err)
	}
	defer sharebridge.StopServer()

	time.Sleep(250 * time.Millisecond)

	// When a client attempts DialWithExplicitTLS on a plain server,
	// AUTH TLS must be rejected with an error and NOT cause a server panic or abort.
	tlsConfig := &tls.Config{InsecureSkipVerify: true}
	_, err = ftp.Dial(
		fmt.Sprintf("127.0.0.1:%d", port),
		ftp.DialWithTimeout(2*time.Second),
		ftp.DialWithExplicitTLS(tlsConfig),
	)
	if err == nil {
		t.Fatal("expected DialWithExplicitTLS to fail when TLS is disabled on server")
	}
	waitForNoClients()

	// The server must still be running and accept standard plain connections!
	if !sharebridge.IsServerRunning() {
		t.Fatal("server should not have crashed when AUTH TLS was rejected")
	}

	plainClient := sharebridge.NewClient()
	if err := plainClient.Connect("127.0.0.1", port, 5); err != nil {
		t.Fatalf("plain client failed to connect after rejected TLS attempt: %v", err)
	}
	defer func() {
		_ = plainClient.Disconnect()
		waitForNoClients()
	}()

	if err := plainClient.Login(user, pass); err != nil {
		t.Fatalf("plain client login failed: %v", err)
	}
}

func TestDisconnectClientAndServerStop(t *testing.T) {
	tempDir, err := os.MkdirTemp("", "ftp_disconnect_test_*")
	if err != nil {
		t.Fatalf("failed to create temp dir: %v", err)
	}
	defer os.RemoveAll(tempDir)

	listener := &mockListener{}
	port := 2827
	user := "admin"
	pass := "pass"

	err = sharebridge.StartServer(tempDir, port, user, pass, false, listener)
	if err != nil {
		t.Fatalf("failed to start server: %v", err)
	}
	defer sharebridge.StopServer()

	time.Sleep(250 * time.Millisecond)

	// Connect two clients
	c1 := sharebridge.NewClient()
	if err := c1.Connect("127.0.0.1", port, 5); err != nil {
		t.Fatalf("failed to connect c1: %v", err)
	}
	defer c1.Disconnect()
	if err := c1.Login(user, pass); err != nil {
		t.Fatalf("failed c1 login: %v", err)
	}

	c2 := sharebridge.NewClient()
	if err := c2.Connect("127.0.0.1", port, 5); err != nil {
		t.Fatalf("failed to connect c2: %v", err)
	}
	defer c2.Disconnect()
	if err := c2.Login(user, pass); err != nil {
		t.Fatalf("failed c2 login: %v", err)
	}

	time.Sleep(50 * time.Millisecond)

	clientsJSON := sharebridge.GetConnectedClientsJSON()
	var clients []sharebridge.ConnectedClientInfo
	if err := json.Unmarshal([]byte(clientsJSON), &clients); err != nil {
		t.Fatalf("failed to unmarshal clients: %v", err)
	}
	if len(clients) != 2 {
		t.Fatalf("expected 2 clients, got %d", len(clients))
	}

	// Disconnect client 1 (clients are sorted by ID ascending, so clients[0] is c1)
	c1ID := int64(clients[0].ID)
	ok := sharebridge.DisconnectClient(c1ID)
	if !ok {
		t.Fatalf("expected DisconnectClient to return true for id %d", c1ID)
	}

	time.Sleep(250 * time.Millisecond)

	// Verify c1 is disconnected
	if c1.IsConnected() {
		// Try a command to confirm
		_, err := c1.GetCurrentDir()
		if err == nil {
			t.Fatal("expected c1 to be disconnected and fail commands")
		}
	}

	// Verify StopServer also severs c2 immediately
	if err := sharebridge.StopServer(); err != nil {
		t.Fatalf("failed to stop server: %v", err)
	}

	time.Sleep(250 * time.Millisecond)
	if c2.IsConnected() {
		_, err := c2.GetCurrentDir()
		if err == nil {
			t.Fatal("expected c2 to be disconnected after server stop")
		}
	}
}
