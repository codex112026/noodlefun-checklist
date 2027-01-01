package main

import (
	"encoding/json"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"time"
)

type auditEntry struct {
	At           time.Time
	Level, Event string
}

func (s *server) events() []auditEntry {
	var a []auditEntry
	b, _ := os.ReadFile(filepath.Join(s.dataDir, "events.json"))
	_ = json.Unmarshal(b, &a)
	return a
}
func (s *server) audit(level, event string) {
	s.auditMu.Lock()
	defer s.auditMu.Unlock()
	a := append(s.events(), auditEntry{time.Now().UTC(), level, event})
	b, _ := json.Marshal(a[max(0, len(a)-500):])
	if atomicFile(filepath.Join(s.dataDir, "events.json"), b) != nil {
		log.Print("cannot save maintenance event")
	}
}
func (s *server) auditLog(w http.ResponseWriter, r *http.Request, _ string) {
	q := r.URL.Query()
	if !validDates(q) {
		http.Error(w, "日期范围错误", 400)
		return
	}
	s.auditMu.Lock()
	a := s.events()
	s.auditMu.Unlock()
	w.Header().Set("Cache-Control", "no-store")
	if q.Get("download") == "1" {
		w.Header().Set("Content-Disposition", "attachment; filename=homedrop.log")
	}
	w.Header().Set("Content-Type", "text/plain; charset=utf-8")
	var out strings.Builder
	for i := len(a) - 1; i >= 0; i-- {
		x := a[i]
		d := x.At.Local().Format(time.DateOnly)
		if d < q.Get("from") || q.Get("to") != "" && d > q.Get("to") || q.Get("level") != "" && q.Get("level") != x.Level {
			continue
		}
		out.WriteString(x.At.Local().Format(time.DateTime) + " " + x.Level + " " + x.Event + "\n")
	}
	if out.Len() == 0 {
		out.WriteString("此范围内无维护事件。完整服务日志请在部署端查看。")
	}
	w.Write([]byte(out.String()))
}
func (s *server) maintenance(w http.ResponseWriter, r *http.Request, _ string) {
	c := s.conf()
	w.Header().Set("Cache-Control", "no-store")
	config := map[string]any{"version": version, "pendingHours": c.PendingTTL.Hours(), "recordHours": c.RecordRetention.Hours(), "pickupHours": c.PickupTTL.Hours(), "afterDownloadHours": c.PickupAfterDownload.Hours(), "maxBytes": c.MaxStorage, "chunkBytes": c.ChunkSize, "approval": s.requiresDeviceApproval(), "onlineSeconds": onlineWindow.Seconds(), "githubEnabled": c.GitHubToken != ""}
	if r.URL.Path == "/admin/config" {
		w.Header().Set("Content-Disposition", "attachment; filename=homedrop-config.json")
		jsonOut(w, 200, config)
		return
	}
	s.mu.RLock()
	defer s.mu.RUnlock()
	n := 0
	for _, t := range s.transfers {
		if t.Status == "pending" {
			n++
		}
	}
	plan := s.planLocked(time.Now())
	jsonOut(w, 200, map[string]any{"config": config, "durabilityRisk": s.durabilityRisk, "capacityWarning": c.MaxStorage > 0 && s.usedBytesLocked() >= c.MaxStorage-c.MaxStorage/10, "used": humanBytes(s.usedBytesLocked()), "uploads": len(s.uploads), "pending": n, "preview": map[string]any{"count": len(plan.Files), "size": humanBytes(plan.Bytes), "records": len(plan.Drop), "revision": plan.Revision}})
}
func (s *server) adminCleanup(w http.ResponseWriter, r *http.Request, _ string) {
	if r.PostForm.Get("confirm") != "yes" || r.PostForm.Get("revision") == "" {
		http.Error(w, "先预览并确认", 400)
		return
	}
	if _, e := s.cleanup(time.Now(), r.PostForm.Get("revision")); e != nil {
		s.audit("WARN", e.Error())
		http.Error(w, e.Error(), 409)
		return
	}
	s.audit("INFO", "完成手动清理")
	jsonOut(w, 200, map[string]bool{"ok": true})
}
