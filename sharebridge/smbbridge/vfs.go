package smbbridge

import (
	"crypto/rand"
	"encoding/binary"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/macos-fuse-t/go-smb2/vfs"
	"github.com/pkg/xattr"
	log "github.com/sirupsen/logrus"
)

/*
================================================================================
ANDROID STORAGE & VFS ARCHITECTURE GUIDE
================================================================================

This virtualFS struct implements `vfs.VFSFileSystem` (and `vfs.ByteRangeLocker`)
from `github.com/macos-fuse-t/go-smb2/vfs`.

1. POSIX Storage Paths vs Android Scoped Storage:
   ----------------------------------------------
   - DIRECT OS CALLS (`os.Open`, `os.Read`, `os.Write`, `os.Stat`):
     These standard Go calls work out-of-the-box on Android IF:
       a) `localPath` is in internal app storage (e.g. `/data/user/0/<package>/files/`)
       b) `localPath` is in app-specific external storage (`/storage/emulated/0/Android/data/<package>/files/`)
       c) The app holds the `android.permission.MANAGE_EXTERNAL_STORAGE` permission (All Files Access)
          on Android 11+ (API 30+), which allows raw POSIX path access under `/storage/emulated/0/`.

================================================================================
*/

// openFile represents an active file or directory handle opened by the SMB server.
type openFile struct {
	mu           sync.Mutex
	path         string
	isDir        bool
	f            *os.File
	h            vfs.VfsHandle
	dirPos       int
	totalRead    int64
	totalWritten int64
	lastReadLog  time.Time
	lastWriteLog time.Time
	startTime    time.Time
	startLogged  bool
}

// virtualFS maps incoming SMB requests to the local filesystem or Android storage.
// It is intentionally unexported so Gomobile does not attempt to generate JNI bindings
// for internal VFS interfaces that use unsupported uint64 handle types.
type virtualFS struct {
	rootPath  string
	openFiles sync.Map // map[vfs.VfsHandle]*openFile
}

// newVirtualFS creates a new VFS rooted at the given local directory path.
func newVirtualFS(rootPath string) *virtualFS {
	return &virtualFS{
		rootPath:  filepath.Clean(rootPath),
		openFiles: sync.Map{},
	}
}

// randint64 generates a non-zero pseudorandom 64-bit integer for VFS file handles.
func randint64() vfs.VfsHandle {
	var b [8]byte
	for {
		if _, err := rand.Read(b[:]); err == nil {
			val := binary.LittleEndian.Uint64(b[:])
			if val != 0 {
				return vfs.VfsHandle(val)
			}
		}
	}
}

// safePath resolves an SMB relative path safely against the VFS root directory,
// preventing directory traversal vulnerabilities (e.g., "../../etc/passwd").
func (fs *virtualFS) safePath(subPath string) string {
	norm := strings.ReplaceAll(subPath, "\\", "/")
	clean := filepath.Clean("/" + norm)
	return filepath.Join(fs.rootPath, clean)
}

// relPath returns the user-friendly relative path from the root share folder.
func (fs *virtualFS) relPath(fullPath string) string {
	rel, err := filepath.Rel(fs.rootPath, fullPath)
	if err != nil || rel == "." || rel == "" {
		return "/"
	}
	return "/" + filepath.ToSlash(rel)
}

