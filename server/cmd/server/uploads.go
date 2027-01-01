package main

import (
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"math/big"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
)

// upload is a resumable upload session. The bytes received so far are simply the size of
// <id>.upload on disk, so a client can always ask "where did I get to?" and continue from there.
type upload struct {
	ID             string    `json:"id"`
	Name           string    `json:"name"`
	Size           int64     `json:"size"`
	Kind           string    `json:"kind"`   // "device" or "web"
	Pickup         bool      `json:"pickup"` // also hand out a 4-digit code / QR for browser download
	SenderToken    string    `json:"senderToken"`
	RecipientToken string    `json:"recipientToken"`
	CreatedAt      time.Time `json:"createdAt"`
	UpdatedAt      time.Time `json:"updatedAt"`
}

// transferView is what the sender sees; it additionally exposes the web pickup code.
type transferView struct {
	transfer
	PickupCode       string     `json:"pickupCode,omitempty"`
	PickupToken      string     `json:"pickupToken,omitempty"`
	PickupUntil      *time.Time `json:"pickupUntil,omitempty"`
	Downloaded       bool       `json:"downloaded"`
	DownloadedAt     *time.Time `json:"downloadedAt,omitempty"`
	DownloadedVia    string     `json:"downloadedVia,omitempty"`
	PayloadAvailable bool       `json:"payloadAvailable"`
	RetainUntil      *time.Time `json:"retainUntil,omitempty"`
}

// newPickupCode is 4 digits, easy to read out loud. It is only a convenience: it is rate limited, it
// stops working after PickupTTL, and the QR code carries a much longer secret instead.
func newPickupCode() string {
	n, err := rand.Int(rand.Reader, big.NewInt(10000))
	if err != nil {
		panic(err)
	}
	return fmt.Sprintf("%04d", n.Int64())
}

func normalizePickupCode(in string) string {
	var b strings.Builder
	for _, r := range in {
		if r >= '0' && r <= '9' {
			b.WriteRune(r)
		}
	}
	return b.String()
}

func safeFileName(name string) string {
	safe := filepath.Base(strings.ReplaceAll(name, "\\", "/"))
	if safe == "." || safe == "/" || safe == "" || safe == ".." {
		return "upload.bin"
	}
	return safe
}

func (s *server) uploadLock(id string) *sync.Mutex {
	m, _ := s.upLocks.LoadOrStore(id, &sync.Mutex{})
	return m.(*sync.Mutex)
}

func (s *server) uploadPath(id string) string { return filepath.Join(s.dataDir, id+".upload") }

// authedToken returns the bearer token if it belongs to a known device, writing a 401 otherwise.
func (s *server) authedToken(w http.ResponseWriter, r *http.Request) (string, bool) {
	token := bearerToken(r)
	if token == "" || !s.auth(r) {
		jsonOut(w, 401, map[string]string{"error": "unauthorized"})
		return "", false
	}
	return token, true
}

func (s *server) ownedUpload(w http.ResponseWriter, r *http.Request, token string) (upload, bool) {
	id := r.PathValue("id")
	if !validID(id) {
		http.NotFound(w, r)
		return upload{}, false
	}
	s.mu.RLock()
	u, ok := s.uploads[id]
	s.mu.RUnlock()
	if !ok || u.SenderToken != token {
		http.NotFound(w, r)
		return upload{}, false
	}
	return u, true
}

