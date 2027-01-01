package main

import (
	"bytes"
	"io"
	"mime/multipart"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func TestAdminHTTPAndProxyHeaderBoundary(t *testing.T) {
	t.Setenv("HOMEDROP_TRUSTED_PROXIES", "172.26.0.1/32")
	_, h := testServer(t)
	for _, p := range []string{"/admin", "/admin/", "/admin/login"} {
		r := httptest.NewRequest("GET", "http://example.test"+p, nil)
		r.RemoteAddr = "192.168.100.40:1234"
		w := httptest.NewRecorder()
		lanTransport(h).ServeHTTP(w, r)
		if w.Code != 403 || w.Header().Get("Set-Cookie") != "" {
			t.Fatalf("%s: %d", p, w.Code)
		}
	}
	r := httptest.NewRequest("GET", "http://example.test/admin", nil)
	r.RemoteAddr = "172.26.0.1:1234"
	r.Header.Set("X-Forwarded-For", "192.168.100.40")
	r.Header.Set("CF-Connecting-IP", "8.8.8.8")
	t.Setenv("HOMEDROP_CLIENT_IP_HEADER", "")
	if got := clientIP(r); got != "172.26.0.1" {
		t.Fatal(got)
	}
	t.Setenv("HOMEDROP_CLIENT_IP_HEADER", "x-forwarded-for")
	if got := clientIP(r); got != "192.168.100.40" {
		t.Fatal(got)
	}
	r.Header.Add("X-Forwarded-For", "192.168.100.41")
	if got := clientIP(r); got != "172.26.0.1" {
		t.Fatal(got)
	}
	r.RemoteAddr = "192.168.100.42:1234"
	if got := clientIP(r); got != "192.168.100.42" {
		t.Fatal(got)
	}
}

func TestSlowApplicationUploadDoesNotBlockOthers(t *testing.T) {
	s, h := testServer(t)
	token := "hd_" + strings.Repeat("a", 64)
	s.dispatch.setApp(application{ID: document, Name: "Checklist", Enabled: true, KeyHash: digestString(token)})
	body := "test content"
	path := baseURL + "/api/v1/apps/" + document + "/files/"
	req := func(task string, bodyReader io.Reader) *http.Request {
		r := httptest.NewRequest("PUT", path+task+"?name=test.pdf&category=ls", bodyReader)
		r.Header.Set("Authorization", "Bearer "+token)
		r.Header.Set("X-Content-SHA256", digestString(body))
		r.ContentLength = int64(len(body))
		return r
	}
	pr, pw := io.Pipe()
	defer pw.Close()
	done := make(chan int, 1)
	go func() { w := httptest.NewRecorder(); h.ServeHTTP(w, req("slow", pr)); done <- w.Code }()
	// Wait until the first request has reserved capacity and is blocked on its body.
	until := time.Now().Add(2 * time.Second)
	for {
		s.mu.RLock()
		occupied := s.stagingCount
		s.mu.RUnlock()
		if occupied == 1 {
			break
		}
		if time.Now().After(until) {
			t.Fatal("slow request never reserved")
		}
		time.Sleep(time.Millisecond)
	}
	w := httptest.NewRecorder()
	h.ServeHTTP(w, req("fast", strings.NewReader(body)))
	if w.Code != 201 {
		t.Fatalf("concurrent upload %d %s", w.Code, w.Body.String())
	}
	if _, err := pw.Write([]byte(body)); err != nil {
		t.Fatal(err)
	}
	pw.Close()
	select {
	case n := <-done:
		if n != 201 {
			t.Fatal(n)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("slow request did not complete")
	}
}

func TestLegacyChunkedUploadCannotExceedQuota(t *testing.T) {
	s, h := testServer(t)
	a, _ := pairDevices(t, h)
	s.cfg.MaxStorage = 1024
	var payload bytes.Buffer
	mw := multipart.NewWriter(&payload)
	f, err := mw.CreateFormFile("file", "large.bin")
	if err != nil {
		t.Fatal(err)
	}
	f.Write(bytes.Repeat([]byte("X"), 4096))
	mw.Close()
	r := httptest.NewRequest("POST", "/api/v1/files", bytes.NewReader(payload.Bytes()))
	r.ContentLength = -1
	r.Header.Set("Authorization", "Bearer "+a)
	r.Header.Set("Content-Type", mw.FormDataContentType())
	w := httptest.NewRecorder()
	h.ServeHTTP(w, r)
	if w.Code != 413 {
		t.Fatalf("oversized chunked request: %d %s", w.Code, w.Body.String())
	}
	s.mu.RLock()
	defer s.mu.RUnlock()
	if s.stagingCount != 0 || s.stagingBytes != 0 || len(s.transfers) != 0 {
		t.Fatal("failed upload left reservation or transfer")
	}
}

func TestTrustedIngressRequiresVerifiedSourceOnSensitiveRoutes(t *testing.T) {
	t.Setenv("HOMEDROP_TRUSTED_PROXIES", "172.26.0.1/32")
	_, h := testServer(t)
	handler := lanTransport(h)
	req := func(header string) int {
		r := httptest.NewRequest("GET", "http://example.test/p/9999", nil)
		r.RemoteAddr = "172.26.0.1:1234"
		r.Header.Set("X-Forwarded-Proto", "https")
		if header != "" {
			r.Header.Set("CF-Connecting-IP", header)
		}
		w := httptest.NewRecorder()
		handler.ServeHTTP(w, r)
		return w.Code
	}
	t.Setenv("HOMEDROP_CLIENT_IP_HEADER", "")
	if got := req("198.51.100.1"); got != 503 {
		t.Fatalf("missing proxy selection=%d", got)
	}
	t.Setenv("HOMEDROP_CLIENT_IP_HEADER", "cf-connecting-ip")
	if got := req("198.51.100.1,198.51.100.2"); got != 503 {
		t.Fatalf("ambiguous proxy=%d", got)
	}
	if got := req("198.51.100.1"); got != 404 {
		t.Fatalf("valid ingress=%d", got)
	}
	if got := req("198.51.100.2"); got != 404 {
		t.Fatalf("separate ingress=%d", got)
	}
}

func TestFinishChecksRetiredRecipientAndKnownUpload(t *testing.T) {
	s, h := testServer(t)
	a, b := pairDevices(t, h)
	data := []byte("preserve")
	r := call(h, "POST", "/api/v1/uploads", a, []byte(`{"name":"pending.txt","size":8,"target":"device","pickup":true}`))
	if r.Code != 201 {
		t.Fatal(r.Code, r.Body.String())
	}
	id := decode(t, r)["id"].(string)
	if r := call(h, "PUT", "/api/v1/uploads/"+id+"?offset=0", a, data); r.Code != 200 {
		t.Fatal(r.Code, r.Body.String())
	}
	s.mu.Lock()
	delete(s.tokens, b)
	u := s.uploads[id]
	u.RecipientToken = "retired-123"
	s.uploads[id] = u
	s.mu.Unlock()
	if r := call(h, "POST", "/api/v1/uploads/"+id+"/finish", a, []byte(`{"sha256":"`+shaHex(data)+`"}`)); r.Code != 409 {
		t.Fatalf("revoked recipient finish=%d %s", r.Code, r.Body.String())
	}
	if !decode(t, call(h, "GET", "/api/v1/transfers/"+id+"/known", a, nil))["known"].(bool) {
		t.Fatal("staged task not known")
	}
	if decode(t, call(h, "GET", "/api/v1/transfers/"+strings.Repeat("a", 32)+"/known", a, nil))["known"].(bool) {
		t.Fatal("missing task reported present")
	}
}