// fileInfoToAttr converts standard os.FileInfo (and Linux/Android Stat_t) to SMB vfs.Attributes.
func fileInfoToAttr(stat os.FileInfo) (*vfs.Attributes, error) {
	if stat == nil {
		return nil, syscall.ENOENT
	}
	a := &vfs.Attributes{}
	a.SetSizeBytes(uint64(stat.Size()))
	a.SetUnixMode(uint32(stat.Mode()))
	a.SetPermissions(vfs.NewPermissionsFromMode(uint32(stat.Mode().Perm())))
	a.SetLastDataModificationTime(stat.ModTime())

	// Attempt to extract detailed POSIX inode / dev / blocks / times from sys Stat_t
	if sysStat, ok := vfs.CompatStat(stat); ok {
		a.SetDeviceNumber(sysStat.Dev)
		a.SetInodeNumber(sysStat.Ino)
		a.SetLinkCount(sysStat.Nlink)
		a.SetDiskSizeBytes(uint64(sysStat.Blocks * 512))
		a.SetUID(sysStat.UID)
		a.SetGID(sysStat.GID)
		a.SetAccessTime(sysStat.Atime)
		a.SetBirthTime(sysStat.Btime)
		a.SetLastStatusChangeTime(sysStat.Ctime)
	} else {
		a.SetLinkCount(1)
		a.SetAccessTime(stat.ModTime())
		a.SetBirthTime(stat.ModTime())
		a.SetLastStatusChangeTime(stat.ModTime())
	}

	if stat.IsDir() {
		a.SetFileType(vfs.FileTypeDirectory)
	} else if stat.Mode()&os.ModeSymlink != 0 {
		a.SetFileType(vfs.FileTypeSymlink)
	} else {
		a.SetFileType(vfs.FileTypeRegularFile)
	}

	return a, nil
}

// GetAttr returns attributes (size, mode, timestamps, file type) for an open handle or root directory.
func (fs *virtualFS) GetAttr(handle vfs.VfsHandle) (*vfs.Attributes, error) {
	if handle != 0 {
		v, ok := fs.openFiles.Load(handle)
		if !ok {
			return nil, syscall.EBADF
		}
		open := v.(*openFile)
		open.mu.Lock()
		f := open.f
		path := open.path
		open.mu.Unlock()
		if f == nil {
			if path != "" {
				info, err := os.Lstat(path)
				if err != nil {
					return nil, err
				}
				return fileInfoToAttr(info)
			}
			return nil, syscall.EBADF
		}
		info, err := f.Stat()
		if err != nil {
			return nil, err
		}
		return fileInfoToAttr(info)
	}

	info, err := os.Lstat(fs.rootPath)
	if err != nil {
		return nil, err
	}
	return fileInfoToAttr(info)
}

// SetAttr sets metadata on the file (timestamps, permissions).
// Note: On Android FAT32/exFAT/Scoped Storage, chmod often fails.
// We silently ignore chmod/chtimes errors to ensure SMB writes continue unhindered.
func (fs *virtualFS) SetAttr(handle vfs.VfsHandle, a *vfs.Attributes) (*vfs.Attributes, error) {
	if handle == 0 {
		return nil, fmt.Errorf("setattr: invalid handle 0")
	}
	if a == nil {
		return nil, nil
	}

	v, ok := fs.openFiles.Load(handle)
	if !ok {
		return nil, fmt.Errorf("setattr: filehandle %d not found", handle)
	}
	open := v.(*openFile)
	open.mu.Lock()
	targetPath := open.path
	open.mu.Unlock()

	oldAttrs, err := fs.GetAttr(handle)
	if err != nil {
		return nil, fmt.Errorf("setattr: failed to read current attributes: %w", err)
	}

	atime, atimeSet := a.GetAccessTime()
	if !atimeSet && oldAttrs != nil {
		atime, _ = oldAttrs.GetAccessTime()
	}
	mtime, mtimeSet := a.GetLastDataModificationTime()
	if !mtimeSet && oldAttrs != nil {
		mtime, _ = oldAttrs.GetLastDataModificationTime()
	}

	if (atimeSet || mtimeSet) && targetPath != "" {
		_ = os.Chtimes(targetPath, atime, mtime)
	}

	if mode, mSet := a.GetUnixMode(); mSet && targetPath != "" {
		_ = os.Chmod(targetPath, os.FileMode(mode))
	}

	return nil, nil
}

// StatFS reports total and available storage capacity.
func (fs *virtualFS) StatFS(handle vfs.VfsHandle) (*vfs.FSAttributes, error) {
	return statFS(fs.rootPath)
}

