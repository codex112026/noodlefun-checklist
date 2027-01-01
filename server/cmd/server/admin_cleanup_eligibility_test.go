package main

import (
	"encoding/json"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestCleanupTransaction(t *testing.T) {
	s, _ := testServer(t)
	now := time.Now()
	old := now.Add(-40 * 24 * time.Hour)
	for i, x := range []transfer{
		{Status: "pending", Kind: "universal-device", VerifiedDownloadAt: &old},
		{Status: "completed", Kind: "universal-device", ReceivedAt: &now, EndedAt: &now},
		{Status: "pending", Kind: "web", fileMeta: fileMeta{CreatedAt: now}, VerifiedDownloadAt: &now},
		{Status: "pending", Kind: "device", fileMeta: fileMeta{CreatedAt: old}},
	} {
		id := strings.Repeat(string(rune('a'+i)), 32)
		x.ID = id
		s.transfers[id] = x
		path := filepath.Join(s.dataDir, id+".bin")
		os.WriteFile(path, []byte("x"), 0600)
		os.Chtimes(path, old, old)
	}
	if s.persistLocked() != nil {
		t.Fatal("state")
	}
	p := s.planLocked(now)
	if len(p.Files) != 1 || len(p.Expire) != 1 {
		t.Fatal(p)
	}
	if _, e := s.cleanup(now, "wrong"); e == nil {
		t.Fatal("stale")
	}
	os.Mkdir(s.statePath()+".tmp", 0700)
	if _, e := s.cleanup(now, p.Revision); e == nil {
		t.Fatal("expected write failure")
	}
	if s.transfers[p.Expire[0]].Status != "pending" {
		t.Fatal("rollback")
	}
	if _, e := os.Stat(filepath.Join(s.dataDir, p.Files[0])); e != nil {
		t.Fatal("file lost")
	}
	os.Remove(s.statePath() + ".tmp")
	if _, e := s.cleanup(now, p.Revision); e != nil {
		t.Fatal(e)
	}
	if s.transfers[p.Expire[0]].Status != "expired" {
		t.Fatal("status")
	}
}
func TestMaintenanceSecrets(t *testing.T) {
	s, h := testServer(t)
	s.cfg.AdminPassword = randomHex(24)
	s.cfg.GitHubToken = randomHex(24)
	sess := s.newSessionValue()
	s.audit("INFO", "服务启动")
	for _, u := range []string{"config", "logs", "maintenance"} {
		w := call(h, "GET", "/admin/"+u, "", nil, "Cookie", adminCookie+"="+sess)
		if w.Code != 200 {
			t.Fatal(w.Code)
		}
		for _, secret := range []string{s.cfg.AdminPassword, s.cfg.GitHubToken, sess} {
			if strings.Contains(w.Body.String(), secret) {
				t.Fatal("secret exposure")
			}
		}
	}
}

func TestLogDialogFilteredDownloadAndRetention(t *testing.T) {
	s, h := testServer(t)
	s.cfg.AdminPassword = randomHex(20)
	if call(h, "GET", "/admin/logs", "", nil).Code == 200 {
		t.Fatal("unprotected log")
	}
	session := s.newSessionValue()
	request := func(path string) *httptest.ResponseRecorder {
		return call(h, "GET", "/admin/"+path, "", nil, "Cookie", adminCookie+"="+session)
	}
	day := time.Date(2026, 12, 27, 19, 30, 0, 0, time.Local)
	events := []auditEntry{{day, "WARN", "evicted"}}
	for i := 0; i < 499; i++ {
		events = append(events, auditEntry{day, "INFO", "sample"})
	}
	b, _ := json.Marshal(events)
	if err := os.WriteFile(filepath.Join(s.dataDir, "events.json"), b, 0600); err != nil {
		t.Fatal(err)
	}
	s.audit("WARN", "newest")
	all := request("logs")
	if all.Code != 200 || strings.Count(all.Body.String(), "\n") != 500 || strings.Contains(all.Body.String(), "evicted") || !strings.Contains(strings.Split(all.Body.String(), "\n")[0], "newest") {
		t.Fatal("expected 500 newest entries")
	}
	path := "logs?from=2026-12-27&to=2026-12-27&level=INFO"
	download := request(path + "&download=1")
	if download.Code != 200 || download.Header().Get("Cache-Control") != "no-store" || !strings.Contains(download.Header().Get("Content-Disposition"), "attachment") || download.Body.String() != request(path).Body.String() || strings.Count(download.Body.String(), "sample") != 499 {
		t.Fatal("filtered download")
	}
	if request("logs?from=2026-12-28&to=2026-12-27").Code != 400 {
		t.Fatal("reversed range")
	}
}
