package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"
)

func uploadFile(t *testing.T, h http.Handler, token, name string, payload []byte, target string, pickup bool) map[string]any {
	t.Helper()
	body, _ := json.Marshal(map[string]any{"name": name, "size": len(payload), "target": target, "pickup": pickup})
	rec := call(h, "POST", "/api/v1/uploads", token, body)
	if rec.Code != 201 {
		t.Fatalf("init: %d %s", rec.Code, rec.Body.String())
	}
	id := decode(t, rec)["id"].(string)
	if len(payload) > 0 {
		if r := call(h, "PUT", "/api/v1/uploads/"+id+"?offset=0", token, payload); r.Code != 200 {
			t.Fatalf("put: %d %s", r.Code, r.Body.String())
		}
	}
	rec = call(h, "POST", "/api/v1/uploads/"+id+"/finish", token, []byte(`{}`))
	if rec.Code != 201 {
		t.Fatalf("finish: %d %s", rec.Code, rec.Body.String())
	}
	return decode(t, rec)
}

func TestPresenceTellsThePhoneWhetherThePCIsOnline(t *testing.T) {
	s, h := testServer(t)
	a, b := pairDevices(t, h) // a = phone, b = pc
	peerOnline := func() bool {
		me := decode(t, call(h, "GET", "/api/v1/devices/me", a, nil))
		return me["peer"].(map[string]any)["online"].(bool)
	}
	if peerOnline() {
		t.Fatal("the PC has not contacted the server yet, it must not look online")
	}
	call(h, "GET", "/api/v1/transfers", b, nil) // the PC polls its inbox
	if !peerOnline() {
		t.Fatal("the PC just polled, it must look online")
	}
	s.seenMu.Lock()
	s.seen[b] = time.Now().Add(-5 * time.Minute)
	s.seenMu.Unlock()
	if peerOnline() {
		t.Fatal("silent for 5 minutes: offline")
	}
}

func TestLongPollReturnsAsSoonAsSomethingArrives(t *testing.T) {
	_, h := testServer(t)
	a, b := pairDevices(t, h)
	var wg sync.WaitGroup
	wg.Add(1)
	go func() {
		defer wg.Done()
		time.Sleep(700 * time.Millisecond)
		uploadFile(t, h, a, "late.txt", []byte("hi"), "device", false)
	}()
	start := time.Now()
	rec := call(h, "GET", "/api/v1/transfers?wait=10", b, nil)
	waited := time.Since(start)
	wg.Wait()
	items := decode(t, rec)["items"].([]any)
	if len(items) != 1 || waited < 500*time.Millisecond || waited > 5*time.Second {
		t.Fatalf("long poll: %d items after %v", len(items), waited)
	}
	// nothing pending: a short wait returns an empty list instead of hanging
	start = time.Now()
	rec = call(h, "GET", "/api/v1/transfers?wait=1", a, nil)
	if len(decode(t, rec)["items"].([]any)) != 0 || time.Since(start) > 3*time.Second {
		t.Fatal("empty long poll should return after the wait")
	}
}

