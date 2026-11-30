package smbbridge

import (
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestSMBClient(t *testing.T) {
	smbclientPath, err := exec.LookPath("smbclient")
	if err != nil {
		t.Skip("smbclient not found, skipping integration test")
	}

	tempDir, err := os.MkdirTemp("", "smb_integration_*")
	if err != nil {
		t.Fatalf("Failed to create temp dir: %v", err)
	}
	defer os.RemoveAll(tempDir)

	testFileName := "hello.txt"
	testFileContent := "Hello from SMB integration test!\n"
	if err := os.WriteFile(filepath.Join(tempDir, testFileName), []byte(testFileContent), 0644); err != nil {
		t.Fatalf("Failed to write test file: %v", err)
	}

	const testPort = 4456
	const username = "smbuser"
	const password = "SecretPassword123"

	if err := StartServer(testPort, tempDir, username, password); err != nil {
		t.Fatalf("StartServer failed: %v", err)
	}
	defer StopServer()

	time.Sleep(50 * time.Millisecond)

	// 1. Test listing shares with smbclient
	cmdList := exec.Command(smbclientPath, "-L", "127.0.0.1", "-p", "4456", "-U", username+"%"+password, "-m", "SMB3")
	outputList, err := cmdList.CombinedOutput()
	if err != nil {
		t.Logf("smbclient -L output: %s", string(outputList))
	} else {
		t.Logf("smbclient -L success: %s", string(outputList))
	}

	// 2. Test reading files with 'ls' and 'get'
	cmdShare := exec.Command(smbclientPath, "//127.0.0.1/share", "-p", "4456", "-U", username+"%"+password, "-m", "SMB3", "-c", "ls; get hello.txt -")
	outputShare, err := cmdShare.CombinedOutput()
	outStr := string(outputShare)
	t.Logf("smbclient //127.0.0.1/share read output:\n%s", outStr)

	if err != nil {
		t.Fatalf("smbclient command failed: %v\nOutput: %s", err, outStr)
	}

	if !strings.Contains(outStr, testFileName) {
		t.Errorf("Expected output to contain %q, but got:\n%s", testFileName, outStr)
	}

	if !strings.Contains(outStr, "Hello from SMB integration test!") {
		t.Errorf("Expected output to contain file content, but got:\n%s", outStr)
	}

	// 3. Test writing a new directory with 'mkdir'
	cmdMkdir := exec.Command(smbclientPath, "//127.0.0.1/share", "-p", "4456", "-U", username+"%"+password, "-m", "SMB3", "-c", "mkdir new_folder; ls")
	outputMkdir, err := cmdMkdir.CombinedOutput()
	if err != nil {
		t.Fatalf("smbclient mkdir failed: %v\nOutput: %s", err, string(outputMkdir))
	}
	t.Logf("smbclient mkdir output:\n%s", string(outputMkdir))

	// Verify that the new directory was created on disk
	createdDir := filepath.Join(tempDir, "new_folder")
	stat, err := os.Stat(createdDir)
	if err != nil || !stat.IsDir() {
		t.Fatalf("Directory new_folder was not created on the underlying filesystem: %v", err)
	}
}
