//go:build linux || darwin || freebsd || openbsd || netbsd || dragonfly

package main

import (
	"fmt"
	"os"
	"path/filepath"
	"syscall"
)

// Keep the lock file in place: unlinking it would allow a second inode to be locked.
func lockDataDirectory(dir string) (*os.File, error) {
	f, err := os.OpenFile(filepath.Join(dir, ".homedrop.lock"), os.O_CREATE|os.O_RDWR, 0600)
	if err != nil {
		return nil, err
	}
	if err = syscall.Flock(int(f.Fd()), syscall.LOCK_EX|syscall.LOCK_NB); err != nil {
		f.Close()
		return nil, fmt.Errorf("data directory already locked or locking unavailable: %w", err)
	}
	return f, nil
}
