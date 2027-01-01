package main

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestLANTransportBoundary(t *testing.T) {
	t.Setenv("HOMEDROP_TRUSTED_PROXIES", "172.26.0.1/32")
	t.Setenv("HOMEDROP_CLIENT_IP_HEADER", "x-forwarded-for")
	cases := []struct {
		remote, proto, forwarded string
		allowed                  bool
	}{
		{"192.168.100.40:1234", "", "", true},
		{"127.0.0.1:1234", "", "", true},
		{"172.26.0.1:1234", "", "", true},
		{"8.8.8.8:1234", "", "", false},
		{"8.8.8.8:1234", "https", "192.168.100.40", false},
		{"172.26.0.1:1234", "https", "8.8.8.8", true},
		{"172.26.0.1:1234", "http", "8.8.8.8", false},
		{"172.26.0.1:1234", "http", "192.168.100.40", true},
		{"172.26.0.1:1234", "", "8.8.8.8", false},
	}
	for _, c := range cases {
		r := httptest.NewRequest("GET", "http://example.test/api/v1/health", nil)
		r.RemoteAddr = c.remote
		r.Header.Set("X-Forwarded-Proto", c.proto)
		r.Header.Set("X-Forwarded-For", c.forwarded)
		w := httptest.NewRecorder()
		lanTransport(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { w.WriteHeader(204) })).ServeHTTP(w, r)
		if (w.Code == 204) != c.allowed {
			t.Errorf("%+v: %d", c, w.Code)
		}
	}
}

func TestLANHTTPSDeviceCredentialBoundary(t *testing.T) {
	t.Setenv("HOMEDROP_TRUSTED_PROXIES", "172.26.0.1/32")
	_, h := testServer(t)
	h = lanTransport(h)
	for _, path := range []string{"/api/v1/devices/me", "/api/v1/devices/register", "/api/v1/apps/checklist/health", "/api/v1/transfers", "/api/v1/uploads"} {
		r := httptest.NewRequest("GET", "http://example.test"+path, nil)
		r.RemoteAddr = "192.168.100.40:1234"
		r.Header.Set("Authorization", "Bearer isolated-test-token")
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		if w.Code != 403 {
			t.Errorf("%s: %d", path, w.Code)
		}
	}
	r := httptest.NewRequest("GET", "http://example.test/api/v1/health", nil)
	r.RemoteAddr = "192.168.100.40:1234"
	w := httptest.NewRecorder()
	h.ServeHTTP(w, r)
	if w.Code != 200 {
		t.Fatal(w.Code)
	}
	r = httptest.NewRequest("POST", "http://example.test/api/v1/devices/register", strings.NewReader(`{"name":"test","platform":"windows"}`))
	r.RemoteAddr = "192.168.100.40:1234"
	w = httptest.NewRecorder()
	h.ServeHTTP(w, r)
	if w.Code != 403 {
		t.Fatal(w.Code)
	}
	r = httptest.NewRequest("GET", "http://example.test/", nil)
	r.RemoteAddr = "192.168.100.40:1234"
	w = httptest.NewRecorder()
	h.ServeHTTP(w, r)
	if w.Code != 200 {
		t.Fatal(w.Code)
	}
}
