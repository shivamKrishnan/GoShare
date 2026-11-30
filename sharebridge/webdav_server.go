package sharebridge

import (
	"bufio"
	"bytes"
	"context"
	"crypto/subtle"
	"crypto/tls"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"mime"
	"net"
	"net/http"
	"net/url"
	"os"
	"path"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"sync"
	"time"

	"golang.org/x/net/webdav"
)

func init() {
	// Register essential media and document MIME types so that Android
	// and minimal Linux runtimes can stream and preview files properly.
	mediaMimeTypes := map[string]string{
		// Video
		".mp4":  "video/mp4",
		".m4v":  "video/mp4",
		".webm": "video/webm",
		".mkv":  "video/x-matroska",
		".mov":  "video/quicktime",
		".avi":  "video/x-msvideo",
		".ts":   "video/mp2t",
		".ogv":  "video/ogg",
		".flv":  "video/x-flv",
		// Audio
		".mp3":  "audio/mpeg",
		".wav":  "audio/wav",
		".ogg":  "audio/ogg",
		".oga":  "audio/ogg",
		".flac": "audio/flac",
		".m4a":  "audio/mp4",
		".aac":  "audio/aac",
		".opus": "audio/opus",
		".weba": "audio/webm",
		".wma":  "audio/x-ms-wma",
		// Images
		".webp": "image/webp",
		".svg":  "image/svg+xml",
		".bmp":  "image/bmp",
		".ico":  "image/x-icon",
		// Documents
		".pdf":  "application/pdf",
		".json": "application/json; charset=utf-8",
		".js":   "application/javascript; charset=utf-8",
		".css":  "text/css; charset=utf-8",
		".txt":  "text/plain; charset=utf-8",
		".md":   "text/plain; charset=utf-8",
	}
	for ext, mimeVal := range mediaMimeTypes {
		_ = mime.AddExtensionType(ext, mimeVal)
	}
}

// getMimeType maps a file path to its canonical MIME type for streaming and playback.
func getMimeType(filePath string) string {
	ext := strings.ToLower(filepath.Ext(filePath))
	switch ext {
	// Video
	case ".mp4", ".m4v":
		return "video/mp4"
	case ".webm":
		return "video/webm"
	case ".mkv":
		return "video/x-matroska"
	case ".mov":
		return "video/quicktime"
	case ".avi":
		return "video/x-msvideo"
	case ".ts":
		return "video/mp2t"
	case ".ogv":
		return "video/ogg"
	case ".flv":
		return "video/x-flv"
	// Audio
	case ".mp3":
		return "audio/mpeg"
	case ".wav":
		return "audio/wav"
	case ".ogg", ".oga":
		return "audio/ogg"
	case ".flac":
		return "audio/flac"
	case ".m4a":
		return "audio/mp4"
	case ".aac":
		return "audio/aac"
	case ".opus":
		return "audio/opus"
	case ".weba":
		return "audio/webm"
	case ".wma":
		return "audio/x-ms-wma"
	// Images
	case ".png":
		return "image/png"
	case ".jpg", ".jpeg":
		return "image/jpeg"
	case ".gif":
		return "image/gif"
	case ".webp":
		return "image/webp"
	case ".svg":
		return "image/svg+xml"
	case ".bmp":
		return "image/bmp"
	case ".ico":
		return "image/x-icon"
	// Documents & Text
	case ".pdf":
		return "application/pdf"
	case ".txt", ".log", ".md":
		return "text/plain; charset=utf-8"
	case ".json":
		return "application/json; charset=utf-8"
	case ".html", ".htm":
		return "text/html; charset=utf-8"
	case ".css":
		return "text/css; charset=utf-8"
	case ".js", ".mjs":
		return "application/javascript; charset=utf-8"
	case ".zip":
		return "application/zip"
	default:
		m := mime.TypeByExtension(ext)
		if m != "" {
			return m
		}
		return "application/octet-stream"
	}
}

// WebdavEventListener provides real-time log callbacks for WebDAV server activity.
// Exported for Gomobile binding into Android Kotlin.
type WebdavEventListener interface {
	OnWebdavLog(message string)
}

// WebdavServer encapsulates the WebDAV HTTP server runtime.
type WebdavServer struct {
	mu           sync.Mutex
	listener     net.Listener
	httpServer   *http.Server
	isRunning    bool
	listenPort   int
	rootDir      string
	username     string
	password     string
	readOnly     bool
	enableHttps  bool
	listenerMu   sync.RWMutex
	eventHandler WebdavEventListener
	activeIPs    sync.Map // string (IP) -> int64 (last seen unix)
	streamLogAt  sync.Map // string (clientIP|path) -> time.Time
}

var (
	defaultWebdavServerLock sync.Mutex
	defaultWebdavServer     = NewWebdavServer()
)

