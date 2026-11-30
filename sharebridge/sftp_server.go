package sharebridge

import (
	"context"
	"crypto/ecdsa"
	"crypto/ed25519"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/rsa"
	"crypto/x509"
	"encoding/binary"
	"encoding/pem"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"path"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"github.com/pkg/sftp"
	"golang.org/x/crypto/ssh"
)

// SftpEventListener provides callbacks for SFTP server lifecycle and transfer events.
// Exported for Gomobile binding into Android Kotlin.
type SftpEventListener interface {
	OnSftpLog(message string)
}

// SftpServer manages an embedded SSH File Transfer Protocol (SFTP) server.
// Pure Go implementation with zero external C dependencies, fully compatible with Gomobile.
type SftpServer struct {
	mu           sync.Mutex
	listener     net.Listener
	isRunning    bool
	listenPort   int
	rootDir      string
	username     string
	password     string
	readOnly     bool
	keysDir      string
	hostKeys     []ssh.Signer
	listenerMu   sync.RWMutex
	eventHandler SftpEventListener
	clientCount  int64
	cancelCtx    context.Context
	cancelFunc   context.CancelFunc
}

var (
	defaultSftpServerLock sync.Mutex
	defaultSftpServer     = NewSftpServer()

	globalHostKeysMu sync.Mutex
	globalHostKeys   []ssh.Signer
	globalKeysDir    string
)

// NewSftpServer creates a new instance of SftpServer.
func NewSftpServer() *SftpServer {
	return &SftpServer{}
}

// SetEventListener registers a listener for real-time SFTP server events.
func (s *SftpServer) SetEventListener(l SftpEventListener) {
	s.listenerMu.Lock()
	defer s.listenerMu.Unlock()
	s.eventHandler = l
}

func (s *SftpServer) logEvent(msg string) {
	s.listenerMu.RLock()
	l := s.eventHandler
	s.listenerMu.RUnlock()
	if l != nil {
		l.OnSftpLog(msg)
	}
}

// SetKeysDirectory sets the directory for persistent host keys.
func (s *SftpServer) SetKeysDirectory(dir string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.keysDir = strings.TrimSpace(dir)
}

// Start boots the SFTP server on the given port.
// Android requires non-root ports (e.g. 2222) unless running with root privileges.
func (s *SftpServer) Start(rootDir string, port int, username, password string, readOnly bool) error {
	return s.StartWithKeysDir(rootDir, port, username, password, readOnly, "")
}