func (s *server) registerUploadRoutes(m *http.ServeMux) {
	m.HandleFunc("POST /api/v1/uploads", func(w http.ResponseWriter, r *http.Request) {
		token, ok := s.authedToken(w, r)
		if !ok {
			return
		}
		var in struct {
			Name     string `json:"name"`
			Size     int64  `json:"size"`
			Target   string `json:"target"`
			DeviceID string `json:"deviceId"`
			Pickup   bool   `json:"pickup"`
		}
		if json.NewDecoder(http.MaxBytesReader(w, r.Body, 8192)).Decode(&in) != nil || in.Size < 0 || strings.TrimSpace(in.Name) == "" {
			jsonOut(w, 400, map[string]string{"error": "name and size required"})
			return
		}
		kind := "device"
		if in.Target == "web" {
			kind = "web"
		} else if in.Target != "" && in.Target != "device" {
			jsonOut(w, 400, map[string]string{"error": "target must be 'device' or 'web'"})
			return
		}
		id := randomHex(16)
		s.mu.Lock()
		if _, active := s.tokens[token]; !active || s.devices[token].PendingApproval {
			s.mu.Unlock()
			jsonOut(w, 401, map[string]string{"error": "unauthorized"})
			return
		}
		recipient := s.paired[token]
		if kind == "web" {
			recipient = ""
		}
		if kind == "device" && in.DeviceID != "" {
			kind = "universal-device"
			recipient = s.resolveLocked(in.DeviceID)
			if recipient == "" || recipient == token || s.devices[recipient].PendingApproval || !s.links[token][recipient] {
				s.mu.Unlock()
				jsonOut(w, 403, map[string]string{"error": "device must be registered and linked before sending"})
				return
			}
		}
		if kind == "device" && recipient == "" {
			s.mu.Unlock()
			jsonOut(w, 409, map[string]string{"error": "no paired device"})
			return
		}
		if err := s.checkCapacityLocked(in.Size); err != nil {
			s.mu.Unlock()
			jsonOut(w, 507, storageFullBody(s))
			return
		}
		f, err := os.OpenFile(s.uploadPath(id), os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0600)
		if err != nil {
			s.mu.Unlock()
			jsonOut(w, 500, map[string]string{"error": "storage unavailable"})
			return
		}
		_ = f.Close()
		now := time.Now().UTC()
		u := upload{ID: id, Name: safeFileName(in.Name), Size: in.Size, Kind: kind, Pickup: kind == "web", SenderToken: token, RecipientToken: recipient, CreatedAt: now, UpdatedAt: now}
		s.uploads[id] = u
		if err := s.persistLocked(); err != nil {
			delete(s.uploads, id)
			s.mu.Unlock()
			_ = os.Remove(s.uploadPath(id))
			jsonOut(w, 500, map[string]string{"error": "state persistence failed"})
			return
		}
		s.mu.Unlock()
		jsonOut(w, 201, map[string]any{"id": id, "chunkSize": s.conf().ChunkSize, "received": 0, "size": u.Size})
	})

	m.HandleFunc("GET /api/v1/uploads/{id}", func(w http.ResponseWriter, r *http.Request) {
		token, ok := s.authedToken(w, r)
		if !ok {
			return
		}
		u, ok := s.ownedUpload(w, r, token)
		if !ok {
			return
		}
		lock := s.uploadLock(u.ID)
		lock.Lock()
		defer lock.Unlock()
		fi, err := os.Stat(s.uploadPath(u.ID))
		if err != nil {
			http.NotFound(w, r)
			return
		}
		jsonOut(w, 200, map[string]any{"id": u.ID, "size": u.Size, "received": fi.Size(), "chunkSize": s.conf().ChunkSize})
	})

	m.HandleFunc("PUT /api/v1/uploads/{id}", func(w http.ResponseWriter, r *http.Request) {
		token, ok := s.authedToken(w, r)
		if !ok {
			return
		}
		u, ok := s.ownedUpload(w, r, token)
		if !ok {
			return
		}
		offset, err := strconv.ParseInt(r.URL.Query().Get("offset"), 10, 64)
		if err != nil || offset < 0 {
			jsonOut(w, 400, map[string]string{"error": "offset required"})
			return
		}
		lock := s.uploadLock(u.ID)
		lock.Lock()
		defer lock.Unlock()
		path := s.uploadPath(u.ID)
		fi, err := os.Stat(path)
		if err != nil {
			http.NotFound(w, r)
			return
		}
		current := fi.Size()
		if offset != current {
			jsonOut(w, 409, map[string]any{"error": "offset mismatch", "received": current})
			return
		}
		remaining := u.Size - current
		if r.ContentLength > remaining {
			jsonOut(w, 413, map[string]any{"error": "chunk exceeds declared file size", "received": current})
			return
		}
		f, err := os.OpenFile(path, os.O_WRONLY|os.O_APPEND, 0600)
		if err != nil {
			jsonOut(w, 500, map[string]string{"error": "storage unavailable"})
			return
		}
		n, copyErr := io.Copy(f, http.MaxBytesReader(w, r.Body, remaining+1))
		if copyErr == nil {
			copyErr = f.Sync()
		}
		closeErr := f.Close()
		if copyErr != nil || closeErr != nil || n > remaining {
			// Roll back the partial chunk so "received" always sits on a chunk boundary the client knows.
			_ = os.Truncate(path, current)
			code := 400
			if n > remaining {
				code = 413
			}
			jsonOut(w, code, map[string]any{"error": "chunk upload failed", "received": current})
			return
		}
		s.mu.Lock()
		if cur, ok := s.uploads[u.ID]; ok {
			cur.UpdatedAt = time.Now().UTC()
			s.uploads[u.ID] = cur
		}
		s.mu.Unlock()
		jsonOut(w, 200, map[string]any{"received": current + n})
	})

	m.HandleFunc("POST /api/v1/uploads/{id}/finish", func(w http.ResponseWriter, r *http.Request) {
		token, ok := s.authedToken(w, r)
		if !ok {
			return
		}
		id := r.PathValue("id")
		if !validID(id) {
			http.NotFound(w, r)
			return
		}
		var in struct {
			SHA256 string `json:"sha256"`
		}
		_ = json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&in)

		lock := s.uploadLock(id)
		lock.Lock()
		defer lock.Unlock()

		s.mu.RLock()
		u, active := s.uploads[id]
		existing, done := s.transfers[id]
		s.mu.RUnlock()
		if !active {
			// A retried "finish" whose first answer was lost must not fail.
			if done && existing.SenderToken == token {
				if existing.Status == "orphaned" {
					jsonOut(w, 409, map[string]string{"error": "recipient authorization revoked; file protected for administrator review"})
					return
				}
				jsonOut(w, 200, s.viewFor(existing))
				return
			}
			http.NotFound(w, r)
			return
		}
		if u.SenderToken != token {
			http.NotFound(w, r)
			return
		}
		path := s.uploadPath(id)
		fi, err := os.Stat(path)
		if err != nil {
			http.NotFound(w, r)
			return
		}
		if fi.Size() != u.Size {
			jsonOut(w, 409, map[string]any{"error": "upload incomplete", "received": fi.Size(), "size": u.Size})
			return
		}
		f, err := os.Open(path)
		if err != nil {
			jsonOut(w, 500, map[string]string{"error": "storage unavailable"})
			return
		}
		h := sha256.New()
		_, copyErr := io.Copy(h, f)
		_ = f.Close()
		if copyErr != nil {
			jsonOut(w, 500, map[string]string{"error": "could not read upload"})
			return
		}
		digest := hex.EncodeToString(h.Sum(nil))
		if in.SHA256 != "" && !strings.EqualFold(in.SHA256, digest) {
			if !s.dropUpload(id) {
				http.Error(w, "persistence failed", 500)
				return
			}
			jsonOut(w, 422, map[string]string{"error": "sha256 mismatch, upload discarded"})
			return
		}
		if err := os.Rename(path, filepath.Join(s.dataDir, id+".bin")); err != nil {
			jsonOut(w, 500, map[string]string{"error": "storage commit failed"})
			return
		}
		cfg := s.conf()
		now := time.Now().UTC()
		item := transfer{
			fileMeta:       fileMeta{ID: id, Name: u.Name, Size: u.Size, SHA256: digest, CreatedAt: now},
			SenderName:     s.nameOf(u.SenderToken),
			RecipientName:  s.nameOf(u.RecipientToken),
			RecipientToken: u.RecipientToken,
			SenderToken:    u.SenderToken,
			Kind:           u.Kind,
			Status:         "pending",
			ExpiresAt: func() time.Time {
				if u.Kind == "universal-device" {
					return time.Time{}
				}
				return now.Add(cfg.PendingTTL)
			}(),
		}
		if u.Kind == "web" {
			// Nobody else will ever collect it, so it lives exactly as long as its code.
			item.ExpiresAt = now.Add(cfg.PickupTTL)
		}
		s.mu.Lock()
		// Device removal can race verification of an already staged upload.
		current, exists := s.uploads[id]
		if !exists || current.SenderToken != token || !s.activeLocked(token) {
			_ = os.Rename(filepath.Join(s.dataDir, id+".bin"), path)
			s.mu.Unlock()
			http.Error(w, "identity changed", 409)
			return
		}
		item.RecipientToken = current.RecipientToken
		if u.Kind != "web" && !s.activeLocked(current.RecipientToken) {
			_ = os.Rename(filepath.Join(s.dataDir, id+".bin"), path)
			s.mu.Unlock()
			jsonOut(w, 409, map[string]string{"error": "recipient authorization revoked; upload retained temporarily"})
			return
		}
		if u.Kind == "web" {
			item.PickupUntil = now.Add(cfg.PickupTTL)
			item.PickupToken = randomHex(12)
			for tries := 0; ; tries++ {
				code := newPickupCode()
				if tries > 200 {
					s.mu.Unlock()
					_ = os.Rename(filepath.Join(s.dataDir, id+".bin"), path)
					http.Error(w, "pickup unavailable", 503)
					return
				}
				if _, taken := s.findPickupLocked(code); !taken {
					item.PickupCode = code
					break
				}
			}
		}
		s.transfers[id] = item
		delete(s.uploads, id)
		if err := s.persistLocked(); err != nil {
			delete(s.transfers, id)
			s.uploads[id] = u
			s.mu.Unlock()
			_ = os.Rename(filepath.Join(s.dataDir, id+".bin"), path)
			jsonOut(w, 500, map[string]string{"error": "state persistence failed"})
			return
		}
		s.mu.Unlock()
		jsonOut(w, 201, s.viewFor(item))
	})

	m.HandleFunc("DELETE /api/v1/uploads/{id}", func(w http.ResponseWriter, r *http.Request) {
		token, ok := s.authedToken(w, r)
		if !ok {
			return
		}
		u, ok := s.ownedUpload(w, r, token)
		if !ok {
			return
		}
		lock := s.uploadLock(u.ID)
		lock.Lock()
		defer lock.Unlock()
		if !s.dropUpload(u.ID) {
			http.Error(w, "persistence failed", 500)
			return
		}
		jsonOut(w, 200, map[string]string{"status": "aborted"})
	})

	// Exact authenticated status; unlike the bounded sent-history list, a negative
	// response is not inferred from pagination. Includes staged uploads.
	m.HandleFunc("GET /api/v1/transfers/{id}/known", func(w http.ResponseWriter, r *http.Request) {
		token, ok := s.authedToken(w, r)
		if !ok {
			return
		}
		id := r.PathValue("id")
		if !validID(id) {
			http.Error(w, "invalid ID", 400)
			return
		}
		s.mu.RLock()
		t, exists := s.transfers[id]
		u, staged := s.uploads[id]
		known := (exists && t.SenderToken == token) || (staged && u.SenderToken == token)
		s.mu.RUnlock()
		jsonOut(w, 200, map[string]bool{"known": known})
	})
	// Sender and recipient history are backed by the persistent transfer ledger.
	m.HandleFunc("GET /api/v1/transfers/sent", func(w http.ResponseWriter, r *http.Request) {
		token, ok := s.authedToken(w, r)
		if !ok {
			return
		}
		s.mu.RLock()
		items := make([]transferView, 0)
		for _, t := range s.transfers {
			if t.SenderToken == token {
				items = append(items, s.viewFor(t))
			}
		}
		s.mu.RUnlock()
		sort.Slice(items, func(i, j int) bool { return items[i].CreatedAt.After(items[j].CreatedAt) })
		if len(items) > 100 {
			items = items[:100]
		}
		jsonOut(w, 200, map[string]any{"items": items})
	})
	m.HandleFunc("GET /api/v1/transfers/received", func(w http.ResponseWriter, r *http.Request) {
		token, ok := s.authedToken(w, r)
		if !ok {
			return
		}
		s.mu.RLock()
		items := make([]transferView, 0)
		for _, t := range s.transfers {
			if t.RecipientToken == token {
				items = append(items, s.viewFor(t))
			}
		}
		s.mu.RUnlock()
		sort.Slice(items, func(i, j int) bool { return items[i].CreatedAt.After(items[j].CreatedAt) })
		if len(items) > 200 {
			items = items[:200]
		}
		jsonOut(w, 200, map[string]any{"items": items})
	})
	m.HandleFunc("POST /api/v1/transfers/{id}/pickup", func(w http.ResponseWriter, r *http.Request) {
		token, ok := s.authedToken(w, r)
		if !ok {
			return
		}
		id := r.PathValue("id")
		s.mu.Lock()
		t, exists := s.transfers[id]
		if !exists || t.SenderToken != token || t.Kind != "universal-device" || t.Status != "completed" || t.EndedAt == nil {
			s.mu.Unlock()
			jsonOut(w, 404, map[string]string{"error": "retained file not found"})
			return
		}
		retainUntil := t.EndedAt.Add(24 * time.Hour)
		now := time.Now().UTC()
		if !now.Before(retainUntil) {
			s.mu.Unlock()
			jsonOut(w, 410, map[string]string{"error": "retention window ended"})
			return
		}
		if _, err := os.Stat(filepath.Join(s.dataDir, id+".bin")); err != nil {
			s.mu.Unlock()
			jsonOut(w, 410, map[string]string{"error": "file payload unavailable"})
			return
		}
		until := now.Add(s.conf().PickupTTL)
		if until.After(retainUntil) {
			until = retainUntil
		}
		t.ExplicitPickup = true
		t.PickupCode = ""
		t.PickupToken = randomHex(12)
		t.PickupUntil = until
		for tries := 0; tries < 200; tries++ {
			code := newPickupCode()
			if _, taken := s.findPickupLocked(code); !taken {
				t.PickupCode = code
				break
			}
		}
		prev := s.transfers[id]
		s.transfers[id] = t
		if err := s.persistLocked(); err != nil {
			s.transfers[id] = prev
			s.mu.Unlock()
			jsonOut(w, 500, map[string]string{"error": "state persistence failed"})
			return
		}
		v := s.viewFor(t)
		s.mu.Unlock()
		jsonOut(w, 200, v)
	})
}

