package main

import (
	"encoding/json"
	"net/url"
	"os"
	"strconv"
	"strings"
	"testing"
	"time"
)

func TestApplicationUploadBindingAndRetention(t *testing.T) {
	s, h := testServer(t)
	s.cfg.AdminPassword = "test admin password"
	s.dispatch.setApp(application{ID: document, Name: "Checklist", Enabled: true, KeepDays: 30})
	a, b := pairDevices(t, h)
	rev := 0
	change := func(action, app string, more url.Values) map[string]any {
		more.Set("action", action)
		more.Set("app", app)
		more.Set("revision", strconv.Itoa(rev))
		more.Set("password", s.cfg.AdminPassword)
		out := adminPost(t, s, h, "integration", more)
		rev++
		return out
	}
	token := change("rotate", document, url.Values{})["credential"].(string)
	change("add", "future", url.Values{"name": {"Future App"}, "enabled": {"true"}, "keepDays": {"0"}})
	token2 := change("rotate", "future", url.Values{})["credential"].(string)
	var path = baseURL + "/api/v1/apps/"
	send := func(app, task, key, name, body, sum string, want int) map[string]any {
		req := call(h, "PUT", path+app+"/files/"+task+"?name="+url.QueryEscape(name)+"&category=ls", key, []byte(body), "X-Content-SHA256", sum)
		if req.Code != want {
			t.Fatalf("upload %s/%s = %d, want %d: %s", app, task, req.Code, want, req.Body.String())
		}
		if want < 300 {
			return decode(t, req)
		}
		return nil
	}
	name := "26-12-30_METRO_LS-123456.pdf"
	body := "test content"
	sum := digestString(body)
	send(document, "task", token2, name, body, sum, 401)
	send(document, "task", token, "../p.pdf", body, sum, 400)
	send(document, "task", token, name, body, digestString("wrong"), 422)
	first := send(document, "task", token, name, body, sum, 201)
	id := first["uploadId"].(string)
	if send(document, "task", token, name, body, sum, 200)["uploadId"] != id {
		t.Fatal("duplicate id")
	}
	send(document, "task", token, name, "different", digestString("different"), 409)
	id2 := send("future", "task", token2, name, body, sum, 201)["uploadId"].(string)
	if id2 == id {
		t.Fatal("cross-app conflict")
	}
	if call(h, "GET", path+"future/files/task", token, nil).Code != 401 {
		t.Fatal("cross-app query")
	}
	if call(h, "GET", path+document+"/health", token, nil).Code != 200 || call(h, "GET", path+document+"/health", a, nil).Code != 401 {
		t.Fatal("health auth")
	}
	if s.dispatch.Jobs[id].Target != "" {
		t.Fatal("unexpected target")
	}
	s.cleanupOnce(time.Now().AddDate(2, 0, 0))
	if _, e := os.Stat(s.jobPath(id)); e != nil {
		t.Fatal("unbound lost", e)
	}
	change("bind", document, url.Values{"device": {deviceID(a)}})
	change("bind", "future", url.Values{"device": {deviceID(b)}})
	feed := func(token string, v2 bool) map[string]any {
		u := baseURL + "/api/v1/delivery"
		if v2 {
			u += "?applications=1"
		}
		return decode(t, call(h, "GET", u, token, nil))
	}
	if len(feed(a, true)["jobs"].([]any)) != 1 || len(feed(b, true)["jobs"].([]any)) != 1 || len(feed(b, false)["jobs"].([]any)) != 0 {
		t.Fatal("wrong delivery/legacy filter")
	}
	if len(feed(b, true)["applications"].([]any)) != 1 {
		t.Fatal("app grants")
	}
	file := func(key, job string) string {
		res := call(h, "GET", baseURL+"/api/v1/delivery/"+job+"/file", key, nil, "X-Destination-Ready", "true")
		if res.Code != 200 || res.Body.String() != body {
			t.Fatalf("file %d", res.Code)
		}
		return res.Header().Get("X-Receipt")
	}
	receipt := func(key, job, nonce string) {
		raw, _ := json.Marshal(map[string]string{"receipt": nonce, "sha256": sum, "result": "saved"})
		if res := call(h, "POST", baseURL+"/api/v1/delivery/"+job+"/receipt", key, raw); res.Code != 200 {
			t.Fatalf("ack %d", res.Code)
		}
	}
	nonce := file(a, id)
	receipt(a, id, nonce)
	expiry := *s.dispatch.Jobs[id].RetainUntil
	receipt(a, id, nonce)
	if !s.dispatch.Jobs[id].RetainUntil.Equal(expiry) {
		t.Fatal("duplicate ACK extended expiry")
	}
	receipt(b, id2, file(b, id2))
	if s.dispatch.Jobs[id2].RetainUntil != nil {
		t.Fatal("permanent policy")
	}
	fresh := change("rotate", "future", url.Values{})["credential"].(string)
	if call(h, "GET", path+"future/files/task", token2, nil).Code != 401 || call(h, "GET", path+"future/files/task", fresh, nil).Code != 200 {
		t.Fatal("rotation")
	}
	change("revoke", "future", url.Values{})
	if call(h, "GET", path+"future/files/task", fresh, nil).Code != 401 {
		t.Fatal("revocation")
	}
	change("edit", document, url.Values{"name": {"Checklist"}, "enabled": {"false"}, "keepDays": {"7"}})
	send(document, "task", token, name, body, sum, 401)
	recovered := &server{dataDir: s.dataDir, cfg: s.cfg}
	if e := recovered.loadState(); e != nil {
		t.Fatal(e)
	}
	if !recovered.dispatch.Jobs[id].RetainUntil.Equal(expiry) {
		t.Fatal("retention changed")
	}
	recovered.cleanupOnce(expiry.Add(-time.Second))
	if _, e := os.Stat(recovered.jobPath(id)); e != nil {
		t.Fatal("early cleanup")
	}
	recovered.cleanupOnce(expiry.Add(time.Second))
	if _, e := os.Stat(recovered.jobPath(id)); !os.IsNotExist(e) {
		t.Fatal("expiry")
	}
	if _, e := os.Stat(recovered.jobPath(id2)); e != nil {
		t.Fatal("permanent payload lost")
	}
	raw, _ := os.ReadFile(recovered.statePath())
	if strings.Contains(string(raw), token) || strings.Contains(string(raw), token2) {
		t.Fatal("cleartext app credential")
	}
}

