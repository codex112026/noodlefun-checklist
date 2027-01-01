package main

import (
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"maps"
	"math/big"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"
)

// Overridden at build time by CI (-ldflags "-X main.version=..."); this literal is the local-build fallback
// and also defines the major.minor series that CI uses.
var version = "0.6.0-alpha.14"

type pairing struct {
	Code       string
	Expires    time.Time
	OwnerToken string
}
type deviceRecord struct {
	Presence        string    `json:"presence,omitempty"`
	ID              string    `json:"deviceId"`
	Name            string    `json:"name"`
	Platform        string    `json:"platform"`
	CreatedAt       time.Time `json:"createdAt"`
	LastSeen        time.Time `json:"lastSeen,omitempty"`
	PendingApproval bool      `json:"pendingApproval,omitempty"`
}

type transfer struct {
	fileMeta
	SenderName     string `json:"senderName"`
	RecipientName  string `json:"recipientName"`
	RecipientToken string `json:"-"`
	SenderToken    string `json:"-"`
	// Kind is "device" (default) for a paired device or "web" for a pickup-code download.
	Kind           string    `json:"kind,omitempty"`
	PickupCode     string    `json:"-"` // 4 digits, typed by hand
	PickupToken    string    `json:"-"` // long secret inside the QR code
	ExplicitPickup bool      `json:"explicitPickup,omitempty"`
	PickupUntil    time.Time `json:"-"` // the code and QR stop working after this
	// Status: pending -> completed | expired | removed. The payload exists only while pending.
	Status             string     `json:"status"`
	ExpiresAt          time.Time  `json:"expiresAt"`
	EndedAt            *time.Time `json:"endedAt,omitempty"`
	ReceivedAt         *time.Time `json:"receivedAt,omitempty"`
	FirstDownloadAt    *time.Time `json:"-"`
	VerifiedDownloadAt *time.Time `json:"-"`
}
type fileMeta struct {
	ID        string    `json:"id"`
	Name      string    `json:"name"`
	Size      int64     `json:"size"`
	SHA256    string    `json:"sha256"`
	CreatedAt time.Time `json:"createdAt"`
}
type persistedTransfer struct {
	Transfer           transfer   `json:"transfer"`
	RecipientToken     string     `json:"recipientToken"`
	SenderToken        string     `json:"senderToken,omitempty"`
	PickupCode         string     `json:"pickupCode,omitempty"`
	PickupToken        string     `json:"pickupToken,omitempty"`
	PickupUntil        time.Time  `json:"pickupUntil,omitempty"`
	FirstDownloadAt    *time.Time `json:"firstDownloadAt,omitempty"`
	VerifiedDownloadAt *time.Time `json:"verifiedDownloadAt,omitempty"`
}
type persistedState struct {
	Schema    int                          `json:"schema,omitempty"`
	Dispatch  dispatch                     `json:"dispatch,omitempty"`
	Pairs     map[string]pairing           `json:"pairs"`
	Tokens    map[string]string            `json:"tokens"`
	Paired    map[string]string            `json:"paired"`
	Transfers map[string]persistedTransfer `json:"transfers"`
	Uploads   map[string]upload            `json:"uploads,omitempty"`
	Instance  string                       `json:"instanceId,omitempty"`
	Devices   map[string]deviceRecord      `json:"devices,omitempty"`
	Links     map[string]map[string]bool   `json:"links,omitempty"`
}

type server struct {
	indexBroken      bool
	durabilityRisk   bool
	backupMu         sync.Mutex
	dispatch         dispatch
	stagingBytes     int64 // protected by mu
	stagingCount     int   // protected by mu
	auditMu          sync.Mutex
	requestGate      sync.RWMutex
	recoveryAttempts map[string]time.Time // successful form nonce, protected by requestGate
	mu               sync.RWMutex
	pairs            map[string]pairing
	tokens           map[string]string
	paired           map[string]string
	transfers        map[string]transfer
	uploads          map[string]upload
	devices          map[string]deviceRecord    // keyed by bearer token; tokens are never serialized into API responses
	links            map[string]map[string]bool // sender token -> selected target tokens
	dataDir          string
	cfg              config
	upLocks          sync.Map
	limits           limiter
	adminKey         []byte
	keyOnce          sync.Once

	instanceID  string
	seenMu      sync.Mutex
	seen        map[string]time.Time
	publishMu   sync.Mutex
	cacheLoaded bool
	updMu       sync.Mutex
	updates     updateIndex
}

// initMaps makes a hand-built server (tests) safe to use.
func (s *server) initMaps() {
	if s.pairs == nil {
		s.pairs = map[string]pairing{}
	}
	if s.tokens == nil {
		s.tokens = map[string]string{}
	}
	if s.paired == nil {
		s.paired = map[string]string{}
	}
	if s.transfers == nil {
		s.transfers = map[string]transfer{}
	}
	if s.uploads == nil {
		s.uploads = map[string]upload{}
	}
	if s.devices == nil {
		s.devices = map[string]deviceRecord{}
	}
	if s.links == nil {
		s.links = map[string]map[string]bool{}
	}
}

func (s *server) statePath() string { return filepath.Join(s.dataDir, "state.json") }

