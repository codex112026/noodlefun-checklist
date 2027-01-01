package main

import (
	"net/http"
	"testing"
)

func TestPendingDeviceAccess(t *testing.T) {
	t.Setenv("HOMEDROP_REQUIRE_DEVICE_APPROVAL", "false")
	s, h := testServer(t)
	a := call(h, http.MethodPost, "/api/v1/devices/register", "", []byte(`{"name":"Existing"}`))
	if a.Code != 201 {
		t.Fatalf("existing registration: %d", a.Code)
	}
	existing := decode(t, a)["token"].(string)
	t.Setenv("HOMEDROP_REQUIRE_DEVICE_APPROVAL", "") // secure default
	b := call(h, http.MethodPost, "/api/v1/devices/register", "", []byte(`{"name":"Pending"}`))
	if b.Code != 201 {
		t.Fatalf("pending registration: %d", b.Code)
	}
	data := decode(t, b)
	token := data["token"].(string)
	id := data["deviceId"].(string)
	if data["pendingApproval"] != true || !s.devices[token].PendingApproval {
		t.Fatal("pending flag missing")
	}
	me := call(h, http.MethodGet, "/api/v1/devices/me", token, nil)
	if me.Code != 200 || decode(t, me)["pendingApproval"] != true {
		t.Fatal("pending identity unavailable")
	}
	if r := call(h, http.MethodGet, "/api/v1/devices", token, nil); r.Code != 401 {
		t.Fatalf("pending directory access: %d", r.Code)
	}
	list := decode(t, call(h, http.MethodGet, "/api/v1/devices", existing, nil))["items"].([]any)
	for _, raw := range list {
		if raw.(map[string]any)["deviceId"] == id {
			t.Fatal("pending device visible")
		}
	}
	if r := call(h, http.MethodPost, "/api/v1/devices/"+id+"/link", existing, nil); r.Code != 404 {
		t.Fatalf("pending target link: %d", r.Code)
	}
	// Even a stale link must not allow uploads to an unapproved recipient.
	s.mu.Lock()
	s.links[existing] = map[string]bool{token: true}
	s.mu.Unlock()
	if r := call(h, http.MethodPost, "/api/v1/uploads", existing, []byte(`{"name":"test.txt","size":1,"target":"device","deviceId":"`+id+`"}`)); r.Code != 403 {
		t.Fatalf("pending target upload: %d", r.Code)
	}
	for _, path := range []string{"/api/v1/devices/pairing", "/api/v1/devices/claim"} {
		if r := call(h, http.MethodPost, path, "", []byte(`{"name":"Bypass","code":"123456"}`)); r.Code != 403 {
			t.Fatalf("legacy bypass %s: %d", path, r.Code)
		}
	}
}