func TestApplicationMigrationPreservesLegacyState(t *testing.T) {
	s, _ := testServer(t)
	legacy := "legacy-token"
	id := randomHex(16)
	delivered := time.Now().UTC().AddDate(0, 0, -60)
	target := "ABCD-EF01"
	st := persistedState{Schema: 5, Tokens: map[string]string{}, Dispatch: dispatch{KeyHash: digestString(legacy), DocumentTarget: target, Fault: true, Jobs: map[string]delivery{id: {ID: id, Role: document, Task: "task", Name: "old.pdf", Size: 2, SHA256: digestString("ok"), State: "delivered", Target: target, Delivered: &delivered}}}}
	if e := os.MkdirAll(s.serviceDir(), 0700); e != nil {
		t.Fatal(e)
	}
	if e := os.WriteFile(s.jobPath(id), []byte("ok"), 0600); e != nil {
		t.Fatal(e)
	}
	raw, _ := json.Marshal(st)
	if e := os.WriteFile(s.statePath(), raw, 0600); e != nil {
		t.Fatal(e)
	}
	if e := s.loadState(); e != nil {
		t.Fatal(e)
	}
	a, ok := s.dispatch.authenticatedApp(document, legacy)
	if !ok || a.Target != target || a.KeepDays != 30 {
		t.Fatal("legacy config changed")
	}
	if s.dispatch.Jobs[id].RetainUntil != nil {
		t.Fatal("old fault data deleted automatically")
	}
	s.cleanupOnce(time.Now().AddDate(10, 0, 0))
	if _, e := os.Stat(s.jobPath(id)); e != nil {
		t.Fatal("migration lost protected bytes")
	}
}