// FSync flushes cached file data to disk.
func (fs *virtualFS) FSync(handle vfs.VfsHandle) error {
	if handle == 0 {
		return fmt.Errorf("fsync: invalid handle 0")
	}
	v, ok := fs.openFiles.Load(handle)
	if !ok {
		return fmt.Errorf("fsync: filehandle %d not found", handle)
	}
	open := v.(*openFile)
	open.mu.Lock()
	f := open.f
	open.mu.Unlock()
	if f == nil {
		return syscall.EBADF
	}
	return f.Sync()
}

// Flush flushes pending buffers.
func (fs *virtualFS) Flush(handle vfs.VfsHandle) error {
	return nil
}

// Open opens an existing file or creates a new file.
func (fs *virtualFS) Open(p string, flags int, mode int) (vfs.VfsHandle, error) {
	resolvedPath := fs.safePath(p)
	rel := fs.relPath(resolvedPath)

	var f *os.File
	var err error
	if flags&0x200000 != 0 { // O_SYMLINK / O_PATH
		f, err = openSymlink(resolvedPath)
	} else {
		f, err = os.OpenFile(resolvedPath, flags, os.FileMode(mode))
	}

	if err != nil {
		if os.IsNotExist(err) {
			LogEvent(fmt.Sprintf("[VERBOSE] ⚠️ [VFS OPEN] %s: %v", rel, err))
		} else {
			LogEvent(fmt.Sprintf("❌ [SMB] Open %q failed: %v", rel, err))
		}
		return 0, err
	}

	h := randint64()
	fs.openFiles.Store(h, &openFile{
		path:      resolvedPath,
		f:         f,
		h:         h,
		isDir:     false,
		startTime: time.Now(),
	})

	isCreate := (flags & (os.O_CREATE | os.O_TRUNC)) != 0
	if isCreate {
		LogEvent(fmt.Sprintf("[VERBOSE] 📄 [VFS CREATE] %s", rel))
	} else {
		LogEvent(fmt.Sprintf("[VERBOSE] 📄 [VFS OPEN] %s", rel))
	}

	return h, nil
}

// Close closes an open file or directory handle.
func (fs *virtualFS) Close(handle vfs.VfsHandle) error {
	v, ok := fs.openFiles.Load(handle)
	if !ok {
		return fmt.Errorf("close: filehandle %d not found", handle)
	}
	open := v.(*openFile)

	open.mu.Lock()
	f := open.f
	open.f = nil
	isDir := open.isDir
	rel := fs.relPath(open.path)
	startTime := open.startTime
	totalRead := open.totalRead
	totalWritten := open.totalWritten
	open.mu.Unlock()

	fs.openFiles.Delete(handle)
	if f != nil {
		_ = f.Close()
	}

	if !isDir {
		elapsed := time.Since(startTime).Seconds()
		if totalRead > 0 {
			speedMB := 0.0
			if elapsed > 0.05 {
				speedMB = (float64(totalRead) / (1024.0 * 1024.0)) / elapsed
			}
			LogEvent(fmt.Sprintf("✅ [SMB] File download %q completed within %.2fs (%.2f MB/s, %d bytes)", rel, elapsed, speedMB, totalRead))
		} else if totalWritten > 0 {
			speedMB := 0.0
			if elapsed > 0.05 {
				speedMB = (float64(totalWritten) / (1024.0 * 1024.0)) / elapsed
			}
			LogEvent(fmt.Sprintf("✅ [SMB] File upload %q completed within %.2fs (%.2f MB/s, %d bytes)", rel, elapsed, speedMB, totalWritten))
		}
	}
	return nil
}