func TestDirectedUploadNeverCreatesPublicPickup(t *testing.T) {
	s, h := testServer(t)
	a, b := pairDevices(t, h)
	view := uploadFile(t, h, a, "doc.txt", []byte("private"), "device", true)
	if view["pickupCode"] != nil || view["pickupToken"] != nil {
		t.Fatalf("public pickup leaked: %v", view)
	}
	if inbox := decode(t, call(h, "GET", "/api/v1/transfers", b, nil))["items"].([]any); len(inbox) != 1 {
		t.Fatal("missing directed file")
	}
	// Existing legacy directed public codes are inaccessible without explicit reissue.
	id := view["id"].(string)
	s.mu.Lock()
	tr := s.transfers[id]
	tr.PickupCode = "4321"
	tr.PickupToken = strings.Repeat("a", 24)
	tr.PickupUntil = time.Now().Add(time.Hour)
	s.transfers[id] = tr
	s.mu.Unlock()
	for _, path := range []string{"/p/4321", "/q/" + tr.PickupToken} {
		if r := call(h, "GET", path, "", nil); r.Code != 404 {
			t.Fatalf("legacy pickup reachable: %s %d", path, r.Code)
		}
	}
}
func TestDeviceTransferReportsDownloadedWhenThePCFetchedIt(t *testing.T) {
	_, h := testServer(t)
	a, b := pairDevices(t, h)
	payload := []byte("plain device transfer")
	view := uploadFile(t, h, a, "plain.txt", payload, "device", false)
	if view["pickupCode"] != nil || view["downloaded"] != false {
		t.Fatalf("a device-only transfer has no pickup and is not downloaded yet: %v", view)
	}
	id := view["id"].(string)
	call(h, "POST", "/api/v1/transfers/"+id+"/complete", b, []byte(`{"sha256":"`+shaHex(payload)+`"}`))
	sent := decode(t, call(h, "GET", "/api/v1/transfers/sent", a, nil))["items"].([]any)[0].(map[string]any)
	if sent["downloaded"] != true || sent["downloadedVia"] != "device" {
		t.Fatalf("after the PC confirmed: %v", sent)
	}
}

func TestQRCodeEndpoint(t *testing.T) {
	_, h := testServer(t)
	a, _ := pairDevices(t, h)
	if r := call(h, "GET", "/api/v1/qr?data=hello", "", nil); r.Code != 401 {
		t.Fatalf("anonymous qr = %d", r.Code)
	}
	r := call(h, "GET", "/api/v1/qr?data=https://drop.example.com/q/abc&size=256", a, nil)
	if r.Code != 200 || r.Header().Get("Content-Type") != "image/png" || !bytes.HasPrefix(r.Body.Bytes(), []byte("\x89PNG")) {
		t.Fatalf("qr: %d %s", r.Code, r.Header().Get("Content-Type"))
	}
	if r := call(h, "GET", "/api/v1/qr?data="+strings.Repeat("a", 600), a, nil); r.Code != 400 {
		t.Fatalf("oversized qr data = %d", r.Code)
	}
}

func TestHealthExposesInstanceAndLANAddress(t *testing.T) {
	s, h := testServer(t)
	s.cfg.LANURL = "http://192.168.1.10:8789"
	m := decode(t, call(h, "GET", "/api/v1/health", "", nil))
	id, _ := m["instanceId"].(string)
	if len(id) != 16 || m["lanUrl"] != "http://192.168.1.10:8789" {
		t.Fatalf("health: %v", m)
	}
	s2 := &server{dataDir: s.dataDir}
	if err := s2.loadState(); err != nil {
		t.Fatal(err)
	}
	if got := decode(t, call(s2.routes(), "GET", "/api/v1/health", "", nil))["instanceId"]; got != id {
		t.Fatalf("instance id must survive a restart: %v vs %v", got, id)
	}
}

func TestWebDownloadedPickupIsRetiredAsCompleted(t *testing.T) {
	s, h := testServer(t)
	a, _ := pairDevices(t, h)
	view := uploadFile(t, h, a, "w.txt", []byte("w"), "web", false)
	code := view["pickupCode"].(string)
	call(h, "GET", "/p/"+code+"/download", "", nil)
	s.cleanupOnce(time.Now().Add(48 * time.Hour))
	sent := decode(t, call(h, "GET", "/api/v1/transfers/sent", a, nil))["items"].([]any)[0].(map[string]any)
	if sent["status"] != "completed" || sent["downloaded"] != true {
		t.Fatalf("a collected web pickup should end as completed: %v", sent)
	}
	if _, err := os.Stat(filepath.Join(s.dataDir, view["id"].(string)+".bin")); !os.IsNotExist(err) {
		t.Fatal("payload must be gone")
	}
}

// ---- updates, with a fake GitHub ----------------------------------------------------------

