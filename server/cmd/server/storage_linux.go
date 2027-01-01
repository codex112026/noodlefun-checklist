package main

import (
	"math"
	"syscall"
)

func diskAvailable(dir string) (int64, bool) {
	var st syscall.Statfs_t
	if syscall.Statfs(dir, &st) != nil || st.Bsize <= 0 {
		return 0, false
	}
	if st.Bavail > uint64(math.MaxInt64)/uint64(st.Bsize) {
		return math.MaxInt64, true
	}
	return int64(st.Bavail * uint64(st.Bsize)), true
}