// Lookup queries metadata for a named entry inside an open directory or root.
func (fs *virtualFS) Lookup(handle vfs.VfsHandle, name string) (*vfs.Attributes, error) {
	parentPath := fs.rootPath
	if handle != 0 {
		v, ok := fs.openFiles.Load(handle)
		if !ok {
			return nil, fmt.Errorf("lookup: filehandle %d not found", handle)
		}
		open := v.(*openFile)
		open.mu.Lock()
		parentPath = open.path
		open.mu.Unlock()
	}

	cleanSub := strings.TrimPrefix(filepath.Clean("/"+strings.ReplaceAll(name, "\\", "/")), "/")
	targetPath := filepath.Join(parentPath, cleanSub)
	if !strings.HasPrefix(targetPath, fs.rootPath) {
		return nil, syscall.EACCES
	}

	info, err := os.Lstat(targetPath)
	if err != nil {
		return nil, err
	}

	return fileInfoToAttr(info)
}

// Mkdir creates a new directory.
func (fs *virtualFS) Mkdir(p string, mode int) (*vfs.Attributes, error) {
	target := fs.safePath(p)
	rel := fs.relPath(target)

	if err := os.Mkdir(target, os.FileMode(mode)); err != nil {
		LogEvent(fmt.Sprintf("❌ [SMB] Mkdir %q failed: %v", rel, err))
		return nil, err
	}

	info, err := os.Stat(target)
	if err != nil {
		return nil, err
	}

	LogEvent(fmt.Sprintf("📁 [SMB] Created directory %q", rel))
	return fileInfoToAttr(info)
}

// Read reads a chunk of bytes from an open file at the specified offset.
func (fs *virtualFS) Read(handle vfs.VfsHandle, buf []byte, offset uint64, flags int) (int, error) {
	if handle == 0 {
		return 0, fmt.Errorf("read: invalid handle 0")
	}

	v, ok := fs.openFiles.Load(handle)
	if !ok {
		return 0, fmt.Errorf("read: filehandle %d not found", handle)
	}
	open := v.(*openFile)
	open.mu.Lock()
	f := open.f
	filePath := open.path
	open.mu.Unlock()
	if f == nil {
		return 0, syscall.EBADF
	}

	n, err := f.ReadAt(buf, int64(offset))
	if n > 0 {
		var logMsg string
		var startMsg string
		now := time.Now()

		open.mu.Lock()
		if !open.startLogged {
			open.startLogged = true
			startMsg = fmt.Sprintf("▶️ [SMB] File download %q started", fs.relPath(filePath))
		}
		open.totalRead += int64(n)
		if open.lastReadLog.IsZero() || now.Sub(open.lastReadLog) > 3*time.Second {
			open.lastReadLog = now
			logMsg = fmt.Sprintf("[VERBOSE] 📖 [VFS READ] %s (%s at offset %s, total: %s)",
				fs.relPath(filePath), formatBytes(int64(n)), formatBytes(int64(offset)), formatBytes(open.totalRead))
		}
		open.mu.Unlock()

		if startMsg != "" {
			LogEvent(startMsg)
		}
		if logMsg != "" {
			LogEvent(logMsg)
		}
	}
	return n, err
}

// Write writes a chunk of bytes to an open file at the specified offset.
func (fs *virtualFS) Write(handle vfs.VfsHandle, buf []byte, offset uint64, flags int) (int, error) {
	if handle == 0 {
		return 0, fmt.Errorf("write: invalid handle 0")
	}

	v, ok := fs.openFiles.Load(handle)
	if !ok {
		return 0, fmt.Errorf("write: filehandle %d not found", handle)
	}
	open := v.(*openFile)
	open.mu.Lock()
	f := open.f
	filePath := open.path
	open.mu.Unlock()
	if f == nil {
		return 0, syscall.EBADF
	}

	n, err := f.WriteAt(buf, int64(offset))
	if n > 0 {
		var logMsg string
		var startMsg string
		now := time.Now()

		open.mu.Lock()
		if !open.startLogged {
			open.startLogged = true
			startMsg = fmt.Sprintf("▶️ [SMB] File upload %q started", fs.relPath(filePath))
		}
		open.totalWritten += int64(n)
		if open.lastWriteLog.IsZero() || now.Sub(open.lastWriteLog) > 3*time.Second {
			open.lastWriteLog = now
			logMsg = fmt.Sprintf("[VERBOSE] ✍️ [VFS WRITE] %s (%s at offset %s, total: %s)",
				fs.relPath(filePath), formatBytes(int64(n)), formatBytes(int64(offset)), formatBytes(open.totalWritten))
		}
		open.mu.Unlock()

		if startMsg != "" {
			LogEvent(startMsg)
		}
		if logMsg != "" {
			LogEvent(logMsg)
		}
	}
	return n, err
}

