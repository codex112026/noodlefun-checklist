package main

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"time"
	_ "time/tzdata"
)

type schedule struct {
	Enabled       bool
	Zone, Clock   string
	Weekday, Keep int
	Next, Retry   time.Time
	Failures      int
	Last          string
}

func (p schedule) after(t time.Time) (time.Time, error) {
	if !p.Enabled {
		return time.Time{}, nil
	}
	zone, e := time.LoadLocation(p.Zone)
	if e != nil || p.Zone == "" || p.Zone == "Local" {
		return time.Time{}, badArchive
	}
	clock, e := time.Parse("15:04", p.Clock)
	if e != nil || p.Weekday < -1 || p.Weekday > 6 {
		return time.Time{}, badArchive
	}
	local := t.In(zone)
	for i := 0; i <= 7; i++ {
		day := local.AddDate(0, 0, i)
		if p.Weekday >= 0 && int(day.Weekday()) != p.Weekday {
			continue
		}
		slot := time.Date(day.Year(), day.Month(), day.Day(), clock.Hour(), clock.Minute(), 0, 0, zone)
		if slot.After(t) {
			return slot.UTC(), nil
		}
	}
	return time.Time{}, badArchive
}

var errBusy = errors.New("存在活动上传、备份任务或等待确认的备份")

