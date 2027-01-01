package main

import (
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestExplicitPresenceLease(t *testing.T) {
	s, h := testServer(t)
	a, b := pairDevices(t, h)
	check := func(expected string) {
		t.Helper()
		items := decode(t, call(h, "GET", "/api/v1/devices", b, nil))["items"].([]any)
		for _, raw := range items {
			d := raw.(map[string]any)
			if d["isSelf"] == false {
				if d["presence"] != expected || d["online"] != (expected == "online") {
					t.Fatal(d)
				}
				return
			}
		}
		t.Fatal("missing peer")
	}
	beat := func(v string) {
		t.Helper()
		if call(h, "POST", "/api/v1/devices/heartbeat", a, []byte("{\"presence\":\""+v+"\"}")).Code != 200 {
			t.Fatal(v)
		}
	}
	beat("online")
	check("online")
	for _, m := range []string{"standby", "offline"} {
		beat(m)
		call(h, "GET", "/api/v1/transfers", a, nil)
		s.touch(a)
		check(m)
		restarted := &server{dataDir: s.dataDir}
		if err := restarted.loadState(); err != nil {
			t.Fatal(err)
		}
		if state, _ := restarted.presenceLocked(a); state != m {
			t.Fatal(state)
		}
	}
	age := func(delta time.Duration) {
		s.mu.Lock()
		defer s.mu.Unlock()
		d := s.devices[a]
		d.LastSeen = time.Now().Add(-delta)
		s.devices[a] = d
	}
	beat("online")
	age(56 * time.Second)
	check("offline")
	beat("standby")
	age(16 * time.Minute)
	check("standby")
	age(46 * time.Minute)
	check("offline")
	if call(h, "POST", "/api/v1/devices/heartbeat", a, []byte("{\"presence\":\"unknown\"}")).Code != 400 {
		t.Fatal("accepted invalid report")
	}
}
func TestRetireDeviceKeepsPendingAndUnbinds(t *testing.T) {
	s, h := testServer(t)
	s.cfg.AdminUser = "a"
	s.cfg.AdminPassword = randomHex(12)
	a, b := pairDevices(t, h)
	id := s.stableDeviceIDLocked(a)
	f := randomHex(16)
	path := filepath.Join(s.dataDir, f+".bin")
	if e := os.WriteFile(path, []byte("ok"), 0600); e != nil {
		t.Fatal(e)
	}
	s.transfers[f] = transfer{fileMeta: fileMeta{ID: f, Size: 2, CreatedAt: time.Now()}, Kind: "universal-device", Status: "pending", RecipientToken: a, SenderToken: b}
	s.links = map[string]map[string]bool{b: {a: true}, a: {b: true}}
	doc, bak := randomHex(16), randomHex(16)
	s.dispatch = dispatch{DocumentTarget: id, BackupTarget: id, Plan: schedule{Enabled: true}, Jobs: map[string]delivery{
		doc: {ID: doc, Size: 2, SHA256: digestString("ok"), Task: doc, Target: id, Role: document, State: "waiting"}, bak: {ID: bak, Size: 2, SHA256: digestString("ok"), Task: bak, Target: id, Role: backupRole, State: "downloading", Receipt: "claimed"},
	}}
	session := s.newSessionValue()
	attempt := func(confirm string) bool {
		v := url.Values{"device": {id}, "csrf": {s.csrfFor(session)}, "confirm": {confirm}}
		rec := call(h, "POST", baseURL+"/admin/devices/revoke", "", []byte(v.Encode()), "Content-Type", "application/x-www-form-urlencoded", "Cookie", adminCookie+"="+session)
		return rec.Code == http.StatusSeeOther && strings.Contains(rec.Header().Get("Location"), "revoked")
	}
	if attempt("") || s.tokens[a] == "" {
		t.Fatal("confirmation not enforced")
	}
	old := s.dataDir
	s.dataDir = path
	if attempt("yes") || s.tokens[a] == "" || s.dispatch.BackupTarget != id || s.transfers[f].RecipientToken != a || !s.links[b][a] {
		t.Fatal("incomplete rollback")
	}
	s.dataDir = old
	if !attempt("yes") {
		t.Fatal("retirement failed")
	}
	if call(h, "GET", "/api/v1/devices/me", a, nil).Code != 401 {
		t.Fatal("credential still valid")
	}
	r := &server{dataDir: old}
	if e := r.loadState(); e != nil {
		t.Fatal(e)
	}
	if r.tokens[a] != "" || r.paired[b] != "" || r.links[b][a] || r.dispatch.DocumentTarget != "" || r.dispatch.BackupTarget != "" || r.dispatch.Plan.Enabled || r.dispatch.Jobs[doc].Target != "" || r.dispatch.Jobs[bak].State != "review" {
		t.Fatal("configuration not detached")
	}
	v := r.transfers[f]
	content, err := os.ReadFile(path)
	if v.Status != "orphaned" || v.RecipientToken == a || v.SenderToken != b || string(content) != "ok" || err != nil || r.transferExpired(v, time.Now().Add(365*24*time.Hour)) {
		t.Fatal("pending file changed")
	}
}