// NewWebdavServer creates a new instance of WebdavServer.
func NewWebdavServer() *WebdavServer {
	return &WebdavServer{}
}

// SetEventListener registers a listener for WebDAV server logs and status.
func (s *WebdavServer) SetEventListener(l WebdavEventListener) {
	s.listenerMu.Lock()
	defer s.listenerMu.Unlock()
	s.eventHandler = l
}

func (s *WebdavServer) logEvent(msg string) {
	s.listenerMu.RLock()
	l := s.eventHandler
	s.listenerMu.RUnlock()
	if l != nil {
		l.OnWebdavLog(msg)
	}
}

// Start boots the WebDAV server on the specified port using HTTP.
func (s *WebdavServer) Start(rootDir string, port int, username, password string, readOnly bool) error {
	return s.StartAdvanced(rootDir, port, username, password, readOnly, false)
}

// StartAdvanced boots the WebDAV server on the specified port with optional HTTPS encryption.
func (s *WebdavServer) StartAdvanced(rootDir string, port int, username, password string, readOnly bool, enableHttps bool) error {
	s.mu.Lock()

	if s.isRunning {
		s.mu.Unlock()
		return errors.New("WebDAV server is already running")
	}

	cleanRoot := filepath.Clean(strings.TrimSpace(rootDir))
	if cleanRoot == "" {
		s.mu.Unlock()
		return errors.New("root directory path cannot be empty")
	}

	fi, err := os.Stat(cleanRoot)
	if err != nil {
		s.mu.Unlock()
		return fmt.Errorf("cannot access shared directory %q: %w", cleanRoot, err)
	}
	if !fi.IsDir() {
		s.mu.Unlock()
		return fmt.Errorf("root path %q is not a directory", cleanRoot)
	}

	if port <= 0 {
		port = 8080
	}

	addr := fmt.Sprintf(":%d", port)
	rawListener, err := net.Listen("tcp", addr)
	if err != nil {
		s.mu.Unlock()
		return fmt.Errorf("failed to bind port %d: %w", port, err)
	}

	listener := rawListener
	if enableHttps {
		cert, certErr := getOrCreateTLSCert()
		if certErr != nil {
			_ = rawListener.Close()
			s.mu.Unlock()
			return fmt.Errorf("failed to initialize TLS certificate for WebDAV: %w", certErr)
		}
		tlsConf := &tls.Config{
			Certificates: []tls.Certificate{cert},
			MinVersion:   tls.VersionTLS12,
		}
		listener = tls.NewListener(rawListener, tlsConf)
	}

	s.listenPort = port
	s.rootDir = cleanRoot
	s.username = strings.TrimSpace(username)
	s.password = password
	s.readOnly = readOnly
	s.enableHttps = enableHttps
	s.listener = listener
	s.isRunning = true

	fs := webdav.Dir(cleanRoot)
	ls := webdav.NewMemLS()

	davHandler := &webdav.Handler{
		Prefix:     "",
		FileSystem: fs,
		LockSystem: ls,
		Logger: func(req *http.Request, logErr error) {
			if logErr != nil {
				if os.IsNotExist(logErr) {
					s.logEvent(fmt.Sprintf("[VERBOSE] ⚠️ [WebDAV] %s %s: %v", req.Method, req.URL.Path, logErr))
				} else {
					s.logEvent(fmt.Sprintf("⚠️ [WebDAV] %s %s: %v", req.Method, req.URL.Path, logErr))
				}
			}
		},
	}

	rootHandler := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		clientIP, _, _ := net.SplitHostPort(r.RemoteAddr)
		if clientIP == "" {
			clientIP = r.RemoteAddr
		}
		s.activeIPs.Store(clientIP, time.Now().Unix())

		cleanPath := path.Clean("/" + r.URL.Path)

		// Support /webdav and /dav aliases mapping transparently to root FileSystem
		effectiveReq := r
		for _, alias := range []string{"/webdav", "/dav"} {
			if cleanPath == alias || strings.HasPrefix(cleanPath, alias+"/") {
				trimmed := strings.TrimPrefix(cleanPath, alias)
				if trimmed == "" {
					trimmed = "/"
				}
				newURL := *r.URL
				newURL.Path = trimmed
				effectiveReq = r.WithContext(r.Context())
				effectiveReq.URL = &newURL
				cleanPath = trimmed
				break
			}
		}

		// 0. Read-safe multi-item ZIP download (allowed on both GET and POST even in Read-Only mode)
		if (r.Method == http.MethodGet || r.Method == http.MethodPost) && r.URL.Query().Get("action") == "zip_selected" {
			handleSelectedZipDownload(w, r, fs, cleanPath)
			return
		}

		// 1. Read-Only Protection
		if s.readOnly {
			switch r.Method {
			case http.MethodPut, http.MethodDelete, "MKCOL", "MOVE", "COPY", "PROPPATCH":
				http.Error(w, "Forbidden: Server is in Read-Only mode", http.StatusForbidden)
				s.logEvent(fmt.Sprintf("⛔ [WebDAV] 403 Forbidden (Read-Only) %s %s from %s", r.Method, r.URL.Path, clientIP))
				return
			case http.MethodPost:
				http.Error(w, "Forbidden: Server is in Read-Only mode", http.StatusForbidden)
				s.logEvent(fmt.Sprintf("⛔ [WebDAV] 403 Forbidden (Read-Only) POST %s from %s", cleanPath, clientIP))
				return
			case "LOCK":
				http.Error(w, "Forbidden: Server is in Read-Only mode", http.StatusForbidden)
				s.logEvent(fmt.Sprintf("⛔ [WebDAV] 403 Forbidden (Read-Only LOCK) %s from %s", cleanPath, clientIP))
				return
			}
		}

		// 2. Handle Browser Form Actions (Upload, Mkdir, Delete, Download Folder/Zip)
		if r.Method == http.MethodPost && !s.readOnly {
			contentType := r.Header.Get("Content-Type")
			if strings.HasPrefix(contentType, "multipart/form-data") ||
				strings.HasPrefix(contentType, "application/x-www-form-urlencoded") ||
				strings.HasPrefix(contentType, "application/json") ||
				r.URL.Query().Get("action") != "" {
				handleWebActions(w, r, fs, cleanPath)
				return
			}
		}

		// 3. Subtitles, Folder Downloads (ZIP & One-by-One listing), Transfers & Metadata
		if r.Method == http.MethodGet {
			action := r.URL.Query().Get("action")
			switch action {
			case "zip", "download_zip":
				handleZipDownload(w, r, fs, cleanPath)
				return
			case "folder_files":
				handleFolderFilesList(w, r, fs, cleanPath)
				return
			case "subtitles":
				handleSubtitlesQuery(w, r, fs, cleanPath)
				return
			case "vtt":
				handleSrtToVtt(w, r, fs, cleanPath)
				return
			case "embedded_vtt":
				handleEmbeddedSubtitleVtt(w, r, fs, cleanPath)
				return
			case "play":
				s.logEvent(fmt.Sprintf("[VERBOSE] 🌐 [WebDAV Player] GET %s (%s)", cleanPath, clientIP))
				renderStandalonePlayerUI(w, r, fs, cleanPath, s.readOnly, s.enableHttps)
				return
			case "upload_status":
				handleUploadStatus(w, r, fs, cleanPath)
				return
			}
			if r.URL.Query().Get("format") == "vtt" {
				handleSrtToVtt(w, r, fs, cleanPath)
				return
			}
			if r.URL.Query().Get("download") == "zip" {
				handleZipDownload(w, r, fs, cleanPath)
				return
			}
		}

		// 4. Browser Directory UI Explorer & High-Performance File Streaming
		if r.Method == http.MethodGet || r.Method == http.MethodHead {
			fi, statErr := fs.Stat(r.Context(), cleanPath)
			if statErr == nil {
				if fi.IsDir() {
					if r.Method == http.MethodGet {
						s.logEvent(fmt.Sprintf("[VERBOSE] 🌐 [WebDAV UI] GET %s (%s)", cleanPath, clientIP))
						renderDirectoryUI(w, r, fs, cleanPath, s.readOnly, s.enableHttps)
						return
					}
					// HEAD on directory
					w.Header().Set("Content-Type", "text/html; charset=utf-8")
					w.WriteHeader(http.StatusOK)
					return
				}

				// Regular file: serve with full HTTP Range streaming support
				s.serveStreamingFile(w, r, fs, cleanPath, fi, clientIP)
				return
			}
			if cleanPath == "/favicon.ico" {
				serveDefaultFavicon(w, r)
				s.logRequest(r.Method, r.URL.Path, http.StatusOK, clientIP, r.UserAgent())
				return
			}
		}

		// 5. Standard WebDAV execution for write & WebDAV protocol methods (PUT, MKCOL, PROPFIND, etc.)
		isUpload := (r.Method == http.MethodPut)
		start := time.Now()

		if isUpload {
			s.logEvent(fmt.Sprintf("▶️ [WebDAV] File upload %q started from %s", cleanPath, clientIP))
		}

		rec := &webdavStatusRecorder{ResponseWriter: w, status: http.StatusOK}
		davHandler.ServeHTTP(rec, effectiveReq)

		elapsed := time.Since(start).Seconds()
		if rec.status < 400 {
			switch r.Method {
			case http.MethodPut:
				uploadSize := r.ContentLength
				if uploadSize < 0 {
					uploadSize = 0
				}
				speedMB := 0.0
				if elapsed > 0.05 && uploadSize > 0 {
					speedMB = (float64(uploadSize) / (1024.0 * 1024.0)) / elapsed
				}
				s.logEvent(fmt.Sprintf("✅ [WebDAV] File upload %q completed within %.2fs (%.2f MB/s, %d bytes)", cleanPath, elapsed, speedMB, uploadSize))
			case "MKCOL":
				s.logEvent(fmt.Sprintf("📁 [WebDAV] Created directory %q (%s)", cleanPath, clientIP))
			case http.MethodDelete:
				s.logEvent(fmt.Sprintf("🗑️ [WebDAV] Deleted %q (%s)", cleanPath, clientIP))
			case "MOVE":
				dst := r.Header.Get("Destination")
				if u, uErr := url.Parse(dst); uErr == nil && u.Path != "" {
					dst = u.Path
				}
				s.logEvent(fmt.Sprintf("✏️ [WebDAV] Moved %q -> %q (%s)", cleanPath, dst, clientIP))
			case "COPY":
				dst := r.Header.Get("Destination")
				if u, uErr := url.Parse(dst); uErr == nil && u.Path != "" {
					dst = u.Path
				}
				s.logEvent(fmt.Sprintf("📋 [WebDAV] Copied %q -> %q (%s)", cleanPath, dst, clientIP))
			}
		}

		// Real-time verbose logging of raw HTTP/WebDAV requests
		s.logRequest(r.Method, r.URL.Path, rec.status, clientIP, r.UserAgent())
	})

	// Wrap rootHandler with Basic Authentication middleware
	authHandler := s.basicAuthMiddleware(s.username, s.password, rootHandler)

	srv := &http.Server{
		Addr:              addr,
		Handler:           authHandler,
		ReadHeaderTimeout: 30 * time.Second,
		IdleTimeout:       120 * time.Second,
	}
	s.httpServer = srv
	s.mu.Unlock()

	protoLabel := "HTTP"
	if enableHttps {
		protoLabel = "HTTPS"
	}
	s.logEvent(fmt.Sprintf("🚀 [WebDAV] Server started on %s port %d (Path: %s, Read-Only: %t)", protoLabel, port, cleanRoot, readOnly))

	go func() {
		if err := srv.Serve(listener); err != nil && !errors.Is(err, http.ErrServerClosed) {
			s.logEvent(fmt.Sprintf("❌ [WebDAV] Server error: %v", err))
		}
	}()

	return nil
}

