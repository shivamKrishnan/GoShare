package sharebridge

import (
	"archive/zip"
	"context"
	_ "embed"
	"encoding/json"
	"fmt"
	"html/template"
	"io"
	"mime"
	"net/http"
	"net/url"
	"os"
	"path"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"golang.org/x/net/webdav"
)

// fileItem represents a single entry in the directory listing.
type fileItem struct {
	Name          string    `json:"name"`
	URL           string    `json:"url"`
	IsDir         bool      `json:"isDir"`
	SizeFormatted string    `json:"sizeFormatted"`
	SizeBytes     int64     `json:"sizeBytes"`
	ModTime       string    `json:"modTime"`
	ModTimeRaw    time.Time `json:"modTimeRaw"`
	ModTimeUnix   int64     `json:"modTimeUnix"`
	IconType      string    `json:"iconType"` // "folder", "image", "video", "audio", "archive", "code", "document"
	IsMedia       bool      `json:"isMedia"`
	IsImage       bool      `json:"isImage"`
}

// breadcrumb represents a segment in the breadcrumb navigation.
type breadcrumb struct {
	Name      string `json:"name"`
	URL       string `json:"url"`
	IsCurrent bool   `json:"isCurrent"`
}

// pageData contains the data passed to the directory explorer template.
type pageData struct {
	CurrentPath    string       `json:"currentPath"`
	CurrentURL     string       `json:"currentUrl"`
	Breadcrumbs    []breadcrumb `json:"breadcrumbs"`
	ParentURL      string       `json:"parentUrl"`
	HasParent      bool         `json:"hasParent"`
	Items          []fileItem   `json:"items"`
	ItemCount      int          `json:"itemCount"`
	TotalSize      string       `json:"totalSize"`
	ReadOnly       bool         `json:"readOnly"`
	IsHTTPS        bool         `json:"isHttps"`
	StandaloneMode bool         `json:"standaloneMode,omitempty"`
	AutoPlayURL    string       `json:"autoPlayUrl,omitempty"`
	AutoPlayName   string       `json:"autoPlayName,omitempty"`
	AutoPlayType   string       `json:"autoPlayType,omitempty"`
	AutoPlaySize   string       `json:"autoPlaySize,omitempty"`
	AutoPlayTime   int64        `json:"autoPlayTime,omitempty"`
	AutoPlaySub    int          `json:"autoPlaySub"`
	BackFolderURL  string       `json:"backFolderUrl,omitempty"`
}