func (s *server) snapshot(dir string, now time.Time) (map[string]string, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if len(s.uploads) > 0 {
		return nil, errBusy
	}
	for _, j := range s.dispatch.Jobs {
		if j.Role == backupRole && j.State != "delivered" {
			return nil, errBusy
		}
	}
	if !s.activeLocked(s.resolveLocked(s.dispatch.BackupTarget)) {
		return nil, errors.New("请先绑定唯一接收设备")
	}
	if e := s.persistLocked(); e != nil {
		return nil, e
	}
	b, e := os.ReadFile(s.statePath())
	if e != nil {
		return nil, e
	}
	var st persistedState
	if json.Unmarshal(b, &st) != nil {
		return nil, badArchive
	}
	paths := archivePaths(st, now)
	if e = os.Mkdir(filepath.Join(dir, "private"), 0700); e != nil {
		return nil, e
	}
	c := s.conf()
	c.AdminPassword = ""
	c.GitHubToken = ""
	c.GitHubAPI = ""
	c.LANURL = ""
	config, _ := json.Marshal(struct {
		Limits   config
		Approval bool
	}{c, s.requiresDeviceApproval()})
	// Only metadata establishing a lower bound is restored. Cached executables are never trusted.
	if e = saveSnapshotFloors(s.dataDir, dir); e != nil {
		return nil, e
	}
	if e = os.WriteFile(filepath.Join(dir, "configuration.json"), config, 0600); e != nil {
		return nil, e
	}
	size := int64(1 << 20)
	for n := range paths {
		if !permitted(n) {
			return nil, badArchive
		}
		if n == "configuration.json" || n == "updates/index.json" {
			continue
		}
		src := filepath.Join(s.dataDir, n)
		fi, e := os.Lstat(src)
		if e != nil || !fi.Mode().IsRegular() {
			return nil, badArchive
		}
		size += fi.Size() + 2048
		if e = os.Link(src, filepath.Join(dir, n)); e != nil {
			return nil, e
		}
	}
	if e = s.checkCapacityLocked(size); e != nil {
		return nil, e
	}
	return paths, nil
}
func (s *server) makeBackup(now time.Time, scheduled bool) error {
	pub, e := publicBackupKey()
	if e != nil {
		return errors.New("请配置有效的独立备份公钥")
	}
	if e = os.MkdirAll(s.serviceDir(), 0700); e != nil {
		return e
	}
	dir, e := os.MkdirTemp(s.serviceDir(), ".snapshot-")
	if e != nil {
		return e
	}
	defer os.RemoveAll(dir)
	paths, e := s.snapshot(dir, now)
	if e != nil {
		return e
	}
	file := filepath.Join(dir, "encrypted")
	f, e := os.OpenFile(file, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0600)
	if e != nil {
		return e
	}
	hash := sha256.New()
	e = writeSnapshot(io.MultiWriter(f, hash), dir, paths, pub)
	if e == nil {
		e = f.Sync()
	}
	ce := f.Close()
	if e != nil || ce != nil {
		return badArchive
	}
	fi, e := os.Stat(file)
	if e != nil {
		return e
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	n := s.nextDispatch()
	if !s.activeLocked(s.resolveLocked(n.BackupTarget)) {
		return errBusy
	}
	if e = s.checkCapacityLocked(fi.Size()); e != nil {
		return e
	}
	id := randomHex(16)
	j := delivery{ID: id, Role: backupRole, Task: id, Name: "HomeDrop-" + now.UTC().Format("20060102-150405") + "-" + id[:8] + ".enc", Target: n.BackupTarget, State: "waiting", SHA256: hex.EncodeToString(hash.Sum(nil)), Size: fi.Size(), Created: now.UTC(), Attempt: 1}
	n.Jobs[id] = j
	n.Plan.Last = "已加密，等待接收设备确认"
	if scheduled {
		n.Plan.Next, e = n.Plan.after(time.Now())
		if e != nil {
			return e
		}
		n.Plan.Failures = 0
		n.Plan.Retry = time.Time{}
	}
	if e = os.Rename(file, s.jobPath(id)); e != nil {
		return e
	}
	if e = syncDir(s.serviceDir()); e != nil {
		os.Remove(s.jobPath(id))
		return e
	}
	if e = s.commitDispatch(n); e != nil {
		os.Remove(s.jobPath(id))
		return e
	}
	s.audit("INFO", "备份已生成 "+id)
	return nil
}
func (s *server) runBackup(now time.Time, scheduled bool) error {
	if !s.backupMu.TryLock() {
		return errBusy
	}
	defer s.backupMu.Unlock()
	if scheduled {
		s.mu.RLock()
		p := s.dispatch.Plan
		s.mu.RUnlock()
		if !p.Enabled || now.Before(p.Next) || now.Before(p.Retry) {
			return nil
		}
	}
	e := s.makeBackup(now, scheduled)
	if e == nil {
		return nil
	}
	msg := "备份失败，请检查公钥、数据文件与可用空间"
	if errors.Is(e, errBusy) || errors.Is(e, errStorageFull) {
		msg = e.Error()
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	n := s.nextDispatch()
	n.Plan.Last = msg
	if scheduled {
		n.Plan.Failures = min(7, n.Plan.Failures+1)
		n.Plan.Retry = now.Add(time.Minute << uint(n.Plan.Failures-1)).UTC()
	}
	s.audit("WARN", msg)
	if s.commitDispatch(n) != nil {
		return errors.New("备份失败，无法保存重试状态")
	}
	return errors.New(msg)
}
func (s *server) backupLoop() {
	tick := time.NewTicker(30 * time.Second)
	defer tick.Stop()
	for {
		_ = s.runBackup(time.Now(), true)
		<-tick.C
	}
}
func (s *server) adminBackup(w http.ResponseWriter, r *http.Request, _ string) {
	w.Header().Set("Cache-Control", "no-store")
	if r.Method == "GET" {
		s.mu.RLock()
		defer s.mu.RUnlock()
		n := s.dispatch
		history := []delivery{}
		for _, j := range n.Jobs {
			if j.Role == backupRole {
				j.Receipt = ""
				history = append(history, j)
			}
		}
		pub, e := publicBackupKey()
		pin := ""
		if e == nil {
			pin = keyID(pub)
		}
		jsonOut(w, 200, map[string]any{"plan": n.Plan, "device": n.BackupTarget, "revision": n.Revision, "jobs": history, "keyID": pin})
		return
	}
	v := r.PostForm
	if v.Get("confirm") != "yes" {
		http.Error(w, "confirmation required", 400)
		return
	}
	if v.Get("action") == "run" {
		if e := s.runBackup(time.Now(), false); e != nil {
			http.Error(w, e.Error(), 409)
			return
		}
		jsonOut(w, 200, map[string]bool{"ok": true})
		return
	}
	if !s.backupMu.TryLock() {
		http.Error(w, "备份正在进行", 409)
		return
	}
	defer s.backupMu.Unlock()
	s.mu.Lock()
	defer s.mu.Unlock()
	n := s.nextDispatch()
	rev, e := strconv.ParseUint(v.Get("revision"), 10, 64)
	if e != nil || rev != n.Revision {
		http.Error(w, "配置已改变，请刷新", 409)
		return
	}
	keep, ke := strconv.Atoi(v.Get("keep"))
	day, de := strconv.Atoi(v.Get("day"))
	target := v.Get("device")
	p := schedule{Enabled: v.Get("enabled") == "true", Clock: v.Get("clock"), Zone: v.Get("zone"), Keep: keep, Weekday: day}
	if target != "" && !s.activeLocked(s.resolveLocked(target)) || p.Enabled && target == "" || ke != nil || de != nil || keep < 1 || keep > 100 || day < -1 || day > 6 {
		http.Error(w, "计划参数或目标无效", 400)
		return
	}
	p.Next, e = p.after(time.Now())
	if e != nil {
		http.Error(w, "时间或时区无效", 400)
		return
	}
	if p.Enabled {
		if _, e = publicBackupKey(); e != nil {
			http.Error(w, "备份公钥未就绪", 409)
			return
		}
	}
	n.bind(backupRole, target)
	n.Revision++
	n.Plan = p
	if s.commitDispatch(n) != nil {
		http.Error(w, "保存失败", 500)
		return
	}
	s.audit("INFO", "更新备份计划及授权")
	jsonOut(w, 200, map[string]bool{"ok": true})
}

// Public information only. No private key and no write access to the data directory.
func (s *server) previewBackup(w http.ResponseWriter, r *http.Request, _ string) {
	h, _, e := readHeader(http.MaxBytesReader(w, r.Body, 16384))
	if e != nil {
		http.Error(w, "无法识别备份头部", 400)
		return
	}
	key, e := publicBackupKey()
	jsonOut(w, 200, map[string]any{"format": h.Format, "version": h.Version, "created": h.Created, "sameKey": e == nil && keyID(key) == h.KeyID, "keyID": h.KeyID, "status": fmt.Sprint("仅识别头部。完整清单、摘要及解密必须由停机工具验证。")})
}