// OpenDir opens a directory for enumeration.
func (fs *virtualFS) OpenDir(p string) (vfs.VfsHandle, error) {
	resolvedPath := fs.safePath(p)
	rel := fs.relPath(resolvedPath)

	f, err := os.OpenFile(resolvedPath, 0, 0)
	if err != nil {
		if os.IsNotExist(err) {
			LogEvent(fmt.Sprintf("[VERBOSE] ⚠️ [VFS OPENDIR] %s: %v", rel, err))
		} else {
			LogEvent(fmt.Sprintf("❌ [SMB] OpenDir %q failed: %v", rel, err))
		}
		return 0, err
	}

	h := randint64()
	fs.openFiles.Store(h, &openFile{
		path:   resolvedPath,
		f:      f,
		h:      h,
		isDir:  true,
		dirPos: 0,
	})

	LogEvent(fmt.Sprintf("[VERBOSE] 📂 [VFS OPENDIR] %s", rel))
	return h, nil
}

// ReadDir enumerates entries inside an open directory.
func (fs *virtualFS) ReadDir(handle vfs.VfsHandle, flags int, maxEntries int) ([]vfs.DirInfo, error) {
	if handle == 0 {
		return nil, nil
	}

	v, ok := fs.openFiles.Load(handle)
	if !ok {
		return nil, fmt.Errorf("readdir: filehandle %d not found", handle)
	}
	open := v.(*openFile)

	open.mu.Lock()
	if open.f == nil {
		open.mu.Unlock()
		return nil, syscall.EBADF
	}

	var results []vfs.DirInfo

	// If client requested restart, reset directory cursor
	if flags&vfs.ReadDirRestart != 0 {
		_, _ = open.f.Seek(0, 0)
		open.dirPos = 0
	}

	// SMB2 expects "." and ".." virtual directory entries on initial enumeration
	if open.dirPos == 0 {
		info, err := open.f.Stat()
		if err != nil {
			open.mu.Unlock()
			return nil, err
		}
		attrs, err := fileInfoToAttr(info)
		if err != nil {
			open.mu.Unlock()
			return nil, err
		}

		results = append(results,
			vfs.DirInfo{
				Name:       ".",
				Attributes: *attrs,
			},
			vfs.DirInfo{
				Name:       "..",
				Attributes: *attrs,
			},
		)
	}

	entries, err := open.f.ReadDir(maxEntries)
	if len(entries) == 0 && err != nil && (err != io.EOF || open.dirPos != 0) {
		open.mu.Unlock()
		return nil, err
	}

	for _, entry := range entries {
		stat, statErr := entry.Info()
		if statErr != nil {
			log.Debugf("[VFS ReadDir] Stat error for entry %s: %v", entry.Name(), statErr)
			continue
		}

		attr, attrErr := fileInfoToAttr(stat)
		if attrErr != nil {
			log.Debugf("[VFS ReadDir] Attr conversion error for entry %s: %v", entry.Name(), attrErr)
			continue
		}

		results = append(results, vfs.DirInfo{
			Name:       entry.Name(),
			Attributes: *attr,
		})
	}

	firstEnum := open.dirPos == 0
	dirPath := open.path
	open.dirPos = 1
	open.mu.Unlock()

	if firstEnum {
		LogEvent(fmt.Sprintf("[VERBOSE] 📂 [VFS LIST] Enumerated %s (found %d items)", fs.relPath(dirPath), len(entries)))
	}

	return results, nil
}

