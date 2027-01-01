package main

import (
	"net/http/httptest"
	"os"
	"strings"
	"sync"
	"testing"
	"time"
)

func TestRegistryRaceAndLocks(t *testing.T) {
	s, h := testServer(t)
	var wg sync.WaitGroup
	results := make(chan int, 30)
	for i := 0; i < 30; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			name := []string{"x", " X ", " x "}[i%3]
			r := call(h, "POST", "/api/v1/devices/register", "", []byte(`{"name":"`+name+`"}`))
			if r.Code == 409 && !strings.Contains(r.Body.String(), "device_name_conflict") {
				t.Error("missing error code")
			}
			results <- r.Code
		}(i)
	}
	wg.Wait()
	close(results)
	counts := map[int]int{}
	for k := range results {
		counts[k]++
	}
	if counts[201] != 1 || counts[409]+counts[429] != 29 || counts[429] == 0 {
		t.Fatal(counts)
	}
	s.tokens["a"] = "A"
	s.tokens["b"] = "B"
	s.tokens["c"] = "C"
	s.devices["b"] = deviceRecord{ID: "B"}
	s.devices["c"] = deviceRecord{ID: "B"}
	if call(h, "POST", "/api/v1/devices/B/link", "a", nil).Code != 404 {
		t.Fatal("ambiguous device")
	}
	delete(s.tokens, "c")
	s.links["a"] = map[string]bool{"b": true}
	os.Mkdir(s.statePath()+".tmp", 0700)
	for _, m := range []string{"POST", "DELETE"} {
		call(h, m, "/api/v1/devices/B/link", "a", nil)
		if !s.links["a"]["b"] {
			t.Fatal("lost link")
		}
	}
	s.pairs["000123"] = pairing{Expires: time.Now().Add(time.Minute), OwnerToken: "a"}
	s.paired["a"] = "b"
	if call(h, "POST", "/api/v1/devices/claim", "", []byte(`{"code":"000123","name":"new"}`)).Code != 409 || s.paired["a"] != "b" {
		t.Fatal("lost pairing")
	}
}
func TestProxyTrustBoundary(t *testing.T) {
	r := httptest.NewRequest("GET", "http://example.org", nil)
	r.Header.Set("X-Forwarded-Proto", "https")
	t.Setenv("HOMEDROP_TRUSTED_PROXIES", "")
	if secureRequest(r) {
		t.Fatal("untrusted")
	}
	t.Setenv("HOMEDROP_TRUSTED_PROXIES", "192.0.2.0/24")
	if !secureRequest(r) {
		t.Fatal("trusted")
	}
}

func TestStateFailsClosed(t *testing.T) {
	s, _ := testServer(t)
	for _, raw := range []string{"null", "{}", `{"schema":999,"tokens":{}}`, `{"transfers":{"invalid":{}}}`, `{"tokens":{},"dispatch":{"Jobs":{"unknown":{}}}}`} {
		if os.WriteFile(s.statePath(), []byte(raw), 0600) != nil || s.loadState() == nil {
			t.Fatal("unsafe state accepted")
		}
	}
	if os.WriteFile(s.statePath(), []byte(`{"tokens":{"device":"legacy"}}`), 0600) != nil || s.loadState() != nil || s.devices["device"].ID != deviceID("device") {
		t.Fatal("legacy upgrade")
	}
	if s.persistLocked() != nil || s.loadState() != nil || s.tokens["device"] != "legacy" {
		t.Fatal("migration lost identity")
	}
}
