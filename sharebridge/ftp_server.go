package sharebridge

import (
	"context"
	"crypto/rand"
	"crypto/rsa"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"math/big"
	"net"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	ftpserver "github.com/fclairamb/ftpserverlib"
	"github.com/spf13/afero"
)

// ServerEventListener is an interface that Android Kotlin can implement
// to receive real-time server callbacks from Go.
type ServerEventListener interface {
	OnStatusChanged(running bool, message string)
	OnClientConnected(remoteAddr string)
	OnClientDisconnected(remoteAddr string)
	OnTransferEvent(event string)
	OnLogError(errMessage string)
}

type listenerHolder struct {
	listener ServerEventListener
}

// ConnectedClientInfo describes a currently connected FTP client.
type ConnectedClientInfo struct {
	ID          uint32 `json:"id"`
	RemoteAddr  string `json:"remoteAddr"`
	IP          string `json:"ip"`
	Port        string `json:"port"`
	User        string `json:"user"`
	ConnectedAt int64  `json:"connectedAt"` // Unix timestamp in seconds
}

// ServerController manages the lifecycle of the embedded Go FTP Server.
type ServerController struct {
	mu          sync.Mutex
	server      *ftpserver.FtpServer
	isRunning   bool
	listenPort  int
	rootDir     string
	listenerPtr atomic.Pointer[listenerHolder]
	clientCount int64
	clientsMu   sync.RWMutex
	clients     map[uint32]*ConnectedClientInfo
	clientCtxs  map[uint32]ftpserver.ClientContext
}

var (
	defaultServer = &ServerController{}
	certOnce      sync.Once
	cachedCert    tls.Certificate
	cachedCertErr error
)

// getOrCreateTLSCert returns a cached self-signed TLS certificate or generates one.
func getOrCreateTLSCert() (tls.Certificate, error) {
	certOnce.Do(func() {
		priv, err := rsa.GenerateKey(rand.Reader, 2048)
		if err != nil {
			cachedCertErr = err
			return
		}

		notBefore := time.Now().Add(-1 * time.Hour)
		notAfter := notBefore.Add(10 * 365 * 24 * time.Hour) // 10 years validity

		serialNumberLimit := new(big.Int).Lsh(big.NewInt(1), 128)
		serialNumber, err := rand.Int(rand.Reader, serialNumberLimit)
		if err != nil {
			cachedCertErr = err
			return
		}

		template := x509.Certificate{
			SerialNumber: serialNumber,
			Subject: pkix.Name{
				Organization: []string{"GoShare"},
				CommonName:   "GoFTP Embedded Server",
			},
			NotBefore:             notBefore,
			NotAfter:              notAfter,
			KeyUsage:              x509.KeyUsageKeyEncipherment | x509.KeyUsageDigitalSignature,
			ExtKeyUsage:           []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth, x509.ExtKeyUsageClientAuth},
			BasicConstraintsValid: true,
			IPAddresses:           []net.IP{net.ParseIP("127.0.0.1"), net.ParseIP("::1")},
			DNSNames:              []string{"localhost", "goshare.local"},
		}

		derBytes, err := x509.CreateCertificate(rand.Reader, &template, &template, &priv.PublicKey, priv)
		if err != nil {
			cachedCertErr = err
			return
		}

		cachedCert = tls.Certificate{
			Certificate: [][]byte{derBytes},
			PrivateKey:  priv,
		}
	})

	return cachedCert, cachedCertErr
}

// StartServer starts the embedded FTP server with the standard configuration.
// Notice: Android requires non-root ports (port > 1024, e.g., 2121).
func StartServer(rootDir string, port int, username string, password string, readOnly bool, listener ServerEventListener) error {
	return StartServerAdvanced(rootDir, port, username, password, readOnly, false, true, 128, 300, 30, port+1, port+20, false, false, listener)
}

// StartServerAdvanced boots the embedded FTP server with full normal and advanced configurations.
func StartServerAdvanced(
	rootDir string,
	port int,
	username string,
	password string,
	readOnly bool,
	anonymousAllowed bool,
	enableFTPS bool,
	bufferSizeKB int,
	idleTimeoutSec int,
	connectionTimeoutSec int,
	pasvPortStart int,
	pasvPortEnd int,
	disableMLSD bool,
	deflateCompression bool,
	listener ServerEventListener,
) error {
	return defaultServer.StartAdvanced(
		rootDir, port, username, password, readOnly, anonymousAllowed, enableFTPS,
		bufferSizeKB, idleTimeoutSec, connectionTimeoutSec,
		pasvPortStart, pasvPortEnd, disableMLSD, deflateCompression, listener,
	)
}