type SubtitleTrack struct {
	Title string `json:"title"`
	URL   string `json:"url"`
	Lang  string `json:"lang"`
	Label string `json:"label"`
}

func handleSubtitlesQuery(w http.ResponseWriter, r *http.Request, fs webdav.FileSystem, videoCleanPath string) {
	ctx := r.Context()
	tracks := []SubtitleTrack{}
	dirPath := path.Dir(videoCleanPath)
	var entries []os.FileInfo
	if dirFile, err := fs.OpenFile(ctx, dirPath, os.O_RDONLY, 0); err == nil {
		entries, _ = dirFile.Readdir(0)
		_ = dirFile.Close()
	}

	videoBase := strings.TrimSuffix(path.Base(videoCleanPath), path.Ext(videoCleanPath))

	for _, entry := range entries {
		if entry.IsDir() {
			continue
		}
		name := entry.Name()
		ext := strings.ToLower(path.Ext(name))
		if ext != ".srt" && ext != ".vtt" && ext != ".ass" && ext != ".ssa" {
			continue
		}

		nameWithoutExt := strings.TrimSuffix(name, ext)
		if strings.HasPrefix(nameWithoutExt, videoBase) || strings.EqualFold(nameWithoutExt, videoBase) || len(entries) <= 20 {
			subURL := path.Join(dirPath, name)
			if !strings.HasPrefix(subURL, "/") {
				subURL = "/" + subURL
			}
			trackURL := (&url.URL{Path: subURL}).EscapedPath()
			if ext == ".srt" || ext == ".ass" || ext == ".ssa" {
				trackURL += "?action=vtt"
			}

			lang := "en"
			label := name
			lowerName := strings.ToLower(name)
			switch {
			case strings.Contains(lowerName, ".en.") || strings.Contains(lowerName, ".eng.") || strings.Contains(lowerName, "english"):
				lang = "en"
				label = "English"
			case strings.Contains(lowerName, ".es.") || strings.Contains(lowerName, ".spa.") || strings.Contains(lowerName, "spanish"):
				lang = "es"
				label = "Spanish"
			case strings.Contains(lowerName, ".fr.") || strings.Contains(lowerName, ".fre.") || strings.Contains(lowerName, "french"):
				lang = "fr"
				label = "French"
			case strings.Contains(lowerName, ".de.") || strings.Contains(lowerName, ".ger.") || strings.Contains(lowerName, "german"):
				lang = "de"
				label = "German"
			case strings.Contains(lowerName, ".hi.") || strings.Contains(lowerName, "hindi"):
				lang = "hi"
				label = "Hindi"
			case strings.Contains(lowerName, ".ja.") || strings.Contains(lowerName, ".jpn.") || strings.Contains(lowerName, "japanese"):
				lang = "ja"
				label = "Japanese"
			case strings.Contains(lowerName, ".zh.") || strings.Contains(lowerName, ".chi.") || strings.Contains(lowerName, "chinese"):
				lang = "zh"
				label = "Chinese"
			}

			tracks = append(tracks, SubtitleTrack{
				Title: name,
				URL:   trackURL,
				Lang:  lang,
				Label: label,
			})
		}
	}

	tracks = appendEmbeddedSubtitleTracks(tracks, r, fs, videoCleanPath)

	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Set("Access-Control-Allow-Origin", "*")
	_ = json.NewEncoder(w).Encode(tracks)
}