// StartWithKeysDir boots the SFTP server with a dedicated directory for persistent host keys.
func (s *SftpServer) StartWithKeysDir(rootDir string, port int, username, password string, readOnly bool, keysDir string) error {
	s.mu.Lock()
	defer s.mu.Unlock()

	if s.isRunning {
		return errors.New("SFTP server is already running")
	}

	cleanRoot := filepath.Clean(strings.TrimSpace(rootDir))
	if cleanRoot == "" {
		return errors.New("root directory path cannot be empty")
	}
	fi, err := os.Stat(cleanRoot)
	if err != nil {
		return fmt.Errorf("cannot access shared directory %q: %w", cleanRoot, err)
	}
	if !fi.IsDir() {
		return fmt.Errorf("root path %q is not a directory", cleanRoot)
	}

	if port <= 0 {
		port = 2222
	}

	effectiveKeysDir := strings.TrimSpace(keysDir)
	if effectiveKeysDir == "" {
		effectiveKeysDir = s.keysDir
	}
	if effectiveKeysDir == "" {
		globalHostKeysMu.Lock()
		effectiveKeysDir = globalKeysDir
		globalHostKeysMu.Unlock()
	}
	if effectiveKeysDir == "" {
		effectiveKeysDir = filepath.Join(os.TempDir(), "goshare_sftp_keys")
	}

	// Generate or load persistent host keys (RSA, ECDSA, Ed25519)
	signers, err := getOrLoadHostKeys(effectiveKeysDir)
	if err != nil {
		return fmt.Errorf("failed to initialize SSH host keys: %w", err)
	}
	s.hostKeys = signers

	cleanUser := strings.TrimSpace(username)
	cleanPass := strings.TrimSpace(password)
	allowAnon := cleanUser == "" || strings.EqualFold(cleanUser, "anonymous") || cleanPass == ""

	sshConfig := &ssh.ServerConfig{
		// Standard OpenSSH banner prevents libssh/Kodi banner parsing errors
		ServerVersion: "SSH-2.0-OpenSSH_8.9p1",
		Config: ssh.Config{
			Ciphers: []string{
				"aes128-gcm@openssh.com",
				"aes256-gcm@openssh.com",
				"chacha20-poly1305@openssh.com",
				"aes128-ctr",
				"aes192-ctr",
				"aes256-ctr",
				"aes128-cbc",
				"3des-cbc",
			},
			KeyExchanges: []string{
				"mlkem768x25519-sha256",
				"curve25519-sha256",
				"curve25519-sha256@libssh.org",
				"ecdh-sha2-nistp256",
				"ecdh-sha2-nistp384",
				"ecdh-sha2-nistp521",
				"diffie-hellman-group14-sha256",
				"diffie-hellman-group14-sha1",
				"diffie-hellman-group16-sha512",
				"diffie-hellman-group-exchange-sha256",
				"diffie-hellman-group-exchange-sha1",
				"diffie-hellman-group1-sha1",
			},
			MACs: []string{
				"hmac-sha2-256-etm@openssh.com",
				"hmac-sha2-512-etm@openssh.com",
				"hmac-sha2-256",
				"hmac-sha2-512",
				"hmac-sha1",
				"hmac-sha1-96",
			},
		},
		PasswordCallback: func(c ssh.ConnMetadata, pass []byte) (*ssh.Permissions, error) {
			if allowAnon || cleanPass == "" {
				return nil, nil
			}
			if (c.User() == cleanUser || cleanUser == "" || strings.EqualFold(c.User(), "anonymous")) && string(pass) == cleanPass {
				return nil, nil
			}
			s.logEvent(fmt.Sprintf("❌ [SFTP AUTH FAILED] Invalid password for user %q from %s", c.User(), c.RemoteAddr()))
			return nil, fmt.Errorf("invalid password for %s", c.User())
		},
		KeyboardInteractiveCallback: func(c ssh.ConnMetadata, client ssh.KeyboardInteractiveChallenge) (*ssh.Permissions, error) {
			if allowAnon || cleanPass == "" {
				return nil, nil
			}
			ans, err := client(c.User(), "", []string{"Password: "}, []bool{false})
			if err != nil {
				return nil, err
			}
			if len(ans) > 0 && (c.User() == cleanUser || cleanUser == "" || strings.EqualFold(c.User(), "anonymous")) && ans[0] == cleanPass {
				return nil, nil
			}
			s.logEvent(fmt.Sprintf("❌ [SFTP AUTH FAILED] Invalid keyboard-interactive password for user %q from %s", c.User(), c.RemoteAddr()))
			return nil, fmt.Errorf("invalid keyboard-interactive password for %s", c.User())
		},
		NoClientAuth: allowAnon || cleanPass == "",
		NoClientAuthCallback: func(c ssh.ConnMetadata) (*ssh.Permissions, error) {
			if allowAnon || cleanPass == "" {
				return nil, nil
			}
			return nil, errors.New("authentication required")
		},
		AuthLogCallback: func(c ssh.ConnMetadata, method string, err error) {
			if err == nil {
				s.logEvent(fmt.Sprintf("✅ [SFTP AUTH] User %q authenticated (%s) from %s", c.User(), method, c.RemoteAddr()))
			}
		},
	}

	// Add all supported host keys (RSA, ECDSA, Ed25519)
	for _, k := range s.hostKeys {
		sshConfig.AddHostKey(k)
	}

	// Bind TCP listener
	addr := fmt.Sprintf("0.0.0.0:%d", port)
	ln, err := net.Listen("tcp4", addr)
	if err != nil {
		ln, err = net.Listen("tcp", fmt.Sprintf(":%d", port))
		if err != nil {
			return fmt.Errorf("failed to bind SFTP listener on port %d: %w", port, err)
		}
	}

	boundPort := ln.Addr().(*net.TCPAddr).Port
	ctx, cancel := context.WithCancel(context.Background())

	s.listener = ln
	s.listenPort = boundPort
	s.rootDir = cleanRoot
	s.username = cleanUser
	s.password = cleanPass
	s.readOnly = readOnly
	s.isRunning = true
	s.cancelCtx = ctx
	s.cancelFunc = cancel
	atomic.StoreInt64(&s.clientCount, 0)

	modeDesc := "Read-Write"
	if readOnly {
		modeDesc = "Read-Only"
	}
	s.logEvent(fmt.Sprintf("🚀 [SFTP] Server listening on port %d (%s) -> %s", boundPort, modeDesc, cleanRoot))

	go s.serveLoop(ln, sshConfig, cleanRoot, readOnly, ctx)

	return nil
}

