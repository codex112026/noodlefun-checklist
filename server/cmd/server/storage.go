package main

import (
	"math"
	"net/http"
)

type storageSnapshot struct {
	Used              int64 `json:"used"`
	Limit             int64 `json:"limit"`
	DiskFree          int64 `json:"diskFree"`
	Available         int64 `json:"available"`
	EffectiveCapacity int64 `json:"effectiveCapacity"`
	Known             bool  `json:"known"`
	Percent           int   `json:"percent"`
	Warning           bool  `json:"warning"`
}

func calculateStorage(used, limit, free int64, known bool) storageSnapshot {
	used = max(0, used)
	out := storageSnapshot{Used: used, Limit: max(0, limit), DiskFree: free, Known: known}
	if !known {
		return out
	}
	out.DiskFree = max(0, free)
	out.Available = out.DiskFree
	if limit > 0 {
		out.Available = min(out.Available, max(0, limit-used))
	}
	out.EffectiveCapacity = used + min(out.Available, math.MaxInt64-used)
	if out.EffectiveCapacity > 0 {
		out.Percent = int(100 * float64(used) / float64(out.EffectiveCapacity))
	}
	out.Warning = out.Available == 0 || out.Percent >= 90 || out.DiskFree < 64*1024*1024
	return out
}

func (s *server) adminStorage(w http.ResponseWriter, _ *http.Request, _ string) {
	s.mu.RLock()
	used := s.usedBytesLocked()
	s.mu.RUnlock()
	free, known := diskAvailable(s.dataDir)
	w.Header().Set("Cache-Control", "no-store")
	jsonOut(w, 200, calculateStorage(used, s.conf().MaxStorage, free, known))
}