// StopServer stops the currently running FTP server.
func StopServer() error {
	return defaultServer.Stop()
}

// IsServerRunning returns true if the FTP server is active.
func IsServerRunning() bool {
	return defaultServer.IsRunning()
}

// GetServerPort returns the port the server is listening on.
func GetServerPort() int {
	return defaultServer.GetPort()
}

// GetActiveClientsCount returns the count of currently connected clients.
func GetActiveClientsCount() int {
	return defaultServer.GetClientCount()
}

// GetConnectedClientsJSON returns the list of connected clients formatted as JSON.
func GetConnectedClientsJSON() string {
	return defaultServer.GetConnectedClientsJSON()
}

// DisconnectClient forcibly disconnects an active client and aborts any active transfer.
func DisconnectClient(clientID int64) bool {
	return defaultServer.DisconnectClient(uint32(clientID))
}

// DisconnectAllClients forcibly disconnects all active clients and aborts active transfers.
func DisconnectAllClients() {
	defaultServer.DisconnectAllClients()
}

func (sc *ServerController) getListener() ServerEventListener {
	h := sc.listenerPtr.Load()
	if h == nil {
		return nil
	}
	return h.listener
}

func (sc *ServerController) setListener(l ServerEventListener) {
	if l != nil {
		sc.listenerPtr.Store(&listenerHolder{listener: l})
	} else {
		sc.listenerPtr.Store(nil)
	}
}

func (sc *ServerController) logEvent(msg string) {
	if l := sc.getListener(); l != nil {
		l.OnTransferEvent(msg)
	}
}

func (sc *ServerController) onClientConnected(cc ftpserver.ClientContext) {
	remoteAddr := ""
	if cc.RemoteAddr() != nil {
		remoteAddr = cc.RemoteAddr().String()
	}
	ip, port, err := net.SplitHostPort(remoteAddr)
	if err != nil {
		ip = remoteAddr
		port = ""
	}

	info := &ConnectedClientInfo{
		ID:          cc.ID(),
		RemoteAddr:  remoteAddr,
		IP:          ip,
		Port:        port,
		ConnectedAt: time.Now().Unix(),
	}

	sc.clientsMu.Lock()
	if sc.clients == nil {
		sc.clients = make(map[uint32]*ConnectedClientInfo)
	}
	if sc.clientCtxs == nil {
		sc.clientCtxs = make(map[uint32]ftpserver.ClientContext)
	}
	sc.clients[cc.ID()] = info
	sc.clientCtxs[cc.ID()] = cc
	uniqueIPs := make(map[string]struct{})
	for _, clientInfo := range sc.clients {
		if clientInfo.IP != "" {
			uniqueIPs[clientInfo.IP] = struct{}{}
		}
	}
	count := int64(len(uniqueIPs))
	sc.clientsMu.Unlock()

	atomic.StoreInt64(&sc.clientCount, count)

	if l := sc.getListener(); l != nil {
		l.OnClientConnected(remoteAddr)
	}
}

func (sc *ServerController) onClientDisconnected(cc ftpserver.ClientContext) {
	remoteAddr := ""
	if cc.RemoteAddr() != nil {
		remoteAddr = cc.RemoteAddr().String()
	}

	sc.clientsMu.Lock()
	if sc.clients != nil {
		delete(sc.clients, cc.ID())
	}
	if sc.clientCtxs != nil {
		delete(sc.clientCtxs, cc.ID())
	}
	uniqueIPs := make(map[string]struct{})
	for _, clientInfo := range sc.clients {
		if clientInfo.IP != "" {
			uniqueIPs[clientInfo.IP] = struct{}{}
		}
	}
	count := int64(len(uniqueIPs))
	sc.clientsMu.Unlock()

	atomic.StoreInt64(&sc.clientCount, count)

	if l := sc.getListener(); l != nil {
		l.OnClientDisconnected(remoteAddr)
	}
}

