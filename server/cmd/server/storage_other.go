//go:build !linux

package main

// Unknown is preferable to treating total host capacity as available bytes.
func diskAvailable(_ string) (int64, bool) { return 0, false }
