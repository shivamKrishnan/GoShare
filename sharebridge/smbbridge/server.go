package smbbridge

import (
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	smb2 "github.com/macos-fuse-t/go-smb2/server"
	"github.com/macos-fuse-t/go-smb2/vfs"
	log "github.com/sirupsen/logrus"
)

// SmbEventListener provides callbacks for SMB server lifecycle and access events.
// Exported for Gomobile binding into Android Kotlin.
type SmbEventListener interface {
	OnSmbLog(message string)
}

var (
	eventListenerLock sync.RWMutex
	eventListener     SmbEventListener
	logrusHookOnce    sync.Once

	defaultServerLock sync.Mutex
	defaultServer     = NewServer()
)

// SetEventListener registers a listener for real-time SMB server events.
func SetEventListener(l SmbEventListener) {
	eventListenerLock.Lock()
	eventListener = l
	eventListenerLock.Unlock()
}

// LogEvent notifies the registered event listener with a formatted log line.
func LogEvent(msg string) {
	eventListenerLock.RLock()
	l := eventListener
	eventListenerLock.RUnlock()
	if l != nil {
		l.OnSmbLog(msg)
	}
}

// isBenignNetworkError checks whether an error is a normal, expected socket closure
// (e.g. client disconnect, idle timeout, EOF, or closed pipe/network connection).
func isBenignNetworkError(err error) bool {
	if err == nil {
		return false
	}
	if err == io.EOF || err == net.ErrClosed {
		return true
	}
	s := strings.ToLower(err.Error())
	return strings.Contains(s, "use of closed network connection") ||
		strings.Contains(s, "connection reset by peer") ||
		strings.Contains(s, "broken pipe") ||
		strings.Contains(s, "context canceled") ||
		strings.Contains(s, "eof")
}

// smbLogrusHook captures info/warn/error and high-value SMB2 control debug logs
// and forwards them to SmbEventListener while filtering high-volume packet/IO spam.
type smbLogrusHook struct{}

func (h *smbLogrusHook) Levels() []log.Level {
	return log.AllLevels
}

func (h *smbLogrusHook) Fire(entry *log.Entry) error {
	msg := entry.Message

	// Filter out noisy benign network closure errors from go-smb2 internals
	msgLower := strings.ToLower(msg)
	if strings.Contains(msgLower, "use of closed network connection") ||
		strings.Contains(msgLower, "connection reset by peer") ||
		strings.Contains(msgLower, "context canceled") {
		return nil
	}

	if len(entry.Data) > 0 {
		var fields []string
		for k, v := range entry.Data {
			fields = append(fields, fmt.Sprintf("%s=%v", k, v))
		}
		msg = fmt.Sprintf("%s (%s)", msg, strings.Join(fields, ", "))
		msgLower = strings.ToLower(msg)
	}

	// Surface high-value go-smb2 control/handshake Debug logs while dropping per-packet I/O spam
	if entry.Level > log.InfoLevel {
		switch {
		case strings.HasPrefix(msgLower, "auth user:"):
			user := strings.TrimSpace(msg[len("auth user:"):])
			if user == "" {
				user = "guest"
			}
			LogEvent(fmt.Sprintf("✅ [SMB AUTH] User %q authenticated", user))
		case strings.HasPrefix(msgLower, "treeconnect:"):
			target := strings.TrimSpace(msg[len("treeconnect:"):])
			if strings.Contains(strings.ToLower(target), "ipc$") {
				LogEvent(fmt.Sprintf("[VERBOSE] 📂 [SMB2] %s", msg))
			} else {
				LogEvent(fmt.Sprintf("📂 [SMB SHARE] Connected: %s", target))
			}
		case msgLower == "negotiate" ||
			msgLower == "sessionsetup" ||
			msgLower == "treedisconnect" ||
			strings.HasPrefix(msgLower, "sessionserversetup") ||
			strings.HasPrefix(msgLower, "new ipc tree") ||
			strings.HasPrefix(msgLower, "new file tree") ||
			strings.HasPrefix(msgLower, "deleting tree"):
			LogEvent(fmt.Sprintf("[VERBOSE] ⚙️ [SMB2] %s", msg))
		}
		return nil
	}

	if entry.Level == log.InfoLevel {
		// Discovery & internal config banners belong in verbose mode; main startup/discovery summary is concise
		if strings.HasPrefix(msg, "[Discovery]") ||
			strings.HasPrefix(msg, "[LLMNR]") ||
			strings.HasPrefix(msg, "[mDNS]") ||
			strings.HasPrefix(msg, "[WS-Discovery]") ||
			strings.HasPrefix(msg, "[NetBIOS]") ||
			strings.Contains(msg, "Configured user authentication") ||
			strings.Contains(msg, "Guest access enabled") {
			LogEvent(fmt.Sprintf("[VERBOSE] [INFO] %s", msg))
			return nil
		}
		LogEvent(fmt.Sprintf("[INFO] %s", msg))
		return nil
	}

	if entry.Level == log.WarnLevel {
		LogEvent(fmt.Sprintf("⚠️ [SMB] %s", msg))
		return nil
	}

	LogEvent(fmt.Sprintf("❌ [SMB] %s", msg))
	return nil
}

