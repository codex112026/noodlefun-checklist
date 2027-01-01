//go:build !linux && !darwin && !freebsd && !openbsd && !netbsd && !dragonfly

package main

import (
	"errors"
	"os"
)

func lockDataDirectory(dir string) (*os.File, error) {
	return nil, errors.New("exclusive data directory locking is unsupported on this server platform")
}
