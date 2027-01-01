package main

import (
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"strings"
	"testing"
)

func TestAdminHistoricalDuplicateDevices(t *testing.T) {
	s, _ := testServer(t)
	s.tokens = map[string]string{"a": " Phone ", "b": "phone", "c": "A unique"}
	s.devices = map[string]deviceRecord{"a": {ID: "A", Platform: "android"}, "b": {ID: "B", Platform: "windows"}, "c": {ID: "C"}}
	d := s.buildAdminData("", "")
	if d.DuplicateDevices != 2 || len(d.Devices) != 3 {
		t.Fatalf("unexpected duplicate count: %+v", d.Devices)
	}
	if !d.Devices[0].DuplicateName || !d.Devices[1].DuplicateName || d.Devices[2].DuplicateName {
		t.Fatal("duplicates must be listed first")
	}
	if d.Devices[0].Platform != "android" || d.Devices[1].Platform != "windows" {
		t.Fatal("missing platform distinction")
	}
	if len(s.tokens) != 3 {
		t.Fatal("listing must not delete devices")
	}
}

func TestAdminResolveHistoricalDuplicate(t *testing.T) {
	s, h := testServer(t)
	s.cfg.AdminPassword = "test-admin-password"
	s.tokens = map[string]string{"a": " Phone ", "b": "phone"}
	s.devices = map[string]deviceRecord{"a": {ID: "A", Name: " Phone ", Platform: "android"}, "b": {ID: "B", Name: "phone", Platform: "windows"}}
	s.links = map[string]map[string]bool{"a": {"b": true}}
	if err := s.persistLocked(); err != nil {
		t.Fatal(err)
	}
	session := s.newSessionValue()
	rename := func(id, name, csrf string) *httptest.ResponseRecorder {
		form := url.Values{"device": {id}, "name": {name}, "csrf": {csrf}}
		r := httptest.NewRequest("POST", "https://example.com/admin/devices/rename", strings.NewReader(form.Encode()))
		r.Header.Set("Content-Type", "application/x-www-form-urlencoded")
		r.AddCookie(&http.Cookie{Name: adminCookie, Value: session})
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		return w
	}
	csrf := s.csrfFor(session)
	if w := rename("B", "Other", "bad"); w.Code != 403 {
		t.Fatalf("CSRF: %d", w.Code)
	}
	if w := rename("B", "Other", csrf); w.Code != 410 {
		t.Fatal(w.Code)
	}
	patch := func(n string) int {
		return call(h, "PATCH", "/api/v1/devices/me", "b", []byte(`{"name":"`+n+`"}`)).Code
	}
	if patch(" PHONE ") != 409 {
		t.Fatal("conflict")
	}
	if err := os.Mkdir(s.statePath()+".tmp", 0700); err != nil {
		t.Fatal(err)
	}
	if patch("Other") != 500 || s.tokens["b"] != "phone" || s.devices["b"].Name != "phone" {
		t.Fatal("rollback")
	}
	os.Remove(s.statePath() + ".tmp")
	if patch(" Other ") != 200 {
		t.Fatal("rename")
	}
	if d := s.buildAdminData("", ""); d.DuplicateDevices != 0 {
		t.Fatal("duplicate not resolved")
	}
	restored := &server{dataDir: s.dataDir}
	if err := restored.loadState(); err != nil {
		t.Fatal(err)
	}
	if restored.tokens["b"] != "Other" || restored.devices["b"].ID != "B" || !restored.links["a"]["b"] || len(restored.tokens) != 2 {
		t.Fatal("rename lost persisted identity or links")
	}
}
