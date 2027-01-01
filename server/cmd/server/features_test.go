package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func call(h http.Handler, method, path, token string, body []byte, headers ...string) *httptest.ResponseRecorder {
	req := httptest.NewRequest(method, path, bytes.NewReader(body))
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	for i := 0; i+1 < len(headers); i += 2 {
		req.Header.Set(headers[i], headers[i+1])
	}
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, req)
	return rec
}

func decode(t *testing.T, rec *httptest.ResponseRecorder) map[string]any {
	t.Helper()
	var m map[string]any
	if err := json.Unmarshal(rec.Body.Bytes(), &m); err != nil {
		t.Fatalf("bad json %q: %v", rec.Body.String(), err)
	}
	return m
}

func pairDevices(t *testing.T, h http.Handler) (a, b string) {
	t.Helper()
	rec := call(h, "POST", "/api/v1/devices/pairing", "", []byte(`{"name":"Android"}`))
	m := decode(t, rec)
	a = m["token"].(string)
	claim, _ := json.Marshal(map[string]string{"code": m["code"].(string), "name": "Windows"})
	rec = call(h, "POST", "/api/v1/devices/claim", "", claim)
	if rec.Code != 201 {
		t.Fatalf("claim: %d %s", rec.Code, rec.Body.String())
	}
	return a, decode(t, rec)["token"].(string)
}

func shaHex(b []byte) string { s := sha256.Sum256(b); return hex.EncodeToString(s[:]) }

func initUpload(t *testing.T, h http.Handler, token, name string, size int, target string) string {
	t.Helper()
	body, _ := json.Marshal(map[string]any{"name": name, "size": size, "target": target})
	rec := call(h, "POST", "/api/v1/uploads", token, body)
	if rec.Code != 201 {
		t.Fatalf("init upload: %d %s", rec.Code, rec.Body.String())
	}
	return decode(t, rec)["id"].(string)
}