func TestApplicationFreshDeletionAndRestart(t *testing.T) {
	s, h := testServer(t)
	s.cfg.AdminPassword = "synthetic password"
	s.dispatch.initApplications()
	if len(s.dispatch.apps()) != 0 {
		t.Fatal("fresh instance exposes phantom Checklist")
	}
	change := func(action string, form url.Values, want int) map[string]any {
		form.Set("action", action)
		form.Set("app", document)
		form.Set("revision", strconv.FormatUint(s.dispatch.Revision, 10))
		form.Set("confirm", "yes")
		session := s.newSessionValue()
		w := call(h, "POST", baseURL+"/admin/integration", "", []byte(form.Encode()), "Content-Type", "application/x-www-form-urlencoded", "Cookie", adminCookie+"="+session, "X-CSRF-Token", s.csrfFor(session))
		if w.Code != want {
			t.Fatalf("%s: %d want %d %s", action, w.Code, want, w.Body.String())
		}
		if want == 200 {
			return decode(t, w)
		}
		return nil
	}
	change("rotate", url.Values{"password": {s.cfg.AdminPassword}}, 404)
	a, _ := pairDevices(t, h)
	add := func() { change("add", url.Values{"name": {"Checklist"}, "enabled": {"true"}, "keepDays": {"30"}}, 200) }
	add()
	token := change("rotate", url.Values{"password": {s.cfg.AdminPassword}}, 200)["credential"].(string)
	change("bind", url.Values{"device": {deviceID(a)}}, 200)
	remove := func(pwd, id string, want int) {
		change("delete", url.Values{"password": {pwd}, "confirmID": {id}}, want)
	}
	remove("wrong", document, 403)
	remove(s.cfg.AdminPassword, "wrong", 400)
	body := "sample content"
	path := baseURL + "/api/v1/apps/checklist"
	w := call(h, "PUT", path+"/files/task?name=example.pdf&category=ls", token, []byte(body), "X-Content-SHA256", digestString(body))
	if w.Code != 201 {
		t.Fatalf("upload: %d %s", w.Code, w.Body.String())
	}
	id := decode(t, w)["uploadId"].(string)
	remove(s.cfg.AdminPassword, document, 409)
	w = call(h, "GET", baseURL+"/api/v1/delivery/"+id+"/file", a, nil, "X-Destination-Ready", "true")
	if w.Code != 200 {
		t.Fatal("delivery failed", w.Code)
	}
	raw, _ := json.Marshal(map[string]string{"receipt": w.Header().Get("X-Receipt"), "sha256": digestString(body), "result": "saved"})
	if call(h, "POST", baseURL+"/api/v1/delivery/"+id+"/receipt", a, raw).Code != 200 {
		t.Fatal("ACK failed")
	}
	remove(s.cfg.AdminPassword, document, 200)
	if len(s.dispatch.apps()) != 0 || call(h, "GET", path+"/health", token, nil).Code != 401 {
		t.Fatal("retired application accessible")
	}
	if got, e := os.ReadFile(s.jobPath(id)); e != nil || string(got) != body {
		t.Fatal("deleted historical payload", e)
	}
	recovered := &server{dataDir: s.dataDir, cfg: s.cfg}
	if e := recovered.loadState(); e != nil {
		t.Fatal(e)
	}
	if len(recovered.dispatch.apps()) != 0 || recovered.dispatch.Jobs[id].State != "delivered" {
		t.Fatal("resurrection or history loss")
	}
	s, h = recovered, recovered.routes()
	add()
	if call(h, "GET", path+"/health", token, nil).Code != 401 {
		t.Fatal("old credential revived")
	}
	newToken := change("rotate", url.Values{"password": {s.cfg.AdminPassword}}, 200)["credential"].(string)
	if newToken == token || call(h, "GET", path+"/health", newToken, nil).Code != 200 {
		t.Fatal("new credential not usable")
	}
}