// Readlink reads the target of a symbolic link.
func (fs *virtualFS) Readlink(handle vfs.VfsHandle) (string, error) {
	if handle == 0 {
		return "", fmt.Errorf("readlink: invalid handle 0")
	}

	v, ok := fs.openFiles.Load(handle)
	if !ok {
		return "", fmt.Errorf("readlink: filehandle %d not found", handle)
	}
	open := v.(*openFile)
	open.mu.Lock()
	p := open.path
	open.mu.Unlock()
	return os.Readlink(p)
}

// Unlink deletes a file or directory.
func (fs *virtualFS) Unlink(handle vfs.VfsHandle) error {
	if handle == 0 {
		return fmt.Errorf("unlink: invalid handle 0")
	}

	v, ok := fs.openFiles.Load(handle)
	if !ok {
		return fmt.Errorf("unlink: filehandle %d not found", handle)
	}
	open := v.(*openFile)
	open.mu.Lock()
	p := open.path
	open.mu.Unlock()
	rel := fs.relPath(p)

	err := os.Remove(p)
	if err != nil {
		LogEvent(fmt.Sprintf("❌ [SMB] Delete %q failed: %v", rel, err))
		return err
	}
	LogEvent(fmt.Sprintf("🗑️ [SMB] Deleted %q", rel))
	return nil
}

// Rmdir removes a directory. In SMB2, deletion is triggered via Unlink / disposition on close.
func (fs *virtualFS) Rmdir(vfs.VfsNode, string) error {
	return nil
}

// Rename moves or renames a file or directory.
func (fs *virtualFS) Rename(from vfs.VfsHandle, to string, flags int) error {
	if from == 0 {
		return fmt.Errorf("rename: invalid source handle 0")
	}

	v, ok := fs.openFiles.Load(from)
	if !ok {
		return fmt.Errorf("rename: filehandle %d not found", from)
	}
	open := v.(*openFile)
	target := fs.safePath(to)

	open.mu.Lock()
	srcPath := open.path
	srcRel := fs.relPath(srcPath)
	dstRel := fs.relPath(target)

	// flags == 0: fail if target exists
	if flags == 0 {
		if _, err := os.Stat(target); err == nil {
			open.mu.Unlock()
			return fmt.Errorf("rename: target %q already exists", target)
		}
	}

	if err := os.Rename(srcPath, target); err != nil {
		open.mu.Unlock()
		LogEvent(fmt.Sprintf("❌ [SMB] Rename %q -> %q failed: %v", srcRel, dstRel, err))
		return err
	}
	open.path = target
	open.mu.Unlock()

	LogEvent(fmt.Sprintf("✏️ [SMB] Renamed %q -> %q", srcRel, dstRel))
	return nil
}

// Truncate resizes a file to the specified length.
func (fs *virtualFS) Truncate(handle vfs.VfsHandle, length uint64) error {
	if handle == 0 {
		return fmt.Errorf("truncate: invalid handle 0")
	}

	v, ok := fs.openFiles.Load(handle)
	if !ok {
		return fmt.Errorf("truncate: filehandle %d not found", handle)
	}
	open := v.(*openFile)
	open.mu.Lock()
	f := open.f
	open.mu.Unlock()
	if f == nil {
		return syscall.EBADF
	}

	return f.Truncate(int64(length))
}

