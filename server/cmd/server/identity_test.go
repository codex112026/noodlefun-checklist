package main

import (
	"net/http"
	"testing"
)

func TestPersistedDeviceIDSurvivesRename(t *testing.T) {
	s, h := testServer(t)
	r := call(h, http.MethodPost, "/api/v1/devices/register", "", []byte(`{"name":"Original"}`))
	if r.Code != 201 {
		t.Fatal(r.Code)
	}
	token := decode(t, r)["token"].(string)
	s.mu.Lock()
	d := s.devices[token]
	d.ID = "ABCD-1234"
	s.devices[token] = d
	s.mu.Unlock()
	r = call(h, http.MethodPatch, "/api/v1/devices/me", token, []byte(`{"name":"Renamed"}`))
	if r.Code != 200 {
		t.Fatal(r.Code)
	}
	r = call(h, http.MethodGet, "/api/v1/devices/me", token, nil)
	if r.Code != 200 || decode(t, r)["deviceId"] != "ABCD-1234" {
		t.Fatalf("identity changed: %s", r.Body.String())
	}
}

func TestOfflineIdentityRotation(t *testing.T) {
	s, h := testServer(t)
	a := decode(t, call(h, http.MethodPost, "/api/v1/devices/register", "", []byte(`{"name":"Old"}`)))
	b := decode(t, call(h, http.MethodPost, "/api/v1/devices/register", "", []byte(`{"name":"Peer"}`)))
	old, peer := a["token"].(string), b["token"].(string)
	s.mu.Lock()
	s.links[old] = map[string]bool{peer: true}
	s.links[peer] = map[string]bool{old: true}
	s.transfers["test"] = transfer{SenderToken: peer, RecipientToken: old, Status: "pending"}
	next, err := s.rotateOfflineIdentityLocked(old)
	if err != nil {
		s.mu.Unlock()
		t.Fatal(err)
	}
	if !s.links[next][peer] || !s.links[peer][next] || s.transfers["test"].RecipientToken != next {
		s.mu.Unlock()
		t.Fatal("references lost")
	}
	s.mu.Unlock()
	if r := call(h, http.MethodGet, "/api/v1/devices/me", old, nil); r.Code != 401 {
		t.Fatalf("old credential: %d", r.Code)
	}
	r := call(h, http.MethodGet, "/api/v1/devices/me", next, nil)
	if r.Code != 200 || decode(t, r)["deviceId"] != a["deviceId"] {
		t.Fatal("stable identity lost")
	}
}

func TestOfflineRotationRollback(t *testing.T) {
	s, h := testServer(t)
	a := decode(t, call(h, http.MethodPost, "/api/v1/devices/register", "", []byte(`{"name":"Old"}`)))
	old := a["token"].(string)
	s.mu.Lock()
	defer s.mu.Unlock()
	s.dataDir += "/missing"
	if _, err := s.rotateOfflineIdentityLocked(old); err == nil {
		t.Fatal("expected persistence failure")
	}
	if s.tokens[old] != "Old" || len(s.tokens) != 1 || s.devices[old].ID != a["deviceId"] {
		t.Fatal("rollback failed")
	}
}

func TestRecoverOfflineDeviceByExactID(t *testing.T) {
	s, h := testServer(t)
	a := decode(t, call(h, http.MethodPost, "/api/v1/devices/register", "", []byte(`{"name":"Recover me"}`)))
	if _, err := s.recoverOfflineDevice("Recover me"); err == nil {
		t.Fatal("name must not authorize recovery")
	}
	next, err := s.recoverOfflineDevice(a["deviceId"].(string))
	if err != nil {
		t.Fatal(err)
	}
	r := call(h, http.MethodGet, "/api/v1/devices/me", next, nil)
	if r.Code != 200 || decode(t, r)["deviceId"] != a["deviceId"] {
		t.Fatal("recovery lost identity")
	}
}
