package main

import (
	"errors"
	"net/http"
	"time"
)

// Temporary upload allocations share the logical quota and filesystem headroom.
// Known sizes reserve exactly the body length. Unknown sizes reserve the
// smaller of the configured maximum and all remaining capacity. No global
// mutex is held while a remote client sends bytes.
func (s *server) reserveStage(r *http.Request, maxBody int64) (int64, func(), int) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if r.ContentLength > maxBody {
		return 0, nil, 413
	}
	if s.stagingCount >= 4 {
		return 0, nil, 503
	}
	available := maxBody
	if limit := s.conf().MaxStorage; limit > 0 {
		available = min(available, max(0, limit-s.usedBytesLocked()-s.stagingBytes))
	}
	if free, known := diskAvailable(s.dataDir); known {
		available = min(available, max(0, free-s.stagingBytes-16*1024*1024))
	}
	if r.ContentLength >= 0 {
		if r.ContentLength > available {
			return 0, nil, 507
		}
		available = r.ContentLength
	}
	if available <= 0 {
		return 0, nil, 507
	}
	s.stagingBytes += available
	s.stagingCount++
	released := false
	// Caller holds s.mu; may call exactly once early before final commit.
	return available, func() {
		if !released {
			s.stagingBytes -= available
			s.stagingCount--
			released = true
		}
	}, 0
}

func stageError(w http.ResponseWriter, err error) {
	var oversized *http.MaxBytesError
	if errors.As(err, &oversized) {
		http.Error(w, "upload exceeds capacity or request limit", 413)
		return
	}
	http.Error(w, "upload interrupted or storage unavailable", 507)
}

// Bounded per-body deadline, not global header/read timeout for downloads or long poll.
// Test recorders may not implement deadlines; actual net/http supports them.
func uploadDeadline(w http.ResponseWriter, duration time.Duration) func() {
	c := http.NewResponseController(w)
	_ = c.SetReadDeadline(time.Now().Add(duration))
	return func() { _ = c.SetReadDeadline(time.Time{}) }
}