// persistLocked atomically replaces state.json. Caller must hold s.mu for writing.
func (s *server) persistLocked() error {
	storedTransfers := make(map[string]persistedTransfer, len(s.transfers))
	for id, item := range s.transfers {
		storedTransfers[id] = persistedTransfer{Transfer: item, RecipientToken: item.RecipientToken, SenderToken: item.SenderToken, PickupCode: item.PickupCode, PickupToken: item.PickupToken, PickupUntil: item.PickupUntil, FirstDownloadAt: item.FirstDownloadAt, VerifiedDownloadAt: item.VerifiedDownloadAt}
	}
	state := persistedState{Schema: 6, Dispatch: s.dispatch, Pairs: s.pairs, Tokens: s.tokens, Paired: s.paired, Transfers: storedTransfers, Uploads: s.uploads, Instance: s.instanceID, Devices: s.devices, Links: s.links}
	b, err := json.Marshal(state)
	if err != nil {
		return err
	}
	tmp := s.statePath() + ".tmp"
	f, err := os.OpenFile(tmp, os.O_CREATE|os.O_TRUNC|os.O_WRONLY, 0600)
	if err != nil {
		return err
	}
	if _, err = f.Write(b); err != nil {
		_ = f.Close()
		_ = os.Remove(tmp)
		return err
	}
	if err = f.Sync(); err != nil {
		_ = f.Close()
		_ = os.Remove(tmp)
		return err
	}
	if err = f.Close(); err != nil {
		_ = os.Remove(tmp)
		return err
	}
	if err = os.Rename(tmp, s.statePath()); err != nil {
		_ = os.Remove(tmp)
		return err
	}
	s.durabilityRisk = true
	if d, err := os.Open(s.dataDir); err == nil {
		s.durabilityRisk = d.Sync() != nil
		_ = d.Close()
	}
	if s.durabilityRisk {
		log.Print("state replaced but directory sync failed; destructive cleanup deferred")
	}
	return nil
}

func (s *server) loadState() error {
	b, err := os.ReadFile(s.statePath())
	if errors.Is(err, os.ErrNotExist) {
		return nil
	}
	if err != nil {
		return err
	}
	var state persistedState
	if err := json.Unmarshal(b, &state); err != nil {
		return fmt.Errorf("decode persistent state: %w", err)
	}
	if state.Schema < 0 || (state.Tokens == nil && state.Paired == nil && state.Pairs == nil && state.Transfers == nil && state.Devices == nil && state.Uploads == nil && state.Instance == "") {
		return errors.New("unrecognized state file")
	}
	if state.Schema > 6 {
		return errors.New("newer data schema")
	}
	state.Dispatch.initApplications()
	for id, a := range state.Dispatch.Applications {
		if a.ID != id || !validApplication(a) {
			return errors.New("invalid application configuration")
		}
	}
	for id, j := range state.Dispatch.Jobs {
		_, appExists := state.Dispatch.recordApp(appForRole(j.Role))
		if !validID(id) || j.ID != id || j.Size <= 0 || !taskKey.MatchString(j.Task) || len(j.SHA256) != 64 || (!appExists || roleForApp(appForRole(j.Role)) != j.Role) && j.Role != backupRole || (j.State == "delivered") != (j.Delivered != nil) {
			return errors.New("invalid delivery record")
		}
		switch j.State {
		case "waiting", "downloading", "retry", "review", "delivered":
		default:
			return errors.New("invalid delivery record")
		}
	}
	// Legacy delivered records may already have no blob. Never recreate or
	// reset their acknowledgement. Previously fault-protected bytes are kept
	// indefinitely, rather than silently deleting them during migration.
	if state.Schema < 6 {
		for id, j := range state.Dispatch.Jobs {
			if appForRole(j.Role) == "" || j.Delivered == nil {
				continue
			}
			if !state.Dispatch.Fault {
				expiry := j.Delivered.AddDate(0, 0, 30)
				j.RetainUntil = &expiry
			}
			if _, err := os.Stat(s.jobPath(id)); os.IsNotExist(err) {
				j.PayloadRemoved = true
			}
			state.Dispatch.Jobs[id] = j
		}
	}
	s.dispatch = state.Dispatch
	if state.Pairs == nil {
		state.Pairs = map[string]pairing{}
	}
	if state.Tokens == nil {
		state.Tokens = map[string]string{}
	}
	if state.Paired == nil {
		state.Paired = map[string]string{}
	}
	if state.Transfers == nil {
		state.Transfers = map[string]persistedTransfer{}
	}
	restoredTransfers := make(map[string]transfer, len(state.Transfers))
	for id, stored := range state.Transfers {
		if !validID(id) || stored.Transfer.ID != id {
			return errors.New("invalid transfer identity")
		}
		item := stored.Transfer
		item.RecipientToken = stored.RecipientToken
		item.SenderToken = stored.SenderToken
		item.PickupCode = stored.PickupCode
		item.PickupToken = stored.PickupToken
		item.PickupUntil = stored.PickupUntil
		if item.Status == "pending" && strings.HasPrefix(item.RecipientToken, "retired-") {
			item.Status = "orphaned"
		}
		item.FirstDownloadAt = stored.FirstDownloadAt
		item.VerifiedDownloadAt = stored.VerifiedDownloadAt
		restoredTransfers[id] = item
	}
	now := time.Now()
	for code, pair := range state.Pairs {
		if now.After(pair.Expires) {
			delete(state.Pairs, code)
		}
	}
	if state.Uploads == nil {
		state.Uploads = map[string]upload{}
	}
	if state.Devices == nil {
		state.Devices = map[string]deviceRecord{}
	}
	if state.Links == nil {
		state.Links = map[string]map[string]bool{}
	}
	// Backward-compatible migration: every existing bearer token becomes a registered device.
	for token, name := range state.Tokens {
		if d, exists := state.Devices[token]; exists {
			if d.ID == "" {
				d.ID = deviceID(token)
			}
			d.Name = name
			state.Devices[token] = d
		} else {
			state.Devices[token] = deviceRecord{ID: deviceID(token), Name: name, Platform: "unknown", CreatedAt: now.UTC()}
		}
	}
	for id, u := range state.Uploads {
		if !validID(id) {
			return errors.New("invalid upload ID")
		}
		path := s.uploadPath(id)
		if _, err := os.Stat(path); os.IsNotExist(err) {
			if _, ok := restoredTransfers[id]; !ok {
				if _, e := os.Stat(filepath.Join(s.dataDir, id+".bin")); e == nil {
					if e = os.Rename(filepath.Join(s.dataDir, id+".bin"), path); e != nil {
						return e
					}
				}
			}
		}
		fi, err := os.Stat(path)
		if err != nil {
			if !os.IsNotExist(err) {
				return err
			}
			delete(state.Uploads, id)
			continue
		}
		u.UpdatedAt = fi.ModTime()
		state.Uploads[id] = u
	}
	s.instanceID = state.Instance
	s.pairs, s.tokens, s.paired, s.transfers, s.uploads, s.devices, s.links = state.Pairs, state.Tokens, state.Paired, restoredTransfers, state.Uploads, state.Devices, state.Links
	return nil
}

