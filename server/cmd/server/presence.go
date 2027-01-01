package main

import (
	"time"
)

// A running long-poll refreshes presence every 10 seconds; Android also sends a 30-second heartbeat.
// Allow a margin for network jitter while retiring disconnected clients within one minute.
const onlineWindow = 55 * time.Second

// Only explicit heartbeats renew an R5 presence lease. Legacy devices retain
// their previous activity semantics. Standby means scheduled, never online.
const standbyWindow = 45 * time.Minute

func (s *server) presenceLocked(token string) (string, time.Time) {
	d := s.devices[token]
	last := d.LastSeen
	if d.Presence == "" {
		_, t := s.online(token)
		if t.After(last) {
			last = t
		}
	}
	age := time.Since(last)
	if !d.PendingApproval && !last.IsZero() && age >= 0 {
		if d.Presence == "standby" && age < standbyWindow {
			return "standby", last
		}
		if (d.Presence == "" || d.Presence == "online") && age < onlineWindow {
			return "online", last
		}
	}
	return "offline", last
}

func (s *server) touch(token string) {
	s.seenMu.Lock()
	if s.seen == nil {
		s.seen = map[string]time.Time{}
	}
	s.seen[token] = time.Now()
	s.seenMu.Unlock()
}

func (s *server) online(token string) (bool, time.Time) {
	s.seenMu.Lock()
	defer s.seenMu.Unlock()
	t, ok := s.seen[token]
	if !ok {
		return false, time.Time{}
	}
	return time.Since(t) < onlineWindow, t
}

// instance is a random id that identifies this particular server. Clients remember it so that a
// local-network address is only trusted if it really answers as the same server.
func (s *server) instance() string {
	s.mu.RLock()
	id := s.instanceID
	s.mu.RUnlock()
	if id != "" {
		return id
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.instanceID == "" {
		s.instanceID = randomHex(8)
		if s.persistLocked() != nil {
			s.instanceID = ""
		}
	}
	return s.instanceID
}

// pendingFor lists what is waiting for this device and is still deliverable.
func (s *server) pendingFor(token string) []transfer {
	now := time.Now()
	s.mu.RLock()
	defer s.mu.RUnlock()
	items := make([]transfer, 0)
	for _, item := range s.transfers {
		if item.RecipientToken == token && item.Status == "pending" && !s.transferExpired(item, now) {
			items = append(items, item)
		}
	}
	return items
}