func (sc *ServerController) onClientAuthenticated(cc ftpserver.ClientContext, user string) {
	remoteAddr := ""
	if cc.RemoteAddr() != nil {
		remoteAddr = cc.RemoteAddr().String()
	}

	sc.clientsMu.Lock()
	if info, ok := sc.clients[cc.ID()]; ok {
		info.User = user
	}
	sc.clientsMu.Unlock()

	displayUser := strings.TrimSpace(user)
	if displayUser == "" {
		displayUser = "anonymous"
	}
	sc.logEvent(fmt.Sprintf("✅ [FTP AUTH] User %q authenticated from %s", displayUser, remoteAddr))
}

func (sc *ServerController) GetConnectedClientsJSON() string {
	sc.clientsMu.RLock()
	defer sc.clientsMu.RUnlock()

	list := make([]*ConnectedClientInfo, 0, len(sc.clients))
	for _, c := range sc.clients {
		list = append(list, c)
	}
	sort.Slice(list, func(i, j int) bool {
		return list[i].ID < list[j].ID
	})
	data, err := json.Marshal(list)
	if err != nil {
		return "[]"
	}
	return string(data)
}

// DisconnectClient forcibly disconnects a specific client by ID and aborts any active transfer.
func (sc *ServerController) DisconnectClient(clientID uint32) bool {
	sc.clientsMu.RLock()
	cc, ok := sc.clientCtxs[clientID]
	sc.clientsMu.RUnlock()

	if !ok || cc == nil {
		return false
	}

	sc.logEvent(fmt.Sprintf("⚠️ Forcibly disconnecting client #%d", clientID))
	_ = cc.Close()
	return true
}

// DisconnectAllClients forcibly disconnects all connected clients and aborts active transfers.
func (sc *ServerController) DisconnectAllClients() {
	sc.clientsMu.RLock()
	toClose := make([]ftpserver.ClientContext, 0, len(sc.clientCtxs))
	for _, cc := range sc.clientCtxs {
		if cc != nil {
			toClose = append(toClose, cc)
		}
	}
	sc.clientsMu.RUnlock()

	if len(toClose) > 0 {
		sc.logEvent(fmt.Sprintf("⚠️ Forcibly disconnecting all %d client session(s)", len(toClose)))
		for _, cc := range toClose {
			_ = cc.Close()
		}
	}
}

// Start configures and boots the FTP server instance with default parameters.
func (sc *ServerController) Start(rootDir string, port int, username string, password string, readOnly bool, listener ServerEventListener) error {
	return sc.StartAdvanced(rootDir, port, username, password, readOnly, false, true, 128, 300, 30, port+1, port+20, true, false, listener)
}

