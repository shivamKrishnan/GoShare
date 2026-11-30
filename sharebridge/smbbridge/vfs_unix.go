//go:build !windows

package smbbridge

import (
	"os"
	"syscall"

	"github.com/macos-fuse-t/go-smb2/vfs"
	"golang.org/x/sys/unix"
)

// statFS queries filesystem statistics (block size, free blocks, total blocks)
// using unix.Statfs. Compatible with Linux and Android OS environments.
func statFS(rootPath string) (*vfs.FSAttributes, error) {
	var statfs unix.Statfs_t
	if err := unix.Statfs(rootPath, &statfs); err != nil {
		// Fallback attributes to prevent crashing if statfs is restricted
		// on certain Android partitions or custom storage providers.
		a := &vfs.FSAttributes{}
		a.SetAvailableBlocks(1000000)
		a.SetBlockSize(4096)
		a.SetBlocks(1000000)
		a.SetFiles(1000000)
		a.SetFreeBlocks(1000000)
		a.SetFreeFiles(1000000)
		a.SetIOSize(4096)
		return a, nil
	}

	a := &vfs.FSAttributes{}
	a.SetAvailableBlocks(uint64(statfs.Bavail))
	a.SetBlockSize(uint64(statfs.Bsize))
	a.SetBlocks(uint64(statfs.Blocks))
	a.SetFiles(uint64(statfs.Files))
	a.SetFreeBlocks(uint64(statfs.Bfree))
	a.SetFreeFiles(uint64(statfs.Ffree))
	a.SetIOSize(uint64(statfs.Bsize))
	return a, nil
}

// openSymlink opens a symlink file without following the link target.
func openSymlink(p string) (*os.File, error) {
	fd, err := unix.Open(p, unix.O_PATH|unix.O_NOFOLLOW, 0)
	if err != nil {
		return nil, err
	}
	return os.NewFile(uintptr(fd), p), nil
}

// applyFileLocks applies advisory byte-range locks via syscall.FcntlFlock.
// On Android, if the underlying filesystem (e.g., FUSE, sdcardfs, FAT32) returns
// ENOTSUP, EOPNOTSUPP, or ENOSYS, the error is gracefully suppressed so the
// SMB server continues relying on its internal in-memory SMB locking tables.
func applyFileLocks(file *os.File, locks []vfs.ByteRangeLock) error {
	const maxInt64 = uint64(^uint64(0) >> 1)
	for _, lock := range locks {
		if lock.Offset > maxInt64 || lock.Length > maxInt64 {
			return syscall.EOVERFLOW
		}
		flock := syscall.Flock_t{
			Start:  int64(lock.Offset),
			Len:    int64(lock.Length),
			Whence: int16(os.SEEK_SET),
		}
		switch lock.Type {
		case vfs.ByteRangeLockShared:
			flock.Type = syscall.F_RDLCK
		case vfs.ByteRangeLockExclusive:
			flock.Type = syscall.F_WRLCK
		case vfs.ByteRangeLockUnlock:
			flock.Type = syscall.F_UNLCK
		default:
			return syscall.EINVAL
		}
		cmd := syscall.F_SETLKW
		if lock.FailImmediately || lock.Type == vfs.ByteRangeLockUnlock {
			cmd = syscall.F_SETLK
		}
		if err := syscall.FcntlFlock(file.Fd(), cmd, &flock); err != nil {
			if err == syscall.ENOTSUP || err == syscall.EOPNOTSUPP || err == syscall.ENOSYS {
				// Underlying storage driver does not support posix flock;
				// the SMB server layer handles concurrent access via in-memory lock tracking.
				return nil
			}
			return err
		}
	}
	return nil
}