func (s *SftpServer) serveLoop(ln net.Listener, config *ssh.ServerConfig, rootDir string, readOnly bool, ctx context.Context) {
	for {
		conn, err := ln.Accept()
		if err != nil {
			select {
			case <-ctx.Done():
				return
			default:
				if !isBenignSFTPNetworkError(err) {
					s.logEvent(fmt.Sprintf("⚠️ [SFTP] Accept error: %v", err))
				}
				return
			}
		}

		remoteAddr := conn.RemoteAddr().String()
		atomic.AddInt64(&s.clientCount, 1)
		s.logEvent(fmt.Sprintf("🔗 [SFTP CONNECT] Client connected from %s", remoteAddr))

		go s.handleConnection(conn, config, rootDir, readOnly, remoteAddr)
	}
}

func (s *SftpServer) handleConnection(conn net.Conn, config *ssh.ServerConfig, rootDir string, readOnly bool, remoteAddr string) {
	defer func() {
		_ = conn.Close()
		atomic.AddInt64(&s.clientCount, -1)
		s.logEvent(fmt.Sprintf("🔌 [SFTP DISCONNECT] Client disconnected from %s", remoteAddr))
	}()

	sConn, chans, reqs, err := ssh.NewServerConn(conn, config)
	if err != nil {
		if !isBenignSFTPNetworkError(err) {
			errStr := err.Error()
			if strings.Contains(errStr, "no auth passed yet") {
				s.logEvent(fmt.Sprintf("[VERBOSE] ℹ️ [SFTP] Client from %s closed connection before authenticating", remoteAddr))
			} else if strings.Contains(errStr, "unable to authenticate") || strings.Contains(errStr, "no supported methods remain") {
				s.logEvent(fmt.Sprintf("⚠️ [SFTP] Authentication failed for %s: client offered no matching credentials", remoteAddr))
			} else {
				s.logEvent(fmt.Sprintf("⚠️ [SFTP] SSH handshake failed from %s: %v", remoteAddr, err))
			}
		}
		return
	}
	defer sConn.Close()

	s.logEvent(fmt.Sprintf("[VERBOSE] 🔐 [SFTP HANDSHAKE] %s (client: %s)", remoteAddr, strings.TrimSpace(string(sConn.ClientVersion()))))

	go ssh.DiscardRequests(reqs)

	for newChannel := range chans {
		if newChannel.ChannelType() != "session" {
			s.logEvent(fmt.Sprintf("[VERBOSE] ⚠️ [SFTP] Rejected channel type %q from %s", newChannel.ChannelType(), remoteAddr))
			_ = newChannel.Reject(ssh.UnknownChannelType, "unknown channel type")
			continue
		}

		channel, requests, err := newChannel.Accept()
		if err != nil {
			continue
		}

		go func(ch ssh.Channel, in <-chan *ssh.Request) {
			defer ch.Close()

			// Concurrently drain and service out-of-band session requests (subsystem, env, pty-req, etc.)
			go func() {
				for req := range in {
					switch req.Type {
					case "subsystem":
						var subsys string
						if len(req.Payload) >= 4 {
							l := binary.BigEndian.Uint32(req.Payload[:4])
							if len(req.Payload) >= int(4+l) {
								subsys = string(req.Payload[4 : 4+l])
							}
						}
						if subsys == "sftp" {
							s.logEvent(fmt.Sprintf("[VERBOSE] ⚙️ [SFTP] Subsystem %q accepted for %s", subsys, remoteAddr))
							_ = req.Reply(true, nil)
						} else {
							s.logEvent(fmt.Sprintf("[VERBOSE] ⚠️ [SFTP] Unsupported subsystem %q rejected for %s", subsys, remoteAddr))
							_ = req.Reply(false, nil)
						}
					case "env", "pty-req":
						_ = req.Reply(true, nil)
					case "shell", "exec":
						s.logEvent(fmt.Sprintf("[VERBOSE] 🛡️ [SFTP] Blocked %q shell request from %s (shell disabled)", req.Type, remoteAddr))
						_ = req.Reply(true, nil)
						banner := fmt.Sprintf("\r\n*** GoShare SFTP Server ***\r\nInteractive terminal shell is disabled.\r\nPlease connect using an SFTP client or file manager (e.g. Kodi, Dolphin, FileZilla, WinSCP, or 'sftp -P %d').\r\n\r\n", s.listenPort)
						_, _ = io.WriteString(ch, banner)
						_, _ = ch.SendRequest("exit-status", false, []byte{0, 0, 0, 0})
						return
					default:
						_ = req.Reply(false, nil)
					}
				}
			}()

			rfs := &rootedFS{rootDir: rootDir, readOnly: readOnly, logger: s.logEvent}
			handlers := sftp.Handlers{
				FileGet:  rfs,
				FilePut:  rfs,
				FileCmd:  rfs,
				FileList: rfs,
			}

			rs := sftp.NewRequestServer(ch, handlers)
			s.logEvent(fmt.Sprintf("[VERBOSE] 📂 [SFTP SESSION] Session active for %s@%s", sConn.User(), remoteAddr))
			if err := rs.Serve(); err != nil && err != io.EOF {
				if !isBenignSFTPNetworkError(err) {
					s.logEvent(fmt.Sprintf("⚠️ [SFTP] Session exited: %v", err))
				}
			}
			_ = rs.Close()
		}(channel, requests)
	}
}