// StartAdvanced configures and boots the FTP server instance with custom parameters.
func (sc *ServerController) StartAdvanced(
	rootDir string,
	port int,
	username string,
	password string,
	readOnly bool,
	anonymousAllowed bool,
	enableFTPS bool,
	bufferSizeKB int,
	idleTimeoutSec int,
	connectionTimeoutSec int,
	pasvPortStart int,
	pasvPortEnd int,
	disableMLSD bool,
	deflateCompression bool,
	listener ServerEventListener,
) error {
	sc.mu.Lock()
	defer sc.mu.Unlock()

	if sc.isRunning {
		return errors.New("FTP server is already running")
	}

	if port <= 1024 {
		return fmt.Errorf("port %d is restricted: Android requires unprivileged ports > 1024 (e.g. 2121)", port)
	}

	cleanRoot := filepath.Clean(strings.TrimSpace(rootDir))
	if cleanRoot == "" || cleanRoot == "." {
		return errors.New("root directory path cannot be empty")
	}

	// Verify or create root directory without failing on read-only existing mount points (e.g. / or /storage)
	if fi, err := os.Stat(cleanRoot); err != nil {
		if os.IsNotExist(err) {
			if mkErr := os.MkdirAll(cleanRoot, 0755); mkErr != nil {
				return fmt.Errorf("failed to access or create root directory %q: %w", cleanRoot, mkErr)
			}
		} else {
			return fmt.Errorf("cannot access root directory %q: %w", cleanRoot, err)
		}
	} else if !fi.IsDir() {
		return fmt.Errorf("root path %q is not a directory", cleanRoot)
	}
	rootDir = cleanRoot

	sc.setListener(listener)
	sc.listenPort = port
	sc.rootDir = rootDir

	sc.clientsMu.Lock()
	sc.clients = make(map[uint32]*ConnectedClientInfo)
	sc.clientCtxs = make(map[uint32]ftpserver.ClientContext)
	sc.clientsMu.Unlock()

	if bufferSizeKB <= 0 {
		bufferSizeKB = 128
	}

	var tlsConf *tls.Config
	if enableFTPS {
		cert, err := getOrCreateTLSCert()
		if err != nil {
			if l := sc.getListener(); l != nil {
				l.OnLogError(fmt.Sprintf("Failed to load TLS cert for FTPS: %v", err))
			}
			return fmt.Errorf("failed to initialize FTPS TLS certificate: %w", err)
		}
		tlsConf = &tls.Config{
			Certificates: []tls.Certificate{cert},
			MinVersion:   tls.VersionTLS12,
		}
	}

	driver := &ftpDriver{
		controller:           sc,
		rootDir:              rootDir,
		port:                 port,
		username:             username,
		password:             password,
		readOnly:             readOnly,
		anonymousAllowed:     anonymousAllowed,
		enableFTPS:           enableFTPS,
		tlsConfig:            tlsConf,
		bufferSizeBytes:      bufferSizeKB * 1024,
		idleTimeoutSec:       idleTimeoutSec,
		connectionTimeoutSec: connectionTimeoutSec,
		pasvPortStart:        pasvPortStart,
		pasvPortEnd:          pasvPortEnd,
		disableMLSD:          disableMLSD,
		deflateCompression:   deflateCompression,
	}

	server := ftpserver.NewFtpServer(driver)
	server.Logger = slog.New(&slogBridgeHandler{controller: sc})
	sc.server = server

	// Bind the listener socket synchronously to verify availability
	if err := server.Listen(); err != nil {
		sc.server = nil
		if l := sc.getListener(); l != nil {
			l.OnLogError(fmt.Sprintf("Failed to bind port %d: %v", port, err))
		}
		return fmt.Errorf("failed to bind FTP server on port %d: %w", port, err)
	}

	sc.isRunning = true
	atomic.StoreInt64(&sc.clientCount, 0)

	if l := sc.getListener(); l != nil {
		modeStr := "Plain FTP"
		if enableFTPS {
			modeStr = "FTPS (TLS 1.2+)"
		}
		l.OnStatusChanged(true, fmt.Sprintf("Server started on port %d [%s] (buffer: %d KB)", port, modeStr, bufferSizeKB))
	}

	// Start server event loop in background goroutine
	go func(expectedServer *ftpserver.FtpServer) {
		serveErr := expectedServer.Serve()
		sc.mu.Lock()
		// Only reset state if this goroutine still owns the active server instance
		// (prevents an exiting Stop() goroutine from clobbering a rapid Start()).
		if sc.server != expectedServer {
			sc.mu.Unlock()
			return
		}
		sc.isRunning = false
		sc.server = nil
		sc.clientsMu.Lock()
		for _, cc := range sc.clientCtxs {
			if cc != nil {
				_ = cc.Close()
			}
		}
		sc.clients = make(map[uint32]*ConnectedClientInfo)
		sc.clientCtxs = make(map[uint32]ftpserver.ClientContext)
		sc.clientsMu.Unlock()
		sc.mu.Unlock()

		if activeListener := sc.getListener(); activeListener != nil {
			if serveErr != nil {
				activeListener.OnLogError(fmt.Sprintf("FTP server terminated with error: %v", serveErr))
				activeListener.OnStatusChanged(false, fmt.Sprintf("Stopped: %v", serveErr))
			} else {
				activeListener.OnStatusChanged(false, "Server stopped gracefully")
			}
		}
	}(server)

	return nil
}