func (s *server) viewFor(t transfer) transferView {
	v := transferView{transfer: t}
	now := time.Now()
	if t.Kind == "universal-device" && t.Status == "completed" && t.EndedAt != nil {
		until := t.EndedAt.Add(24 * time.Hour)
		v.RetainUntil = &until
		_, err := os.Stat(filepath.Join(s.dataDir, t.ID+".bin"))
		v.PayloadAvailable = err == nil && now.Before(until)
	} else if t.Status == "pending" || t.Status == "orphaned" {
		_, err := os.Stat(filepath.Join(s.dataDir, t.ID+".bin"))
		v.PayloadAvailable = err == nil
	}
	if (t.Kind == "web" || t.ExplicitPickup) && t.PickupCode != "" && (t.Status == "pending" || (t.Kind == "universal-device" && t.Status == "completed" && v.PayloadAvailable)) && now.Before(t.PickupUntil) {
		v.PickupCode = t.PickupCode
		v.PickupToken = t.PickupToken
		until := t.PickupUntil
		v.PickupUntil = &until
	}
	switch {
	case t.Status == "completed" && t.Kind != "web":
		v.Downloaded, v.DownloadedVia = true, "device"
		v.DownloadedAt = t.EndedAt
	case t.FirstDownloadAt != nil:
		v.Downloaded, v.DownloadedVia = true, "web"
		v.DownloadedAt = t.FirstDownloadAt
	case t.Status == "completed":
		v.Downloaded, v.DownloadedVia = true, "web"
		v.DownloadedAt = t.EndedAt
	}
	return v
}