var srtTimeRegex = regexp.MustCompile(`(\d{2}:\d{2}:\d{2}),(\d{3})\s*-->\s*(\d{2}:\d{2}:\d{2}),(\d{3})`)

func handleSrtToVtt(w http.ResponseWriter, r *http.Request, fs webdav.FileSystem, cleanPath string) {
	ctx := r.Context()
	f, err := fs.OpenFile(ctx, cleanPath, os.O_RDONLY, 0)
	if err != nil {
		http.Error(w, "Subtitle not found", http.StatusNotFound)
		return
	}
	defer f.Close()

	data, err := io.ReadAll(f)
	if err != nil {
		http.Error(w, "Failed to read subtitle", http.StatusInternalServerError)
		return
	}

	ext := strings.ToLower(path.Ext(cleanPath))
	if ext == "" {
		ext = ".srt"
	}
	vtt, convErr := convertExternalSubtitleToVTT(data, ext)
	if convErr != nil || strings.TrimSpace(vtt) == "" {
		var buf bytes.Buffer
		buf.WriteString("WEBVTT - GoShare Stream\n\n")
		scanner := bufio.NewScanner(bytes.NewReader(data))
		for scanner.Scan() {
			line := scanner.Text()
			if srtTimeRegex.MatchString(line) {
				line = srtTimeRegex.ReplaceAllString(line, "${1}.${2} --> ${3}.${4}")
			}
			line = assAnyBraceRegex.ReplaceAllString(line, "")
			buf.WriteString(line)
			buf.WriteString("\n")
		}
		vtt = buf.String()
	}

	w.Header().Set("Content-Type", "text/vtt; charset=utf-8")
	w.Header().Set("Access-Control-Allow-Origin", "*")
	w.Header().Set("Cache-Control", "public, max-age=3600")
	w.WriteHeader(http.StatusOK)
	_, _ = w.Write([]byte(vtt))
}

