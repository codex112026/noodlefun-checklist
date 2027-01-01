package main

import (
	"net/http"
	"strings"
	"testing"
	"time"
)

func TestPickupR2FormAndBrand(t *testing.T) {
	s, h := testServer(t)
	s.cfg.AdminPassword = randomHex(16)
	a, _ := pairDevices(t, h)
	view := uploadFile(t, h, a, "<img onerror=alert(1)>图片.zip", []byte("test archive"), "web", true)
	code := view["pickupCode"].(string)
	post := func(body string) *http.Response {
		return call(h, "POST", "/pickup", "", []byte(body), "Content-Type", "application/x-www-form-urlencoded").Result()
	}
	for _, raw := range []string{"code=00000", "code=12", "code=1234&code=4321", "code=12ab"} {
		if post(raw).StatusCode != 400 {
			t.Fatal("bad form input")
		}
	}
	for path, match := range map[string]string{"/": "pickup-r2.js", "/admin": "logo-r4.svg", "/logo-r4.svg": "translate(4 5.1)", "/pickup-r2.js": "onpaste"} {
		r := call(h, "GET", path, "", nil)
		if path == "/admin" && r.Code == 303 {
			continue
		}
		if r.Code != 200 || !strings.Contains(r.Body.String(), match) {
			t.Fatalf("missing asset %s (%d)", path, r.Code)
		}
	}
	v := call(h, "POST", "/pickup", "", []byte("code="+code), "Content-Type", "application/x-www-form-urlencoded")
	html := v.Body.String()
	if v.Code != 200 || !strings.Contains(html, "/p/"+code+"/download") || strings.Contains(html, "<img onerror") ||
		!strings.Contains(html, "SHA-256") || strings.Contains(html, "模拟") ||
		v.Header().Get("Cache-Control") != "no-store" || v.Header().Get("Referrer-Policy") != "no-referrer" ||
		!strings.Contains(v.Header().Get("Content-Security-Policy"), "script-src 'nonce-") {
		t.Fatal("unsafe or incomplete pickup")
	}
	id := view["id"].(string)
	item := s.transfers[id]
	if item.FirstDownloadAt != nil || item.VerifiedDownloadAt != nil {
		t.Fatal("lookup counted as a download")
	}
	item.PickupUntil = time.Now().Add(-time.Minute)
	s.transfers[id] = item
	if post("code="+code).StatusCode != 404 {
		t.Fatal("expired")
	}
	for i := 0; i < 7; i++ {
		if post("code="+code).StatusCode != 404 {
			t.Fatal("unexpected limit")
		}
	}
	if call(h, "GET", "/q/"+view["pickupToken"].(string), "", nil).Code != 429 || post("code="+code).StatusCode != 429 {
		t.Fatal("shared limiter")
	}
}