// Stop terminates the running server, severs all client connections, and aborts any active transfers.
func (sc *ServerController) Stop() error {
	sc.mu.Lock()
	defer sc.mu.Unlock()

	if !sc.isRunning || sc.server == nil {
		return nil
	}

	// 1. Forcibly close all active client sessions and abort ongoing transfers
	sc.clientsMu.RLock()
	toClose := make([]ftpserver.ClientContext, 0, len(sc.clientCtxs))
	for _, cc := range sc.clientCtxs {
		if cc != nil {
			toClose = append(toClose, cc)
		}
	}
	sc.clientsMu.RUnlock()

	for _, cc := range toClose {
		_ = cc.Close()
	}

	// 2. Stop server listener socket
	err := sc.server.Stop()
	sc.isRunning = false
	sc.server = nil
	atomic.StoreInt64(&sc.clientCount, 0)

	sc.clientsMu.Lock()
	sc.clients = make(map[uint32]*ConnectedClientInfo)
	sc.clientCtxs = make(map[uint32]ftpserver.ClientContext)
	sc.clientsMu.Unlock()

	if l := sc.getListener(); l != nil {
		l.OnStatusChanged(false, "Server stopped by user")
	}

	return err
}

func (sc *ServerController) IsRunning() bool {
	sc.mu.Lock()
	defer sc.mu.Unlock()
	return sc.isRunning
}

func (sc *ServerController) GetPort() int {
	sc.mu.Lock()
	defer sc.mu.Unlock()
	return sc.listenPort
}

func (sc *ServerController) GetClientCount() int {
	sc.clientsMu.RLock()
	defer sc.clientsMu.RUnlock()
	uniqueIPs := make(map[string]struct{})
	for _, clientInfo := range sc.clients {
		if clientInfo.IP != "" {
			uniqueIPs[clientInfo.IP] = struct{}{}
		}
	}
	return len(uniqueIPs)
}

// slogBridgeHandler intercepts all ftpserverlib structured logs
// and surfaces raw FTP commands and responses as verbose diagnostics to the Android UI.
type slogBridgeHandler struct {
	controller *ServerController
	attrs      []slog.Attr
}

func (h *slogBridgeHandler) Enabled(_ context.Context, _ slog.Level) bool {
	return true
}

func (h *slogBridgeHandler) Handle(_ context.Context, r slog.Record) error {
	var line string
	r.Attrs(func(a slog.Attr) bool {
		if a.Key == "line" {
			line = a.Value.String()
		}
		return true
	})

	var formatted string
	switch r.Message {
	case "Received line":
		if strings.HasPrefix(strings.ToUpper(line), "PASS") {
			formatted = "[VERBOSE] --> [Client] PASS *****"
		} else {
			formatted = fmt.Sprintf("[VERBOSE] --> [Client] %s", line)
		}
	case "Sending answer":
		formatted = fmt.Sprintf("[VERBOSE] <-- [Server] %s", line)
	default:
		if r.Level >= slog.LevelWarn {
			formatted = fmt.Sprintf("⚠️ [%s] %s %s", r.Level, r.Message, line)
		} else if line != "" {
			formatted = fmt.Sprintf("[VERBOSE] [%s] %s: %s", r.Level, r.Message, line)
		}
	}

	if formatted != "" {
		h.controller.logEvent(formatted)
	}
	return nil
}

func (h *slogBridgeHandler) WithAttrs(attrs []slog.Attr) slog.Handler {
	return &slogBridgeHandler{
		controller: h.controller,
		attrs:      append(h.attrs, attrs...),
	}
}

func (h *slogBridgeHandler) WithGroup(_ string) slog.Handler {
	return h
}

// ftpDriver implements ftpserver.MainDriver
type ftpDriver struct {
	controller           *ServerController
	rootDir              string
	port                 int
	username             string
	password             string
	readOnly             bool
	anonymousAllowed     bool
	enableFTPS           bool
	tlsConfig            *tls.Config
	bufferSizeBytes      int
	idleTimeoutSec       int
	connectionTimeoutSec int
	pasvPortStart        int
	pasvPortEnd          int
	disableMLSD          bool
	deflateCompression   bool
}