func isMediaFile(filePath string) bool {
	ext := strings.ToLower(filepath.Ext(filePath))
	switch ext {
	case ".mp4", ".m4v", ".webm", ".mkv", ".mov", ".avi", ".ts", ".ogv", ".flv",
		".mp3", ".wav", ".ogg", ".oga", ".flac", ".m4a", ".aac", ".opus", ".weba", ".wma":
		return true
	default:
		return false
	}
}

func minInt64(a, b int64) int64 {
	if a < b {
		return a
	}
	return b
}

func (s *WebdavServer) shouldLogStreamStart(clientIP, cleanPath string) bool {
	key := clientIP + "|" + cleanPath
	now := time.Now()
	if prev, ok := s.streamLogAt.Load(key); ok {
		if ts, ok := prev.(time.Time); ok && now.Sub(ts) < 10*time.Second {
			return false
		}
	}
	s.streamLogAt.Store(key, now)
	return true
}

// serveStreamingFile streams files with adaptive clamped HTTP 206 Partial Content range support (Kodi-like chunking),
// explicit MIME types, and progressive byte seeking without downloading the whole file.
func (s *WebdavServer) serveStreamingFile(w http.ResponseWriter, r *http.Request, fs webdav.FileSystem, cleanPath string, fi os.FileInfo, clientIP string) {
	ctx := r.Context()
	f, err := fs.OpenFile(ctx, cleanPath, os.O_RDONLY, 0)
	if err != nil {
		http.Error(w, fmt.Sprintf("Failed to open file: %v", err), http.StatusNotFound)
		s.logEvent(fmt.Sprintf("⚠️ [WebDAV] Failed to open %q for %s: %v", cleanPath, clientIP, err))
		return
	}
	defer f.Close()

	fileName := fi.Name()
	mimeType := getMimeType(cleanPath)
	totalSize := fi.Size()

	// Handle HEAD requests immediately without transferring data
	if r.Method == http.MethodHead {
		w.Header().Set("Accept-Ranges", "bytes")
		w.Header().Set("Content-Type", mimeType)
		w.Header().Set("Content-Length", strconv.FormatInt(totalSize, 10))
		w.WriteHeader(http.StatusOK)
		s.logEvent(fmt.Sprintf("[VERBOSE] 🌐 [WebDAV] HEAD %s -> 200 (%s, %d bytes)", cleanPath, clientIP, totalSize))
		return
	}

	q := r.URL.Query()
	isDownload := q.Get("download") == "1" || q.Get("action") == "download"
	isMedia := isMediaFile(cleanPath)
	rangeHeader := r.Header.Get("Range")

	// If explicit download, non-media file, or no Range header specified (full file GET by clients/downloads),
	// serve standard whole file with HTTP 200 OK
	if isDownload || !isMedia || rangeHeader == "" {
		if isDownload {
			w.Header().Set("Content-Disposition", fmt.Sprintf("attachment; filename=%q; filename*=UTF-8''%s", fileName, url.PathEscape(fileName)))
			w.Header().Set("X-Content-Type-Options", "nosniff")
			w.Header().Set("Referrer-Policy", "no-referrer")
		} else {
			w.Header().Set("Content-Disposition", fmt.Sprintf("inline; filename=%q", fileName))
		}
		w.Header().Set("Accept-Ranges", "bytes")
		w.Header().Set("Content-Type", mimeType)
		w.Header().Set("X-Content-Type-Options", "nosniff")

		start := time.Now()
		s.logEvent(fmt.Sprintf("▶️ [WebDAV] File download %q started (%s)", cleanPath, clientIP))
		rec := &webdavStatusRecorder{ResponseWriter: w, status: http.StatusOK}
		http.ServeContent(rec, r, fileName, fi.ModTime(), f)

		elapsed := time.Since(start).Seconds()
		transferred := rec.bytesWritten
		speedMB := 0.0
		if elapsed > 0.05 && transferred > 0 {
			speedMB = (float64(transferred) / (1024.0 * 1024.0)) / elapsed
		}
		s.logEvent(fmt.Sprintf("✅ [WebDAV] File download %q completed within %.2fs (%.2f MB/s, %d bytes)", cleanPath, elapsed, speedMB, transferred))
		return
	}

	// Media progressive streaming: Kodi-style clamped chunk range streaming
	// 3 MB chunk size: buffers 5-10s of 1080p buffer in <30ms, without flooding the network
	const maxChunkSize int64 = 3 * 1024 * 1024

	var start, end int64
	isRange := false

	if rangeHeader != "" {
		isRange = true
		rangeVal := strings.TrimSpace(strings.TrimPrefix(rangeHeader, "bytes="))
		if idx := strings.Index(rangeVal, ","); idx != -1 {
			rangeVal = rangeVal[:idx]
		}
		parts := strings.Split(rangeVal, "-")
		if len(parts) == 2 {
			startStr := strings.TrimSpace(parts[0])
			endStr := strings.TrimSpace(parts[1])
			if startStr != "" && endStr != "" {
				sVal, err1 := strconv.ParseInt(startStr, 10, 64)
				eVal, err2 := strconv.ParseInt(endStr, 10, 64)
				if err1 != nil || err2 != nil || sVal > eVal || sVal >= totalSize {
					w.Header().Set("Content-Range", fmt.Sprintf("bytes */%d", totalSize))
					http.Error(w, "Requested Range Not Satisfiable", http.StatusRequestedRangeNotSatisfiable)
					return
				}
				start = sVal
				end = eVal
				if end >= totalSize {
					end = totalSize - 1
				}
				if end-start+1 > maxChunkSize {
					end = start + maxChunkSize - 1
				}
			} else if startStr != "" && endStr == "" {
				sVal, err := strconv.ParseInt(startStr, 10, 64)
				if err != nil || sVal >= totalSize {
					w.Header().Set("Content-Range", fmt.Sprintf("bytes */%d", totalSize))
					http.Error(w, "Requested Range Not Satisfiable", http.StatusRequestedRangeNotSatisfiable)
					return
				}
				start = sVal
				end = start + maxChunkSize - 1
				if end >= totalSize {
					end = totalSize - 1
				}
			} else if startStr == "" && endStr != "" {
				suffix, err := strconv.ParseInt(endStr, 10, 64)
				if err != nil {
					w.Header().Set("Content-Range", fmt.Sprintf("bytes */%d", totalSize))
					http.Error(w, "Requested Range Not Satisfiable", http.StatusRequestedRangeNotSatisfiable)
					return
				}
				if suffix > maxChunkSize {
					suffix = maxChunkSize
				}
				start = totalSize - suffix
				if start < 0 {
					start = 0
				}
				end = totalSize - 1
			} else {
				start = 0
				end = minInt64(maxChunkSize-1, totalSize-1)
			}
		} else {
			start = 0
			end = minInt64(maxChunkSize-1, totalSize-1)
		}
	} else {
		// No Range header specified by player: return first 3 MB chunk or whole file if smaller
		if totalSize <= maxChunkSize {
			w.Header().Set("Content-Length", strconv.FormatInt(totalSize, 10))
			w.Header().Set("Content-Type", mimeType)
			w.Header().Set("Accept-Ranges", "bytes")
			w.Header().Set("Content-Disposition", fmt.Sprintf("inline; filename=%q", fileName))
			w.WriteHeader(http.StatusOK)

			dlStart := time.Now()
			s.logEvent(fmt.Sprintf("▶️ [WebDAV] File download %q started (%s)", cleanPath, clientIP))
			written, _ := io.Copy(w, f)
			elapsed := time.Since(dlStart).Seconds()
			speedMB := 0.0
			if elapsed > 0.05 && written > 0 {
				speedMB = (float64(written) / (1024.0 * 1024.0)) / elapsed
			}
			s.logEvent(fmt.Sprintf("✅ [WebDAV] File download %q completed within %.2fs (%.2f MB/s, %d bytes)", cleanPath, elapsed, speedMB, written))
			return
		}
		isRange = true
		start = 0
		end = maxChunkSize - 1
	}

	chunkLen := end - start + 1
	if _, seekErr := f.Seek(start, io.SeekStart); seekErr != nil {
		http.Error(w, "Failed to seek media stream", http.StatusInternalServerError)
		return
	}

	w.Header().Set("Accept-Ranges", "bytes")
	w.Header().Set("Content-Type", mimeType)
	w.Header().Set("Content-Range", fmt.Sprintf("bytes %d-%d/%d", start, end, totalSize))
	w.Header().Set("Content-Length", strconv.FormatInt(chunkLen, 10))
	w.Header().Set("Content-Disposition", fmt.Sprintf("inline; filename=%q", fileName))
	w.Header().Set("Cache-Control", "no-cache")
	w.WriteHeader(http.StatusPartialContent)

	if start == 0 && chunkLen > 1024 && s.shouldLogStreamStart(clientIP, cleanPath) {
		s.logEvent(fmt.Sprintf("▶️ [WebDAV] Streaming media %q (%d bytes) to %s", fileName, totalSize, clientIP))
	}

	if isRange && start > 0 {
		s.logEvent(fmt.Sprintf("[VERBOSE] 📡 [WebDAV] Seek chunk %q (bytes %d-%d/%d, %d bytes) for %s", fileName, start, end, totalSize, chunkLen, clientIP))
	} else {
		s.logEvent(fmt.Sprintf("[VERBOSE] 📡 [WebDAV] Stream chunk %q (bytes %d-%d/%d, %d bytes) for %s", fileName, start, end, totalSize, chunkLen, clientIP))
	}

	_, _ = io.CopyN(w, f, chunkLen)
}