func TestResumableUploadSurvivesRestartAndDeletesAfterReceive(t *testing.T) {
	s, h := testServer(t)
	a, b := pairDevices(t, h)
	payload := bytes.Repeat([]byte("0123456789"), 30) // 300 bytes
	id := initUpload(t, h, a, "big file.bin", len(payload), "")

	// wrong offset is refused and tells the client where to continue
	rec := call(h, "PUT", "/api/v1/uploads/"+id+"?offset=50", a, payload[:100])
	if rec.Code != 409 || decode(t, rec)["received"].(float64) != 0 {
		t.Fatalf("offset mismatch: %d %s", rec.Code, rec.Body.String())
	}
	if rec = call(h, "PUT", "/api/v1/uploads/"+id+"?offset=0", a, payload[:100]); rec.Code != 200 {
		t.Fatalf("chunk 1: %d %s", rec.Code, rec.Body.String())
	}
	// finishing early is refused
	if rec = call(h, "POST", "/api/v1/uploads/"+id+"/finish", a, []byte(`{}`)); rec.Code != 409 {
		t.Fatalf("early finish = %d", rec.Code)
	}

	// "server restart": a brand-new server instance over the same directory
	s2 := &server{dataDir: s.dataDir}
	if err := s2.loadState(); err != nil {
		t.Fatal(err)
	}
	h2 := s2.routes()
	rec = call(h2, "GET", "/api/v1/uploads/"+id, a, nil)
	if rec.Code != 200 || decode(t, rec)["received"].(float64) != 100 {
		t.Fatalf("status after restart: %d %s", rec.Code, rec.Body.String())
	}
	if rec = call(h2, "PUT", "/api/v1/uploads/"+id+"?offset=100", a, payload[100:]); rec.Code != 200 {
		t.Fatalf("chunk 2: %d %s", rec.Code, rec.Body.String())
	}
	// another device cannot touch it
	if rec = call(h2, "PUT", "/api/v1/uploads/"+id+"?offset=300", b, []byte("x")); rec.Code != 404 {
		t.Fatalf("foreign upload access = %d", rec.Code)
	}
	fin, _ := json.Marshal(map[string]string{"sha256": shaHex(payload)})
	rec = call(h2, "POST", "/api/v1/uploads/"+id+"/finish", a, fin)
	if rec.Code != 201 {
		t.Fatalf("finish: %d %s", rec.Code, rec.Body.String())
	}
	// a retried finish (lost response) is harmless
	if rec = call(h2, "POST", "/api/v1/uploads/"+id+"/finish", a, fin); rec.Code != 200 {
		t.Fatalf("retried finish = %d", rec.Code)
	}

	// recipient sees it, downloads with Range, confirms
	inbox := decode(t, call(h2, "GET", "/api/v1/transfers", b, nil))["items"].([]any)
	if len(inbox) != 1 || inbox[0].(map[string]any)["name"] != "big file.bin" {
		t.Fatalf("inbox: %v", inbox)
	}
	part := call(h2, "GET", "/api/v1/transfers/"+id+"/download", b, nil, "Range", "bytes=250-")
	if part.Code != 206 || !bytes.Equal(part.Body.Bytes(), payload[250:]) {
		t.Fatalf("range download: %d len=%d", part.Code, part.Body.Len())
	}
	if rec = call(h2, "POST", "/api/v1/transfers/"+id+"/complete", b, []byte(`{"sha256":"`+shaHex(payload)+`"}`)); rec.Code != 200 {
		t.Fatalf("complete: %d %s", rec.Code, rec.Body.String())
	}
	if _, err := os.Stat(filepath.Join(s.dataDir, id+".bin")); !os.IsNotExist(err) {
		t.Fatal("payload must be deleted from the server after the recipient confirmed it")
	}
	if rec = call(h2, "GET", "/api/v1/transfers/"+id+"/download", b, nil); rec.Code != 404 {
		t.Fatalf("download after completion = %d", rec.Code)
	}
	sent := decode(t, call(h2, "GET", "/api/v1/transfers/sent", a, nil))["items"].([]any)
	if len(sent) != 1 || sent[0].(map[string]any)["status"] != "completed" {
		t.Fatalf("sender view: %v", sent)
	}
}

func TestFinishRejectsWrongChecksumAndOversizedChunk(t *testing.T) {
	s, h := testServer(t)
	a, _ := pairDevices(t, h)
	id := initUpload(t, h, a, "x.bin", 10, "")
	if rec := call(h, "PUT", "/api/v1/uploads/"+id+"?offset=0", a, bytes.Repeat([]byte("a"), 11)); rec.Code != 413 {
		t.Fatalf("oversized chunk = %d", rec.Code)
	}
	if fi, _ := os.Stat(filepath.Join(s.dataDir, id+".upload")); fi.Size() != 0 {
		t.Fatalf("partial oversized chunk must be rolled back, size=%d", fi.Size())
	}
	call(h, "PUT", "/api/v1/uploads/"+id+"?offset=0", a, bytes.Repeat([]byte("a"), 10))
	if rec := call(h, "POST", "/api/v1/uploads/"+id+"/finish", a, []byte(`{"sha256":"`+strings.Repeat("0", 64)+`"}`)); rec.Code != 422 {
		t.Fatalf("wrong checksum = %d", rec.Code)
	}
	if _, err := os.Stat(filepath.Join(s.dataDir, id+".upload")); !os.IsNotExist(err) {
		t.Fatal("rejected upload must be discarded")
	}
}

func TestUploadRequiresPairingForDeviceTarget(t *testing.T) {
	_, h := testServer(t)
	rec := call(h, "POST", "/api/v1/devices/pairing", "", []byte(`{"name":"Lonely"}`))
	tok := decode(t, rec)["token"].(string)
	rec = call(h, "POST", "/api/v1/uploads", tok, []byte(`{"name":"a","size":1}`))
	if rec.Code != 409 {
		t.Fatalf("unpaired upload = %d", rec.Code)
	}
}