// Stop cleanly stops the running SFTP server.
func (s *SftpServer) Stop() error {
	s.mu.Lock()
	defer s.mu.Unlock()

	if !s.isRunning {
		return nil
	}

	if s.cancelFunc != nil {
		s.cancelFunc()
		s.cancelFunc = nil
	}
	if s.listener != nil {
		_ = s.listener.Close()
		s.listener = nil
	}

	s.isRunning = false
	atomic.StoreInt64(&s.clientCount, 0)
	s.logEvent("🛑 [SFTP] Server stopped successfully")
	return nil
}

// IsRunning reports if the SFTP server is currently running.
func (s *SftpServer) IsRunning() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.isRunning
}

// GetPort returns the listening port.
func (s *SftpServer) GetPort() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.listenPort
}

// GetClientCount returns the number of active SFTP client connections.
func (s *SftpServer) GetClientCount() int {
	return int(atomic.LoadInt64(&s.clientCount))
}

// ============================================================================
// ROOTED CHROOT FILESYSTEM HANDLER
// Ensures all SFTP operations (including "/" requests from Kodi/Dolphin)
// are strictly confined to the user's shared root directory.
// ============================================================================

type rootedFS struct {
	rootDir  string
	readOnly bool
	logger   func(string)
}

type sftpTrackedFile struct {
	file        *os.File
	name        string
	isUpload    bool
	startTime   time.Time
	transferred int64
	logger      func(string)
	closeOnce   sync.Once
}

func (f *sftpTrackedFile) ReadAt(p []byte, off int64) (n int, err error) {
	n, err = f.file.ReadAt(p, off)
	if n > 0 {
		atomic.AddInt64(&f.transferred, int64(n))
	}
	return n, err
}

func (f *sftpTrackedFile) WriteAt(p []byte, off int64) (n int, err error) {
	n, err = f.file.WriteAt(p, off)
	if n > 0 {
		atomic.AddInt64(&f.transferred, int64(n))
	}
	return n, err
}

func (f *sftpTrackedFile) Close() error {
	var err error
	f.closeOnce.Do(func() {
		err = f.file.Close()
		elapsed := time.Since(f.startTime).Seconds()
		total := atomic.LoadInt64(&f.transferred)
		if f.logger != nil {
			if total == 0 && !f.isUpload {
				f.logger(fmt.Sprintf("[VERBOSE] 📄 [SFTP] Closed read handle %q (0 bytes transferred)", f.name))
				return
			}
			speedMB := 0.0
			if elapsed > 0.05 && total > 0 {
				speedMB = (float64(total) / (1024.0 * 1024.0)) / elapsed
			}
			action := "File download"
			if f.isUpload {
				action = "File upload"
			}
			f.logger(fmt.Sprintf("✅ [SFTP] %s %q completed within %.2fs (%.2f MB/s, %d bytes)", action, f.name, elapsed, speedMB, total))
		}
	})
	return err
}