// Stop shuts down the WebDAV server gracefully.
func (s *WebdavServer) Stop() error {
	s.mu.Lock()

	if !s.isRunning {
		s.mu.Unlock()
		return nil
	}

	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()

	var err error
	if s.httpServer != nil {
		err = s.httpServer.Shutdown(ctx)
	} else if s.listener != nil {
		err = s.listener.Close()
	}

	s.isRunning = false
	s.httpServer = nil
	s.listener = nil
	s.mu.Unlock()

	s.logEvent("🛑 [WebDAV] Server stopped cleanly")
	return err
}

// IsRunning reports whether the WebDAV server is currently listening.
func (s *WebdavServer) IsRunning() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.isRunning
}

// IsHTTPS reports whether the current WebDAV server instance uses HTTPS.
func (s *WebdavServer) IsHTTPS() bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.isRunning && s.enableHttps
}

// GetPort returns the current active listening port.
func (s *WebdavServer) GetPort() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.listenPort
}

// GetActiveClientsCount returns the count of active unique client IPs seen in the last 60 seconds.
func (s *WebdavServer) GetActiveClientsCount() int {
	cutoff := time.Now().Unix() - 60
	count := 0
	s.activeIPs.Range(func(key, value any) bool {
		lastSeen, ok := value.(int64)
		if ok && lastSeen >= cutoff {
			count++
		} else {
			s.activeIPs.Delete(key)
		}
		return true
	})
	return count
}

