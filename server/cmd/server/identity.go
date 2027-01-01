package main

import (
	"errors"
	"maps"
	"net/http"
	"time"
)

// stableDeviceIDLocked returns the persisted identity rather than deriving it
// from a potentially rotated credential. Caller holds s.mu.
func (s *server) stableDeviceIDLocked(token string) string {
	if id := s.devices[token].ID; id != "" {
		return id
	}
	return deviceID(token)
}

// rotateOfflineIdentityLocked migrates durable references in one transaction.
// Internal only: callers must quiesce all request handlers before invoking it.
// Active uploads are deliberately rejected rather than silently reassigned.
var errIdentityUnavailable = errors.New("identity unavailable")
var errIdentityUpload = errors.New("active uploads must finish first")
var errIdentityNotFound = errors.New("device ID not found")
var errIdentityAmbiguous = errors.New("ambiguous device ID")

func (s *server) rotateOfflineIdentityLocked(old string) (string, error) {
	name, ok := s.tokens[old]
	if !ok || s.devices[old].PendingApproval {
		return "", errIdentityUnavailable
	}
	for _, u := range s.uploads {
		if u.SenderToken == old || u.RecipientToken == old {
			return "", errIdentityUpload
		}
	}
	next := randomHex(32)
	for s.tokens[next] != "" {
		next = randomHex(32)
	}
	tokens, devices, pairs, paired, links, transfers := s.tokens, s.devices, s.pairs, s.paired, s.links, s.transfers
	s.tokens = maps.Clone(tokens)
	s.devices = maps.Clone(devices)
	s.pairs = maps.Clone(pairs)
	s.paired = make(map[string]string, len(paired))
	s.links = make(map[string]map[string]bool, len(links))
	s.transfers = maps.Clone(transfers)
	replace := func(v string) string {
		if v == old {
			return next
		}
		return v
	}
	d := devices[old]
	d.ID = s.stableDeviceIDLocked(old)
	d.Name = name
	d.LastSeen = time.Time{}
	d.Presence = ""
	delete(s.tokens, old)
	delete(s.devices, old)
	s.tokens[next] = name
	s.devices[next] = d
	for k, p := range pairs {
		if p.OwnerToken == old {
			delete(s.pairs, k)
		}
	}
	for k, v := range paired {
		s.paired[replace(k)] = replace(v)
	}
	for k, targets := range links {
		out := make(map[string]bool, len(targets))
		for target, v := range targets {
			out[replace(target)] = v
		}
		s.links[replace(k)] = out
	}
	for k, t := range transfers {
		t.SenderToken = replace(t.SenderToken)
		t.RecipientToken = replace(t.RecipientToken)
		s.transfers[k] = t
	}
	if err := s.persistLocked(); err != nil {
		s.tokens, s.devices, s.pairs, s.paired, s.links, s.transfers = tokens, devices, pairs, paired, links, transfers
		return "", err
	}
	s.seenMu.Lock()
	delete(s.seen, old)
	s.seenMu.Unlock()
	return next, nil
}

// recoverOfflineDevice resolves an exact, unique persisted device ID.
// Only the offline maintenance command may call this function.
func (s *server) recoverOfflineDevice(id string) (string, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	var old string
	for token := range s.tokens {
		if s.stableDeviceIDLocked(token) == id {
			if old != "" {
				return "", errIdentityAmbiguous
			}
			old = token
		}
	}
	if old == "" {
		return "", errIdentityNotFound
	}
	return s.rotateOfflineIdentityLocked(old)
}

// Recovery authenticates before taking its exclusive gate. The long poll has
// its own short, revalidated critical sections; idle waiting must not block recovery.
func (s *server) isolateRecovery(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if !(r.Method == http.MethodPost && r.URL.Path == "/admin/devices/recover") &&
			!((r.Method == http.MethodGet || r.Method == http.MethodHead) && r.URL.Path == "/api/v1/transfers") {
			s.requestGate.RLock()
			defer s.requestGate.RUnlock()
		}
		next.ServeHTTP(w, r)
	})
}