func (fs *rootedFS) toRealPath(p string) (string, error) {
	clean := path.Clean("/" + p)
	rel, err := filepath.Rel("/", clean)
	if err != nil {
		return "", os.ErrInvalid
	}
	realPath := filepath.Join(fs.rootDir, rel)
	cleanReal := filepath.Clean(realPath)
	if !strings.HasPrefix(cleanReal, fs.rootDir) {
		return "", os.ErrPermission
	}
	return cleanReal, nil
}

func (fs *rootedFS) Fileread(r *sftp.Request) (io.ReaderAt, error) {
	rp, err := fs.toRealPath(r.Filepath)
	if err != nil {
		return nil, err
	}
	f, err := os.Open(rp)
	if err != nil {
		if fs.logger != nil && !os.IsNotExist(err) {
			fs.logger(fmt.Sprintf("❌ [SFTP] Open for read %q failed: %v", r.Filepath, err))
		} else if fs.logger != nil {
			fs.logger(fmt.Sprintf("[VERBOSE] ⚠️ [SFTP] Open for read %q not found: %v", r.Filepath, err))
		}
		return nil, err
	}
	if fs.logger != nil {
		fs.logger(fmt.Sprintf("▶️ [SFTP] File download %q started", r.Filepath))
	}
	return &sftpTrackedFile{
		file:      f,
		name:      r.Filepath,
		isUpload:  false,
		startTime: time.Now(),
		logger:    fs.logger,
	}, nil
}

func (fs *rootedFS) Filewrite(r *sftp.Request) (io.WriterAt, error) {
	if fs.readOnly {
		if fs.logger != nil {
			fs.logger(fmt.Sprintf("⛔ [SFTP] File upload blocked (Read-Only): %q", r.Filepath))
		}
		return nil, os.ErrPermission
	}
	rp, err := fs.toRealPath(r.Filepath)
	if err != nil {
		return nil, err
	}
	pflags := r.Pflags()
	flags := os.O_RDWR
	if pflags.Creat {
		flags |= os.O_CREATE
	}
	if pflags.Trunc {
		flags |= os.O_TRUNC
	}
	if pflags.Excl {
		flags |= os.O_EXCL
	}
	f, err := os.OpenFile(rp, flags, 0666)
	if err != nil {
		if fs.logger != nil {
			fs.logger(fmt.Sprintf("❌ [SFTP] Open for upload %q failed: %v", r.Filepath, err))
		}
		return nil, err
	}
	if fs.logger != nil {
		fs.logger(fmt.Sprintf("▶️ [SFTP] File upload %q started", r.Filepath))
	}
	return &sftpTrackedFile{
		file:      f,
		name:      r.Filepath,
		isUpload:  true,
		startTime: time.Now(),
		logger:    fs.logger,
	}, nil
}

func (fs *rootedFS) OpenFile(r *sftp.Request) (sftp.WriterAtReaderAt, error) {
	rp, err := fs.toRealPath(r.Filepath)
	if err != nil {
		return nil, err
	}
	pflags := r.Pflags()
	if fs.readOnly && (pflags.Write || pflags.Creat || pflags.Trunc) {
		if fs.logger != nil {
			fs.logger(fmt.Sprintf("⛔ [SFTP] Write blocked (Read-Only): %q", r.Filepath))
		}
		return nil, os.ErrPermission
	}

	var osFlags int
	isUpload := false
	if pflags.Read && pflags.Write {
		osFlags = os.O_RDWR
		isUpload = true
	} else if pflags.Write {
		osFlags = os.O_WRONLY
		isUpload = true
	} else {
		osFlags = os.O_RDONLY
	}

	if pflags.Creat {
		osFlags |= os.O_CREATE
	}
	if pflags.Trunc {
		osFlags |= os.O_TRUNC
	}
	if pflags.Excl {
		osFlags |= os.O_EXCL
	}

	f, err := os.OpenFile(rp, osFlags, 0666)
	if err != nil {
		if fs.logger != nil && !os.IsNotExist(err) {
			fs.logger(fmt.Sprintf("❌ [SFTP] OpenFile %q failed: %v", r.Filepath, err))
		} else if fs.logger != nil {
			fs.logger(fmt.Sprintf("[VERBOSE] ⚠️ [SFTP] OpenFile %q not found: %v", r.Filepath, err))
		}
		return nil, err
	}
	action := "File download"
	if isUpload {
		action = "File upload"
	}
	if fs.logger != nil {
		fs.logger(fmt.Sprintf("▶️ [SFTP] %s %q started", action, r.Filepath))
	}
	return &sftpTrackedFile{
		file:      f,
		name:      r.Filepath,
		isUpload:  isUpload,
		startTime: time.Now(),
		logger:    fs.logger,
	}, nil
}