func initLogging() {
	logrusHookOnce.Do(func() {
		log.SetLevel(log.DebugLevel)
		log.AddHook(&smbLogrusHook{})
		smb2.SetLogger(log.StandardLogger())
	})
}

// sanitizeNetBIOSName produces an uppercase ASCII NetBIOS label <= 15 bytes.
func sanitizeNetBIOSName(name string) string {
	var b strings.Builder
	lastDash := false
	for _, r := range strings.TrimSpace(strings.ToUpper(name)) {
		switch {
		case (r >= 'A' && r <= 'Z') || (r >= '0' && r <= '9'):
			b.WriteRune(r)
			lastDash = false
		case r == '-' || r == '_' || r == ' ' || r == '.':
			if !lastDash && b.Len() > 0 {
				b.WriteByte('-')
				lastDash = true
			}
		}
		if b.Len() >= 15 {
			break
		}
	}
	out := strings.Trim(b.String(), "-")
	if out == "" {
		return "GOSHARE-SMB"
	}
	return out
}

// formatBytes returns human-readable formatted byte sizes.
func formatBytes(b int64) string {
	if b < 0 {
		return "0 B"
	}
	const unit = 1024
	if b < unit {
		return fmt.Sprintf("%d B", b)
	}
	div, exp := int64(unit), 0
	for n := b / unit; n >= unit; n /= unit {
		div *= unit
		exp++
	}
	return fmt.Sprintf("%.1f %cB", float64(b)/float64(div), "KMGTPE"[exp])
}

// keepaliveLoggingListener wraps a net.Listener to configure TCP keepalives and log connection events.
type keepaliveLoggingListener struct {
	net.Listener
}

func newKeepaliveLoggingListener(ln net.Listener) net.Listener {
	return &keepaliveLoggingListener{Listener: ln}
}

func (l *keepaliveLoggingListener) Accept() (net.Conn, error) {
	conn, err := l.Listener.Accept()
	if err != nil {
		return nil, err
	}

	remoteAddr := conn.RemoteAddr().String()

	// 1. Enable TCP KeepAlive (30s) and NoDelay so Android doesn't drop idle connections,
	// while allowing sufficient margin for Wi-Fi power-save modes.
	if tcpConn, ok := conn.(*net.TCPConn); ok {
		_ = tcpConn.SetKeepAlive(true)
		_ = tcpConn.SetKeepAlivePeriod(30 * time.Second)
		_ = tcpConn.SetNoDelay(true)
	}

	LogEvent(fmt.Sprintf("[VERBOSE] 🔗 [CONNECT] Socket opened from %s (TCP keepalive: 30s)", remoteAddr))

	return newLoggingConn(conn, remoteAddr), nil
}

type acceptResult struct {
	conn net.Conn
	err  error
}

// multiListener multiplexes multiple net.Listeners (e.g., port 4450 and auxiliary port 445)
// into a single net.Listener so smb2.Server.ServeListener runs once without data races on
// Server.listener or Server.serverGuid.
type multiListener struct {
	listeners []net.Listener
	addr      net.Addr
	ch        chan acceptResult
	done      chan struct{}
	closeOnce sync.Once
	wg        sync.WaitGroup
}

