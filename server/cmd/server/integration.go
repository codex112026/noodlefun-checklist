package main

import (
	"net/http"
	"os"
	"strconv"
	"strings"
	"time"
)

// All application configuration changes share the existing admin CSRF and
// revision guard. Application tokens are hash-only and returned exactly once.
func (s *server) integration(w http.ResponseWriter, r *http.Request, session string) {
	w.Header().Set("Cache-Control", "no-store")
	s.mu.Lock()
	defer s.mu.Unlock()
	n := s.nextDispatch()
	if r.Method == "GET" {
		apps := []applicationView{}
		for _, a := range n.apps() {
			apps = append(apps, a.view())
		}
		jobs := []delivery{}
		for _, j := range n.Jobs {
			if j.State == "review" {
				j.Receipt = ""
				jobs = append(jobs, j)
			}
		}
		jsonOut(w, 200, map[string]any{"revision": n.Revision, "applications": apps, "jobs": jobs})
		return
	}
	v := r.PostForm
	rev, e := strconv.ParseUint(v.Get("revision"), 10, 64)
	if e != nil || rev != n.Revision || v.Get("confirm") != "yes" {
		http.Error(w, "状态改变，请刷新", 409)
		return
	}
	action, id := v.Get("action"), v.Get("app")
	if id == "" {
		id = document
	} // compatibility with previous admin requests
	a, exists := n.app(id)
	secret := ""
	switch action {
	case "add", "edit":
		if action == "add" && exists || action == "edit" && !exists {
			http.Error(w, "应用 ID 冲突或不存在", 409)
			return
		}
		days, e := strconv.Atoi(v.Get("keepDays"))
		if e != nil || v.Get("enabled") != "true" && v.Get("enabled") != "false" {
			http.Error(w, "应用配置无效", 400)
			return
		}
		if !exists {
			a = application{ID: id}
		}
		a.Name = strings.TrimSpace(v.Get("name"))
		a.Enabled = v.Get("enabled") == "true"
		a.KeepDays = days
		if !validApplication(a) {
			http.Error(w, "应用配置无效", 400)
			return
		}
		n.setApp(a)
	case "rotate", "revoke":
		if !exists {
			http.NotFound(w, r)
			return
		}
		if !secureRequest(r) || !sameSecret(v.Get("password"), s.conf().AdminPassword) {
			http.Error(w, "需要 HTTPS 与管理员密码", 403)
			return
		}
		a.KeyHash = ""
		if action == "rotate" {
			secret = "hd_" + randomHex(32)
			a.KeyHash = digestString(secret)
		}
		n.setApp(a)
	case "delete":
		if !exists {
			http.NotFound(w, r)
			return
		}
		if !secureRequest(r) || !sameSecret(v.Get("password"), s.conf().AdminPassword) {
			http.Error(w, "需要 HTTPS 与管理员密码", 403)
			return
		}
		if v.Get("confirmID") != a.ID {
			http.Error(w, "请输入完整应用 ID 确认删除", 400)
			return
		}
		// Deletion retires only configuration and credentials; refuse while any
		// pending/review task could lose its only authorized receiver.
		for _, j := range n.Jobs {
			if j.Role == roleForApp(a.ID) && j.State != "delivered" {
				http.Error(w, "存在未确认任务，请先完成接收或核对在途任务", 409)
				return
			}
		}
		a.Target = ""
		a.KeyHash = ""
		a.Enabled = false
		a.Deleted = true
		n.setApp(a)
	case "bind":
		if !exists {
			http.NotFound(w, r)
			return
		}
		target := v.Get("device")
		if target != "" && !s.activeLocked(s.resolveLocked(target)) {
			http.Error(w, "设备不可用", 409)
			return
		}
		n.bind(roleForApp(a.ID), target)
	case "reconcile":
		// In-flight deliveries are deliberately not auto-moved: the old device
		// may have durably saved the file but not yet returned its ACK.
		j, ok := n.Jobs[v.Get("id")]
		if !ok || j.State != "review" || j.Target != n.target(j.Role) || j.Receipt == "" {
			http.Error(w, "请先重新绑定原设备", 409)
			return
		}
		j.State = "downloading"
		n.Jobs[j.ID] = j
	case "redispatch":
		j, ok := n.Jobs[v.Get("id")]
		if !ok || j.State != "review" || n.target(j.Role) == "" || v.Get("checked") != "not-saved" {
			http.Error(w, "需核对旧设备是否已保存", 409)
			return
		}
		j.Target = n.target(j.Role)
		j.State = "waiting"
		j.Attempt++
		j.Receipt = ""
		n.Jobs[j.ID] = j
	default:
		http.Error(w, "unknown action", 400)
		return
	}
	n.Revision++
	if s.commitDispatch(n) != nil {
		http.Error(w, "保存失败", 500)
		return
	}
	s.audit("INFO", "应用接入变更 "+action+" "+strconv.FormatUint(n.Revision, 10))
	jsonOut(w, 200, map[string]any{"revision": n.Revision, "credential": secret})
}

func (s *server) cleanupDelivered(now time.Time) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.durabilityRisk {
		return
	}
	n := s.nextDispatch()
	changed := false
	for id, j := range n.Jobs {
		if j.State != "delivered" || j.Delivered == nil {
			continue
		}
		if j.Role == backupRole {
			if now.Sub(*j.Delivered) > time.Minute {
				_ = os.Remove(s.jobPath(id))
			}
			continue
		}
		if appForRole(j.Role) == "" || j.PayloadRemoved || j.RetainUntil == nil || now.Before(*j.RetainUntil) {
			continue
		}
		if e := os.Remove(s.jobPath(id)); e == nil || os.IsNotExist(e) {
			if !j.PayloadRemoved {
				j.PayloadRemoved = true
				n.Jobs[id] = j
				changed = true
			}
		}
	}
	if changed {
		if s.commitDispatch(n) != nil {
			s.audit("WARN", "已到期应用文件清理状态保存失败")
		}
	}
}
