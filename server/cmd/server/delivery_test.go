package main

import (
	"encoding/json"
	"net/http"
	"net/url"
	"os"
	"strings"
	"testing"
	"time"
)

const baseURL = "https://example.test"

func adminPost(t *testing.T, s *server, h http.Handler, path string, v url.Values) map[string]any {
	t.Helper()
	session := s.newSessionValue()
	v.Set("confirm", "yes")
	w := call(h, "POST", baseURL+"/admin/"+path, "", []byte(v.Encode()), "Content-Type", "application/x-www-form-urlencoded", "Cookie", adminCookie+"="+session, "X-CSRF-Token", s.csrfFor(session))
	if w.Code != 200 {
		t.Fatalf("%s %d %s", path, w.Code, w.Body.String())
	}
	return decode(t, w)
}
func TestChecklistLifecycle(t *testing.T) {
	s, h := testServer(t)
	s.cfg.AdminPassword = randomHex(12)
	s.dispatch.setApp(application{ID: document, Name: "Checklist", Enabled: true, KeepDays: 30})
	a, b := pairDevices(t, h)
	api := adminPost(t, s, h, "integration", url.Values{"action": {"rotate"}, "revision": {"0"}, "password": {s.cfg.AdminPassword}})["credential"].(string)
	raw, _ := os.ReadFile(s.statePath())
	if strings.Contains(string(raw), api) {
		t.Fatal("stored app token")
	}
	bind := func(token, v string) {
		adminPost(t, s, h, "integration", url.Values{"action": {"bind"}, "revision": {v}, "device": {deviceID(token)}})
	}
	bind(a, "1")
	path := baseURL + "/api/v1/checklist/tasks/"
	pdf := "%PDF-1.7\n%%EOF"
	hash := digestString(pdf)
	put := func(token, id, body string, want int) string {
		w := call(h, "PUT", path+id+"?type=LS&date=2026-12-27&supplier=..%2FMetro&number=22", token, []byte(body), "Content-Type", "application/pdf", "X-Content-SHA256", digestString(body))
		if w.Code != want {
			t.Fatalf("put %d want %d", w.Code, want)
		}
		if want > 299 {
			return ""
		}
		d := decode(t, w)
		if strings.Contains(d["Name"].(string), "/") {
			t.Fatal("path")
		}
		return d["ID"].(string)
	}
	put(a, "one", pdf, 401)
	put(api, "one", "not a PDF", 422)
	id := put(api, "one", pdf, 201)
	if put(api, "one", pdf, 200) != id {
		t.Fatal("idempotency")
	}
	put(api, "one", pdf+"\n", 409)
	id2 := put(api, "two", pdf, 201)
	if !strings.HasSuffix(s.dispatch.Jobs[id2].Name, "_02.pdf") {
		t.Fatal("collision")
	}
	s.cleanupOnce(time.Now().AddDate(2, 0, 0))
	if _, e := os.Stat(s.jobPath(id)); e != nil {
		t.Fatal("premature deletion")
	}
	file := func(id string) string { return baseURL + "/api/v1/delivery/" + id + "/file" }
	if call(h, "GET", file(id), b, nil).Code != 404 || call(h, "GET", file(id), a, nil).Code != 409 {
		t.Fatal("authorization")
	}
	get := func(token, id string) string {
		w := call(h, "GET", file(id), token, nil, "X-Destination-Ready", "true")
		if w.Body.String() != pdf {
			t.Fatal("file", w.Code)
		}
		return w.Header().Get("X-Receipt")
	}
	old := get(a, id)
	bind(b, "2")
	if s.dispatch.Jobs[id].State != "review" || s.dispatch.Jobs[id2].Target != deviceID(b) {
		t.Fatal("switch")
	}
	receipt := func(token, nonce, sum, result string) int {
		raw, _ := json.Marshal(map[string]string{"receipt": nonce, "sha256": sum, "result": result})
		return call(h, "POST", baseURL+"/api/v1/delivery/"+id+"/receipt", token, raw).Code
	}
	if receipt(a, old, hash, "saved") == 200 {
		t.Fatal("revocation")
	}
	adminPost(t, s, h, "integration", url.Values{"action": {"redispatch"}, "revision": {"3"}, "id": {id}, "checked": {"not-saved"}})
	nonce := get(b, id)
	if receipt(b, nonce, "wrong", "saved") != 409 || receipt(b, nonce, hash, "failed") != 200 {
		t.Fatal("validation")
	}
	next := &server{dataDir: s.dataDir, cfg: s.cfg}
	if next.loadState() != nil {
		t.Fatal("reload")
	}
	s = next
	h = s.routes()
	if get(b, id) != nonce || receipt(b, nonce, hash, "saved") != 200 || receipt(b, nonce, hash, "saved") != 200 {
		t.Fatal("replay")
	}
	if put(api, "one", pdf, 200) != id || s.dispatch.Jobs[id].State != "delivered" {
		t.Fatal("repeat")
	}
	if _, e := os.Stat(s.jobPath(id)); e != nil {
		t.Fatal("premature deletion", e)
	}
	if call(h, "GET", path+"one", api, nil).Code != 200 || call(h, "GET", path+"one", b, nil).Code != 401 {
		t.Fatal("app auth")
	}
	expiry := *s.dispatch.Jobs[id].RetainUntil
	s.cleanupOnce(expiry.Add(-time.Second))
	if _, e := os.Stat(s.jobPath(id)); e != nil {
		t.Fatal("premature deletion", e)
	}
	s.cleanupOnce(expiry.Add(time.Second))
	if _, e := os.Stat(s.jobPath(id)); !os.IsNotExist(e) {
		t.Fatal("expired payload retained")
	}
	adminPost(t, s, h, "integration", url.Values{"action": {"revoke"}, "revision": {"4"}, "password": {s.cfg.AdminPassword}})
	put(api, "three", pdf, 401)
}