func fakeGitHub(t *testing.T, tag string) *httptest.Server {
	apk := bytes.Repeat([]byte("APK"), 1000)
	exe := bytes.Repeat([]byte("EXE"), 500)
	files := map[int64][]byte{
		1: apk, 2: []byte(`{"versionName":"0.3.2-alpha","versionCode":1042}`),
		3: exe, 4: []byte("untrusted comment: signature\nRWQ-fake-signature\n"), 5: []byte(`{"version":"0.3.2"}`),
	}
	names := map[int64]string{1: "homedrop-android.apk", 2: "homedrop-android.json", 3: "homedrop-windows-setup.exe", 4: "homedrop-windows-setup.exe.sig", 5: "homedrop-windows.json"}
	mux := http.NewServeMux()
	mux.HandleFunc("/repos/o/r/releases", func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Authorization") != "Bearer pat-secret" {
			http.Error(w, "bad credentials", 401)
			return
		}
		var assets []map[string]any
		for id := int64(1); id <= 5; id++ {
			assets = append(assets, map[string]any{"id": id, "name": names[id], "size": len(files[id])})
		}
		json.NewEncoder(w).Encode([]any{
			map[string]any{"tag_name": tag, "body": "what's new", "draft": false, "published_at": "2026-12-15T10:00:00Z", "assets": assets},
		})
	})
	mux.HandleFunc("/repos/o/r/releases/assets/", func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Authorization") != "Bearer pat-secret" || r.Header.Get("Accept") != "application/octet-stream" {
			http.Error(w, "nope", 401)
			return
		}
		var id int64
		fmt.Sscanf(strings.TrimPrefix(r.URL.Path, "/repos/o/r/releases/assets/"), "%d", &id)
		http.Redirect(w, r, fmt.Sprintf("/cdn/%d", id), http.StatusFound) // like GitHub: redirect to a CDN
	})
	mux.HandleFunc("/cdn/", func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("Authorization") != "" {
			t.Error("the GitHub token must not be forwarded to the CDN")
		}
		var id int64
		fmt.Sscanf(strings.TrimPrefix(r.URL.Path, "/cdn/"), "%d", &id)
		w.Write(files[id])
	})
	return httptest.NewServer(mux)
}

func TestUpdatesAreMirroredFromPrivateGitHubAndServedToPairedDevices(t *testing.T) {
	gh := fakeGitHub(t, "v0.3.2-alpha")
	defer gh.Close()
	s, h := testServer(t)
	a, _ := pairDevices(t, h)

	// not configured / nothing synced yet
	if m := decode(t, call(h, "GET", "/api/v1/updates/android", a, nil)); m["available"] != false {
		t.Fatalf("before sync: %v", m)
	}
	s.cfg.GitHubAPI, s.cfg.GitHubRepo, s.cfg.GitHubToken = gh.URL, "o/r", "wrong"
	if err := s.syncUpdates(); err == nil {
		t.Fatal("bad token")
	}
	s.cfg.GitHubToken = "pat-secret"
	if s.syncUpdates() == nil {
		t.Fatal("unsigned fixture accepted")
	}
	if call(h, "GET", "/api/v1/updates/android", "", nil).Code != 401 || call(h, "GET", "/api/v1/updates/windows", a, nil).Code != 204 || call(h, "GET", "/api/v1/updates/android/download", a, nil).Code != 404 {
		t.Fatal("untrusted distribution")
	}
}
func TestVersionComparison(t *testing.T) {
	for _, c := range []struct {
		a, b  string
		newer bool
	}{{"0.3.2", "0.3.1", true}, {"0.3.1", "0.3.1", false}, {"0.3.1-alpha", "0.3.1", false}, {"1.0.0", "0.9.9", true}, {"v0.10.0", "0.9.0", true}, {"0.3.0", "0.3.1", false}} {
		if versionNewer(c.a, c.b) != c.newer {
			t.Errorf("versionNewer(%q,%q) want %v", c.a, c.b, c.newer)
		}
	}
}