func TestStorageLimitRejectsWithClearMessage(t *testing.T) {
	s, h := testServer(t)
	s.cfg.MaxStorage = 100
	a, _ := pairDevices(t, h)
	initUpload(t, h, a, "one.bin", 80, "")
	rec := call(h, "POST", "/api/v1/uploads", a, []byte(`{"name":"two.bin","size":30}`))
	if rec.Code != 507 {
		t.Fatalf("over limit = %d %s", rec.Code, rec.Body.String())
	}
	m := decode(t, rec)
	if m["code"] != "storage_full" || m["limit"].(float64) != 100 || m["used"].(float64) != 80 {
		t.Fatalf("unexpected body: %v", m)
	}
	// legacy multipart upload is checked too
	req := httptest.NewRequest("POST", "/api/v1/files", bytes.NewReader(make([]byte, 500)))
	req.Header.Set("Authorization", "Bearer "+a)
	req.Header.Set("Content-Type", "multipart/form-data; boundary=x")
	r2 := httptest.NewRecorder()
	h.ServeHTTP(r2, req)
	if r2.Code != 507 {
		t.Fatalf("legacy over limit = %d", r2.Code)
	}
}

func TestPendingFilesExpireAndSenderSeesIt(t *testing.T) {
	s, h := testServer(t)
	s.cfg.PendingTTL = 14 * 24 * time.Hour
	a, b := pairDevices(t, h)
	payload := []byte("old file")
	id := initUpload(t, h, a, "old.txt", len(payload), "")
	call(h, "PUT", "/api/v1/uploads/"+id+"?offset=0", a, payload)
	call(h, "POST", "/api/v1/uploads/"+id+"/finish", a, []byte(`{}`))

	// not expired yet
	if st := s.cleanupOnce(time.Now().Add(13 * 24 * time.Hour)); st.Expired != 0 {
		t.Fatal("expired too early")
	}
	// 15 days later
	later := time.Now().Add(15 * 24 * time.Hour)
	if st := s.cleanupOnce(later); st.Expired != 1 {
		t.Fatalf("expired = %d", st.Expired)
	}
	if _, err := os.Stat(filepath.Join(s.dataDir, id+".bin")); !os.IsNotExist(err) {
		t.Fatal("expired payload must be removed")
	}
	sent := decode(t, call(h, "GET", "/api/v1/transfers/sent", a, nil))["items"].([]any)
	if sent[0].(map[string]any)["status"] != "expired" {
		t.Fatalf("sender should see expired: %v", sent)
	}
	if inbox := decode(t, call(h, "GET", "/api/v1/transfers", b, nil))["items"].([]any); len(inbox) != 0 {
		t.Fatal("expired transfer must leave the inbox")
	}
	// the record itself is forgotten after the retention period
	if st := s.cleanupOnce(later.Add(31 * 24 * time.Hour)); st.RecordsDropped != 1 {
		t.Fatalf("records dropped = %d", st.RecordsDropped)
	}
}

func TestCleanupRemovesOrphansAndStaleUploads(t *testing.T) {
	s, h := testServer(t)
	a, _ := pairDevices(t, h)
	old := time.Now().Add(-3 * time.Hour)
	orphanOld := filepath.Join(s.dataDir, strings.Repeat("a", 32)+".bin")
	orphanNew := filepath.Join(s.dataDir, strings.Repeat("b", 32)+".bin")
	os.WriteFile(orphanOld, []byte("x"), 0600)
	os.WriteFile(orphanNew, []byte("x"), 0600)
	os.Chtimes(orphanOld, old, old)
	id := initUpload(t, h, a, "stale.bin", 10, "")
	s.cleanupOnce(time.Now())
	if _, err := os.Stat(orphanOld); !os.IsNotExist(err) {
		t.Fatal("old orphan should be removed")
	}
	if _, err := os.Stat(orphanNew); err != nil {
		t.Fatal("fresh orphan must be kept (could be mid-commit)")
	}
	if _, err := os.Stat(filepath.Join(s.dataDir, id+".upload")); err != nil {
		t.Fatal("active upload must be kept")
	}
	s.cleanupOnce(time.Now().Add(25 * time.Hour))
	if _, err := os.Stat(filepath.Join(s.dataDir, id+".upload")); !os.IsNotExist(err) {
		t.Fatal("abandoned upload should be removed after 24h")
	}
}

