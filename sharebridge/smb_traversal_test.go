package sharebridge_test

import (
	"encoding/json"
	"os"
	"path/filepath"
	"testing"

	"goshare/sharebridge"
	"goshare/sharebridge/smbbridge"
)

func TestClientSMBSubfolderSameNameAsShareTraversal(t *testing.T) {
	tempDir := t.TempDir()
	// Subfolder named literally "share" inside root shared dir
	nested := filepath.Join(tempDir, "share", "deep")
	if err := os.MkdirAll(nested, 0755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(nested, "note.txt"), []byte("nested-smb-ok"), 0644); err != nil {
		t.Fatal(err)
	}

	srv := smbbridge.NewServer()
	srv.SetDiscoveryEnabled(false)
	srv.SetShareName("share")
	if err := srv.Start(tempDir, "GOSHARE-SMB", 0, "admin", "pass123", false); err != nil {
		t.Fatalf("SMB server start failed: %v", err)
	}
	defer srv.Stop()

	port := srv.GetPort()

	for _, initialShare := range []string{"share", ""} {
		modeName := "direct-share"
		if initialShare == "" {
			modeName = "root-share-browser"
		}
		t.Run(modeName, func(t *testing.T) {
			c := sharebridge.NewClient()
			if err := c.ConnectWithProtocol(sharebridge.ProtocolSMB, "127.0.0.1", port, initialShare, 5); err != nil {
				t.Fatalf("ConnectWithProtocol failed: %v", err)
			}
			defer c.Disconnect()

			if err := c.Login("admin", "pass123"); err != nil {
				t.Fatalf("Login failed: %v", err)
			}

			if initialShare == "" {
				// Step into share "share" from root
				if err := c.ChangeDir("share"); err != nil {
					t.Fatalf("ChangeDir into share failed: %v", err)
				}
			}

			// Now step into subfolder literally named "share"
			if err := c.ChangeDir("share"); err != nil {
				t.Fatalf("ChangeDir into subfolder 'share' failed: %v", err)
			}

			cur, err := c.GetCurrentDir()
			if err != nil {
				t.Fatalf("GetCurrentDir failed: %v", err)
			}
			wantCur := "/share"
			if initialShare == "" {
				wantCur = "/share/share"
			}
			if cur != wantCur {
				t.Fatalf("expected current dir %q, got %q", wantCur, cur)
			}

			// List current directory -> MUST contain "deep", NOT loop back to root
			jsonStr, err := c.ListFilesJSON("")
			if err != nil {
				t.Fatalf("ListFilesJSON failed: %v", err)
			}
			var entries []sharebridge.FileEntry
			if err := json.Unmarshal([]byte(jsonStr), &entries); err != nil {
				t.Fatalf("unmarshal failed: %v", err)
			}
			if len(entries) != 1 || entries[0].Name != "deep" || entries[0].Type != "dir" {
				t.Fatalf("expected only subfolder 'deep', got %+v", entries)
			}

			// Enter "deep" and verify "note.txt"
			if err := c.ChangeDir("deep"); err != nil {
				t.Fatalf("ChangeDir into 'deep' failed: %v", err)
			}
			jsonStr2, err := c.ListFilesJSON("")
			if err != nil {
				t.Fatalf("ListFilesJSON in deep failed: %v", err)
			}
			var deepEntries []sharebridge.FileEntry
			if err := json.Unmarshal([]byte(jsonStr2), &deepEntries); err != nil {
				t.Fatalf("unmarshal failed: %v", err)
			}
			if len(deepEntries) != 1 || deepEntries[0].Name != "note.txt" {
				t.Fatalf("expected 'note.txt' in deep, got %+v", deepEntries)
			}

			// Navigate back up twice
			if err := c.ChangeDirToParent(); err != nil {
				t.Fatalf("ChangeDirToParent 1 failed: %v", err)
			}
			if err := c.ChangeDirToParent(); err != nil {
				t.Fatalf("ChangeDirToParent 2 failed: %v", err)
			}
			rootCur, _ := c.GetCurrentDir()
			wantBack := "/"
			if initialShare == "" {
				wantBack = "/share"
			}
			if rootCur != wantBack {
				t.Fatalf("expected %q after 2x parent, got %q", wantBack, rootCur)
			}
		})
	}
}