func newMultiListener(listeners ...net.Listener) net.Listener {
	if len(listeners) == 1 {
		return listeners[0]
	}
	var primaryAddr net.Addr
	if len(listeners) > 0 {
		primaryAddr = listeners[0].Addr()
	}
	m := &multiListener{
		listeners: listeners,
		addr:      primaryAddr,
		ch:        make(chan acceptResult, 16),
		done:      make(chan struct{}),
	}
	for _, ln := range listeners {
		m.wg.Add(1)
		go func(l net.Listener) {
			defer m.wg.Done()
			for {
				c, err := l.Accept()
				if err != nil {
					select {
					case <-m.done:
						return
					default:
					}
					if errors.Is(err, net.ErrClosed) {
						return
					}
					select {
					case m.ch <- acceptResult{err: err}:
					case <-m.done:
						return
					}
					time.Sleep(10 * time.Millisecond)
					continue
				}
				select {
				case m.ch <- acceptResult{conn: c}:
				case <-m.done:
					_ = c.Close()
					return
				}
			}
		}(ln)
	}
	go func() {
		m.wg.Wait()
		close(m.ch)
	}()
	return m
}

func (m *multiListener) Accept() (net.Conn, error) {
	select {
	case <-m.done:
		return nil, net.ErrClosed
	case res, ok := <-m.ch:
		if !ok {
			return nil, net.ErrClosed
		}
		return res.conn, res.err
	}
}

func (m *multiListener) Close() error {
	var firstErr error
	m.closeOnce.Do(func() {
		close(m.done)
		for _, ln := range m.listeners {
			if err := ln.Close(); err != nil && !errors.Is(err, net.ErrClosed) && firstErr == nil {
				firstErr = err
			}
		}
	})
	return firstErr
}

func (m *multiListener) Addr() net.Addr {
	return m.addr
}

// loggingConn intercepts Read, Write, and Close to track metrics and log connection life events.
type loggingConn struct {
	net.Conn
	remoteAddr string
	startTime  time.Time
	readBytes  int64
	writeBytes int64
	hasTraffic atomic.Bool
	closed     atomic.Bool
}

func newLoggingConn(c net.Conn, remote string) *loggingConn {
	return &loggingConn{
		Conn:       c,
		remoteAddr: remote,
		startTime:  time.Now(),
	}
}

func (c *loggingConn) Read(b []byte) (int, error) {
	n, err := c.Conn.Read(b)
	if n > 0 {
		atomic.AddInt64(&c.readBytes, int64(n))
		if c.hasTraffic.CompareAndSwap(false, true) {
			LogEvent(fmt.Sprintf("🔗 [SMB] Client connected from %s", c.remoteAddr))
		}
	}
	if err != nil && !c.closed.Load() {
		if isBenignNetworkError(err) {
			dur := time.Since(c.startTime).Truncate(time.Millisecond)
			LogEvent(fmt.Sprintf("[VERBOSE] 🔌 [CONN] Client %s closed connection (EOF after %v, received %s)",
				c.remoteAddr, dur, formatBytes(atomic.LoadInt64(&c.readBytes))))
		} else {
			LogEvent(fmt.Sprintf("⚠️ [CONN] Read error from %s: %v", c.remoteAddr, err))
		}
	}
	return n, err
}

func (c *loggingConn) Write(b []byte) (int, error) {
	n, err := c.Conn.Write(b)
	if n > 0 {
		atomic.AddInt64(&c.writeBytes, int64(n))
	}
	if err != nil && !c.closed.Load() {
		if !isBenignNetworkError(err) {
			LogEvent(fmt.Sprintf("⚠️ [CONN] Write error to %s: %v", c.remoteAddr, err))
		}
	}
	return n, err
}

func (c *loggingConn) Close() error {
	if c.closed.CompareAndSwap(false, true) {
		dur := time.Since(c.startTime).Truncate(time.Second)
		rx := atomic.LoadInt64(&c.readBytes)
		tx := atomic.LoadInt64(&c.writeBytes)
		if rx > 0 || tx > 0 {
			LogEvent(fmt.Sprintf("🔌 [SMB] Client %s disconnected (active: %v, rx: %s, tx: %s)",
				c.remoteAddr, dur, formatBytes(rx), formatBytes(tx)))
		} else {
			LogEvent(fmt.Sprintf("[VERBOSE] 🔌 [DISCONNECT] Idle socket %s closed (0 B)", c.remoteAddr))
		}
	}
	return c.Conn.Close()
}

