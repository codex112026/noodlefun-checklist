package main

import (
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"
)

func TestAdminSessionLifecycle(t *testing.T) {
	s, h := testServer(t)
	s.cfg.AdminUser = "admin"
	s.cfg.AdminPassword = "test-admin-password"
	request := func(handler http.Handler, path, session string, form url.Values) *httptest.ResponseRecorder {
		r := httptest.NewRequest(http.MethodPost, "https://example.test"+path, strings.NewReader(form.Encode()))
		r.Header.Set("Content-Type", "application/x-www-form-urlencoded")
		if session != "" {
			r.AddCookie(&http.Cookie{Name: adminCookie, Value: session})
		}
		w := httptest.NewRecorder()
		handler.ServeHTTP(w, r)
		return w
	}
	login := func(old string) string {
		w := request(h, "/admin/login", old, url.Values{"user": {"admin"}, "password": {"test-admin-password"}})
		if w.Code != http.StatusSeeOther {
			t.Fatalf("login status %d", w.Code)
		}
		cookies := w.Result().Cookies()
		if len(cookies) != 1 {
			t.Fatal("missing session cookie")
		}
		c := cookies[0]
		if c.MaxAge != 30*24*60*60 || c.MaxAge != int(adminSessionTTL.Seconds()) || !c.Secure || !c.HttpOnly || c.SameSite != http.SameSiteStrictMode {
			t.Fatalf("invalid cookie attributes: %+v", c)
		}
		exp, err := strconv.ParseInt(strings.Split(c.Value, ".")[0], 10, 64)
		if err != nil || exp < time.Now().Add(adminSessionTTL-5*time.Second).Unix() || exp > time.Now().Add(adminSessionTTL).Unix() {
			t.Fatal("incorrect session expiry")
		}
		return c.Value
	}
	valid := func(s *server, value string) bool {
		r := httptest.NewRequest(http.MethodGet, "https://example.test/admin", nil)
		r.AddCookie(&http.Cookie{Name: adminCookie, Value: value})
		_, ok := s.adminSession(r)
		return ok
	}
	first := login("")
	second := login(first)
	if first == second || valid(s, first) || !valid(s, second) {
		t.Fatal("session replacement failed")
	}
	restarted := &server{dataDir: s.dataDir, cfg: s.cfg}
	if valid(restarted, first) || !valid(restarted, second) {
		t.Fatal("restart lost session state")
	}
	w := request(h, "/admin/logout", second, url.Values{"csrf": {s.csrfFor(second)}})
	if w.Code != http.StatusSeeOther || valid(s, second) || valid(restarted, second) {
		t.Fatalf("logout failed: %d", w.Code)
	}
	payload := strconv.FormatInt(time.Now().Unix()-1, 10) + ".expired"
	if valid(s, payload+"."+s.adminSessionSignature(payload)) {
		t.Fatal("expired session accepted")
	}
	third := login("")
	s.cfg.AdminPassword = "changed-password"
	if valid(s, third) {
		t.Fatal("old password session accepted")
	}
}

func TestCleanupAdminRevocations(t *testing.T) {
	s, _ := testServer(t)
	now := time.Now()
	old := s.adminRevocationPath("expired")
	recent := s.adminRevocationPath("recent")
	unknown := filepath.Join(s.dataDir, "admin-revoked-unknown")
	for _, p := range []string{old, recent, unknown} {
		if err := os.WriteFile(p, nil, 0600); err != nil {
			t.Fatal(err)
		}
	}
	past := now.Add(-adminSessionTTL - 48*time.Hour)
	for _, p := range []string{old, unknown} {
		if err := os.Chtimes(p, past, past); err != nil {
			t.Fatal(err)
		}
	}
	if n := s.cleanupAdminRevocations(now); n != 1 {
		t.Fatalf("removed %d", n)
	}
	if _, err := os.Stat(old); !os.IsNotExist(err) {
		t.Fatal("expired marker retained")
	}
	for _, p := range []string{recent, unknown} {
		if _, err := os.Stat(p); err != nil {
			t.Fatal(err)
		}
	}
}