func jsonOut(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}
func validID(id string) bool {
	if len(id) != 32 {
		return false
	}
	_, err := hex.DecodeString(id)
	return err == nil
}
func randomHex(n int) string {
	b := make([]byte, n)
	if _, e := rand.Read(b); e != nil {
		panic(e)
	}
	return hex.EncodeToString(b)
}
func bearerToken(r *http.Request) string {
	h := strings.TrimSpace(r.Header.Get("Authorization"))
	if !strings.HasPrefix(h, "Bearer ") {
		return ""
	}
	return strings.TrimSpace(strings.TrimPrefix(h, "Bearer "))
}
func (s *server) auth(r *http.Request) bool {
	t := bearerToken(r)
	if t == "" {
		return false
	}
	s.mu.RLock()
	_, ok := s.tokens[t]
	ok = ok && !s.devices[t].PendingApproval
	if ok && s.devices[t].Presence == "" && r.URL.Path != "/api/v1/devices/heartbeat" {
		s.touch(t)
	}
	s.mu.RUnlock()
	return ok
}
func (s *server) routes() http.Handler {
	s.initMaps()
	m := http.NewServeMux()
	s.registerDelivery(m)
	s.registerUploadRoutes(m)
	s.registerQRRoutes(m)
	s.registerUpdateRoutes(m)
	s.registerWebRoutes(m)
	s.registerAdminRoutes(m)
	m.HandleFunc("GET /api/v1/health", func(w http.ResponseWriter, r *http.Request) {
		jsonOut(w, 200, map[string]string{
			"status": "ok", "service": "homedrop-server", "version": version, "timestamp": time.Now().UTC().Format(time.RFC3339),
			"instanceId": s.instance(), "lanUrl": s.conf().LANURL,
		})
	})
	// Device registry: all authenticated devices registered on this server can discover one another.
	// The legacy one-to-one pairing endpoints remain available for older clients.
	m.HandleFunc("GET /api/v1/devices", func(w http.ResponseWriter, r *http.Request) {
		if !s.auth(r) {
			jsonOut(w, 401, map[string]string{"error": "unauthorized"})
			return
		}
		current := bearerToken(r)
		s.mu.RLock()
		items := make([]map[string]any, 0, len(s.devices))
		for token, d := range s.devices {
			if _, active := s.tokens[token]; !active || d.PendingApproval {
				continue
			}
			mode, last := s.presenceLocked(token)
			online := mode == "online"
			item := map[string]any{
				"deviceId": d.ID, "name": d.Name, "platform": d.Platform,
				"createdAt": d.CreatedAt.UTC().Format(time.RFC3339), "online": online, "presence": mode,
				"isSelf":     token == current,
				"linked":     s.links[current][token],
				"linkedToMe": s.links[token][current],
			}
			if !last.IsZero() {
				item["lastSeen"] = last.UTC().Format(time.RFC3339)
			}
			items = append(items, item)
		}
		s.mu.RUnlock()
		sort.Slice(items, func(i, j int) bool {
			if items[i]["isSelf"].(bool) != items[j]["isSelf"].(bool) {
				return items[i]["isSelf"].(bool)
			}
			if items[i]["online"].(bool) != items[j]["online"].(bool) {
				return items[i]["online"].(bool)
			}
			return items[i]["name"].(string) < items[j]["name"].(string)
		})
		jsonOut(w, 200, map[string]any{"items": items, "count": len(items)})
	})
	// Logical links are directional. Existing queued transfers survive unlinking.
	for _, method := range []string{"POST", "DELETE"} {
		m.HandleFunc(method+" /api/v1/devices/{deviceId}/link", func(w http.ResponseWriter, r *http.Request) {
			current, id := bearerToken(r), r.PathValue("deviceId")
			s.mu.Lock()
			defer s.mu.Unlock()
			if !s.activeLocked(current) {
				jsonOut(w, 401, map[string]string{"error": "unauthorized"})
				return
			}
			target := s.resolveLocked(id)
			if target == current || !s.activeLocked(target) {
				jsonOut(w, 404, map[string]string{"error": "target device not found or ambiguous"})
				return
			}
			desired := r.Method == "POST"
			old, exists := s.links[current]
			if old[target] != desired {
				next := maps.Clone(old)
				if next == nil {
					next = map[string]bool{}
				}
				if desired {
					next[target] = true
				} else {
					delete(next, target)
				}
				s.links[current] = next
				if s.persistLocked() != nil {
					if exists {
						s.links[current] = old
					} else {
						delete(s.links, current)
					}
					jsonOut(w, 500, map[string]string{"error": "state persistence failed"})
					return
				}
			}
			jsonOut(w, 200, map[string]any{"linked": desired, "deviceId": id, "queuedTransfersRetained": true})
		})
	}
	// Heartbeat persists presence so online status survives server restarts.
	m.HandleFunc("POST /api/v1/devices/heartbeat", func(w http.ResponseWriter, r *http.Request) {
		token := bearerToken(r)
		if token == "" || !s.auth(r) {
			jsonOut(w, 401, map[string]string{"error": "unauthorized"})
			return
		}
		var heartbeat struct {
			Presence string `json:"presence"`
			Platform string `json:"platform"`
		}
		if r.Body != nil {
			_ = json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&heartbeat)
		}
		switch heartbeat.Presence {
		case "", "online", "offline", "standby":
		default:
			http.Error(w, "invalid presence", 400)
			return
		}
		now := time.Now().UTC()
		s.mu.Lock()
		d, exists := s.devices[token]
		if !exists || !s.activeLocked(token) {
			s.mu.Unlock()
			jsonOut(w, 401, map[string]string{"error": "device not registered"})
			return
		}
		before := d
		d.LastSeen = now
		d.Presence = heartbeat.Presence
		if platform := normalizePlatform(heartbeat.Platform); platform != "unknown" {
			d.Platform = platform
		}
		s.devices[token] = d
		if err := s.persistLocked(); err != nil {
			s.devices[token] = before
			s.mu.Unlock()
			jsonOut(w, 500, map[string]string{"error": "state persistence failed"})
			return
		}
		s.mu.Unlock()
		jsonOut(w, 200, map[string]any{"ok": true, "deviceId": d.ID, "lastSeen": now.Format(time.RFC3339)})
	})
	m.HandleFunc("PATCH /api/v1/devices/me", func(w http.ResponseWriter, r *http.Request) {
		if !s.auth(r) {
			jsonOut(w, 401, map[string]string{"error": "unauthorized"})
			return
		}
		var in struct {
			Name string `json:"name"`
		}
		if json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&in) != nil || strings.TrimSpace(in.Name) == "" {
			jsonOut(w, 400, map[string]string{"error": "device name required"})
			return
		}
		token := bearerToken(r)
		s.mu.Lock()

		if !s.activeLocked(token) {
			s.mu.Unlock()
			jsonOut(w, 401, map[string]string{"error": "unauthorized"})
			return
		}
		old, had := s.devices[token]
		prev := s.tokens[token]
		if s.conflictsLocked(token, in.Name) {
			s.mu.Unlock()
			nameConflict(w)
			return
		}
		name := strings.TrimSpace(in.Name)
		s.tokens[token] = name
		d := s.devices[token]
		if d.ID == "" {
			d.ID = deviceID(token)
		}
		d.Name = name
		if d.Platform == "" {
			d.Platform = "unknown"
		}
		if d.CreatedAt.IsZero() {
			d.CreatedAt = time.Now().UTC()
		}
		s.devices[token] = d
		if err := s.persistLocked(); err != nil {
			s.tokens[token] = prev
			if had {
				s.devices[token] = old
			} else {
				delete(s.devices, token)
			}
			s.mu.Unlock()
			jsonOut(w, 500, map[string]string{"error": "state persistence failed"})
			return
		}
		s.mu.Unlock()
		jsonOut(w, 200, map[string]any{"deviceId": d.ID, "name": d.Name, "platform": d.Platform})
	})
	// Direct registration replaces one-time pairing codes for current clients. Legacy pairing endpoints remain for older releases.
	m.HandleFunc("POST /api/v1/devices/register", func(w http.ResponseWriter, r *http.Request) {
		if !s.limits.take("register:"+clientIP(r), 12, 15*time.Minute) || !s.limits.take("register:all", 120, time.Hour) {
			jsonOut(w, 429, map[string]string{"error": "registration rate limited"})
			return
		}
		var in struct {
			Name     string `json:"name"`
			Platform string `json:"platform"`
		}
		if json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&in) != nil || strings.TrimSpace(in.Name) == "" {
			jsonOut(w, 400, map[string]string{"error": "device name required"})
			return
		}
		now := time.Now().UTC()
		s.mu.Lock()
		if s.conflictsLocked("", in.Name) {
			s.mu.Unlock()
			nameConflict(w)
			return
		}
		// A pending request does not reserve a device name forever. Expire only
		// unapproved identities, never previously approved devices or their files.
		removed := map[string]deviceRecord{}
		for key, d := range s.devices {
			if d.PendingApproval && !d.CreatedAt.IsZero() && now.Sub(d.CreatedAt) > 7*24*time.Hour {
				removed[key] = d
				delete(s.devices, key)
				delete(s.tokens, key)
			}
		}
		restorePending := func() {
			for key, d := range removed {
				s.devices[key] = d
				s.tokens[key] = d.Name
			}
		}
		pendingCount := 0
		for _, d := range s.devices {
			if d.PendingApproval {
				pendingCount++
			}
		}
		if s.requiresDeviceApproval() && pendingCount >= 200 {
			restorePending()
			s.mu.Unlock()
			jsonOut(w, 429, map[string]string{"error": "too many pending registrations"})
			return
		}
		token := s.newTokenLocked()
		if s.tokens == nil {
			s.tokens = map[string]string{}
		}
		if s.devices == nil {
			s.devices = map[string]deviceRecord{}
		}
		s.tokens[token] = strings.TrimSpace(in.Name)
		s.devices[token] = deviceRecord{ID: deviceID(token), Name: strings.TrimSpace(in.Name), Platform: normalizePlatform(in.Platform), CreatedAt: now, LastSeen: now, PendingApproval: s.requiresDeviceApproval()}
		if err := s.persistLocked(); err != nil {
			delete(s.tokens, token)
			delete(s.devices, token)
			restorePending()
			s.mu.Unlock()
			jsonOut(w, 500, map[string]string{"error": "state persistence failed"})
			return
		}
		s.mu.Unlock()
		jsonOut(w, 201, map[string]any{"token": token, "deviceName": strings.TrimSpace(in.Name), "deviceId": deviceID(token), "registered": true, "pendingApproval": s.requiresDeviceApproval()})
	})
	m.HandleFunc("POST /api/v1/devices/pairing", func(w http.ResponseWriter, r *http.Request) {
		if s.requiresDeviceApproval() {
			jsonOut(w, 403, map[string]string{"error": "legacy pairing disabled during approval mode"})
			return
		}
		var in struct {
			Name     string `json:"name"`
			Platform string `json:"platform"`
		}
		if json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&in) != nil || strings.TrimSpace(in.Name) == "" {
			jsonOut(w, 400, map[string]string{"error": "device name required"})
			return
		}
		codeN, codeErr := rand.Int(rand.Reader, big.NewInt(1000000))
		if codeErr != nil {
			jsonOut(w, 500, map[string]string{"error": "pairing code generation failed"})
			return
		}
		code := fmt.Sprintf("%06d", codeN.Int64())

		s.mu.Lock()

		if s.conflictsLocked("", in.Name) {
			s.mu.Unlock()
			nameConflict(w)
			return
		}
		if _, exists := s.pairs[code]; exists {
			s.mu.Unlock()
			http.Error(w, "retry pairing", 409)
			return
		}
		token := s.newTokenLocked()
		s.pairs[code] = pairing{Code: code, Expires: time.Now().Add(5 * time.Minute), OwnerToken: token}
		s.tokens[token] = strings.TrimSpace(in.Name)
		s.devices[token] = deviceRecord{ID: deviceID(token), Name: strings.TrimSpace(in.Name), Platform: normalizePlatform(in.Platform), CreatedAt: time.Now().UTC()}
		if err := s.persistLocked(); err != nil {
			delete(s.pairs, code)
			delete(s.tokens, token)
			delete(s.devices, token)
			s.mu.Unlock()
			jsonOut(w, 500, map[string]string{"error": "state persistence failed"})
			return
		}
		s.mu.Unlock()
		jsonOut(w, 201, map[string]any{"code": code, "token": token, "expiresIn": 300, "deviceName": in.Name, "deviceId": deviceID(token)})
	})
	m.HandleFunc("POST /api/v1/devices/claim", func(w http.ResponseWriter, r *http.Request) {
		if s.requiresDeviceApproval() {
			jsonOut(w, 403, map[string]string{"error": "legacy pairing disabled during approval mode"})
			return
		}
		var in struct {
			Code     string `json:"code"`
			Name     string `json:"name"`
			Platform string `json:"platform"`
		}
		if json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&in) != nil || in.Code == "" || strings.TrimSpace(in.Name) == "" {
			jsonOut(w, 400, map[string]string{"error": "code and device name required"})
			return
		}
		s.mu.Lock()
		defer s.mu.Unlock()
		p, ok := s.pairs[in.Code]
		if !ok || time.Now().After(p.Expires) {
			delete(s.pairs, in.Code)
			jsonOut(w, 400, map[string]string{"error": "pairing code invalid or expired"})
			return
		}

		if s.conflictsLocked("", in.Name) {
			nameConflict(w)
			return
		}
		if !s.activeLocked(p.OwnerToken) || s.paired[p.OwnerToken] != "" {
			http.Error(w, "pairing owner unavailable", 409)
			return
		}
		token := s.newTokenLocked()
		delete(s.pairs, in.Code)

		s.tokens[token] = strings.TrimSpace(in.Name)
		s.devices[token] = deviceRecord{ID: deviceID(token), Name: strings.TrimSpace(in.Name), Platform: normalizePlatform(in.Platform), CreatedAt: time.Now().UTC()}
		s.paired[p.OwnerToken] = token
		s.paired[token] = p.OwnerToken
		if err := s.persistLocked(); err != nil {
			delete(s.tokens, token)
			delete(s.devices, token)
			delete(s.paired, p.OwnerToken)
			delete(s.paired, token)
			s.pairs[in.Code] = p
			jsonOut(w, 500, map[string]string{"error": "state persistence failed"})
			return
		}
		jsonOut(w, 201, map[string]any{
			"token": token, "deviceName": in.Name, "deviceId": deviceID(token),
			"pairedWith": s.tokens[p.OwnerToken], "peerName": s.tokens[p.OwnerToken], "peerDeviceId": s.stableDeviceIDLocked(p.OwnerToken),
		})
	})
	m.HandleFunc("GET /api/v1/devices/me", func(w http.ResponseWriter, r *http.Request) {
		pendingToken := bearerToken(r)
		s.mu.RLock()
		pendingDevice := s.devices[pendingToken]
		_, known := s.tokens[pendingToken]
		s.mu.RUnlock()
		if known && pendingDevice.PendingApproval {
			jsonOut(w, 200, map[string]any{"name": pendingDevice.Name, "deviceId": pendingDevice.ID, "pendingApproval": true, "status": "pendingApproval", "paired": false})
			return
		}
		if !s.auth(r) {
			jsonOut(w, 401, map[string]string{"error": "unauthorized"})
			return
		}
		token := bearerToken(r)
		s.mu.RLock()
		name := s.tokens[token]
		device := s.devices[token]
		peerToken := s.paired[token]
		peerName := s.tokens[peerToken]
		peerID := s.stableDeviceIDLocked(peerToken)
		selfID := s.stableDeviceIDLocked(token)
		mode, last := s.presenceLocked(peerToken)
		selfMode, _ := s.presenceLocked(token)
		s.mu.RUnlock()
		out := map[string]any{"name": name, "status": selfMode, "presence": selfMode, "deviceId": selfID, "platform": device.Platform, "createdAt": device.CreatedAt, "paired": peerToken != ""}
		if peerToken != "" {
			on := mode == "online"
			peer := map[string]any{"name": peerName, "deviceId": peerID, "online": on, "presence": mode}
			if !last.IsZero() {
				peer["lastSeen"] = last.UTC().Format(time.RFC3339)
			}
			out["peer"] = peer
		}
		jsonOut(w, 200, out)
	})
	m.HandleFunc("POST /api/v1/files", func(w http.ResponseWriter, r *http.Request) {
		token := bearerToken(r)
		if token == "" || !s.auth(r) {
			jsonOut(w, 401, map[string]string{"error": "unauthorized"})
			return
		}
		s.mu.RLock()
		recipientToken := s.paired[token]
		senderName := s.tokens[token]
		recipientName := s.tokens[recipientToken]
		s.mu.RUnlock()
		if recipientToken == "" {
			jsonOut(w, 409, map[string]string{"error": "no paired device"})
			return
		}
		limit, release, code := s.reserveStage(r, 1<<40)
		if code != 0 {
			http.Error(w, "storage or upload limit", code)
			return
		}
		defer func() { s.mu.Lock(); release(); s.mu.Unlock() }()
		defer uploadDeadline(w, 30*time.Minute)()
		r.Body = http.MaxBytesReader(w, r.Body, limit)
		reader, err := r.MultipartReader()
		if err != nil {
			http.Error(w, "invalid multipart", 400)
			return
		}
		f, err := reader.NextPart()
		if err != nil {
			stageError(w, err)
			return
		}
		defer f.Close()
		if f.FormName() != "file" || f.FileName() == "" {
			http.Error(w, "multipart field file required", 400)
			return
		}
		id := randomHex(16)
		safe := filepath.Base(f.FileName())
		if safe == "." || safe == "/" || safe == "" {
			safe = "upload.bin"
		}
		tmp := filepath.Join(s.dataDir, id+".part")
		out, err := os.OpenFile(tmp, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0600)
		if err != nil {
			jsonOut(w, 500, map[string]string{"error": "storage unavailable"})
			return
		}
		hash := sha256.New()
		n, copyErr := io.Copy(io.MultiWriter(out, hash), f)
		if copyErr == nil {
			next, err := reader.NextPart()
			if err != io.EOF {
				if next != nil {
					next.Close()
				}
				if err == nil {
					err = errors.New("only one file supported")
				}
				copyErr = err
			}
		}
		// Drain any epilogue inside the same encoded body limit.
		if copyErr == nil {
			_, copyErr = io.Copy(io.Discard, r.Body)
		}
		if copyErr == nil {
			copyErr = out.Sync()
		}
		closeErr := out.Close()
		if copyErr != nil || closeErr != nil {
			_ = os.Remove(tmp)
			stageError(w, copyErr)
			return
		}
		if err := os.Rename(tmp, filepath.Join(s.dataDir, id+".bin")); err != nil {
			_ = os.Remove(tmp)
			jsonOut(w, 500, map[string]string{"error": "storage commit failed"})
			return
		}
		meta := fileMeta{ID: id, Name: safe, Size: n, SHA256: hex.EncodeToString(hash.Sum(nil)), CreatedAt: time.Now().UTC()}
		item := transfer{fileMeta: meta, SenderName: senderName, RecipientName: recipientName, RecipientToken: recipientToken, SenderToken: token, Kind: "device", Status: "pending", ExpiresAt: meta.CreatedAt.Add(s.conf().PendingTTL)}
		s.mu.Lock()
		if !s.activeLocked(token) || !s.activeLocked(recipientToken) || s.paired[token] != recipientToken {
			s.mu.Unlock()
			_ = os.Remove(filepath.Join(s.dataDir, id+".bin"))
			http.Error(w, "identity changed", 409)
			return
		}
		release()
		if err := s.checkCapacityLocked(n); err != nil {
			s.mu.Unlock()
			_ = os.Remove(filepath.Join(s.dataDir, id+".bin"))
			jsonOut(w, 507, storageFullBody(s))
			return
		}
		s.transfers[id] = item
		if err := s.persistLocked(); err != nil {
			delete(s.transfers, id)
			s.mu.Unlock()
			_ = os.Remove(filepath.Join(s.dataDir, id+".bin"))
			jsonOut(w, 500, map[string]string{"error": "state persistence failed"})
			return
		}
		s.mu.Unlock()
		jsonOut(w, 201, item)
	})
	m.HandleFunc("GET /api/v1/transfers", func(w http.ResponseWriter, r *http.Request) {
		token := bearerToken(r)
		wait, _ := strconv.Atoi(r.URL.Query().Get("wait"))
		wait = max(0, min(55, wait))
		deadline := time.Now().Add(time.Duration(wait) * time.Second)
		var lastTouch time.Time
		for {
			s.requestGate.RLock()
			s.mu.RLock()
			active := token != "" && s.activeLocked(token)
			if active && time.Since(lastTouch) >= 10*time.Second && s.devices[token].Presence == "" {
				s.touch(token)
				lastTouch = time.Now()
			}
			s.mu.RUnlock()
			if !active {
				jsonOut(w, 401, map[string]string{"error": "unauthorized"})
				s.requestGate.RUnlock()
				return
			}
			items := s.pendingFor(token)
			if len(items) > 0 || !time.Now().Before(deadline) {
				jsonOut(w, 200, map[string]any{"items": items})
				s.requestGate.RUnlock()
				return
			}
			s.requestGate.RUnlock()
			select {
			case <-r.Context().Done():
				return
			case <-time.After(500 * time.Millisecond):
			}
		}
	})
	m.HandleFunc("GET /api/v1/transfers/{id}/download", func(w http.ResponseWriter, r *http.Request) {
		token := bearerToken(r)
		if token == "" || !s.auth(r) {
			jsonOut(w, 401, map[string]string{"error": "unauthorized"})
			return
		}
		id := r.PathValue("id")
		if !validID(id) {
			http.NotFound(w, r)
			return
		}
		s.mu.RLock()
		item, ok := s.transfers[id]
		allowed := ok && item.RecipientToken == token && item.Status == "pending" && !s.transferExpired(item, time.Now())
		s.mu.RUnlock()
		if !allowed {
			http.NotFound(w, r)
			return
		}
		f, err := os.Open(filepath.Join(s.dataDir, id+".bin"))
		if err != nil {
			http.NotFound(w, r)
			return
		}
		defer f.Close()
		w.Header().Set("Content-Type", "application/octet-stream")
		w.Header().Set("Content-Disposition", "attachment; filename*=UTF-8''"+url.PathEscape(item.Name))
		w.Header().Set("X-HomeDrop-SHA256", item.SHA256)
		http.ServeContent(w, r, item.Name, item.CreatedAt, f)
	})
	m.HandleFunc("POST /api/v1/transfers/{id}/complete", func(w http.ResponseWriter, r *http.Request) {
		token := bearerToken(r)
		if token == "" || !s.auth(r) {
			jsonOut(w, 401, map[string]string{"error": "unauthorized"})
			return
		}
		var in struct {
			SHA256 string `json:"sha256"`
		}
		if json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&in) != nil || len(in.SHA256) != 64 {
			jsonOut(w, 400, map[string]string{"error": "client sha256 required"})
			return
		}
		id := r.PathValue("id")
		if !validID(id) {
			http.NotFound(w, r)
			return
		}
		s.mu.RLock()
		item, ok := s.transfers[id]
		s.mu.RUnlock()
		if !ok || item.RecipientToken != token {
			http.NotFound(w, r)
			return
		}
		if item.Status == "completed" {
			jsonOut(w, 200, map[string]string{"status": "completed"})
			return
		}
		if item.Status != "pending" {
			jsonOut(w, 410, map[string]string{"error": "transfer is no longer available", "status": item.Status})
			return
		}
		if !strings.EqualFold(in.SHA256, item.SHA256) {
			jsonOut(w, 422, map[string]string{"error": "sha256 mismatch"})
			return
		}
		// Confirm the stored payload still matches its upload-time digest. Hashing happens outside the
		// global lock so a large file cannot stall every other request.
		f, err := os.Open(filepath.Join(s.dataDir, id+".bin"))
		if err != nil {
			jsonOut(w, 404, map[string]string{"error": "file not found"})
			return
		}
		h := sha256.New()
		_, copyErr := io.Copy(h, f)
		closeErr := f.Close()
		if copyErr != nil || closeErr != nil || !strings.EqualFold(hex.EncodeToString(h.Sum(nil)), item.SHA256) {
			jsonOut(w, 500, map[string]string{"error": "stored file integrity check failed"})
			return
		}
		s.mu.Lock()
		cur, ok := s.transfers[id]
		if !ok || cur.Status != "pending" {
			s.mu.Unlock()
			if !ok || cur.Status != "completed" {
				http.Error(w, "transfer retired", 410)
				return
			}
			jsonOut(w, 200, map[string]string{"status": "completed"})
			return
		}
		ended := time.Now().UTC()
		cur.Status = "completed"
		cur.ReceivedAt = &ended
		cur.EndedAt = &ended
		s.transfers[id] = cur
		if err := s.persistLocked(); err != nil {
			cur.Status = "pending"
			cur.ReceivedAt = nil
			cur.EndedAt = nil
			s.transfers[id] = cur
			s.mu.Unlock()
			jsonOut(w, 500, map[string]string{"error": "state persistence failed"})
			return
		}
		safe := !s.durabilityRisk
		s.mu.Unlock()
		// New universal-device deliveries retain their payload for 24 hours; legacy paired clients
		// keep the historical immediate-cleanup behavior during the client migration.
		if safe && item.Kind != "universal-device" {
			s.removePayload(id)
		}
		jsonOut(w, 200, map[string]string{"status": "completed"})
	})
	m.HandleFunc("GET /api/v1/files/{id}", func(w http.ResponseWriter, r *http.Request) {
		token := bearerToken(r)
		if token == "" || !s.auth(r) {
			jsonOut(w, 401, map[string]string{"error": "unauthorized"})
			return
		}
		id := r.PathValue("id")
		if !validID(id) {
			http.NotFound(w, r)
			return
		}
		s.mu.RLock()
		item, ok := s.transfers[id]
		s.mu.RUnlock()
		if !ok || item.Status != "pending" || (item.RecipientToken != token && item.SenderToken != token) {
			http.NotFound(w, r)
			return
		}
		f, err := os.Open(filepath.Join(s.dataDir, id+".bin"))
		if err != nil {
			http.NotFound(w, r)
			return
		}
		defer f.Close()
		w.Header().Set("Content-Disposition", `attachment; filename="`+id+`.bin"`)
		w.Header().Set("Content-Type", "application/octet-stream")
		http.ServeContent(w, r, id, time.Time{}, f)
	})
	return securityHeaders(s.isolateRecovery(m))
}
func securityHeaders(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if strings.HasPrefix(r.URL.Path, "/api/") {
			w.Header().Set("Access-Control-Allow-Origin", "*")
			w.Header().Set("Access-Control-Allow-Methods", "GET, POST, PUT, PATCH, DELETE, OPTIONS")
			w.Header().Set("Access-Control-Allow-Headers", "Authorization, Content-Type")
		}
		w.Header().Set("X-Content-Type-Options", "nosniff")
		w.Header().Set("Referrer-Policy", "no-referrer")
		if r.Method == http.MethodOptions {
			w.WriteHeader(204)
			return
		}
		next.ServeHTTP(w, r)
	})
}
func main() {
	addr := os.Getenv("HOMEDROP_LISTEN")
	if addr == "" {
		addr = ":8788"
	}
	dir := os.Getenv("HOMEDROP_DATA_DIR")
	if dir == "" {
		dir = "/app/data"
	}
	if err := os.MkdirAll(dir, 0700); err != nil {
		log.Fatal(err)
	}
	lock, err := lockDataDirectory(dir)
	if err != nil {
		log.Fatalf("lock persistent state: %v", err)
	}
	defer lock.Close()
	if len(os.Args) > 1 && os.Args[1] != "recover-device" {
		if e := offlineRestore(dir, os.Args[1:]); e != nil {
			log.Fatal(e)
		}
		return
	}
	s := &server{pairs: map[string]pairing{}, tokens: map[string]string{}, paired: map[string]string{}, transfers: map[string]transfer{}, uploads: map[string]upload{}, dataDir: dir, cfg: loadConfig()}
	s.initMaps()
	if err := s.loadState(); err != nil {
		log.Fatalf("load persistent state: %v", err)
	}
	// Explicit offline maintenance mode. Never start HTTP handlers in this mode.
	if len(os.Args) > 1 {
		if len(os.Args) != 4 || os.Args[1] != "recover-device" || os.Args[3] != "--server-stopped" {
			log.Fatal("usage: server recover-device DEVICE_ID --server-stopped (stop all other server processes first)")
		}
		credential, err := s.recoverOfflineDevice(os.Args[2])
		if err != nil {
			log.Fatal(err)
		}
		// stdout is intentionally separate from service logging. Redirect to a private file.
		fmt.Fprintln(os.Stdout, credential)
		return
	}
	c := s.conf()
	log.Printf("config: pending TTL %s, record retention %s, storage limit %d bytes (0 = unlimited), chunk %d bytes", c.PendingTTL, c.RecordRetention, c.MaxStorage, c.ChunkSize)
	if strings.TrimSpace(os.Getenv("HOMEDROP_TRUSTED_PROXIES")) == "" {
		log.Print("HTTPS ingress warning: no trusted proxies configured; forwarded TLS is not accepted")
	} else {
		header := strings.ToLower(strings.TrimSpace(os.Getenv("HOMEDROP_CLIENT_IP_HEADER")))
		if header != "cf-connecting-ip" && header != "x-forwarded-for" {
			log.Print("HTTPS ingress warning: configure trusted, overwritten HOMEDROP_CLIENT_IP_HEADER before login, registration or pickup")
		}
	}
	if c.AdminPassword == "" {
		log.Printf("admin console disabled: set HOMEDROP_ADMIN_PASSWORD (at least %d characters) to enable /admin", minAdminPasswordLength)
	} else if len(c.AdminPassword) < minAdminPasswordLength {
		log.Printf("admin console disabled: HOMEDROP_ADMIN_PASSWORD must be at least %d characters", minAdminPasswordLength)
	}
	s.audit("INFO", "服务启动")
	go s.backupLoop()
	go s.cleanupLoop()
	go s.updateLoop()
	srv := &http.Server{Addr: addr, Handler: lanTransport(s.routes()), ReadHeaderTimeout: 10 * time.Second, IdleTimeout: 120 * time.Second}
	log.Printf("HomeDrop %s listening on %s", version, addr)
	log.Fatal(srv.ListenAndServe())
}

// Approval is secure by default; only an explicit legacy opt-out disables it.
func (s *server) requiresDeviceApproval() bool {
	return !strings.EqualFold(strings.TrimSpace(os.Getenv("HOMEDROP_REQUIRE_DEVICE_APPROVAL")), "false")
}
