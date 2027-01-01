package main

import (
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
)

func TestOnlineRecovery(t *testing.T) {
	s, h := testServer(t)
	s.cfg.AdminPassword = "test-admin-password"
	a := decode(t, call(h, http.MethodPost, "/api/v1/devices/register", "", []byte(`{"name":"Recover"}`)))
	old := a["token"].(string)
	s.dispatch.DocumentTarget = a["deviceId"].(string)
	s.dispatch.BackupTarget = a["deviceId"].(string)
	session := s.newSessionValue()
	request := func(password, csrf string, secure bool) *httptest.ResponseRecorder {
		form := url.Values{"device": {a["deviceId"].(string)}, "password": {password}, "csrf": {csrf}, "confirm": {"yes"}}
		scheme := "http"
		if secure {
			scheme = "https"
		}
		r := httptest.NewRequest("POST", scheme+"://example.com/admin/devices/recover", strings.NewReader(form.Encode()))
		r.Header.Set("Content-Type", "application/x-www-form-urlencoded")
		r.AddCookie(&http.Cookie{Name: adminCookie, Value: session})
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		return w
	}
	csrf := s.csrfFor(session)
	for _, x := range []struct {
		password, csrf string
		secure         bool
	}{{s.cfg.AdminPassword, csrf, false}, {"wrong", csrf, true}, {s.cfg.AdminPassword, "wrong", true}} {
		if w := request(x.password, x.csrf, x.secure); w.Code != 403 {
			t.Fatalf("expected forbidden, got %d", w.Code)
		}
	}
	s.requestGate.RLock()
	w := request(s.cfg.AdminPassword, csrf, true)
	s.requestGate.RUnlock()
	if w.Code != 503 {
		t.Fatalf("busy recovery: %d", w.Code)
	}
	w = request(s.cfg.AdminPassword, csrf, true)
	if w.Code != 200 || w.Header().Get("Cache-Control") != "no-store" {
		t.Fatalf("recovery: %d", w.Code)
	}
	if r := call(h, "GET", "/api/v1/devices/me", old, nil); r.Code != 401 {
		t.Fatal("old credential accepted")
	}
	s.mu.RLock()
	var next string
	for k := range s.tokens {
		next = k
	}
	s.mu.RUnlock()
	if !s.entitled(next, document) || !s.entitled(next, backupRole) || s.entitled(old, document) {
		t.Fatal("role bindings not rotated")
	}
	if !strings.Contains(w.Header().Get("Content-Security-Policy"), "script-src 'nonce-") || strings.Count(w.Body.String(), next) != 1 || !strings.Contains(w.Body.String(), "navigator.clipboard.writeText") || !strings.Contains(w.Body.String(), "readonly") {
		t.Fatal("unsafe recovery view")
	}
	if next == old || !strings.Contains(w.Body.String(), next) {
		t.Fatal("missing new credential")
	}
	if r := call(h, "GET", "/api/v1/devices/me", next, nil); r.Code != 200 || decode(t, r)["deviceId"] != a["deviceId"] {
		t.Fatal("identity lost")
	}
}

func TestAdminRevokeAmbiguousIdentity(t *testing.T) {
	s, h := testServer(t)
	s.cfg.AdminPassword = "test-admin-password"
	a := decode(t, call(h, "POST", "/api/v1/devices/register", "", []byte(`{"name":"One"}`)))
	b := decode(t, call(h, "POST", "/api/v1/devices/register", "", []byte(`{"name":"Two"}`)))
	s.mu.Lock()
	d := s.devices[b["token"].(string)]
	d.ID = a["deviceId"].(string)
	s.devices[b["token"].(string)] = d
	s.mu.Unlock()
	session := s.newSessionValue()
	form := url.Values{"confirm":{"yes"},"device": {a["deviceId"].(string)}, "csrf": {s.csrfFor(session)}}
	r := httptest.NewRequest("POST", "https://example.com/admin/devices/revoke", strings.NewReader(form.Encode()))
	r.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	r.AddCookie(&http.Cookie{Name: adminCookie, Value: session})
	w := httptest.NewRecorder()
	h.ServeHTTP(w, r)
	if !strings.Contains(w.Header().Get("Location"), "revoke-failed") {
		t.Fatalf("unexpected redirect %s", w.Header().Get("Location"))
	}
	s.mu.RLock()
	defer s.mu.RUnlock()
	if len(s.tokens) != 2 {
		t.Fatal("ambiguous revoke removed a device")
	}
}
