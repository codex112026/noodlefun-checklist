package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"mime/multipart"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func testServer(t *testing.T) (*server, http.Handler) {
	t.Helper()
	t.Setenv("HOMEDROP_REQUIRE_DEVICE_APPROVAL", "false") // legacy fixtures opt out explicitly
	dir := t.TempDir()
	s := &server{pairs: map[string]pairing{}, tokens: map[string]string{}, paired: map[string]string{}, transfers: map[string]transfer{}, dataDir: dir}
	return s, s.routes()
}

func TestPairingAndIdentity(t *testing.T) {
	_, h := testServer(t)
	create := httptest.NewRequest(http.MethodPost, "/api/v1/devices/pairing", bytes.NewBufferString(`{"name":"Windows"}`))
	create.Header.Set("Content-Type", "application/json")
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, create)
	if rec.Code != http.StatusCreated {
		t.Fatalf("create status = %d: %s", rec.Code, rec.Body.String())
	}
	var created struct {
		Code  string `json:"code"`
		Token string `json:"token"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &created); err != nil {
		t.Fatal(err)
	}
	if len(created.Code) != 6 || created.Token == "" {
		t.Fatalf("invalid pairing response: %+v", created)
	}
	claimBody, _ := json.Marshal(map[string]string{"code": created.Code, "name": "Android"})
	claim := httptest.NewRequest(http.MethodPost, "/api/v1/devices/claim", bytes.NewReader(claimBody))
	claim.Header.Set("Content-Type", "application/json")
	claimRec := httptest.NewRecorder()
	h.ServeHTTP(claimRec, claim)
	if claimRec.Code != http.StatusCreated {
		t.Fatalf("claim status = %d: %s", claimRec.Code, claimRec.Body.String())
	}
	me := httptest.NewRequest(http.MethodGet, "/api/v1/devices/me", nil)
	me.Header.Set("Authorization", "Bearer "+created.Token)
	meRec := httptest.NewRecorder()
	h.ServeHTTP(meRec, me)
	if meRec.Code != http.StatusOK {
		t.Fatalf("identity status = %d", meRec.Code)
	}
	replay := httptest.NewRequest(http.MethodPost, "/api/v1/devices/claim", bytes.NewReader(claimBody))
	replay.Header.Set("Content-Type", "application/json")
	replayRec := httptest.NewRecorder()
	h.ServeHTTP(replayRec, replay)
	if replayRec.Code != http.StatusBadRequest {
		t.Fatalf("pair code replay should fail, got %d", replayRec.Code)
	}
}

func TestAuthenticatedFileTransfer(t *testing.T) {
	s, h := testServer(t)
	s.tokens["test-token"] = "test"
	s.tokens["receiver-token"] = "receiver"
	s.paired["test-token"] = "receiver-token"
	s.paired["receiver-token"] = "test-token"
	var body bytes.Buffer
	mw := multipart.NewWriter(&body)
	part, err := mw.CreateFormFile("file", "hello.txt")
	if err != nil {
		t.Fatal(err)
	}
	_, _ = part.Write([]byte("hello homedrop"))
	_ = mw.Close()
	upload := httptest.NewRequest(http.MethodPost, "/api/v1/files", &body)
	upload.Header.Set("Content-Type", mw.FormDataContentType())
	denied := httptest.NewRecorder()
	h.ServeHTTP(denied, upload)
	if denied.Code != http.StatusUnauthorized {
		t.Fatalf("unauthenticated upload status = %d", denied.Code)
	}
	upload = httptest.NewRequest(http.MethodPost, "/api/v1/files", bytes.NewReader(body.Bytes()))
	upload.Header.Set("Content-Type", mw.FormDataContentType())
	upload.Header.Set("Authorization", "Bearer test-token")
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, upload)
	if rec.Code != http.StatusCreated {
		t.Fatalf("upload status = %d: %s", rec.Code, rec.Body.String())
	}
	var meta fileMeta
	if err := json.Unmarshal(rec.Body.Bytes(), &meta); err != nil {
		t.Fatal(err)
	}
	if meta.Size != int64(len("hello homedrop")) {
		t.Fatalf("wrong size: %d", meta.Size)
	}
	download := httptest.NewRequest(http.MethodGet, "/api/v1/files/"+meta.ID, nil)
	download.Header.Set("Authorization", "Bearer test-token")
	downRec := httptest.NewRecorder()
	h.ServeHTTP(downRec, download)
	if downRec.Code != http.StatusOK || downRec.Body.String() != "hello homedrop" {
		t.Fatalf("download mismatch: status %d body %q", downRec.Code, downRec.Body.String())
	}
	if _, err := os.Stat(filepath.Join(s.dataDir, meta.ID+".bin")); err != nil {
		t.Fatal(err)
	}
}

func TestPairedTransferInboxAndAuthorization(t *testing.T) {
	_, h := testServer(t)
	// Create the sender device and a one-time pairing code.
	createBody := bytes.NewBufferString(`{"name":"Windows PC"}`)
	create := httptest.NewRequest(http.MethodPost, "/api/v1/devices/pairing", createBody)
	create.Header.Set("Content-Type", "application/json")
	createRec := httptest.NewRecorder()
	h.ServeHTTP(createRec, create)
	if createRec.Code != http.StatusCreated {
		t.Fatalf("create: %d %s", createRec.Code, createRec.Body.String())
	}
	var sender struct {
		Code  string `json:"code"`
		Token string `json:"token"`
	}
	if err := json.Unmarshal(createRec.Body.Bytes(), &sender); err != nil {
		t.Fatal(err)
	}

	claimBody := bytes.NewBufferString(`{"code":"` + sender.Code + `","name":"Android"}`)
	claim := httptest.NewRequest(http.MethodPost, "/api/v1/devices/claim", claimBody)
	claim.Header.Set("Content-Type", "application/json")
	claimRec := httptest.NewRecorder()
	h.ServeHTTP(claimRec, claim)
	if claimRec.Code != http.StatusCreated {
		t.Fatalf("claim: %d %s", claimRec.Code, claimRec.Body.String())
	}
	var receiver struct {
		Token string `json:"token"`
	}
	if err := json.Unmarshal(claimRec.Body.Bytes(), &receiver); err != nil {
		t.Fatal(err)
	}

	var body bytes.Buffer
	mw := multipart.NewWriter(&body)
	part, _ := mw.CreateFormFile("file", "hello.txt")
	_, _ = part.Write([]byte("transfer payload"))
	_ = mw.Close()
	upload := httptest.NewRequest(http.MethodPost, "/api/v1/files", &body)
	upload.Header.Set("Content-Type", mw.FormDataContentType())
	upload.Header.Set("Authorization", "Bearer "+sender.Token)
	uploadRec := httptest.NewRecorder()
	h.ServeHTTP(uploadRec, upload)
	if uploadRec.Code != http.StatusCreated {
		t.Fatalf("upload: %d %s", uploadRec.Code, uploadRec.Body.String())
	}
	var item transfer
	if err := json.Unmarshal(uploadRec.Body.Bytes(), &item); err != nil {
		t.Fatal(err)
	}
	if item.RecipientName != "Android" || item.Status != "pending" {
		t.Fatalf("bad transfer metadata: %+v", item)
	}

	inbox := httptest.NewRequest(http.MethodGet, "/api/v1/transfers", nil)
	inbox.Header.Set("Authorization", "Bearer "+receiver.Token)
	inboxRec := httptest.NewRecorder()
	h.ServeHTTP(inboxRec, inbox)
	if inboxRec.Code != http.StatusOK || !bytes.Contains(inboxRec.Body.Bytes(), []byte(item.ID)) {
		t.Fatalf("inbox: %d %s", inboxRec.Code, inboxRec.Body.String())
	}

	unauthorized := httptest.NewRequest(http.MethodGet, "/api/v1/transfers/"+item.ID+"/download", nil)
	unauthorized.Header.Set("Authorization", "Bearer "+sender.Token)
	unauthorizedRec := httptest.NewRecorder()
	h.ServeHTTP(unauthorizedRec, unauthorized)
	if unauthorizedRec.Code != http.StatusNotFound {
		t.Fatalf("sender should not download recipient inbox item, got %d", unauthorizedRec.Code)
	}

	download := httptest.NewRequest(http.MethodGet, "/api/v1/transfers/"+item.ID+"/download", nil)
	download.Header.Set("Authorization", "Bearer "+receiver.Token)
	downloadRec := httptest.NewRecorder()
	h.ServeHTTP(downloadRec, download)
	if downloadRec.Code != http.StatusOK || downloadRec.Body.String() != "transfer payload" {
		t.Fatalf("download: %d %q", downloadRec.Code, downloadRec.Body.String())
	}
}

func TestPersistentStateSurvivesRestart(t *testing.T) {
	dir := t.TempDir()
	first := &server{pairs: map[string]pairing{}, tokens: map[string]string{}, paired: map[string]string{}, transfers: map[string]transfer{}, dataDir: dir}
	first.tokens["sender-token"] = "Windows"
	first.tokens["receiver-token"] = "Android"
	first.paired["sender-token"] = "receiver-token"
	first.paired["receiver-token"] = "sender-token"
	first.transfers["0123456789abcdef0123456789abcdef"] = transfer{fileMeta: fileMeta{ID: "0123456789abcdef0123456789abcdef", Name: "persist.txt", Size: 4, SHA256: "abcd"}, SenderName: "Windows", RecipientName: "Android", RecipientToken: "receiver-token", Status: "pending"}
	if err := first.persistLocked(); err != nil {
		t.Fatal(err)
	}
	second := &server{pairs: map[string]pairing{}, tokens: map[string]string{}, paired: map[string]string{}, transfers: map[string]transfer{}, dataDir: dir}
	if err := second.loadState(); err != nil {
		t.Fatal(err)
	}
	if second.tokens["sender-token"] != "Windows" || second.paired["receiver-token"] != "sender-token" {
		t.Fatal("device credentials or pairing were not restored")
	}
	restored := second.transfers["0123456789abcdef0123456789abcdef"]
	if restored.Status != "pending" {
		t.Fatalf("transfer status not restored: %q", restored.Status)
	}
	if restored.RecipientToken != "receiver-token" {
		t.Fatal("recipient authorization token was not restored")
	}
}

func TestCompleteRequiresMatchingClientChecksum(t *testing.T) {
	s, h := testServer(t)
	payload := []byte("checksum verified payload")
	digest := sha256.Sum256(payload)
	id := "0123456789abcdef0123456789abcdef"
	if err := os.WriteFile(filepath.Join(s.dataDir, id+".bin"), payload, 0600); err != nil {
		t.Fatal(err)
	}
	s.tokens["receiver-token"] = "Android"
	s.transfers[id] = transfer{fileMeta: fileMeta{ID: id, Name: "x.txt", Size: int64(len(payload)), SHA256: hex.EncodeToString(digest[:])}, RecipientToken: "receiver-token", Status: "pending"}
	bad := httptest.NewRequest(http.MethodPost, "/api/v1/transfers/"+id+"/complete", bytes.NewBufferString(`{"sha256":"`+strings.Repeat("0", 64)+`"}`))
	bad.Header.Set("Authorization", "Bearer receiver-token")
	badRec := httptest.NewRecorder()
	h.ServeHTTP(badRec, bad)
	if badRec.Code != http.StatusUnprocessableEntity {
		t.Fatalf("mismatched checksum status = %d: %s", badRec.Code, badRec.Body.String())
	}
	good := httptest.NewRequest(http.MethodPost, "/api/v1/transfers/"+id+"/complete", bytes.NewBufferString(`{"sha256":"`+hex.EncodeToString(digest[:])+`"}`))
	good.Header.Set("Authorization", "Bearer receiver-token")
	goodRec := httptest.NewRecorder()
	h.ServeHTTP(goodRec, good)
	if goodRec.Code != http.StatusOK {
		t.Fatalf("matching checksum completion status = %d: %s", goodRec.Code, goodRec.Body.String())
	}
	if s.transfers[id].Status != "completed" {
		t.Fatal("transfer was not marked completed")
	}
}

func TestDeviceRegistryListsAllRegisteredDevices(t *testing.T) {
	s, h := testServer(t)

	createDevice := func(name, platform string) string {
		body, _ := json.Marshal(map[string]string{"name": name, "platform": platform})
		req := httptest.NewRequest(http.MethodPost, "/api/v1/devices/pairing", bytes.NewReader(body))
		req.Header.Set("Content-Type", "application/json")
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		if rec.Code != http.StatusCreated {
			t.Fatalf("register %s: %d %s", name, rec.Code, rec.Body.String())
		}
		var out struct {
			Token string `json:"token"`
		}
		if err := json.Unmarshal(rec.Body.Bytes(), &out); err != nil {
			t.Fatal(err)
		}
		return out.Token
	}

	first := createDevice("Phone A", "android")
	_ = createDevice("Desktop B", "windows")

	req := httptest.NewRequest(http.MethodGet, "/api/v1/devices", nil)
	req.Header.Set("Authorization", "Bearer "+first)
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	if rec.Code != http.StatusOK {
		t.Fatalf("device list: %d %s", rec.Code, rec.Body.String())
	}
	var out struct {
		Count int `json:"count"`
		Items []struct {
			ID       string `json:"deviceId"`
			Name     string `json:"name"`
			Platform string `json:"platform"`
			Self     bool   `json:"isSelf"`
		} `json:"items"`
	}
	if err := json.Unmarshal(rec.Body.Bytes(), &out); err != nil {
		t.Fatal(err)
	}
	if out.Count != 2 || len(out.Items) != 2 {
		t.Fatalf("expected two registered devices, got count=%d items=%d", out.Count, len(out.Items))
	}
	foundPhone, foundDesktop := false, false
	for _, item := range out.Items {
		if item.Name == "Phone A" && item.Platform == "android" && item.Self {
			foundPhone = true
		}
		if item.Name == "Desktop B" && item.Platform == "windows" && !item.Self {
			foundDesktop = true
		}
		if item.ID == "" {
			t.Fatal("deviceId missing")
		}
	}
	if !foundPhone || !foundDesktop {
		t.Fatalf("registry metadata missing: %+v", out.Items)
	}

	// Registry records are persisted and survive a server restart.
	restarted := &server{dataDir: s.dataDir}
	if err := restarted.loadState(); err != nil {
		t.Fatal(err)
	}
	if len(restarted.devices) != 2 {
		t.Fatalf("expected two persisted devices, got %d", len(restarted.devices))
	}
}

func TestDeviceRenameUpdatesRegistry(t *testing.T) {
	_, h := testServer(t)
	body := bytes.NewBufferString(`{"name":"Original"}`)
	create := httptest.NewRequest(http.MethodPost, "/api/v1/devices/pairing", body)
	create.Header.Set("Content-Type", "application/json")
	created := httptest.NewRecorder()
	h.ServeHTTP(created, create)
	var identity struct {
		Token string `json:"token"`
	}
	if err := json.Unmarshal(created.Body.Bytes(), &identity); err != nil {
		t.Fatal(err)
	}

	rename := httptest.NewRequest(http.MethodPatch, "/api/v1/devices/me", bytes.NewBufferString(`{"name":"Renamed Phone"}`))
	rename.Header.Set("Authorization", "Bearer "+identity.Token)
	rename.Header.Set("Content-Type", "application/json")
	renamed := httptest.NewRecorder()
	h.ServeHTTP(renamed, rename)
	if renamed.Code != http.StatusOK {
		t.Fatalf("rename: %d %s", renamed.Code, renamed.Body.String())
	}

	list := httptest.NewRequest(http.MethodGet, "/api/v1/devices", nil)
	list.Header.Set("Authorization", "Bearer "+identity.Token)
	listed := httptest.NewRecorder()
	h.ServeHTTP(listed, list)
	if listed.Code != http.StatusOK || !bytes.Contains(listed.Body.Bytes(), []byte("Renamed Phone")) {
		t.Fatalf("renamed device not reflected: %d %s", listed.Code, listed.Body.String())
	}
}

func TestDeviceHeartbeatPersistsLastSeenAndPresence(t *testing.T) {
	s, h := testServer(t)
	create := httptest.NewRequest(http.MethodPost, "/api/v1/devices/pairing", bytes.NewBufferString(`{"name":"Heartbeat Phone"}`))
	created := httptest.NewRecorder()
	h.ServeHTTP(created, create)
	var identity struct {
		Token string `json:"token"`
	}
	if err := json.Unmarshal(created.Body.Bytes(), &identity); err != nil {
		t.Fatal(err)
	}

	heartbeat := httptest.NewRequest(http.MethodPost, "/api/v1/devices/heartbeat", bytes.NewBufferString(`{"platform":"android"}`))
	heartbeat.Header.Set("Authorization", "Bearer "+identity.Token)
	heartbeatRec := httptest.NewRecorder()
	h.ServeHTTP(heartbeatRec, heartbeat)
	if heartbeatRec.Code != http.StatusOK {
		t.Fatalf("heartbeat: %d %s", heartbeatRec.Code, heartbeatRec.Body.String())
	}
	var ack struct {
		LastSeen time.Time `json:"lastSeen"`
	}
	if err := json.Unmarshal(heartbeatRec.Body.Bytes(), &ack); err != nil {
		t.Fatal(err)
	}
	if ack.LastSeen.IsZero() {
		t.Fatal("heartbeat response missing lastSeen")
	}

	// A fresh server process has no in-memory activity map; persisted heartbeat still marks it online.
	restarted := &server{dataDir: s.dataDir}
	if err := restarted.loadState(); err != nil {
		t.Fatal(err)
	}
	restartedHandler := restarted.routes()
	list := httptest.NewRequest(http.MethodGet, "/api/v1/devices", nil)
	list.Header.Set("Authorization", "Bearer "+identity.Token)
	listed := httptest.NewRecorder()
	restartedHandler.ServeHTTP(listed, list)
	if listed.Code != http.StatusOK || !bytes.Contains(listed.Body.Bytes(), []byte(`"online":true`)) || !bytes.Contains(listed.Body.Bytes(), []byte(`"lastSeen"`)) || !bytes.Contains(listed.Body.Bytes(), []byte(`"platform":"android"`)) {
		t.Fatalf("persisted presence missing: %d %s", listed.Code, listed.Body.String())
	}
}

func TestDeviceHeartbeatRequiresAuthenticationAndExpires(t *testing.T) {
	s, h := testServer(t)
	unauthorized := httptest.NewRecorder()
	h.ServeHTTP(unauthorized, httptest.NewRequest(http.MethodPost, "/api/v1/devices/heartbeat", nil))
	if unauthorized.Code != http.StatusUnauthorized {
		t.Fatalf("unauthenticated heartbeat status = %d", unauthorized.Code)
	}

	s.tokens["stale-token"] = "Old Device"
	s.devices["stale-token"] = deviceRecord{ID: deviceID("stale-token"), Name: "Old Device", Platform: "windows", CreatedAt: time.Now().Add(-time.Hour), LastSeen: time.Now().Add(-onlineWindow - time.Minute)}
	s.tokens["requester-token"] = "Current Device"
	s.devices["requester-token"] = deviceRecord{ID: deviceID("requester-token"), Name: "Current Device", Platform: "android", CreatedAt: time.Now()}
	list := httptest.NewRequest(http.MethodGet, "/api/v1/devices", nil)
	list.Header.Set("Authorization", "Bearer requester-token")
	listed := httptest.NewRecorder()
	h.ServeHTTP(listed, list)
	if listed.Code != http.StatusOK || !bytes.Contains(listed.Body.Bytes(), []byte(`"online":false`)) {
		t.Fatalf("stale device should be offline: %d %s", listed.Code, listed.Body.String())
	}
}