func formatBytes(b int64) string {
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

func getIconType(name string, isDir bool) string {
	if isDir {
		return "folder"
	}
	ext := strings.ToLower(filepath.Ext(name))
	switch ext {
	case ".png", ".jpg", ".jpeg", ".gif", ".webp", ".svg", ".bmp", ".ico":
		return "image"
	case ".mp4", ".m4v", ".webm", ".mkv", ".mov", ".avi", ".mts", ".ogv", ".flv":
		return "video"
	case ".mp3", ".wav", ".ogg", ".flac", ".m4a", ".aac", ".opus", ".weba", ".wma":
		return "audio"
	case ".zip", ".tar", ".gz", ".tgz", ".rar", ".7z", ".bz2", ".xz":
		return "archive"
	case ".go", ".kt", ".java", ".py", ".js", ".ts", ".html", ".css", ".json", ".xml", ".yml", ".yaml", ".sh", ".c", ".cpp", ".rs":
		return "code"
	default:
		return "document"
	}
}

// buildBreadcrumbs splits the current URL path into clickable segments.
func escapeURLPath(p string) string {
	if p == "" {
		return "/"
	}
	return (&url.URL{Path: p}).EscapedPath()
}

func buildBreadcrumbs(urlPath string) []breadcrumb {
	clean := path.Clean("/" + urlPath)
	if clean == "/" {
		return []breadcrumb{{Name: "~", URL: "/", IsCurrent: true}}
	}

	parts := strings.Split(strings.Trim(clean, "/"), "/")
	crumbs := []breadcrumb{{Name: "~", URL: "/", IsCurrent: false}}

	accum := ""
	for _, part := range parts {
		if part == "" {
			continue
		}
		accum += "/" + part
		crumbs = append(crumbs, breadcrumb{
			Name:      part,
			URL:       escapeURLPath(accum + "/"),
			IsCurrent: false,
		})
	}
	if len(crumbs) > 0 {
		crumbs[len(crumbs)-1].IsCurrent = true
	}
	return crumbs
}

// renderDirectoryUI lists the contents of a directory via the webdav.FileSystem
// and serves the modern Open WebUI-inspired HTML interface.
func renderDirectoryUI(w http.ResponseWriter, r *http.Request, fs webdav.FileSystem, reqPath string, readOnly bool, isHTTPS bool) {
	ctx := r.Context()
	cleanPath := path.Clean("/" + reqPath)
	urlPath := path.Clean("/" + r.URL.Path)

	dirFile, err := fs.OpenFile(ctx, cleanPath, os.O_RDONLY, 0)
	if err != nil {
		http.Error(w, fmt.Sprintf("Failed to open directory: %v", err), http.StatusInternalServerError)
		return
	}
	defer dirFile.Close()

	fileInfos, err := dirFile.Readdir(-1)
	if err != nil && err != io.EOF {
		http.Error(w, fmt.Sprintf("Failed to read directory contents: %v", err), http.StatusInternalServerError)
		return
	}

	// Sort entries: directories first (alphabetical), then files (alphabetical)
	sort.Slice(fileInfos, func(i, j int) bool {
		if fileInfos[i].IsDir() != fileInfos[j].IsDir() {
			return fileInfos[i].IsDir()
		}
		return strings.ToLower(fileInfos[i].Name()) < strings.ToLower(fileInfos[j].Name())
	})

	var items []fileItem
	var totalBytes int64

	for _, fi := range fileInfos {
		name := fi.Name()
		if strings.HasSuffix(name, ".goshare.part") {
			continue
		}
		itemRawPath := path.Join(urlPath, name)
		if fi.IsDir() {
			itemRawPath += "/"
		} else {
			totalBytes += fi.Size()
		}
		itemURL := escapeURLPath(itemRawPath)

		sizeStr := "-"
		if !fi.IsDir() {
			sizeStr = formatBytes(fi.Size())
		}

		iconType := getIconType(name, fi.IsDir())
		items = append(items, fileItem{
			Name:          name,
			URL:           itemURL,
			IsDir:         fi.IsDir(),
			SizeFormatted: sizeStr,
			SizeBytes:     fi.Size(),
			ModTime:       fi.ModTime().Format("2006-01-02 15:04"),
			ModTimeRaw:    fi.ModTime(),
			ModTimeUnix:   fi.ModTime().Unix(),
			IconType:      iconType,
			IsMedia:       iconType == "video" || iconType == "audio",
			IsImage:       iconType == "image",
		})
	}

	hasParent := cleanPath != "/"
	parentURL := ""
	if hasParent {
		parentRaw := path.Dir(urlPath)
		if !strings.HasSuffix(parentRaw, "/") {
			parentRaw += "/"
		}
		parentURL = escapeURLPath(parentRaw)
	}

	currentURLRaw := urlPath
	if !strings.HasSuffix(currentURLRaw, "/") {
		currentURLRaw += "/"
	}
	data := pageData{
		CurrentPath: urlPath,
		CurrentURL:  escapeURLPath(currentURLRaw),
		Breadcrumbs: buildBreadcrumbs(urlPath),
		ParentURL:   parentURL,
		HasParent:   hasParent,
		Items:       items,
		ItemCount:   len(items),
		TotalSize:   formatBytes(totalBytes),
		ReadOnly:    readOnly,
		IsHTTPS:     isHTTPS,
		AutoPlaySub: -1,
	}

	if isAjaxRequest(r) || r.URL.Query().Get("action") == "json" {
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		_ = json.NewEncoder(w).Encode(data)
		return
	}

	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	_ = uiTemplate.Execute(w, data)
}

func renderStandalonePlayerUI(w http.ResponseWriter, r *http.Request, fs webdav.FileSystem, reqPath string, readOnly bool, isHTTPS bool) {
	ctx := r.Context()
	cleanPath := path.Clean("/" + reqPath)
	fi, err := fs.Stat(ctx, cleanPath)
	if err != nil {
		http.Error(w, fmt.Sprintf("Media file not found: %v", err), http.StatusNotFound)
		return
	}
	if fi.IsDir() {
		renderDirectoryUI(w, r, fs, cleanPath, readOnly, isHTTPS)
		return
	}

	mediaType := getIconType(fi.Name(), false)
	if mediaType != "audio" {
		mediaType = "video"
	}

	var startSec int64
	if tStr := strings.TrimSpace(r.URL.Query().Get("t")); tStr != "" {
		if parsed, pErr := strconv.ParseInt(tStr, 10, 64); pErr == nil && parsed > 0 {
			startSec = parsed
		}
	}
	subIdx := -1
	if sStr := strings.TrimSpace(r.URL.Query().Get("sub")); sStr != "" {
		if parsed, pErr := strconv.Atoi(sStr); pErr == nil && parsed >= 0 {
			subIdx = parsed
		}
	}

	parentDir := path.Dir(cleanPath)
	if !strings.HasSuffix(parentDir, "/") {
		parentDir += "/"
	}
	backURL := (&url.URL{Path: parentDir}).EscapedPath()
	fileURL := (&url.URL{Path: cleanPath}).EscapedPath()

	data := pageData{
		CurrentPath:    parentDir,
		Breadcrumbs:    buildBreadcrumbs(parentDir),
		ReadOnly:       readOnly,
		IsHTTPS:        isHTTPS,
		StandaloneMode: true,
		AutoPlayURL:    fileURL,
		AutoPlayName:   fi.Name(),
		AutoPlayType:   mediaType,
		AutoPlaySize:   formatBytes(fi.Size()),
		AutoPlayTime:   startSec,
		AutoPlaySub:    subIdx,
		BackFolderURL:  backURL,
	}

	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	_ = uiTemplate.Execute(w, data)
}

func isAjaxRequest(r *http.Request) bool {
	return r.Header.Get("X-Requested-With") == "XMLHttpRequest" ||
		strings.Contains(r.Header.Get("Accept"), "application/json") ||
		r.URL.Query().Get("ajax") == "1"
}

func redirectBack(w http.ResponseWriter, r *http.Request) {
	target := r.URL.Path
	if target == "" || !strings.HasSuffix(target, "/") {
		target += "/"
	}
	for strings.HasPrefix(target, "//") {
		target = strings.TrimPrefix(target, "/")
	}
	if !strings.HasPrefix(target, "/") {
		target = "/" + target
	}
	http.Redirect(w, r, target, http.StatusSeeOther)
}

type FlatFileInfo struct {
	Name string `json:"name"`
	Path string `json:"path"`
	URL  string `json:"url"`
	Size int64  `json:"size"`
}

// handleFolderFilesList returns a flat JSON array of all files in a folder tree for one-by-one downloading.
func handleFolderFilesList(w http.ResponseWriter, r *http.Request, fs webdav.FileSystem, reqPath string) {
	ctx := r.Context()
	cleanPath := path.Clean("/" + reqPath)

	var fileList []FlatFileInfo

	var walkDir func(currentPath, relPrefix string) error
	walkDir = func(currentPath, relPrefix string) error {
		f, err := fs.OpenFile(ctx, currentPath, os.O_RDONLY, 0)
		if err != nil {
			return err
		}
		defer f.Close()

		entries, err := f.Readdir(0)
		if err != nil {
			return err
		}

		for _, entry := range entries {
			entryName := entry.Name()
			if strings.HasSuffix(entryName, ".goshare.part") {
				continue
			}
			subPath := path.Join(currentPath, entryName)
			relPath := path.Join(relPrefix, entryName)
			if entry.IsDir() {
				if err := walkDir(subPath, relPath); err != nil {
					return err
				}
			} else {
				fileList = append(fileList, FlatFileInfo{
					Name: entryName,
					Path: relPath,
					URL:  escapeURLPath(subPath),
					Size: entry.Size(),
				})
			}
		}
		return nil
	}

	if err := walkDir(cleanPath, ""); err != nil {
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		w.WriteHeader(http.StatusInternalServerError)
		_, _ = fmt.Fprintf(w, `{"error":%q}`, err.Error())
		return
	}

	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	_ = json.NewEncoder(w).Encode(fileList)
}

func sanitizeSelectedItemName(raw string) (string, bool) {
	name := strings.TrimSpace(raw)
	if name == "" || name == "." || name == ".." || strings.Contains(name, "/") || strings.Contains(name, "\\") || strings.HasSuffix(name, uploadPartSuffix) {
		return "", false
	}
	return name, true
}

func parseSelectedItems(r *http.Request) []string {
	var rawList []string
	ct := strings.ToLower(r.Header.Get("Content-Type"))
	if strings.Contains(ct, "application/json") && r.Body != nil {
		var payload struct {
			Items   []string `json:"items"`
			Targets []string `json:"targets"`
		}
		if err := json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(&payload); err == nil {
			rawList = append(rawList, payload.Items...)
			rawList = append(rawList, payload.Targets...)
		}
	} else if r.Method == http.MethodPost {
		_ = r.ParseForm()
		rawList = append(rawList, r.PostForm["item"]...)
		rawList = append(rawList, r.PostForm["items"]...)
		rawList = append(rawList, r.PostForm["target"]...)
		rawList = append(rawList, r.PostForm["targets"]...)
	}

	q := r.URL.Query()
	rawList = append(rawList, q["item"]...)
	rawList = append(rawList, q["items"]...)
	rawList = append(rawList, q["target"]...)
	rawList = append(rawList, q["targets"]...)

	seen := make(map[string]struct{}, len(rawList))
	var out []string
	for _, raw := range rawList {
		name, ok := sanitizeSelectedItemName(raw)
		if !ok {
			continue
		}
		if _, dup := seen[name]; dup {
			continue
		}
		seen[name] = struct{}{}
		out = append(out, name)
	}
	return out
}

// handleSelectedZipDownload streams a single ZIP archive containing multiple selected files and folders.
func handleSelectedZipDownload(w http.ResponseWriter, r *http.Request, fs webdav.FileSystem, reqPath string) {
	ctx := r.Context()
	cleanPath := path.Clean("/" + reqPath)
	selected := parseSelectedItems(r)
	if len(selected) == 0 {
		http.Error(w, "No valid items selected", http.StatusBadRequest)
		return
	}

	type selectedEntry struct {
		name     string
		fullPath string
		info     os.FileInfo
	}
	var validEntries []selectedEntry
	for _, name := range selected {
		fullPath := path.Join(cleanPath, name)
		fi, err := fs.Stat(ctx, fullPath)
		if err != nil {
			continue
		}
		validEntries = append(validEntries, selectedEntry{
			name:     name,
			fullPath: fullPath,
			info:     fi,
		})
	}
	if len(validEntries) == 0 {
		http.Error(w, "None of the selected items exist", http.StatusNotFound)
		return
	}

	baseName := path.Base(cleanPath)
	if baseName == "/" || baseName == "." || baseName == "" {
		baseName = "GoShare"
	}
	zipFileName := baseName + "-selected.zip"

	w.Header().Set("Content-Type", "application/zip")
	w.Header().Set("Content-Disposition", fmt.Sprintf("attachment; filename=%q", zipFileName))
	w.Header().Set("Cache-Control", "no-cache, no-store, must-revalidate")

	zipWriter := zip.NewWriter(w)
	defer zipWriter.Close()

	start := time.Now()
	defaultWebdavServer.logEvent(fmt.Sprintf("▶️ [WebDAV] Multi-item ZIP download started (%d items from %q)", len(validEntries), cleanPath))

	var totalBytes int64
	var walkZip func(currentPath, relPrefix string) error
	walkZip = func(currentPath, relPrefix string) error {
		f, err := fs.OpenFile(ctx, currentPath, os.O_RDONLY, 0)
		if err != nil {
			return err
		}
		defer f.Close()

		entries, err := f.Readdir(0)
		if err != nil {
			return err
		}

		for _, entry := range entries {
			entryName := entry.Name()
			if strings.HasSuffix(entryName, uploadPartSuffix) {
				continue
			}
			subPath := path.Join(currentPath, entryName)
			relPath := path.Join(relPrefix, entryName)
			if entry.IsDir() {
				dirHeader := &zip.FileHeader{
					Name:     relPath + "/",
					Modified: entry.ModTime(),
				}
				_, _ = zipWriter.CreateHeader(dirHeader)
				if err := walkZip(subPath, relPath); err != nil {
					return err
				}
			} else {
				fileHeader := &zip.FileHeader{
					Name:     relPath,
					Method:   zip.Deflate,
					Modified: entry.ModTime(),
				}
				wz, err := zipWriter.CreateHeader(fileHeader)
				if err != nil {
					return err
				}
				src, err := fs.OpenFile(ctx, subPath, os.O_RDONLY, 0)
				if err != nil {
					continue
				}
				n, _ := io.Copy(wz, src)
				_ = src.Close()
				totalBytes += n
			}
		}
		return nil
	}

	for _, item := range validEntries {
		if item.info.IsDir() {
			dirHeader := &zip.FileHeader{
				Name:     item.name + "/",
				Modified: item.info.ModTime(),
			}
			_, _ = zipWriter.CreateHeader(dirHeader)
			_ = walkZip(item.fullPath, item.name)
		} else {
			fileHeader := &zip.FileHeader{
				Name:     item.name,
				Method:   zip.Deflate,
				Modified: item.info.ModTime(),
			}
			wz, err := zipWriter.CreateHeader(fileHeader)
			if err != nil {
				continue
			}
			src, err := fs.OpenFile(ctx, item.fullPath, os.O_RDONLY, 0)
			if err != nil {
				continue
			}
			n, _ := io.Copy(wz, src)
			_ = src.Close()
			totalBytes += n
		}
	}

	_ = zipWriter.Flush()
	elapsed := time.Since(start).Seconds()
	speedMB := 0.0
	if elapsed > 0.05 && totalBytes > 0 {
		speedMB = (float64(totalBytes) / (1024.0 * 1024.0)) / elapsed
	}
	defaultWebdavServer.logEvent(fmt.Sprintf("✅ [WebDAV] Multi-item ZIP download completed (%d items) in %.2fs (%.2f MB/s, %d bytes)", len(validEntries), elapsed, speedMB, totalBytes))
}

// handleZipDownload streams an on-the-fly ZIP archive of the entire folder tree.
func handleZipDownload(w http.ResponseWriter, r *http.Request, fs webdav.FileSystem, reqPath string) {
	ctx := r.Context()
	cleanPath := path.Clean("/" + reqPath)

	folderName := path.Base(cleanPath)
	if folderName == "/" || folderName == "." || folderName == "" {
		folderName = "GoShare-Root"
	}

	zipFileName := folderName + ".zip"
	w.Header().Set("Content-Type", "application/zip")
	w.Header().Set("Content-Disposition", fmt.Sprintf("attachment; filename=%q", zipFileName))
	w.Header().Set("Cache-Control", "no-cache, no-store, must-revalidate")

	zipWriter := zip.NewWriter(w)
	defer zipWriter.Close()

	start := time.Now()
	defaultWebdavServer.logEvent(fmt.Sprintf("▶️ [WebDAV] Folder ZIP download started: %q", cleanPath))

	var totalBytes int64
	var walkZip func(currentPath, relPrefix string) error
	walkZip = func(currentPath, relPrefix string) error {
		f, err := fs.OpenFile(ctx, currentPath, os.O_RDONLY, 0)
		if err != nil {
			return err
		}
		defer f.Close()

		entries, err := f.Readdir(0)
		if err != nil {
			return err
		}

		for _, entry := range entries {
			entryName := entry.Name()
			if strings.HasSuffix(entryName, ".goshare.part") {
				continue
			}
			subPath := path.Join(currentPath, entryName)
			relPath := path.Join(relPrefix, entryName)

			if entry.IsDir() {
				// Add directory entry in zip
				dirHeader := &zip.FileHeader{
					Name:     relPath + "/",
					Modified: entry.ModTime(),
				}
				_, _ = zipWriter.CreateHeader(dirHeader)
				if err := walkZip(subPath, relPath); err != nil {
					return err
				}
			} else {
				fileHeader := &zip.FileHeader{
					Name:     relPath,
					Method:   zip.Deflate,
					Modified: entry.ModTime(),
				}
				wz, err := zipWriter.CreateHeader(fileHeader)
				if err != nil {
					return err
				}
				src, err := fs.OpenFile(ctx, subPath, os.O_RDONLY, 0)
				if err != nil {
					continue
				}
				n, _ := io.Copy(wz, src)
				src.Close()
				totalBytes += n
			}
		}
		return nil
	}

	_ = walkZip(cleanPath, "")
	_ = zipWriter.Flush()
	elapsed := time.Since(start).Seconds()
	speedMB := 0.0
	if elapsed > 0.05 && totalBytes > 0 {
		speedMB = (float64(totalBytes) / (1024.0 * 1024.0)) / elapsed
	}
	defaultWebdavServer.logEvent(fmt.Sprintf("✅ [WebDAV] Folder ZIP download completed: %q in %.2fs (%.2f MB/s, %d bytes)", cleanPath, elapsed, speedMB, totalBytes))
}

const uploadPartSuffix = ".goshare.part"

type webUploadSession struct {
	startTime time.Time
	resumed   bool
}

var webUploadSessions sync.Map // key: partPath -> *webUploadSession

func sanitizeUploadRelPath(raw string) (string, bool) {
	rel := strings.ReplaceAll(strings.TrimSpace(raw), "\\", "/")
	rel = path.Clean("/" + rel)
	rel = strings.TrimPrefix(rel, "/")
	if rel == "" || rel == "." || rel == ".." || strings.HasPrefix(rel, "../") || strings.HasSuffix(rel, uploadPartSuffix) {
		return "", false
	}
	return rel, true
}

func ensureUploadParentDirs(ctx context.Context, fs webdav.FileSystem, baseCleanPath, targetFilePath string) {
	parentDir := path.Dir(targetFilePath)
	if parentDir != baseCleanPath && parentDir != "/" && parentDir != "." {
		subDirs := strings.Split(strings.TrimPrefix(parentDir, "/"), "/")
		curr := ""
		for _, sd := range subDirs {
			if sd == "" {
				continue
			}
			curr = path.Join(curr, sd)
			_ = fs.Mkdir(ctx, "/"+curr, 0755)
		}
	}
}

func handleUploadStatus(w http.ResponseWriter, r *http.Request, fs webdav.FileSystem, baseCleanPath string) {
	relRaw := r.URL.Query().Get("path")
	relPath, ok := sanitizeUploadRelPath(relRaw)
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	if !ok {
		w.WriteHeader(http.StatusBadRequest)
		_, _ = w.Write([]byte(`{"status":"error","message":"Invalid upload path"}`))
		return
	}
	targetFilePath := path.Join(baseCleanPath, relPath)
	partPath := targetFilePath + uploadPartSuffix
	fi, err := fs.Stat(r.Context(), partPath)
	if err != nil {
		_, _ = w.Write([]byte(`{"exists":false,"offset":0}`))
		return
	}
	_, _ = fmt.Fprintf(w, `{"exists":true,"offset":%d}`, fi.Size())
}

// handleWebActions handles browser-initiated form actions (file uploads, chunked resume, new directory creation, delete).
func handleWebActions(w http.ResponseWriter, r *http.Request, fs webdav.FileSystem, reqPath string) {
	ctx := r.Context()
	cleanPath := path.Clean("/" + reqPath)
	action := r.URL.Query().Get("action")
	if action == "" {
		action = r.FormValue("action")
	}

	switch action {
	case "zip_selected":
		handleSelectedZipDownload(w, r, fs, cleanPath)
		return

	case "upload":
		mr, err := r.MultipartReader()
		if err != nil {
			if isAjaxRequest(r) {
				w.Header().Set("Content-Type", "application/json; charset=utf-8")
				w.WriteHeader(http.StatusBadRequest)
				_, _ = fmt.Fprintf(w, `{"status":"error","message":%q}`, fmt.Sprintf("Invalid multipart request: %v", err))
				return
			}
			http.Error(w, fmt.Sprintf("Failed to read multipart upload: %v", err), http.StatusBadRequest)
			return
		}

		uploadedCount := 0
		for {
			part, err := mr.NextPart()
			if err == io.EOF {
				break
			}
			if err != nil {
				if isAjaxRequest(r) {
					w.Header().Set("Content-Type", "application/json; charset=utf-8")
					w.WriteHeader(http.StatusBadRequest)
					_, _ = fmt.Fprintf(w, `{"status":"error","message":%q}`, fmt.Sprintf("Upload stream error: %v", err))
					return
				}
				http.Error(w, fmt.Sprintf("Failed to read upload stream: %v", err), http.StatusBadRequest)
				return
			}

			cd := part.Header.Get("Content-Disposition")
			_, cdParams, _ := mime.ParseMediaType(cd)
			rawFilename := ""
			if cdParams != nil {
				rawFilename = cdParams["filename"]
			}
			if rawFilename == "" {
				rawFilename = part.FileName()
			}
			if rawFilename == "" {
				continue
			}

			relPath := part.Header.Get("X-File-Path")
			if relPath == "" {
				relPath = part.Header.Get("X-Relative-Path")
			}
			if relPath == "" {
				relPath = rawFilename
			}
			relPath = strings.ReplaceAll(relPath, "\\", "/")
			relPath = path.Clean("/" + relPath)
			relPath = strings.TrimPrefix(relPath, "/")
			if relPath == "" || relPath == "." || relPath == ".." || strings.HasPrefix(relPath, "../") {
				continue
			}

			cleanName := relPath
			targetFilePath := path.Join(cleanPath, relPath)

			// Recursively ensure parent directory exists
			parentDir := path.Dir(targetFilePath)
			if parentDir != cleanPath && parentDir != "/" && parentDir != "." {
				subDirs := strings.Split(strings.TrimPrefix(parentDir, "/"), "/")
				curr := ""
				for _, sd := range subDirs {
					if sd == "" {
						continue
					}
					curr = path.Join(curr, sd)
					_ = fs.Mkdir(ctx, "/"+curr, 0755)
				}
			}

			dst, err := fs.OpenFile(ctx, targetFilePath, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0644)
			if err != nil {
				defaultWebdavServer.logEvent(fmt.Sprintf("❌ [WebDAV] File upload %q failed: %v", cleanName, err))
				if isAjaxRequest(r) {
					w.Header().Set("Content-Type", "application/json; charset=utf-8")
					w.WriteHeader(http.StatusInternalServerError)
					_, _ = fmt.Fprintf(w, `{"status":"error","message":%q}`, fmt.Sprintf("Failed to create destination file: %v", err))
					return
				}
				http.Error(w, fmt.Sprintf("Failed to create destination file %q: %v", cleanName, err), http.StatusInternalServerError)
				return
			}

			uploadStart := time.Now()
			defaultWebdavServer.logEvent(fmt.Sprintf("▶️ [WebDAV] File upload %q started (Web UI)", cleanName))
			written, copyErr := io.Copy(dst, part)
			_ = dst.Close()

			if copyErr != nil {
				defaultWebdavServer.logEvent(fmt.Sprintf("❌ [WebDAV] File upload %q failed: %v", cleanName, copyErr))
				if isAjaxRequest(r) {
					w.Header().Set("Content-Type", "application/json; charset=utf-8")
					w.WriteHeader(http.StatusInternalServerError)
					_, _ = fmt.Fprintf(w, `{"status":"error","message":%q}`, fmt.Sprintf("Failed to write destination file: %v", copyErr))
					return
				}
				http.Error(w, fmt.Sprintf("Failed to write destination file %q: %v", cleanName, copyErr), http.StatusInternalServerError)
				return
			}

			elapsed := time.Since(uploadStart).Seconds()
			speedMB := 0.0
			if elapsed > 0.05 && written > 0 {
				speedMB = (float64(written) / (1024.0 * 1024.0)) / elapsed
			}
			defaultWebdavServer.logEvent(fmt.Sprintf("✅ [WebDAV] File upload %q completed within %.2fs (%.2f MB/s, %d bytes)", cleanName, elapsed, speedMB, written))
			uploadedCount++
		}

		if isAjaxRequest(r) {
			w.Header().Set("Content-Type", "application/json; charset=utf-8")
			w.WriteHeader(http.StatusOK)
			_, _ = fmt.Fprintf(w, `{"status":"ok","uploaded":%d}`, uploadedCount)
			return
		}

		redirectBack(w, r)
		return

	case "upload_chunk":
		relRaw := r.URL.Query().Get("path")
		if relRaw == "" {
			relRaw = r.Header.Get("X-File-Path")
		}
		relPath, ok := sanitizeUploadRelPath(relRaw)
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		if !ok {
			w.WriteHeader(http.StatusBadRequest)
			_, _ = w.Write([]byte(`{"status":"error","message":"Invalid upload path"}`))
			return
		}

		offsetStr := r.URL.Query().Get("offset")
		if offsetStr == "" {
			offsetStr = r.Header.Get("X-Upload-Offset")
		}
		offset, err := strconv.ParseInt(offsetStr, 10, 64)
		if err != nil || offset < 0 {
			w.WriteHeader(http.StatusBadRequest)
			_, _ = w.Write([]byte(`{"status":"error","message":"Invalid upload offset"}`))
			return
		}

		totalStr := r.URL.Query().Get("total")
		if totalStr == "" {
			totalStr = r.Header.Get("X-Upload-Total")
		}
		totalSize, _ := strconv.ParseInt(totalStr, 10, 64)
		isFinal := r.URL.Query().Get("final") == "1"

		targetFilePath := path.Join(cleanPath, relPath)
		partPath := targetFilePath + uploadPartSuffix
		ensureUploadParentDirs(ctx, fs, cleanPath, targetFilePath)

		openFlags := os.O_CREATE | os.O_WRONLY
		if offset == 0 {
			openFlags |= os.O_TRUNC
			webUploadSessions.Store(partPath, &webUploadSession{startTime: time.Now()})
			defaultWebdavServer.logEvent(fmt.Sprintf("▶️ [WebDAV] File upload %q started (Web UI)", relPath))
		} else {
			fi, statErr := fs.Stat(ctx, partPath)
			if statErr != nil {
				w.WriteHeader(http.StatusConflict)
				_, _ = w.Write([]byte(`{"status":"offset_mismatch","currentOffset":0}`))
				return
			}
			if offset > fi.Size() {
				w.WriteHeader(http.StatusConflict)
				_, _ = fmt.Fprintf(w, `{"status":"offset_mismatch","currentOffset":%d}`, fi.Size())
				return
			}
			if _, hasSess := webUploadSessions.Load(partPath); !hasSess {
				webUploadSessions.Store(partPath, &webUploadSession{startTime: time.Now(), resumed: true})
				defaultWebdavServer.logEvent(fmt.Sprintf("⏩ [WebDAV] Resuming upload %q at offset %d bytes (Web UI)", relPath, offset))
			}
		}

		dst, openErr := fs.OpenFile(ctx, partPath, openFlags, 0644)
		if openErr != nil {
			defaultWebdavServer.logEvent(fmt.Sprintf("❌ [WebDAV] File upload %q failed: %v", relPath, openErr))
			w.WriteHeader(http.StatusInternalServerError)
			_, _ = fmt.Fprintf(w, `{"status":"error","message":%q}`, fmt.Sprintf("Failed to open upload target: %v", openErr))
			return
		}

		if offset > 0 {
			if _, seekErr := dst.Seek(offset, io.SeekStart); seekErr != nil {
				_ = dst.Close()
				w.WriteHeader(http.StatusInternalServerError)
				_, _ = fmt.Fprintf(w, `{"status":"error","message":%q}`, fmt.Sprintf("Failed to seek offset: %v", seekErr))
				return
			}
		}

		written, copyErr := io.Copy(dst, r.Body)
		_ = dst.Close()

		if copyErr != nil {
			currOffset := offset + written
			if fi, sErr := fs.Stat(ctx, partPath); sErr == nil {
				currOffset = fi.Size()
			}
			defaultWebdavServer.logEvent(fmt.Sprintf("⚠️ [WebDAV] Upload chunk %q interrupted at %d bytes: %v", relPath, currOffset, copyErr))
			w.WriteHeader(http.StatusInternalServerError)
			_, _ = fmt.Fprintf(w, `{"status":"error","currentOffset":%d,"message":%q}`, currOffset, fmt.Sprintf("Chunk write failed: %v", copyErr))
			return
		}

		newOffset := offset + written
		done := isFinal || (totalSize == 0 && offset == 0) || (totalSize > 0 && newOffset >= totalSize)
		if done {
			_ = fs.RemoveAll(ctx, targetFilePath)
			if renErr := fs.Rename(ctx, partPath, targetFilePath); renErr != nil {
				defaultWebdavServer.logEvent(fmt.Sprintf("❌ [WebDAV] Finalize upload %q failed: %v", relPath, renErr))
				w.WriteHeader(http.StatusInternalServerError)
				_, _ = fmt.Fprintf(w, `{"status":"error","message":%q}`, fmt.Sprintf("Failed to finalize file: %v", renErr))
				return
			}
			elapsed := 0.0
			if rawSess, loaded := webUploadSessions.LoadAndDelete(partPath); loaded {
				if sess, ok := rawSess.(*webUploadSession); ok {
					elapsed = time.Since(sess.startTime).Seconds()
				}
			}
			speedMB := 0.0
			if elapsed > 0.001 && newOffset > 0 {
				speedMB = (float64(newOffset) / (1024.0 * 1024.0)) / elapsed
			}
			defaultWebdavServer.logEvent(fmt.Sprintf("✅ [WebDAV] File upload %q completed within %.2fs (%.2f MB/s, %d bytes)", relPath, elapsed, speedMB, newOffset))
		}

		w.WriteHeader(http.StatusOK)
		_, _ = fmt.Fprintf(w, `{"status":"ok","completed":%t,"offset":%d}`, done, newOffset)
		return

	case "upload_cancel":
		relRaw := r.URL.Query().Get("path")
		relPath, ok := sanitizeUploadRelPath(relRaw)
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		if ok {
			partPath := path.Join(cleanPath, relPath) + uploadPartSuffix
			webUploadSessions.Delete(partPath)
			_ = fs.RemoveAll(ctx, partPath)
		}
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(`{"status":"cancelled"}`))
		return

	case "mkdir":
		dirName := strings.TrimSpace(r.FormValue("dirname"))
		if dirName == "" || strings.Contains(dirName, "/") || strings.Contains(dirName, "\\") || dirName == "." || dirName == ".." {
			if isAjaxRequest(r) {
				w.Header().Set("Content-Type", "application/json; charset=utf-8")
				w.WriteHeader(http.StatusBadRequest)
				_, _ = fmt.Fprintf(w, `{"status":"error","message":"Invalid directory name"}`)
				return
			}
			http.Error(w, "Invalid directory name", http.StatusBadRequest)
			return
		}

		targetDirPath := path.Join(cleanPath, dirName)
		if err := fs.Mkdir(ctx, targetDirPath, 0755); err != nil {
			defaultWebdavServer.logEvent(fmt.Sprintf("❌ [WebDAV] Create directory %q failed: %v", targetDirPath, err))
			if isAjaxRequest(r) {
				w.Header().Set("Content-Type", "application/json; charset=utf-8")
				w.WriteHeader(http.StatusInternalServerError)
				_, _ = fmt.Fprintf(w, `{"status":"error","message":%q}`, fmt.Sprintf("Failed to create directory: %v", err))
				return
			}
			http.Error(w, fmt.Sprintf("Failed to create directory: %v", err), http.StatusInternalServerError)
			return
		}
		defaultWebdavServer.logEvent(fmt.Sprintf("📁 [WebDAV] Created directory %q (Web UI)", targetDirPath))

		if isAjaxRequest(r) {
			w.Header().Set("Content-Type", "application/json; charset=utf-8")
			w.WriteHeader(http.StatusOK)
			_, _ = fmt.Fprintf(w, `{"status":"ok","message":"Directory created"}`)
			return
		}

		redirectBack(w, r)
		return

	case "delete":
		targetName := strings.TrimSpace(r.FormValue("target"))
		if targetName == "" {
			if isAjaxRequest(r) {
				w.Header().Set("Content-Type", "application/json; charset=utf-8")
				w.WriteHeader(http.StatusBadRequest)
				_, _ = fmt.Fprintf(w, `{"status":"error","message":"Missing delete target"}`)
				return
			}
			http.Error(w, "Missing delete target", http.StatusBadRequest)
			return
		}

		targetPath := path.Join(cleanPath, path.Base(targetName))
		if targetPath == "/" {
			if isAjaxRequest(r) {
				w.Header().Set("Content-Type", "application/json; charset=utf-8")
				w.WriteHeader(http.StatusBadRequest)
				_, _ = fmt.Fprintf(w, `{"status":"error","message":"Cannot delete root directory"}`)
				return
			}
			http.Error(w, "Cannot delete root directory", http.StatusBadRequest)
			return
		}

		if err := fs.RemoveAll(ctx, targetPath); err != nil {
			defaultWebdavServer.logEvent(fmt.Sprintf("❌ [WebDAV] Delete %q failed: %v", targetPath, err))
			if isAjaxRequest(r) {
				w.Header().Set("Content-Type", "application/json; charset=utf-8")
				w.WriteHeader(http.StatusInternalServerError)
				_, _ = fmt.Fprintf(w, `{"status":"error","message":%q}`, fmt.Sprintf("Failed to delete target: %v", err))
				return
			}
			http.Error(w, fmt.Sprintf("Failed to delete target: %v", err), http.StatusInternalServerError)
			return
		}
		defaultWebdavServer.logEvent(fmt.Sprintf("🗑️ [WebDAV] Deleted %q (Web UI)", targetPath))

		if isAjaxRequest(r) {
			w.Header().Set("Content-Type", "application/json; charset=utf-8")
			w.WriteHeader(http.StatusOK)
			_, _ = fmt.Fprintf(w, `{"status":"ok","message":"Deleted successfully"}`)
			return
		}

		redirectBack(w, r)
		return

	case "delete_batch":
		targets := parseSelectedItems(r)
		w.Header().Set("Content-Type", "application/json; charset=utf-8")
		if len(targets) == 0 {
			w.WriteHeader(http.StatusBadRequest)
			_, _ = w.Write([]byte(`{"status":"error","message":"No valid delete targets"}`))
			return
		}

		deleted := 0
		var failedMsgs []string
		for _, targetName := range targets {
			targetPath := path.Join(cleanPath, targetName)
			if targetPath == "/" {
				failedMsgs = append(failedMsgs, fmt.Sprintf("%s: cannot delete root directory", targetName))
				continue
			}
			if err := fs.RemoveAll(ctx, targetPath); err != nil {
				defaultWebdavServer.logEvent(fmt.Sprintf("❌ [WebDAV] Batch delete %q failed: %v", targetPath, err))
				failedMsgs = append(failedMsgs, fmt.Sprintf("%s: %v", targetName, err))
				continue
			}
			defaultWebdavServer.logEvent(fmt.Sprintf("🗑️ [WebDAV] Deleted %q (Web UI batch)", targetPath))
			deleted++
		}

		if deleted == 0 && len(failedMsgs) > 0 {
			w.WriteHeader(http.StatusInternalServerError)
			_ = json.NewEncoder(w).Encode(map[string]any{
				"status":  "error",
				"deleted": 0,
				"failed":  len(failedMsgs),
				"message": strings.Join(failedMsgs, "; "),
			})
			return
		}

		w.WriteHeader(http.StatusOK)
		_ = json.NewEncoder(w).Encode(map[string]any{
			"status":  "ok",
			"deleted": deleted,
			"failed":  len(failedMsgs),
			"errors":  failedMsgs,
		})
		return

	default:
		redirectBack(w, r)
	}
}

// Embedded Web UI assets compiled into the binary via //go:embed.
//
//go:embed webui/explorer.html
var uiExplorerHTML string

//go:embed webui/styles.css
var uiStylesCSS string

//go:embed webui/app.js
var uiAppJS string

var uiTemplate = template.Must(
	template.New("explorer").Funcs(template.FuncMap{
		"uiStyles": func() template.CSS { return template.CSS(uiStylesCSS) },
		"uiScript": func() template.JS { return template.JS(uiAppJS) },
	}).Parse(uiExplorerHTML),
)