func (fs *rootedFS) Filecmd(r *sftp.Request) error {
	rp, err := fs.toRealPath(r.Filepath)
	if err != nil {
		return err
	}
	if fs.readOnly {
		switch r.Method {
		case "Setstat", "Rename", "Rmdir", "Mkdir", "Link", "Symlink", "Remove":
			if fs.logger != nil {
				fs.logger(fmt.Sprintf("⛔ [SFTP] %s blocked (Read-Only): %q", r.Method, r.Filepath))
			}
			return os.ErrPermission
		}
	}
	switch r.Method {
	case "Mkdir":
		if err := os.MkdirAll(rp, 0755); err != nil {
			if fs.logger != nil {
				fs.logger(fmt.Sprintf("❌ [SFTP] Mkdir %q failed: %v", r.Filepath, err))
			}
			return err
		}
		if fs.logger != nil {
			fs.logger(fmt.Sprintf("📁 [SFTP] Created directory %q", r.Filepath))
		}
		return nil
	case "Rmdir", "Remove":
		if err := os.RemoveAll(rp); err != nil {
			if fs.logger != nil {
				fs.logger(fmt.Sprintf("❌ [SFTP] Delete %q failed: %v", r.Filepath, err))
			}
			return err
		}
		if fs.logger != nil {
			fs.logger(fmt.Sprintf("🗑️ [SFTP] Deleted %q", r.Filepath))
		}
		return nil
	case "Rename":
		target, err := fs.toRealPath(r.Target)
		if err != nil {
			return err
		}
		if err := os.Rename(rp, target); err != nil {
			if fs.logger != nil {
				fs.logger(fmt.Sprintf("❌ [SFTP] Rename %q -> %q failed: %v", r.Filepath, r.Target, err))
			}
			return err
		}
		if fs.logger != nil {
			fs.logger(fmt.Sprintf("✏️ [SFTP] Renamed %q -> %q", r.Filepath, r.Target))
		}
		return nil
	case "Setstat":
		if fs.logger != nil {
			fs.logger(fmt.Sprintf("[VERBOSE] ⚙️ [SFTP] Setstat %q", r.Filepath))
		}
		return nil
	case "Symlink":
		target, err := fs.toRealPath(r.Target)
		if err != nil {
			return err
		}
		if err := os.Symlink(target, rp); err != nil {
			if fs.logger != nil {
				fs.logger(fmt.Sprintf("❌ [SFTP] Symlink %q -> %q failed: %v", r.Filepath, r.Target, err))
			}
			return err
		}
		if fs.logger != nil {
			fs.logger(fmt.Sprintf("🔗 [SFTP] Symlinked %q -> %q", r.Filepath, r.Target))
		}
		return nil
	default:
		return sftp.ErrSSHFxOpUnsupported
	}
}

type listerAt []os.FileInfo

func (l listerAt) ListAt(ls []os.FileInfo, offset int64) (int, error) {
	if offset >= int64(len(l)) {
		return 0, io.EOF
	}
	n := copy(ls, l[offset:])
	if n < len(ls) {
		return n, io.EOF
	}
	return n, nil
}