func TestWebPickup(t *testing.T) {
	s, h := testServer(t)
	rec := call(h, "POST", "/api/v1/devices/pairing", "", []byte(`{"name":"Phone"}`))
	tok := decode(t, rec)["token"].(string) // not paired with anyone: web pickup needs no pairing
	payload := []byte("hello from the phone")
	id := initUpload(t, h, tok, "照片 1.txt", len(payload), "web")
	call(h, "PUT", "/api/v1/uploads/"+id+"?offset=0", tok, payload)
	rec = call(h, "POST", "/api/v1/uploads/"+id+"/finish", tok, []byte(`{}`))
	code, _ := decode(t, rec)["pickupCode"].(string)
	if rec.Code != 201 || len(code) != 4 {
		t.Fatalf("finish web: %d %s", rec.Code, rec.Body.String())
	}
	// public landing page needs no login
	if rec = call(h, "GET", "/", "", nil); rec.Code != 200 || !strings.Contains(rec.Body.String(), "网页取件") {
		t.Fatalf("landing: %d", rec.Code)
	}
	spaced := code[:2] + " " + code[2:]
	if rec = call(h, "GET", "/pickup?code="+url.QueryEscape(spaced), "", nil); rec.Code != 303 || rec.Header().Get("Location") != "/p/"+code {
		t.Fatalf("pickup redirect: %d %s", rec.Code, rec.Header().Get("Location"))
	}
	page := call(h, "GET", "/p/"+code, "", nil)
	if page.Code != 200 || !strings.Contains(page.Body.String(), "照片 1.txt") {
		t.Fatalf("pickup page: %d", page.Code)
	}
	dl := call(h, "GET", "/p/"+code+"/download", "", nil)
	if dl.Code != 200 || !bytes.Equal(dl.Body.Bytes(), payload) {
		t.Fatalf("download: %d %q", dl.Code, dl.Body.String())
	}
	if !strings.Contains(dl.Header().Get("Content-Disposition"), "UTF-8''") {
		t.Fatal("download should carry a UTF-8 file name")
	}
	if left := time.Until(s.transfers[id].ExpiresAt); left > 25*time.Hour {
		t.Fatalf("pickup should expire soon after first download, %v left", left)
	}
	// resume is possible after the first download started
	if r := call(h, "GET", "/p/"+code+"/download", "", nil, "Range", "bytes=6-"); r.Code != 206 {
		t.Fatalf("range pickup = %d", r.Code)
	}
	// wrong codes are refused and eventually rate limited
	for i := 0; i < 8; i++ {
		if r := call(h, "GET", "/p/0000", "", nil); r.Code != 404 {
			t.Fatalf("bad code = %d", r.Code)
		}
	}
	if r := call(h, "GET", "/p/0000", "", nil); r.Code != 429 {
		t.Fatalf("rate limit = %d", r.Code)
	}
}