// Symlink creates a symbolic link.
func (fs *virtualFS) Symlink(targetHandle vfs.VfsHandle, source string, flag int) (*vfs.Attributes, error) {
	v, ok := fs.openFiles.Load(targetHandle)
	if !ok {
		return nil, fmt.Errorf("symlink: filehandle %d not found", targetHandle)
	}
	open := v.(*openFile)

	open.mu.Lock()
	defer open.mu.Unlock()

	target := open.path
	if open.f != nil {
		if err := open.f.Close(); err != nil {
			return nil, err
		}
		open.f = nil
	}
	_ = os.Remove(target)

	if err := os.Symlink(source, target); err != nil {
		return nil, err
	}

	linkFile, err := openSymlink(target)
	if err != nil {
		return nil, err
	}
	open.f = linkFile

	info, err := open.f.Stat()
	if err != nil {
		return nil, err
	}

	return fileInfoToAttr(info)
}

// Link creates a hard link. Not typically supported on Android filesystems.
func (fs *virtualFS) Link(vfs.VfsNode, vfs.VfsNode, string) (*vfs.Attributes, error) {
	return nil, nil
}

// Listxattr returns a list of extended attribute keys.
func (fs *virtualFS) Listxattr(handle vfs.VfsHandle) ([]string, error) {
	if handle == 0 {
		return nil, fmt.Errorf("listxattr: invalid handle 0")
	}
	v, ok := fs.openFiles.Load(handle)
	if !ok {
		return nil, fmt.Errorf("listxattr: filehandle %d not found", handle)
	}
	open := v.(*openFile)
	open.mu.Lock()
	f := open.f
	open.mu.Unlock()
	if f == nil {
		return []string{}, nil
	}

	names, err := xattr.FList(f)
	if err != nil {
		return []string{}, nil
	}
	return names, nil
}

// Getxattr reads an extended attribute value.
func (fs *virtualFS) Getxattr(handle vfs.VfsHandle, key string, val []byte) (int, error) {
	if handle == 0 {
		return 0, fmt.Errorf("getxattr: invalid handle 0")
	}
	v, ok := fs.openFiles.Load(handle)
	if !ok {
		return 0, fmt.Errorf("getxattr: filehandle %d not found", handle)
	}
	open := v.(*openFile)
	open.mu.Lock()
	f := open.f
	open.mu.Unlock()
	if f == nil {
		return 0, syscall.EBADF
	}

	data, err := xattr.FGet(f, key)
	if err != nil {
		return 0, err
	}

	n := len(data)
	if val != nil {
		n = copy(val, data)
	}
	return n, nil
}

// Setxattr sets an extended attribute.
func (fs *virtualFS) Setxattr(handle vfs.VfsHandle, key string, val []byte) error {
	if handle == 0 {
		return fmt.Errorf("setxattr: invalid handle 0")
	}
	v, ok := fs.openFiles.Load(handle)
	if !ok {
		return fmt.Errorf("setxattr: filehandle %d not found", handle)
	}
	open := v.(*openFile)
	open.mu.Lock()
	f := open.f
	open.mu.Unlock()
	if f == nil {
		return syscall.EBADF
	}

	_ = xattr.FSet(f, key, val)
	return nil
}

// Removexattr removes an extended attribute.
func (fs *virtualFS) Removexattr(handle vfs.VfsHandle, key string) error {
	if handle == 0 {
		return fmt.Errorf("removexattr: invalid handle 0")
	}
	v, ok := fs.openFiles.Load(handle)
	if !ok {
		return fmt.Errorf("removexattr: filehandle %d not found", handle)
	}
	open := v.(*openFile)
	open.mu.Lock()
	f := open.f
	open.mu.Unlock()
	if f == nil {
		return syscall.EBADF
	}

	_ = xattr.FRemove(f, key)
	return nil
}

// Lock implements vfs.ByteRangeLocker to support byte-range locking on open files.
func (fs *virtualFS) Lock(handle vfs.VfsHandle, locks []vfs.ByteRangeLock) error {
	v, ok := fs.openFiles.Load(handle)
	if !ok {
		return syscall.EBADF
	}
	open := v.(*openFile)
	open.mu.Lock()
	isDir := open.isDir
	f := open.f
	open.mu.Unlock()
	if isDir || f == nil {
		return syscall.EBADF
	}
	return applyFileLocks(f, locks)
}