func (fs *rootedFS) Filelist(r *sftp.Request) (sftp.ListerAt, error) {
	rp, err := fs.toRealPath(r.Filepath)
	if err != nil {
		return nil, err
	}
	switch r.Method {
	case "List":
		entries, err := os.ReadDir(rp)
		if err != nil {
			if fs.logger != nil {
				fs.logger(fmt.Sprintf("❌ [SFTP LIST] %q failed: %v", r.Filepath, err))
			}
			return nil, err
		}
		infos := make([]os.FileInfo, 0, len(entries))
		for _, e := range entries {
			fi, err := e.Info()
			if err == nil {
				infos = append(infos, fi)
			}
		}
		if fs.logger != nil {
			fs.logger(fmt.Sprintf("[VERBOSE] 📁 [SFTP LIST] %q (%d item(s))", r.Filepath, len(infos)))
		}
		return listerAt(infos), nil
	case "Stat":
		fi, err := os.Stat(rp)
		if err != nil {
			return nil, err
		}
		if fs.logger != nil {
			fs.logger(fmt.Sprintf("[VERBOSE] 🔍 [SFTP STAT] %q (%d bytes)", r.Filepath, fi.Size()))
		}
		return listerAt([]os.FileInfo{fi}), nil
	case "Readlink":
		fi, err := os.Lstat(rp)
		if err != nil {
			return nil, err
		}
		if fs.logger != nil {
			fs.logger(fmt.Sprintf("[VERBOSE] 🔗 [SFTP READLINK] %q", r.Filepath))
		}
		return listerAt([]os.FileInfo{fi}), nil
	default:
		return nil, sftp.ErrSSHFxOpUnsupported
	}
}

func (fs *rootedFS) RealPath(p string) (string, error) {
	clean := path.Clean("/" + p)
	return clean, nil
}

func (fs *rootedFS) StatVFS(r *sftp.Request) (*sftp.StatVFS, error) {
	var stat syscall.Statfs_t
	if err := syscall.Statfs(fs.rootDir, &stat); err == nil {
		return &sftp.StatVFS{
			Bsize:   uint64(stat.Bsize),
			Frsize:  uint64(stat.Bsize),
			Blocks:  stat.Blocks,
			Bfree:   stat.Bfree,
			Bavail:  stat.Bavail,
			Files:   stat.Files,
			Ffree:   stat.Ffree,
			Favail:  stat.Ffree,
			Namemax: 255,
		}, nil
	}
	return &sftp.StatVFS{
		Bsize:   4096,
		Frsize:  4096,
		Blocks:  10000000,
		Bfree:   5000000,
		Bavail:  5000000,
		Files:   1000000,
		Ffree:   500000,
		Favail:  500000,
		Namemax: 255,
	}, nil
}

// getOrLoadHostKeys retrieves persistent host keys from memory or loads/generates them from disk.
func getOrLoadHostKeys(dir string) ([]ssh.Signer, error) {
	globalHostKeysMu.Lock()
	defer globalHostKeysMu.Unlock()

	if len(globalHostKeys) > 0 {
		return globalHostKeys, nil
	}

	if err := os.MkdirAll(dir, 0700); err != nil {
		// Even if directory creation fails, proceed to generate in memory
	}

	signers, err := loadOrGenerateHostKeys(dir)
	if err != nil {
		return nil, err
	}

	globalHostKeys = signers
	return globalHostKeys, nil
}

// loadOrGenerateHostKeys generates or loads persistent RSA, ECDSA, and Ed25519 host keys.
// RSA is listed first to match clients like Kodi that previously recorded RSA keys.
func loadOrGenerateHostKeys(dir string) ([]ssh.Signer, error) {
	var signers []ssh.Signer

	// 1. RSA 2048 (Universal legacy compatibility for Kodi & older SFTP clients)
	rsaPath := filepath.Join(dir, "sftp_host_rsa")
	rsaSigner := getOrGenerateKey(rsaPath, func() ([]byte, error) {
		priv, err := rsa.GenerateKey(rand.Reader, 2048)
		if err != nil {
			return nil, err
		}
		der := x509.MarshalPKCS1PrivateKey(priv)
		return pem.EncodeToMemory(&pem.Block{Type: "RSA PRIVATE KEY", Bytes: der}), nil
	})
	if rsaSigner != nil {
		signers = append(signers, rsaSigner)
	}

	// 2. ECDSA P-256 (Broad compatibility)
	ecPath := filepath.Join(dir, "sftp_host_ecdsa")
	ecSigner := getOrGenerateKey(ecPath, func() ([]byte, error) {
		priv, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
		if err != nil {
			return nil, err
		}
		der, err := x509.MarshalECPrivateKey(priv)
		if err != nil {
			return nil, err
		}
		return pem.EncodeToMemory(&pem.Block{Type: "EC PRIVATE KEY", Bytes: der}), nil
	})
	if ecSigner != nil {
		signers = append(signers, ecSigner)
	}

	// 3. Ed25519 (Fast modern standard)
	edPath := filepath.Join(dir, "sftp_host_ed25519")
	edSigner := getOrGenerateKey(edPath, func() ([]byte, error) {
		_, priv, err := ed25519.GenerateKey(rand.Reader)
		if err != nil {
			return nil, err
		}
		der, err := x509.MarshalPKCS8PrivateKey(priv)
		if err != nil {
			return nil, err
		}
		return pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: der}), nil
	})
	if edSigner != nil {
		signers = append(signers, edSigner)
	}

	if len(signers) == 0 {
		return nil, errors.New("failed to generate any valid SSH host key")
	}

	return signers, nil
}