func (d *ftpDriver) GetSettings() (*ftpserver.Settings, error) {
	pasvStart := d.pasvPortStart
	pasvEnd := d.pasvPortEnd
	if pasvStart <= 0 || pasvEnd <= 0 || pasvStart > pasvEnd {
		pasvStart = d.port + 1
		pasvEnd = d.port + 20
	}
	idleTimeout := d.idleTimeoutSec
	if idleTimeout <= 0 {
		idleTimeout = 300
	}
	connTimeout := d.connectionTimeoutSec
	if connTimeout <= 0 {
		connTimeout = 30
	}

	deflateLevel := 0
	if d.deflateCompression {
		deflateLevel = 6
	}

	return &ftpserver.Settings{
		ListenAddr:                      fmt.Sprintf(":%d", d.port),
		PassiveTransferPortRange:        &ftpserver.PortRange{Start: pasvStart, End: pasvEnd},
		PassiveTransferPortMultiplexing: true,
		IdleTimeout:                     idleTimeout,
		ConnectionTimeout:               connTimeout,
		Banner:                          "220 Android GoShare Server Ready",
		DisableActiveMode:               false,
		// DisableMLSD forces standard RFC 959 Unix LIST format (drwxr-xr-x)
		// This guarantees maximum compatibility with Kodi (ftpparse), VLC, and Dolphin
		DisableMLSD:             d.disableMLSD,
		DeflateCompressionLevel: deflateLevel,
	}, nil
}

func (d *ftpDriver) ClientConnected(cc ftpserver.ClientContext) (string, error) {
	d.controller.onClientConnected(cc)
	cc.SetDebug(true)
	return "Android GoShare Server Ready", nil
}

func (d *ftpDriver) ClientDisconnected(cc ftpserver.ClientContext) {
	d.controller.onClientDisconnected(cc)
}

func (d *ftpDriver) AuthUser(cc ftpserver.ClientContext, user, pass string) (ftpserver.ClientDriver, error) {
	if d.username != "" || d.password != "" {
		isAnon := strings.EqualFold(user, "anonymous") || user == ""
		if d.anonymousAllowed && isAnon {
			// Permitted anonymous login
		} else if user != d.username || pass != d.password {
			if l := d.controller.getListener(); l != nil {
				l.OnLogError(fmt.Sprintf("Auth failed for user %q from %s", user, cc.RemoteAddr().String()))
			}
			return nil, errors.New("530 Invalid username or password")
		}
	}

	d.controller.onClientAuthenticated(cc, user)

	baseFs := afero.NewBasePathFs(afero.NewOsFs(), d.rootDir)
	var effectiveFs afero.Fs = baseFs
	if d.readOnly {
		effectiveFs = afero.NewReadOnlyFs(baseFs)
	}

	return &loggingClientDriver{
		Fs:              effectiveFs,
		controller:      d.controller,
		bufferSizeBytes: d.bufferSizeBytes,
	}, nil
}

func (d *ftpDriver) GetTLSConfig() (*tls.Config, error) {
	if !d.enableFTPS || d.tlsConfig == nil {
		return nil, errors.New("FTPS / TLS is not enabled on this server")
	}
	return d.tlsConfig, nil
}

// loggingClientDriver wraps afero.Fs and implements:
// - ftpserver.ClientDriverExtensionFileList for Kodi-compatible Unix LIST mode normalization
// - ftpserver.ClientDriverExtentionFileTransfer for configurable buffer sizes, REST seek support, and streaming logs
type loggingClientDriver struct {
	afero.Fs
	controller      *ServerController
	bufferSizeBytes int
}

const maxVerboseDirEntries = 50

// ReadDir logs directory listings in verbose mode and normalizes mode bits (e.g. drwxr-xr-x).
func (cd *loggingClientDriver) ReadDir(name string) ([]os.FileInfo, error) {
	f, err := cd.Fs.Open(name)
	if err != nil {
		cd.controller.logEvent(fmt.Sprintf("❌ [FTP] ReadDir(%q) Open error: %v", name, err))
		return nil, err
	}
	defer f.Close()

	entries, err := f.Readdir(-1)
	if err != nil {
		cd.controller.logEvent(fmt.Sprintf("❌ [FTP] ReadDir(%q) Readdir error: %v", name, err))
		return nil, err
	}

	cd.controller.logEvent(fmt.Sprintf("[VERBOSE] 📁 ReadDir(%q): %d item(s) found", name, len(entries)))

	normalized := make([]os.FileInfo, len(entries))
	for i, entry := range entries {
		if i < maxVerboseDirEntries {
			itemType := "file"
			if entry.IsDir() {
				itemType = "DIR"
			}
			cd.controller.logEvent(fmt.Sprintf("[VERBOSE]    [%s] %s (%d bytes)", itemType, entry.Name(), entry.Size()))
		} else if i == maxVerboseDirEntries {
			cd.controller.logEvent(fmt.Sprintf("[VERBOSE]    ... and %d more item(s)", len(entries)-maxVerboseDirEntries))
		}

		normalized[i] = &standardFileInfo{FileInfo: entry}
	}

	return normalized, nil
}