func TestAdminConsole(t *testing.T) {
	s, h := testServer(t)
	// disabled without a password
	if r := call(h, "GET", "/admin", "", nil); r.Code != 503 {
		t.Fatalf("admin without password = %d", r.Code)
	}
	s.cfg.AdminUser, s.cfg.AdminPassword = "boss", "correct horse"
	a, _ := pairDevices(t, h)
	payload := []byte("admin test")
	id := initUpload(t, h, a, "visible.txt", len(payload), "")
	call(h, "PUT", "/api/v1/uploads/"+id+"?offset=0", a, payload)
	call(h, "POST", "/api/v1/uploads/"+id+"/finish", a, []byte(`{}`))

	// no session: only the login form
	if r := call(h, "GET", "/admin", "", nil); r.Code != 200 || strings.Contains(r.Body.String(), "visible.txt") || !strings.Contains(r.Body.String(), "登录") {
		t.Fatal("anonymous visitors must only see the login form")
	}
	if r := call(h, "POST", "/admin/cleanup", "", nil); r.Code != 303 {
		t.Fatalf("anonymous action should bounce to login, got %d", r.Code)
	}
	login := func(user, pass string) *httptest.ResponseRecorder {
		form := url.Values{"user": {user}, "password": {pass}}.Encode()
		return call(h, "POST", "/admin/login", "", []byte(form), "Content-Type", "application/x-www-form-urlencoded")
	}
	if r := login("boss", "wrong"); r.Code != 401 {
		t.Fatalf("wrong password = %d", r.Code)
	}
	ok := login("boss", "correct horse")
	if ok.Code != 303 {
		t.Fatalf("login = %d", ok.Code)
	}
	var cookie *http.Cookie
	for _, c := range ok.Result().Cookies() {
		if c.Name == adminCookie {
			cookie = c
		}
	}
	if cookie == nil || !cookie.HttpOnly || cookie.SameSite != http.SameSiteStrictMode {
		t.Fatalf("session cookie must be HttpOnly + SameSite=Strict: %+v", cookie)
	}
	ck := cookie.Name + "=" + cookie.Value
	dash := call(h, "GET", "/admin", "", nil, "Cookie", ck)
	if dash.Code != 200 || !strings.Contains(dash.Body.String(), "visible.txt") {
		t.Fatalf("dashboard: %d", dash.Code)
	}
	csrfStart := strings.Index(dash.Body.String(), `name="csrf" value="`) + len(`name="csrf" value="`)
	csrf := dash.Body.String()[csrfStart : csrfStart+32]
	post := func(path, extra string) *httptest.ResponseRecorder {
		return call(h, "POST", path, "", []byte(extra), "Cookie", ck, "Content-Type", "application/x-www-form-urlencoded")
	}
	if r := post("/admin/transfers/"+id+"/delete", "csrf=bad"); r.Code != 403 {
		t.Fatalf("missing CSRF must be rejected, got %d", r.Code)
	}
	if r := post("/admin/transfers/"+id+"/delete", "confirm=yes&csrf="+csrf); r.Code != 303 {
		t.Fatalf("delete = %d", r.Code)
	}
	if s.transfers[id].Status != "removed" {
		t.Fatalf("status = %q", s.transfers[id].Status)
	}
	if _, err := os.Stat(filepath.Join(s.dataDir, id+".bin")); !os.IsNotExist(err) {
		t.Fatal("admin delete must remove the payload")
	}
	// revoke a device
	var short string
	for tok := range s.tokens {
		short = deviceID(tok)
	}
	before := len(s.tokens)
	if r := post("/admin/devices/revoke", fmt.Sprintf("confirm=yes&csrf=%s&device=%s", csrf, short)); r.Code != 303 || len(s.tokens) != before-1 {
		t.Fatalf("revoke: %d tokens %d->%d", r.Code, before, len(s.tokens))
	}
	// logging in is rate limited after repeated failures
	for i := 0; i < 5; i++ {
		login("boss", "nope")
	}
	if r := login("boss", "correct horse"); r.Code != 429 {
		t.Fatalf("lockout = %d", r.Code)
	}
}

func TestLegacyFilesEndpointIsRestricted(t *testing.T) {
	_, h := testServer(t)
	a, b := pairDevices(t, h)
	other := decode(t, call(h, "POST", "/api/v1/devices/pairing", "", []byte(`{"name":"Stranger"}`)))["token"].(string)
	payload := []byte("private")
	id := initUpload(t, h, a, "p.txt", len(payload), "")
	call(h, "PUT", "/api/v1/uploads/"+id+"?offset=0", a, payload)
	call(h, "POST", "/api/v1/uploads/"+id+"/finish", a, []byte(`{}`))
	if r := call(h, "GET", "/api/v1/files/"+id, other, nil); r.Code != 404 {
		t.Fatalf("stranger could read a file: %d", r.Code)
	}
	if r := call(h, "GET", "/api/v1/files/"+id, b, nil); r.Code != 200 {
		t.Fatalf("recipient should be able to read: %d", r.Code)
	}
}