// Server encapsulates the SMB2/3 server instance, its network listener,
// and network discovery providers (mDNS and WS-Discovery).
// Unexported fields ensure 100% Gomobile compatibility when generating Android AAR bindings.
type Server struct {
	mu          sync.Mutex
	smbServer   *smb2.Server
	listener    net.Listener
	running     bool
	port        int
	localPath   string
	shareName   string
	serverName  string
	workgroup   string
	discoveryOn bool
	discovery   *DiscoveryManager
}

// NewServer creates a new instance of the SMB bridge server.
func NewServer() *Server {
	initLogging()
	return &Server{
		shareName:   "share",
		serverName:  "Android-SMB",
		workgroup:   "WORKGROUP",
		discoveryOn: true,
		discovery:   NewDiscoveryManager(),
	}
}

// Start begins serving the SMB share from the specified local directory path.
// - localPath: Absolute path on the Android filesystem to share (e.g., "/sdcard" or SAF path).
// - serverName: NetBIOS / advertised host name (e.g., "Android-SMB").
// - port: TCP port to bind (default 4450 for unprivileged Android, or 445 for root).
// - username: User credential (empty string disables authentication / enables guest).
// - password: Password for authentication.
// - readOnly: If true, write, delete, and mkdir operations are forbidden.
func (s *Server) Start(localPath, serverName string, port int, username, password string, readOnly bool) error {
	s.mu.Lock()
	defer s.mu.Unlock()

	if s.running {
		return fmt.Errorf("server is already running on port %d", s.port)
	}

	cleanName := strings.TrimSpace(serverName)
	if cleanName == "" {
		cleanName = "Android-SMB"
	}
	s.serverName = cleanName

	cleanShare := strings.TrimSpace(s.shareName)
	if cleanShare == "" {
		cleanShare = "share"
	}

	// Validate local folder path
	absPath := strings.TrimSpace(localPath)
	if absPath == "" {
		return fmt.Errorf("local directory path cannot be empty")
	}
	fi, err := os.Stat(absPath)
	if err != nil {
		return fmt.Errorf("cannot access shared directory %q: %w", absPath, err)
	}
	if !fi.IsDir() {
		return fmt.Errorf("path %q is not a directory", absPath)
	}

	// 1. Configure Authentication & Windows SSPI NTLM Target Identity
	cleanUser := strings.TrimSpace(username)
	cleanPass := strings.TrimSpace(password)
	allowGuest := cleanUser == ""

	wg := strings.TrimSpace(s.workgroup)
	if wg == "" {
		wg = "WORKGROUP"
	}
	nbName := sanitizeNetBIOSName(cleanName)
	nbDomain := sanitizeNetBIOSName(wg)
	dnsHost := sanitizeMDNSHostname(cleanName) + ".local"

	auth := &smb2.NTLMAuthenticator{
		TargetSPN:    nbName,
		NbDomain:     nbDomain,
		NbName:       nbName,
		DnsName:      dnsHost,
		DnsDomain:    "local",
		UserPassword: map[string]string{},
		AllowGuest:   allowGuest,
	}
	if !allowGuest {
		auth.UserPassword[cleanUser] = cleanPass
		log.Infof("[SMB] Configured user authentication for %q", cleanUser)
	} else {
		log.Infof("[SMB] Guest access enabled (no password required)")
	}

	// 2. Configure Virtual File System and Shares
	fs := newVirtualFS(absPath)

	shares := map[string]vfs.VFSFileSystem{
		cleanShare: fs,
		"share":    fs, // alias for cross-client compatibility
		"storage":  fs, // alias for cross-client compatibility
	}

	// 3. SMB Server Engine Settings:
	// IgnoreSetAttrErr is enabled so Android filesystems that don't allow chmod/timestamp
	// changes won't cause SMB file creation or copy requests to fail.
	cfg := &smb2.ServerConfig{
		AllowGuest:                allowGuest,
		MaxIOReads:                1024,
		MaxIOWrites:               1024,
		Xatrrs:                    false, // disabled by default for Android compatibility
		IgnoreSetAttrErr:          true,  // crucial for Android SAF / FAT32 storage
		EnableSMB3PosixExtensions: true,
	}

	// 4. Bind TCP listener
	// Explicitly bind tcp4 on 0.0.0.0 to prevent Android's bindv6only from dropping IPv4 packets
	addr := fmt.Sprintf("0.0.0.0:%d", port)
	rawListener, err := net.Listen("tcp4", addr)
	if err != nil {
		// Fallback to standard tcp bind
		rawListener, err = net.Listen("tcp", fmt.Sprintf(":%d", port))
		if err != nil {
			return fmt.Errorf("failed to bind TCP listener on port %d: %w", port, err)
		}
	}

	// Wrap raw listener with keepalive & verbose logging
	primaryLn := newKeepaliveLoggingListener(rawListener)
	boundPort := rawListener.Addr().(*net.TCPAddr).Port

	listeners := []net.Listener{primaryLn}
	hasAux445 := false
	if boundPort != 445 {
		if auxLn, auxErr := net.Listen("tcp4", "0.0.0.0:445"); auxErr == nil {
			listeners = append(listeners, newKeepaliveLoggingListener(auxLn))
			hasAux445 = true
		}
	}

	combinedListener := newMultiListener(listeners...)

	srv := smb2.NewServer(cfg, auth, shares)

	s.smbServer = srv
	s.listener = combinedListener
	s.running = true
	s.port = boundPort
	s.localPath = absPath

	LogEvent(fmt.Sprintf("🚀 [SMB] Server listening on %s (Share: \\\\%s\\%s -> %s)",
		rawListener.Addr().String(), s.serverName, cleanShare, absPath))
	if boundPort != 445 {
		if hasAux445 {
			LogEvent("🚀 [SMB] Also listening on standard SMB port 445 (root/privileged mode)")
		} else {
			LogEvent(fmt.Sprintf("[VERBOSE] ℹ️ [SMB] Port 445 unavailable on non-root Android; serving on %d (macOS/iOS/Android clients resolve port %d via mDNS)", s.port, s.port))
		}
	}

	// Launch single ServeListener goroutine multiplexing primary (+ optional port 445) connections
	go func(expectedLn net.Listener) {
		defer func() {
			if r := recover(); r != nil {
				LogEvent(fmt.Sprintf("⚠️ [SMB] Recovered from ServeListener panic: %v", r))
			}
			s.mu.Lock()
			// Only reset state if we are still the active listener (prevents race with rapid restart)
			if s.listener == expectedLn {
				s.running = false
				s.listener = nil
				s.smbServer = nil
			}
			s.mu.Unlock()
		}()
		if err := srv.ServeListener(expectedLn); err != nil && !isBenignNetworkError(err) {
			LogEvent(fmt.Sprintf("⚠️ [SMB] ServeListener exited: %v", err))
		}
	}(combinedListener)

	// 5. Start Network Discovery Services (mDNS on 5353, WS-Discovery on 3702, LLMNR on 5355)
	if s.discoveryOn && s.discovery != nil {
		if discErr := s.discovery.Start(cleanName, wg, s.port); discErr != nil {
			LogEvent(fmt.Sprintf("⚠️ [Discovery] Network discovery failed to start: %v", discErr))
		}
	}

	return nil
}