func (s *WebdavServer) logRequest(method, reqPath string, status int, clientIP, userAgent string) {
	shortUA := userAgent
	if len(shortUA) > 30 {
		shortUA = shortUA[:30] + "..."
	}
	if status >= 400 && status != http.StatusNotFound {
		s.logEvent(fmt.Sprintf("❌ [WebDAV] %s %s -> %d (%s, %s)", method, reqPath, status, clientIP, shortUA))
		return
	}
	s.logEvent(fmt.Sprintf("[VERBOSE] 🌐 [WebDAV] %s %s -> %d (%s, %s)", method, reqPath, status, clientIP, shortUA))
}

const defaultFaviconSVG = `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 32 32"><rect width="32" height="32" rx="7" fill="#238636"/><text x="16" y="21.5" font-family="monospace" font-size="15" font-weight="bold" text-anchor="middle" fill="#ffffff">GS</text></svg>`

func serveDefaultFavicon(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "image/svg+xml")
	w.Header().Set("Cache-Control", "public, max-age=86400")
	w.Header().Set("Content-Length", strconv.Itoa(len(defaultFaviconSVG)))
	w.WriteHeader(http.StatusOK)
	if r.Method != http.MethodHead {
		_, _ = w.Write([]byte(defaultFaviconSVG))
	}
}