func getOrGenerateKey(path string, generator func() ([]byte, error)) ssh.Signer {
	// Try loading from file if it exists
	if data, err := os.ReadFile(path); err == nil && len(data) > 0 {
		if signer, err := ssh.ParsePrivateKey(data); err == nil {
			return signer
		}
	}

	// Generate new key
	pemBytes, err := generator()
	if err != nil {
		return nil
	}

	// Try saving to disk for persistence across server restarts
	_ = os.WriteFile(path, pemBytes, 0600)

	signer, err := ssh.ParsePrivateKey(pemBytes)
	if err != nil {
		return nil
	}
	return signer
}

func isBenignSFTPNetworkError(err error) bool {
	if err == nil {
		return true
	}
	msg := strings.ToLower(err.Error())
	return strings.Contains(msg, "use of closed network connection") ||
		strings.Contains(msg, "connection reset by peer") ||
		strings.Contains(msg, "broken pipe") ||
		strings.Contains(msg, "eof")
}

// ============================================================================
// PACKAGE-LEVEL GOMOBILE SINGLETON METHODS
// ============================================================================

// SetSFTPHostKeysDir sets the persistent directory where host keys (RSA, ECDSA, Ed25519) are stored.
// On Android, pass context.filesDir.absolutePath so keys survive server and app restarts.
func SetSFTPHostKeysDir(dir string) {
	globalHostKeysMu.Lock()
	defer globalHostKeysMu.Unlock()
	globalKeysDir = strings.TrimSpace(dir)
}

// SetSFTPEventListener registers a callback interface for real-time SFTP server logs.
func SetSFTPEventListener(listener SftpEventListener) {
	defaultSftpServerLock.Lock()
	srv := defaultSftpServer
	defaultSftpServerLock.Unlock()
	srv.SetEventListener(listener)
}

// StartSFTPServer starts the embedded SFTP server.
func StartSFTPServer(rootDir string, port int, username, password string, readOnly bool) error {
	defaultSftpServerLock.Lock()
	srv := defaultSftpServer
	defaultSftpServerLock.Unlock()
	return srv.Start(rootDir, port, username, password, readOnly)
}

// StartSFTPServerWithKeysDir starts the embedded SFTP server with a dedicated keys directory.
func StartSFTPServerWithKeysDir(rootDir string, port int, username, password string, readOnly bool, keysDir string) error {
	defaultSftpServerLock.Lock()
	srv := defaultSftpServer
	defaultSftpServerLock.Unlock()
	return srv.StartWithKeysDir(rootDir, port, username, password, readOnly, keysDir)
}

// StopSFTPServer cleanly stops the embedded SFTP server.
func StopSFTPServer() error {
	defaultSftpServerLock.Lock()
	srv := defaultSftpServer
	defaultSftpServerLock.Unlock()
	return srv.Stop()
}

// IsSFTPServerRunning reports whether the SFTP server is currently active.
func IsSFTPServerRunning() bool {
	defaultSftpServerLock.Lock()
	srv := defaultSftpServer
	defaultSftpServerLock.Unlock()
	return srv.IsRunning()
}

// GetSFTPServerPort returns the active port of the SFTP server.
func GetSFTPServerPort() int {
	defaultSftpServerLock.Lock()
	srv := defaultSftpServer
	defaultSftpServerLock.Unlock()
	return srv.GetPort()
}

// GetSFTPActiveClientsCount returns the number of connected SFTP clients.
func GetSFTPActiveClientsCount() int {
	defaultSftpServerLock.Lock()
	srv := defaultSftpServer
	defaultSftpServerLock.Unlock()
	return srv.GetClientCount()
}