// RefreshNetwork updates platform-discovered LAN addresses and re-announces discovery services
// without restarting the running SMB TCP listener or dropping active client sessions.
func (s *Server) RefreshNetwork(addrsCsv string) {
	SetLocalAddresses(addrsCsv)
	s.mu.Lock()
	disc := s.discovery
	running := s.running
	discOn := s.discoveryOn
	s.mu.Unlock()

	if running && discOn && disc != nil {
		disc.RefreshNetwork()
	}
}

// Stop cleanly terminates the SMB server, discovery beacons, and all active client connections.
func (s *Server) Stop() error {
	s.mu.Lock()
	defer s.mu.Unlock()

	if !s.running {
		return nil
	}

	LogEvent(fmt.Sprintf("🛑 [SMB] Stopping SMB server on port %d...", s.port))

	// 1. Stop discovery beacons first so clients don't initiate new connections
	if s.discovery != nil {
		_ = s.discovery.Stop()
	}

	// 2. Shut down SMB server engine and active sessions
	if s.smbServer != nil {
		s.smbServer.Shutdown()
		s.smbServer = nil
	}

	// 3. Close network listeners
	if s.listener != nil {
		_ = s.listener.Close()
		s.listener = nil
	}

	s.running = false
	LogEvent("🛑 [SMB] Server stopped successfully")
	return nil
}