// basicAuthMiddleware enforces HTTP Basic Authentication if credentials are configured.
func (s *WebdavServer) basicAuthMiddleware(expectedUser, expectedPass string, next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if expectedUser == "" && expectedPass == "" {
			next.ServeHTTP(w, r)
			return
		}

		user, pass, ok := r.BasicAuth()
		if !ok {
			w.Header().Set("WWW-Authenticate", `Basic realm="GoShare WebDAV"`)
			http.Error(w, "Unauthorized", http.StatusUnauthorized)
			clientIP, _, _ := net.SplitHostPort(r.RemoteAddr)
			if clientIP == "" {
				clientIP = r.RemoteAddr
			}
			s.logEvent(fmt.Sprintf("[VERBOSE] 🔐 [WebDAV] Auth challenge sent to %s for %s", clientIP, r.URL.Path))
			return
		}
		if subtle.ConstantTimeCompare([]byte(user), []byte(expectedUser)) != 1 ||
			subtle.ConstantTimeCompare([]byte(pass), []byte(expectedPass)) != 1 {
			w.Header().Set("WWW-Authenticate", `Basic realm="GoShare WebDAV"`)
			http.Error(w, "Unauthorized: Invalid credentials", http.StatusUnauthorized)
			clientIP, _, _ := net.SplitHostPort(r.RemoteAddr)
			if clientIP == "" {
				clientIP = r.RemoteAddr
			}
			s.logEvent(fmt.Sprintf("🔒 [WebDAV] 401 Invalid credentials from %s for %s", clientIP, r.URL.Path))
			return
		}

		next.ServeHTTP(w, r)
	})
}

type webdavStatusRecorder struct {
	http.ResponseWriter
	status       int
	bytesWritten int64
}

func (r *webdavStatusRecorder) WriteHeader(status int) {
	r.status = status
	r.ResponseWriter.WriteHeader(status)
}

func (r *webdavStatusRecorder) Write(b []byte) (int, error) {
	n, err := r.ResponseWriter.Write(b)
	r.bytesWritten += int64(n)
	return n, err
}

// Gomobile global wrapper functions
func StartWebDAVServer(rootDir string, port int, username, password string, readOnly bool) error {
	return StartWebDAVServerAdvanced(rootDir, port, username, password, readOnly, false)
}

func StartWebDAVServerAdvanced(rootDir string, port int, username, password string, readOnly bool, enableHttps bool) error {
	defaultWebdavServerLock.Lock()
	srv := defaultWebdavServer
	defaultWebdavServerLock.Unlock()
	return srv.StartAdvanced(rootDir, port, username, password, readOnly, enableHttps)
}

func StopWebDAVServer() error {
	defaultWebdavServerLock.Lock()
	srv := defaultWebdavServer
	defaultWebdavServerLock.Unlock()
	return srv.Stop()
}

func IsWebDAVServerRunning() bool {
	defaultWebdavServerLock.Lock()
	srv := defaultWebdavServer
	defaultWebdavServerLock.Unlock()
	return srv.IsRunning()
}

func IsWebDAVServerHTTPS() bool {
	defaultWebdavServerLock.Lock()
	srv := defaultWebdavServer
	defaultWebdavServerLock.Unlock()
	return srv.IsHTTPS()
}

func GetWebDAVServerPort() int {
	defaultWebdavServerLock.Lock()
	srv := defaultWebdavServer
	defaultWebdavServerLock.Unlock()
	return srv.GetPort()
}

func GetWebDAVActiveClientsCount() int {
	return defaultWebdavServer.GetActiveClientsCount()
}

func SetWebDAVEventListener(l WebdavEventListener) {
	defaultWebdavServer.SetEventListener(l)
}