func TestDeviceIdentityShowsNameAndNumberOnBothSides(t *testing.T) {
	_, h := testServer(t)
	rec := call(h, "POST", "/api/v1/devices/pairing", "", []byte(`{"name":"Android"}`))
	pm := decode(t, rec)
	a := pm["token"].(string)
	idA, _ := pm["deviceId"].(string)
	if len(idA) != 9 || idA[4] != '-' {
		t.Fatalf("pairing response must carry a device id like ABCD-1234, got %q", idA)
	}
	// before anyone claims the code the owner is not paired yet
	me := decode(t, call(h, "GET", "/api/v1/devices/me", a, nil))
	if me["paired"] != false || me["peer"] != nil || me["deviceId"] != idA {
		t.Fatalf("unclaimed: %v", me)
	}
	claim, _ := json.Marshal(map[string]string{"code": pm["code"].(string), "name": "Windows PC"})
	cm := decode(t, call(h, "POST", "/api/v1/devices/claim", "", claim))
	b := cm["token"].(string)
	idB := cm["deviceId"].(string)
	if cm["peerName"] != "Android" || cm["peerDeviceId"] != idA || idB == idA {
		t.Fatalf("claim response: %v", cm)
	}
	meA := decode(t, call(h, "GET", "/api/v1/devices/me", a, nil))
	peerA := meA["peer"].(map[string]any)
	if meA["paired"] != true || peerA["name"] != "Windows PC" || peerA["deviceId"] != idB {
		t.Fatalf("owner now sees: %v", meA)
	}
	meB := decode(t, call(h, "GET", "/api/v1/devices/me", b, nil))
	peerB := meB["peer"].(map[string]any)
	if peerB["name"] != "Android" || peerB["deviceId"] != idA || meB["deviceId"] != idB {
		t.Fatalf("claimer sees: %v", meB)
	}
	// the id is derived from the token but must not contain it
	if strings.Contains(strings.ReplaceAll(idA, "-", ""), a[:8]) {
		t.Fatal("device id must not leak the token")
	}
}

func TestAdminDashboardShowsDevicePresence(t *testing.T) {
	s, _ := testServer(t)
	now := time.Now()
	s.tokens["phone-token"] = "POCO F6"
	s.tokens["desktop-token"] = "Windows PC"
	s.devices["phone-token"] = deviceRecord{ID: deviceID("phone-token"), Name: "POCO F6", Platform: "android"}
	s.devices["desktop-token"] = deviceRecord{ID: deviceID("desktop-token"), Name: "Windows PC", Platform: "windows", LastSeen: now.Add(-2 * onlineWindow)}
	s.seen = map[string]time.Time{"phone-token": now}

	data := s.buildAdminData("csrf", "")
	if data.OnlineDevices != 1 {
		t.Fatalf("online device count = %d, want 1", data.OnlineDevices)
	}
	if len(data.Devices) != 2 {
		t.Fatalf("device count = %d, want 2", len(data.Devices))
	}

	rows := map[string]adminDeviceRow{}
	for _, row := range data.Devices {
		rows[row.Name] = row
	}
	phone := rows["POCO F6"]
	if !phone.Online || phone.Status != "在线" || phone.LastSeen == "从未上线" {
		t.Fatalf("phone presence not rendered correctly: %+v", phone)
	}
	desktop := rows["Windows PC"]
	if desktop.Online || desktop.Status != "离线" || desktop.LastSeen == "从未上线" {
		t.Fatalf("desktop presence not rendered correctly: %+v", desktop)
	}
}