// IsRunning reports whether the SMB server is actively accepting connections.
func (s *Server) IsRunning() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.running
}

// GetPort returns the TCP port number the server is listening on.
func (s *Server) GetPort() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.port
}

// GetServerName returns the advertised hostname of the SMB server.
func (s *Server) GetServerName() string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.serverName
}

// SetServerName configures the broadcast network hostname for discovery.
func (s *Server) SetServerName(name string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	clean := strings.TrimSpace(name)
	if clean != "" {
		s.serverName = clean
	}
}

// SetShareName configures the primary SMB share name (e.g., "share" or "downloads").
func (s *Server) SetShareName(name string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	clean := strings.TrimSpace(name)
	if clean != "" {
		s.shareName = clean
	}
}

// GetShareName returns the configured primary SMB share name.
func (s *Server) GetShareName() string {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.shareName == "" {
		return "share"
	}
	return s.shareName
}

// SetWorkgroup configures the SMB and WS-Discovery workgroup.
func (s *Server) SetWorkgroup(workgroup string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	clean := strings.TrimSpace(workgroup)
	if clean != "" {
		s.workgroup = clean
	}
}

// SetDiscoveryEnabled toggles network discovery (mDNS and WS-Discovery).
func (s *Server) SetDiscoveryEnabled(enabled bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.discoveryOn = enabled
}

// ============================================================================
// PACKAGE-LEVEL SINGLETON METHODS (EXPORTED FOR GOMOBILE & TESTING)
// ============================================================================

// StartServer starts the default SMB server singleton.
func StartServer(port int, localPath string, username string, password string) error {
	defaultServerLock.Lock()
	srv := defaultServer
	defaultServerLock.Unlock()
	return srv.Start(localPath, srv.GetServerName(), port, username, password, false)
}

// StartServerWithDiscovery starts the default SMB server with a specific server name.
func StartServerWithDiscovery(port int, localPath string, username string, password string, serverName string) error {
	defaultServerLock.Lock()
	srv := defaultServer
	defaultServerLock.Unlock()
	return srv.Start(localPath, serverName, port, username, password, false)
}

// StopServer stops the default SMB server singleton.
func StopServer() error {
	defaultServerLock.Lock()
	srv := defaultServer
	defaultServerLock.Unlock()
	return srv.Stop()
}

// IsServerRunning reports if the default SMB server singleton is active.
func IsServerRunning() bool {
	defaultServerLock.Lock()
	srv := defaultServer
	defaultServerLock.Unlock()
	return srv.IsRunning()
}

// RefreshNetwork updates LAN addresses and refreshes discovery announcements on the default singleton.
func RefreshNetwork(addrsCsv string) {
	defaultServerLock.Lock()
	srv := defaultServer
	defaultServerLock.Unlock()
	srv.RefreshNetwork(addrsCsv)
}

// SetServerName configures the advertised hostname on the default singleton.
func SetServerName(name string) {
	defaultServerLock.Lock()
	srv := defaultServer
	defaultServerLock.Unlock()
	srv.SetServerName(name)
}

// SetShareName configures the primary SMB share name on the default singleton.
func SetShareName(name string) {
	defaultServerLock.Lock()
	srv := defaultServer
	defaultServerLock.Unlock()
	srv.SetShareName(name)
}

// SetWorkgroup configures the workgroup on the default singleton.
func SetWorkgroup(workgroup string) {
	defaultServerLock.Lock()
	srv := defaultServer
	defaultServerLock.Unlock()
	srv.SetWorkgroup(workgroup)
}

// SetDiscoveryEnabled toggles network discovery on the default singleton.
func SetDiscoveryEnabled(enabled bool) {
	defaultServerLock.Lock()
	srv := defaultServer
	defaultServerLock.Unlock()
	srv.SetDiscoveryEnabled(enabled)
}
