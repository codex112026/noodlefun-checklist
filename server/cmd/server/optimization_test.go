package main

import (
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"strings"
	"testing"
	"time"
)

func TestRecoveryIdlePollAndProxy(t *testing.T) {
	s, h := testServer(t)
	s.cfg.AdminPassword = "admin-test"
	a := decode(t, call(h, "POST", "/api/v1/devices/register", "", []byte(`{"name":"Idle"}`)))
	old := a["token"].(string)
	id := a["deviceId"].(string)
	session := s.newSessionValue()
	request := func(scheme, forwarded string) *httptest.ResponseRecorder {
		f := url.Values{"device": {id}, "password": {s.cfg.AdminPassword}, "csrf": {s.csrfFor(session)}, "confirm": {"yes"}, "operation": {"12345678123456781234567812345678"}}
		r := httptest.NewRequest("POST", scheme+"://example.com/admin/devices/recover", strings.NewReader(f.Encode()))
		r.Header.Set("Content-Type", "application/x-www-form-urlencoded")
		r.Header.Set("X-Forwarded-Proto", forwarded)
		r.AddCookie(&http.Cookie{Name: adminCookie, Value: session})
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		return w
	}
	t.Setenv("HOMEDROP_TRUSTED_PROXIES", "")
	if w := request("http", "https"); w.Code != 403 {
		t.Fatalf("untrusted proxy %d", w.Code)
	}
	t.Setenv("HOMEDROP_TRUSTED_PROXIES", "192.0.2.0/24")
	poll := make(chan *httptest.ResponseRecorder, 1)
	go func() { poll <- call(h, "GET", "/api/v1/transfers?wait=10", old, nil) }()
	time.Sleep(150 * time.Millisecond)
	select {
	case w := <-poll:
		t.Fatalf("poll unexpectedly closed %d", w.Code)
	default:
	}
	// Periodic revalidation is short; a simultaneous scan may briefly use the gate.
	var w *httptest.ResponseRecorder
	for i := 0; i < 5; i++ {
		w = request("http", "https")
		if w.Code != 503 {
			break
		}
		time.Sleep(20 * time.Millisecond)
	}
	if w.Code != 200 {
		t.Fatalf("trusted proxy recovery %d %s", w.Code, w.Body.String())
	}
	select {
	case w := <-poll:
		if w.Code != 401 {
			t.Fatalf("old poll authorized: %d", w.Code)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("old poll did not terminate after rotation")
	}
	if w := request("http", "https"); w.Code != 409 {
		t.Fatalf("replayed form %d", w.Code)
	}
	var next string
	s.mu.RLock()
	for k := range s.tokens {
		next = k
	}
	s.mu.RUnlock()
	if next == old || decode(t, call(h, "GET", "/api/v1/devices/me", next, nil))["deviceId"] != id {
		t.Fatal("device identity changed")
	}
	raw, _ := os.ReadFile(s.dataDir + "/events.json")
	for _, secret := range []string{old, next, s.cfg.AdminPassword, session} {
		if strings.Contains(string(raw), secret) {
			t.Fatal("secret in audit")
		}
	}
	if !strings.Contains(string(raw), "transport") || !strings.Contains(string(raw), "repeat") || !strings.Contains(string(raw), "在线身份恢复成功") {
		t.Fatal("missing recovery diagnostic")
	}
}

func TestEffectiveStorage(t *testing.T) {
	for _, c := range []struct {
		used, limit, free, avail, total int64
		known, warn                     bool
	}{
		{20, 100, 200, 80, 100, true, false}, {20, 100, 15, 15, 35, true, false}, {20, 0, 15, 15, 35, true, false}, {100, 80, 300, 0, 100, true, true}, {9, 0, 1, 1, 10, true, true}, {0, 0, 0, 0, 0, true, true}, {10, 80, 0, 0, 0, false, false},
	} {
		const unit = 1024 * 1024 * 1024
		got := calculateStorage(c.used*unit, c.limit*unit, c.free*unit, c.known)
		if got.Available != c.avail*unit || got.EffectiveCapacity != c.total*unit || got.Warning != c.warn || got.Known != c.known {
			t.Fatalf("storage %v: %+v", c, got)
		}
	}
	s, h := testServer(t)
	s.cfg.AdminPassword = "admin-test"
	if w := call(h, "GET", "/admin/storage", "", nil); w.Code != 303 {
		t.Fatalf("unguarded storage %d", w.Code)
	}
	if w := call(h, "GET", "/admin/storage", "", nil, "Cookie", adminCookie+"="+s.newSessionValue()); w.Code != 200 || w.Header().Get("Cache-Control") != "no-store" {
		t.Fatalf("storage %d", w.Code)
	}
}

func TestFileDisplayNoDuplicateStatus(t *testing.T) {
	s, _ := testServer(t)
	now := time.Now()
	id := strings.Repeat("a", 32)
	s.transfers[id] = transfer{fileMeta: fileMeta{ID: id, Name: "test.zip", CreatedAt: now, Size: 1}, Kind: "universal-device", Status: "completed", EndedAt: &now}
	if err := os.WriteFile(s.dataDir+"/"+id+".bin", []byte{1}, 0600); err != nil {
		t.Fatal(err)
	}
	d := s.dashboard("", "", url.Values{"q": {id}})
	if len(d.Rows) != 1 {
		t.Fatal("internal ID search lost")
	}
	row := d.Rows[0]
	if row.ID != id || row.StatusZh != "已送达" || row.Payload != "有文件" || row.RetainUntil == "—" {
		t.Fatalf("unexpected display %+v", row)
	}
}

func TestOnlineRecoveryPersistenceFailurePreservesIdentity(t *testing.T) {
	s, h := testServer(t)
	s.cfg.AdminPassword = "admin-test"
	a := decode(t, call(h, "POST", "/api/v1/devices/register", "", []byte(`{"name":"Retain"}`)))
	old := a["token"].(string)
	id := a["deviceId"].(string)
	session := s.newSessionValue()
	f := url.Values{"device": {id}, "password": {s.cfg.AdminPassword}, "csrf": {s.csrfFor(session)}, "confirm": {"yes"}}
	if err := os.Mkdir(s.statePath()+".tmp", 0700); err != nil {
		t.Fatal(err)
	}
	defer os.Remove(s.statePath() + ".tmp")
	w := call(h, "POST", "https://example.com/admin/devices/recover", "", []byte(f.Encode()), "Content-Type", "application/x-www-form-urlencoded", "Cookie", adminCookie+"="+session)
	if w.Code != 500 {
		t.Fatalf("expected persistence failure, got %d", w.Code)
	}
	if me := call(h, "GET", "/api/v1/devices/me", old, nil); me.Code != 200 || decode(t, me)["deviceId"] != id {
		t.Fatal("old identity not preserved")
	}
	s.mu.RLock()
	if len(s.tokens) != 1 {
		t.Fatal("partial recovery")
	}
	s.mu.RUnlock()
	raw, _ := os.ReadFile(s.dataDir + "/events.json")
	if !strings.Contains(string(raw), "persistence") || strings.Contains(string(raw), old) {
		t.Fatal("diagnostic missing or leaks credential")
	}
}