func (s *server) nameOf(token string) string {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return s.tokens[token]
}

func (s *server) dropUpload(id string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	u, ok := s.uploads[id]
	if !ok {
		return false
	}
	delete(s.uploads, id)
	if s.persistLocked() != nil {
		s.uploads[id] = u
		return false
	}
	if s.durabilityRisk {
		return false
	}
	e := os.Remove(s.uploadPath(id))
	return e == nil || os.IsNotExist(e)
}

// findPickupLocked looks up a collectable pickup by its 4-digit code. Caller holds s.mu.
func (s *server) findPickupLocked(code string) (transfer, bool) {
	now := time.Now()
	for _, t := range s.transfers {
		if (t.Kind == "web" || t.ExplicitPickup) && (t.Status == "pending" || (t.Kind == "universal-device" && t.Status == "completed" && t.EndedAt != nil && time.Now().Before(t.EndedAt.Add(24*time.Hour)))) && t.PickupCode != "" && t.PickupCode == code && now.Before(t.PickupUntil) {
			return t, true
		}
	}
	return transfer{}, false
}

// findPickupTokenLocked looks up a pickup by the long secret that the QR code carries.
func (s *server) findPickupTokenLocked(token string) (transfer, bool) {
	now := time.Now()
	for _, t := range s.transfers {
		if (t.Kind == "web" || t.ExplicitPickup) && (t.Status == "pending" || (t.Kind == "universal-device" && t.Status == "completed" && t.EndedAt != nil && time.Now().Before(t.EndedAt.Add(24*time.Hour)))) && t.PickupToken != "" && t.PickupToken == token && now.Before(t.PickupUntil) {
			return t, true
		}
	}
	return transfer{}, false
}

// deviceID is a short, stable, non-secret identifier users can compare on both screens
// ("ABCD-1234"). It is derived from the device token with SHA-256, so it cannot be used to recover the token.
func normalizePlatform(value string) string {
	switch strings.ToLower(strings.TrimSpace(value)) {
	case "android":
		return "android"
	case "windows":
		return "windows"
	case "linux":
		return "linux"
	case "macos":
		return "macos"
	default:
		return "unknown"
	}
}

func deviceID(token string) string {
	sum := sha256.Sum256([]byte(token))
	h := strings.ToUpper(hex.EncodeToString(sum[:4]))
	return h[:4] + "-" + h[4:]
}