func (cd *loggingClientDriver) Mkdir(name string, perm os.FileMode) error {
	err := cd.Fs.Mkdir(name, perm)
	if err != nil {
		cd.controller.logEvent(fmt.Sprintf("❌ [FTP] Mkdir %q failed: %v", name, err))
		return err
	}
	cd.controller.logEvent(fmt.Sprintf("📁 [FTP] Created directory %q", name))
	return nil
}

func (cd *loggingClientDriver) MkdirAll(path string, perm os.FileMode) error {
	err := cd.Fs.MkdirAll(path, perm)
	if err != nil {
		cd.controller.logEvent(fmt.Sprintf("❌ [FTP] MkdirAll %q failed: %v", path, err))
		return err
	}
	cd.controller.logEvent(fmt.Sprintf("📁 [FTP] Created directory %q", path))
	return nil
}

func (cd *loggingClientDriver) Remove(name string) error {
	err := cd.Fs.Remove(name)
	if err != nil {
		cd.controller.logEvent(fmt.Sprintf("❌ [FTP] Delete %q failed: %v", name, err))
		return err
	}
	cd.controller.logEvent(fmt.Sprintf("🗑️ [FTP] Deleted %q", name))
	return nil
}

func (cd *loggingClientDriver) RemoveAll(path string) error {
	err := cd.Fs.RemoveAll(path)
	if err != nil {
		cd.controller.logEvent(fmt.Sprintf("❌ [FTP] Delete %q failed: %v", path, err))
		return err
	}
	cd.controller.logEvent(fmt.Sprintf("🗑️ [FTP] Deleted %q", path))
	return nil
}

func (cd *loggingClientDriver) Rename(oldname, newname string) error {
	err := cd.Fs.Rename(oldname, newname)
	if err != nil {
		cd.controller.logEvent(fmt.Sprintf("❌ [FTP] Rename %q -> %q failed: %v", oldname, newname, err))
		return err
	}
	cd.controller.logEvent(fmt.Sprintf("✏️ [FTP] Renamed %q -> %q", oldname, newname))
	return nil
}

// GetHandle implements ftpserver.ClientDriverExtentionFileTransfer.
// This allows custom buffer size streaming, file offset seeking (REST),
// and detailed transfer progress logging.
func (cd *loggingClientDriver) GetHandle(name string, flags int, offset int64) (ftpserver.FileTransfer, error) {
	f, err := cd.Fs.OpenFile(name, flags, 0644)
	if err != nil {
		cd.controller.logEvent(fmt.Sprintf("❌ [FTP] OpenFile error (%s): %v", name, err))
		return nil, err
	}

	if offset > 0 {
		if _, err := f.Seek(offset, io.SeekStart); err != nil {
			cd.controller.logEvent(fmt.Sprintf("⚠️ [FTP] Seek offset %d failed (%s): %v", offset, name, err))
			_ = f.Close()
			return nil, err
		}
	}

	bufSize := cd.bufferSizeBytes
	if bufSize <= 0 {
		bufSize = 128 * 1024
	}

	isUpload := (flags & (os.O_WRONLY | os.O_RDWR | os.O_CREATE | os.O_APPEND)) != 0
	action := "File download"
	if isUpload {
		action = "File upload"
	}
	cd.controller.logEvent(fmt.Sprintf("▶️ [FTP] %s %q started", action, name))

	return &bufferedFileTransfer{
		file:       f,
		bufferSize: bufSize,
		controller: cd.controller,
		name:       name,
		isUpload:   isUpload,
		startTime:  time.Now(),
	}, nil
}

// bufferedFileTransfer wraps afero.File to implement ftpserver.FileTransfer,
// io.WriterTo, and io.ReaderFrom using the configured transfer buffer size.
type bufferedFileTransfer struct {
	file        afero.File
	bufferSize  int
	controller  *ServerController
	name        string
	isUpload    bool
	transferred int64
	startTime   time.Time
	errMu       sync.Mutex
	transferErr error
}

