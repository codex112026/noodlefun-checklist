//go:build linux || darwin || freebsd || openbsd || netbsd || dragonfly

package main

import "testing"

func TestDataDirectoryExclusiveLock(t *testing.T) {
	dir := t.TempDir()
	first, err := lockDataDirectory(dir)
	if err != nil {
		t.Fatal(err)
	}
	if second, err := lockDataDirectory(dir); err == nil {
		second.Close()
		first.Close()
		t.Fatal("second lock succeeded")
	}
	if err := first.Close(); err != nil {
		t.Fatal(err)
	}
	third, err := lockDataDirectory(dir)
	if err != nil {
		t.Fatal(err)
	}
	defer third.Close()
}