func (b *bufferedFileTransfer) recordError(err error) {
	if err == nil || errors.Is(err, io.EOF) {
		return
	}
	b.errMu.Lock()
	if b.transferErr == nil {
		b.transferErr = err
	}
	b.errMu.Unlock()
}

func (b *bufferedFileTransfer) Read(p []byte) (n int, err error) {
	n, err = b.file.Read(p)
	if n > 0 {
		atomic.AddInt64(&b.transferred, int64(n))
	}
	if err != nil && !errors.Is(err, io.EOF) {
		b.recordError(err)
	}
	return n, err
}

func (b *bufferedFileTransfer) Write(p []byte) (n int, err error) {
	n, err = b.file.Write(p)
	if n > 0 {
		atomic.AddInt64(&b.transferred, int64(n))
	}
	if err != nil {
		b.recordError(err)
	}
	return n, err
}

func (b *bufferedFileTransfer) Seek(offset int64, whence int) (int64, error) {
	return b.file.Seek(offset, whence)
}

func (b *bufferedFileTransfer) Close() error {
	err := b.file.Close()
	b.errMu.Lock()
	tErr := b.transferErr
	b.errMu.Unlock()
	if tErr == nil && err != nil {
		tErr = err
	}

	elapsed := time.Since(b.startTime).Seconds()
	total := atomic.LoadInt64(&b.transferred)
	speedMB := 0.0
	if elapsed > 0.001 && total > 0 {
		speedMB = (float64(total) / (1024.0 * 1024.0)) / elapsed
	}
	action := "File download"
	if b.isUpload {
		action = "File upload"
	}
	if tErr != nil {
		b.controller.logEvent(fmt.Sprintf("⚠️ [FTP] %s %q interrupted after %.2fs (%.2f MB/s, %d bytes): %v", action, b.name, elapsed, speedMB, total, tErr))
	} else {
		b.controller.logEvent(fmt.Sprintf("✅ [FTP] %s %q completed within %.2fs (%.2f MB/s, %d bytes)", action, b.name, elapsed, speedMB, total))
	}
	return err
}

// WriteTo implements io.WriterTo so io.Copy uses our custom buffer size for downloads.
func (b *bufferedFileTransfer) WriteTo(w io.Writer) (int64, error) {
	bufSize := b.bufferSize
	if bufSize <= 0 {
		bufSize = 128 * 1024
	}
	buf := make([]byte, bufSize)
	var total int64
	for {
		nr, er := b.file.Read(buf)
		if nr > 0 {
			nw, ew := w.Write(buf[:nr])
			if nw > 0 {
				total += int64(nw)
				atomic.AddInt64(&b.transferred, int64(nw))
			}
			if ew != nil {
				b.recordError(ew)
				return total, ew
			}
			if nr != nw {
				b.recordError(io.ErrShortWrite)
				return total, io.ErrShortWrite
			}
		}
		if er != nil {
			if er == io.EOF {
				return total, nil
			}
			b.recordError(er)
			return total, er
		}
	}
}

// ReadFrom implements io.ReaderFrom so io.Copy uses our custom buffer size for uploads.
func (b *bufferedFileTransfer) ReadFrom(r io.Reader) (int64, error) {
	bufSize := b.bufferSize
	if bufSize <= 0 {
		bufSize = 128 * 1024
	}
	buf := make([]byte, bufSize)
	var total int64
	for {
		nr, er := r.Read(buf)
		if nr > 0 {
			nw, ew := b.file.Write(buf[:nr])
			if nw > 0 {
				total += int64(nw)
				atomic.AddInt64(&b.transferred, int64(nw))
			}
			if ew != nil {
				b.recordError(ew)
				return total, ew
			}
			if nr != nw {
				b.recordError(io.ErrShortWrite)
				return total, io.ErrShortWrite
			}
		}
		if er != nil {
			if er == io.EOF {
				return total, nil
			}
			b.recordError(er)
			return total, er
		}
	}
}

// standardFileInfo ensures standard Unix permissions are exposed in FTP LIST
type standardFileInfo struct {
	os.FileInfo
}

func (s *standardFileInfo) Mode() os.FileMode {
	if s.FileInfo.IsDir() {
		return os.ModeDir | 0755
	}
	return 0644
}
