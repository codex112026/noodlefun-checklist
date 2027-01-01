package main

import (
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/hex"
	"html/template"
	"log"
	"maps"
	"mime"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"time"
)

const (
	adminCookie     = "hd_admin"
	adminSessionTTL = 30 * 24 * time.Hour
)

func (s *server) adminEnabled() bool {
	c := s.conf()
	return len(c.AdminPassword) >= minAdminPasswordLength
}

// sessionKey is a random secret kept in the data directory so admin sessions survive restarts.
func (s *server) sessionKey() []byte {
	s.keyOnce.Do(func() {
		path := filepath.Join(s.dataDir, "session.key")
		if b, err := os.ReadFile(path); err == nil && len(b) == 64 {
			if key, err := hex.DecodeString(string(b)); err == nil {
				s.adminKey = key
				return
			}
		}
		key := make([]byte, 32)
		if _, err := rand.Read(key); err != nil {
			panic(err)
		}
		s.adminKey = key
		_ = os.WriteFile(path, []byte(hex.EncodeToString(key)), 0600)
	})
	return s.adminKey
}

func (s *server) sign(msg string) string {
	h := hmac.New(sha256.New, s.sessionKey())
	h.Write([]byte(msg))
	return hex.EncodeToString(h.Sum(nil))
}

func (s *server) newSessionValue() string {
	exp := strconv.FormatInt(time.Now().Add(adminSessionTTL).Unix(), 10)
	nonce := make([]byte, 32)
	if _, err := rand.Read(nonce); err != nil {
		panic(err)
	}
	payload := exp + "." + hex.EncodeToString(nonce)
	return payload + "." + s.adminSessionSignature(payload)
}

func (s *server) adminSessionSignature(payload string) string {
	cfg := s.conf()
	return s.sign("admin-session-v2:" + payload + ":" + cfg.AdminUser + ":" + cfg.AdminPassword)
}

func (s *server) adminRevocationPath(session string) string {
	digest := sha256.Sum256([]byte(session))
	return filepath.Join(s.dataDir, "admin-revoked-"+hex.EncodeToString(digest[:]))
}

// Revocation markers are retained for a full session lifetime plus a safety
// day after their last write. This also covers legacy empty markers without
// storing the bearer credential. Never remove unknown or non-regular entries.
func (s *server) cleanupAdminRevocations(now time.Time) int {
	entries, err := os.ReadDir(s.dataDir)
	if err != nil {
		return 0
	}
	removed := 0
	for _, entry := range entries {
		digest, ok := strings.CutPrefix(entry.Name(), "admin-revoked-")
		if !ok || len(digest) != 64 {
			continue
		}
		if _, err := hex.DecodeString(digest); err != nil {
			continue
		}
		info, err := entry.Info()
		if err != nil || !info.Mode().IsRegular() || now.Sub(info.ModTime()) <= adminSessionTTL+24*time.Hour {
			continue
		}
		if os.Remove(filepath.Join(s.dataDir, entry.Name())) == nil {
			removed++
		}
	}
	return removed
}

// adminSession returns the session cookie value if it is genuine and unexpired.
func (s *server) adminSession(r *http.Request) (string, bool) {
	c, err := r.Cookie(adminCookie)
	if err != nil {
		return "", false
	}
	parts := strings.Split(c.Value, ".")
	if len(parts) != 3 {
		return "", false
	}
	exp, err := strconv.ParseInt(parts[0], 10, 64)
	if err != nil || time.Now().Unix() >= exp {
		return "", false
	}
	if subtle.ConstantTimeCompare([]byte(parts[2]), []byte(s.adminSessionSignature(parts[0]+"."+parts[1]))) != 1 {
		return "", false
	}
	if _, err := os.Stat(s.adminRevocationPath(c.Value)); !os.IsNotExist(err) {
		return "", false
	}
	return c.Value, true
}

func (s *server) csrfFor(session string) string { return s.sign("csrf:" + session)[:32] }

func secureRequest(r *http.Request) bool {
	return r.TLS != nil || trustedProxy(r) && strings.EqualFold(r.Header.Get("X-Forwarded-Proto"), "https")
}

func sameSecret(a, b string) bool {
	ha, hb := sha256.Sum256([]byte(a)), sha256.Sum256([]byte(b))
	return subtle.ConstantTimeCompare(ha[:], hb[:]) == 1
}

func adminHeaders(w http.ResponseWriter) {
	w.Header().Set("Referrer-Policy", "no-referrer")
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Content-Security-Policy", "default-src 'none'; img-src 'self'; style-src 'unsafe-inline'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'")
	w.Header().Set("X-Frame-Options", "DENY")
}

var adminLoginTpl = template.Must(template.New("admin-login").Parse(`<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta name="robots" content="noindex"><link rel="icon" href="/logo-r4.svg" type="image/svg+xml"><title>登录 · HomeDrop Server</title>
<style>
*{box-sizing:border-box}body{margin:0;min-height:100vh;display:grid;place-items:center;padding:24px;color:#edf5ff;background:radial-gradient(ellipse at 15% 0%,#193452 0,transparent 45%),#081321;font-family:Inter,-apple-system,"Segoe UI","Microsoft YaHei",sans-serif}main{width:100%;max-width:420px;padding:28px;background:linear-gradient(145deg,#14263b,#0f1d2e);border:1px solid #29415d;border-radius:16px}.brand{display:flex;align-items:center;gap:13px;margin-bottom:28px}h1{font-size:23px;margin:0}small,label{color:#9db0c8}label{display:block;margin:16px 0 6px}input,button{width:100%;border-radius:10px;padding:12px;font:inherit}input{background:#102238;border:1px solid #405a78;color:#edf5ff}button{margin-top:22px;border:1px solid #168fff;background:linear-gradient(120deg,#087ff2,#0758d5);color:white;font-weight:700;cursor:pointer}.err{color:#ff9ca5;background:#3a202d;padding:12px;border-radius:10px}
</style></head><body><main><div class="brand"><img width="42" height="42" alt="" src="/logo-r4.svg"><div><h1>HomeDrop Server</h1><small>管理后台 · 登录</small></div></div>
{{if .Error}}<p class="err" role="alert">{{.Error}}</p>{{end}}
{{if not .SecureTransport}}<p class="err">管理后台必须通过 HTTPS 访问。</p>{{end}}
<form method="post" action="/admin/login"><label for="user">账号</label><input id="user" name="user" autocomplete="username" required><label for="password">密码</label><input id="password" type="password" name="password" autocomplete="current-password" required><button type="submit">登录</button></form></main></body></html>`))

var adminDisabledTpl = template.Must(template.Must(pageTpl.Clone()).Parse(`{{define "body"}}
<h1>管理后台未启用</h1>
<p>请在服务器环境变量里设置 <code>HOMEDROP_ADMIN_PASSWORD</code>（至少 8 位），可选 <code>HOMEDROP_ADMIN_USER</code>（默认 admin），然后重启服务。</p>
{{end}}`))

type adminTransferRow struct {
	Source, Type                                                                                                                              string
	ID, ShortID, Name, Size, Kind, Sender, Recipient, Status, StatusZh, Created, Received, WebDownloaded, Expires, Code, Payload, RetainUntil string
	Deletable                                                                                                                                 bool
	Downloadable                                                                                                                              bool
}
type adminDeviceRow struct {
	Name, ShortID, PairedWith string
	LinkedBy                  string
	DuplicateName             bool
	Platform, RegisteredAt    string
	PendingApproval           bool
	Status, LastSeen          string
	Online                    bool
}
type adminData struct {
	Today                                string
	Nonce                                string
	SecureTransport                      bool
	Total, Page, Pages                   int
	CleanupCount                         int
	CleanupSize                          string
	Title, Version, CSRF, Flash          string
	Used, Limit                          string
	Percent, OnlineDevices               int
	DuplicateDevices                     int
	HasLimit                             bool
	Pending, Completed, Expired, Removed, AwaitingPickup, Collected int
	UpdTag, UpdSynced, UpdError          string
	UpdAndroid, UpdWindows               string
	GitHubOK                             bool
	Rows                                 []adminTransferRow
	Devices                              []adminDeviceRow
	TTLDays, RetentionDays               int
	Error                                string
}

var statusZh = map[string]string{"collected": "已取件", "awaitingPickup": "待取件", "pending": "待接收", "completed": "已送达", "expired": "已过期", "removed": "已移除", "orphaned": "接收设备已注销"}

func (s *server) buildAdminData(csrf, flash string) adminData {
	return s.dashboard(csrf, flash, nil)
}
func (s *server) dashboard(csrf, flash string, q url.Values) adminData {
	cfg := s.conf()
	d := adminData{Today: time.Now().Format(time.DateOnly), Title: "管理后台", Version: version, CSRF: csrf, Flash: flash, TTLDays: int(cfg.PendingTTL / (24 * time.Hour)), RetentionDays: int(cfg.RecordRetention / (24 * time.Hour))}
	idx := s.loadUpdates()
	d.GitHubOK = cfg.GitHubToken != ""
	d.UpdTag, d.UpdError = idx.Tag, idx.LastError
	if !idx.SyncedAt.IsZero() {
		d.UpdSynced = idx.SyncedAt.Local().Format("2006-01-02 15:04")
	}
	d.UpdAndroid, d.UpdWindows = "无", "无"
	if idx.Android != nil {
		d.UpdAndroid = idx.Android.VersionName + " · " + idx.Android.Source + " · " + idx.Android.Imported.Local().Format(time.DateTime)
	}
	if idx.Windows != nil {
		d.UpdWindows = idx.Windows.Version + " · " + idx.Windows.Source + " · " + idx.Windows.Imported.Local().Format(time.DateTime)
	}
	s.mu.RLock()
	used := s.usedBytesLocked()
	d.Used = humanBytes(used)
	if cfg.MaxStorage > 0 {
		d.HasLimit = true
		d.Limit = humanBytes(cfg.MaxStorage)
		d.Percent = int(used * 100 / cfg.MaxStorage)
		if d.Percent > 100 {
			d.Percent = 100
		}
	}
	list := make([]transfer, 0, len(s.transfers))
	for _, t := range s.transfers {
		list = append(list, t)
	}
	jobState := map[string]string{}
	jobSnapshot := map[string]delivery{}
	for _, j := range s.dispatch.Jobs {
		app, ok := s.dispatch.recordApp(appForRole(j.Role))
		if !ok {
			continue
		}
		t := transfer{fileMeta: fileMeta{ID: j.ID, Name: j.Name, CreatedAt: j.Created, Size: j.Size}, SenderName: app.Name, RecipientName: j.Target, Kind: j.Role, Status: "pending", ReceivedAt: j.Delivered}
		if j.State == "delivered" {
			t.Status = "completed"
		}
		jobState[j.ID] = j.State
		jobSnapshot[j.ID] = j
		list = append(list, t)
	}
	reverse := map[string][]string{}
	names := map[string]int{}
	for src, n := range s.tokens {
		names[strings.ToLower(strings.TrimSpace(n))]++
		for dst, on := range s.links[src] {
			if on {
				reverse[dst] = append(reverse[dst], n+" · "+s.stableDeviceIDLocked(src))
			}
		}
	}
	for token, name := range s.tokens {
		device := s.devices[token]
		mode, last := s.presenceLocked(token)
		online := mode == "online"
		row := adminDeviceRow{
			Name: name, ShortID: s.stableDeviceIDLocked(token), Online: online && !device.PendingApproval, PendingApproval: device.PendingApproval,
			Status: "离线", LastSeen: "从未上线", Platform: device.Platform, RegisteredAt: "未知",
		}
		if row.Platform == "" {
			row.Platform = "未知"
		}
		if !device.CreatedAt.IsZero() {
			row.RegisteredAt = device.CreatedAt.Local().Format("2006-01-02 15:04:05")
		}
		if device.PendingApproval {
			row.Status = "待审批"
		} else if mode == "standby" {
			row.Status = "省电待机"
		} else if online {
			row.Status = "在线"
			d.OnlineDevices++
		}
		if !last.IsZero() {
			row.LastSeen = last.Local().Format("2006-01-02 15:04:05")
		}
		var targets []string
		for target, linked := range s.links[token] {
			if name, exists := s.tokens[target]; linked && exists {
				targets = append(targets, name+" · "+s.stableDeviceIDLocked(target))
			}
		}
		sort.Strings(targets)
		row.PairedWith = strings.Join(targets, "、")
		incoming := reverse[token]
		sort.Strings(incoming)
		row.PairedWith = strconv.Itoa(len(targets)) + " · " + row.PairedWith
		row.LinkedBy = strconv.Itoa(len(incoming)) + " · " + strings.Join(incoming, "、")
		row.DuplicateName = names[strings.ToLower(strings.TrimSpace(name))] > 1
		if row.DuplicateName {
			d.DuplicateDevices++
		}
		d.Devices = append(d.Devices, row)
	}

	s.mu.RUnlock()
	d.Nonce = randomHex(16)
	filtered := list[:0]
	now := time.Now()
	// Project into the dashboard snapshot only. Never change device ACK or retention.
	for _, t := range list {
		if t.Kind == "web" && (t.Status == "pending" || t.Status == "completed") {
			switch {
			case !s.pickupAvailable(t, now):
				t.Status = "expired"
			case t.VerifiedDownloadAt != nil:
				t.Status = "collected"
			default:
				t.Status = "awaitingPickup"
			}
		}
		switch t.Status {
		case "awaitingPickup":
			d.AwaitingPickup++
		case "collected":
			d.Collected++
		case "pending":
			d.Pending++
		case "completed":
			d.Completed++
		case "expired":
			d.Expired++
		case "removed":
			d.Removed++
		}

		if matchesQuery(t, q) {
			filtered = append(filtered, t)
		}
	}
	list = filtered
	sort.Slice(list, func(i, j int) bool {
		if list[i].CreatedAt.Equal(list[j].CreatedAt) {
			return list[i].ID > list[j].ID
		}
		return list[i].CreatedAt.After(list[j].CreatedAt)
	})
	d.Total = len(list)
	d.Pages = max(1, (d.Total+19)/20)
	page, _ := strconv.Atoi(q.Get("page"))
	d.Page = min(d.Pages, max(1, page))
	if q == nil {
		list = list[:min(3, len(list))]
	} else {
		list = list[(d.Page-1)*20 : min(d.Page*20, len(list))]
	}
	for _, t := range list {
		kind := "设备"
		if t.Kind == "web" {
			kind = "网页取件"
		}
		recipient := t.RecipientName
		if t.Kind == "web" {
			recipient = "网页"
		}
		expires := "—"
		if t.Status == "pending" {
			if t.Kind == "universal-device" {
				expires = "等待设备接收"
			} else {
				expires = s.expiryOf(t).Local().Format("2006-01-02 15:04")
			}
		}
		payload, retainUntil := "", "—"
		displayStatus := statusZh[t.Status]
		downloadable := t.Status == "collected" || t.Status == "awaitingPickup"
		if downloadable {
			until := s.expiryOf(t)
			if t.PickupUntil.Before(until) { until = t.PickupUntil }
			expires = until.Local().Format("2006-01-02 15:04")
		}
		if t.Kind == "universal-device" && t.VerifiedDownloadAt != nil {
			displayStatus += " · 网页已取件"
		}
		if t.Status == "orphaned" {
			expires = "保护留存，待管理员处理"
			downloadable = true
		}
		if t.Status == "pending" {
			payload = ""
			downloadable = true
		}
		if t.Status == "pending" && s.transferExpired(t, time.Now()) {
			downloadable = false
			expires = "已到期，等待清理"
		}
		if t.Kind == "universal-device" && t.Status == "completed" && t.EndedAt != nil {
			until := t.EndedAt.Add(24 * time.Hour)
			if time.Now().Before(until) {
				payload = ""
				retainUntil = until.Local().Format("01-02 15:04")
				downloadable = true
			} else {
				retainUntil = "留存期结束"
			}
		}
		if downloadable {
			info, err := os.Stat(filepath.Join(s.dataDir, t.ID+".bin"))
			if err != nil || !info.Mode().IsRegular() {
				downloadable = false
				if t.Status == "pending" {
					payload = ""
				}
			}
		}
		received := "—"
		if t.ReceivedAt != nil {
			received = t.ReceivedAt.Local().Format("2006-01-02 15:04:05")
		}
		webDownloaded := "—"
		if t.VerifiedDownloadAt != nil {
			webDownloaded = t.VerifiedDownloadAt.Local().Format("2006-01-02 15:04:05")
		} else if t.FirstDownloadAt != nil {
			webDownloaded = t.FirstDownloadAt.Local().Format("2006-01-02 15:04:05") + "（旧记录，未验证）"
		}
		if appForRole(t.Kind) == "" {
			if st, e := os.Lstat(filepath.Join(s.dataDir, t.ID+".bin")); e == nil && st.Mode().IsRegular() {
				payload = "有文件"
			} else {
				payload = "无文件"
				downloadable = false
			}
		}
		if appForRole(t.Kind) != "" {
			kind = "应用文件"
			downloadable = false
			expires = "最终确认前保护"
			if detail := map[string]string{"retry": "失败待重试", "review": "暂停待核对", "downloading": "下载中"}[jobState[t.ID]]; detail != "" {
				displayStatus += " · " + detail
			}
			if t.Status == "completed" {
				if j := jobSnapshot[t.ID]; j.RetainUntil != nil {
					expires = j.RetainUntil.Local().Format("2006-01-02 15:04")
				} else {
					expires = "永久保留"
				}
			}
			if _, e := os.Stat(s.jobPath(t.ID)); e == nil {
				payload = "有文件"
			} else {
				payload = "无文件"
			}
		}
		d.Rows = append(d.Rows, adminTransferRow{
			ID: t.ID, ShortID: t.ID[:min(8, len(t.ID))], Name: t.Name, Size: humanBytes(t.Size), Kind: kind, Sender: t.SenderName, Recipient: recipient,
			Status: t.Status, StatusZh: displayStatus, Created: t.CreatedAt.Local().Format("2006-01-02 15:04:05"), Received: received, WebDownloaded: webDownloaded,
			Expires: expires, Source: sourceOf(t), Type: fileType(t.Name), Payload: payload, RetainUntil: retainUntil, Deletable: appForRole(t.Kind) == "", Downloadable: downloadable,
		})
	}
	sort.Slice(d.Devices, func(i, j int) bool {
		a, b := d.Devices[i], d.Devices[j]
		if a.DuplicateName != b.DuplicateName {
			return a.DuplicateName
		}
		if a.Name != b.Name {
			return a.Name < b.Name
		}
		return a.ShortID < b.ShortID
	})
	return d
}

func (s *server) registerAdminRoutes(m *http.ServeMux) {
	guard := func(h func(w http.ResponseWriter, r *http.Request, session string)) http.HandlerFunc {
		return func(w http.ResponseWriter, r *http.Request) {
			if !s.adminEnabled() {
				adminHeaders(w)
				w.WriteHeader(http.StatusServiceUnavailable)
				_ = adminDisabledTpl.Execute(w, pageData{Title: "管理后台"})
				return
			}
			session, ok := s.adminSession(r)
			if !ok {
				if r.URL.Path == "/admin/devices/recover" {
					s.audit("WARN", "身份恢复失败: admin_session")
				}
				http.Redirect(w, r, "/admin", http.StatusSeeOther)
				return
			}
			if r.Method == http.MethodPost {
				token := r.Header.Get("X-CSRF-Token")
				if token == "" || strings.HasPrefix(r.Header.Get("Content-Type"), "application/x-www-form-urlencoded") {
					r.Body = http.MaxBytesReader(w, r.Body, 65536)
					_ = r.ParseForm()
					if token == "" {
						token = r.PostForm.Get("csrf")
					}
				}
				if subtle.ConstantTimeCompare([]byte(token), []byte(s.csrfFor(session))) != 1 {
					if r.URL.Path == "/admin/devices/recover" {
						s.audit("WARN", "身份恢复失败: csrf")
					}
					http.Error(w, "invalid CSRF token", http.StatusForbidden)
					return
				}
			}
			if r.Method == "POST" {
				s.audit("INFO", "管理员请求 "+strings.Split(strings.TrimPrefix(r.URL.Path, "/admin/"), "/")[0])
			}
			h(w, r, session)
		}
	}
	m.HandleFunc("GET /admin/storage", guard(s.adminStorage))
	m.HandleFunc("GET /admin/backup", guard(s.adminBackup))
	m.HandleFunc("POST /admin/backup", guard(s.adminBackup))
	m.HandleFunc("POST /admin/backup/preview", guard(s.previewBackup))
	m.HandleFunc("GET /admin/integration", guard(s.integration))
	m.HandleFunc("POST /admin/integration", guard(s.integration))
	m.HandleFunc("GET /admin/console.js", guard(func(w http.ResponseWriter, r *http.Request, _ string) {
		w.Header().Set("Content-Type", "text/javascript; charset=utf-8")
		w.Header().Set("Cache-Control", "no-store")
		w.Write(consoleJS)
	}))
	m.HandleFunc("GET /admin/files", guard(func(w http.ResponseWriter, r *http.Request, _ string) {
		q := r.URL.Query()
		if !validDates(q) {
			http.Error(w, "日期范围无效", 400)
			return
		}
		d := s.dashboard("", "", q)
		w.Header().Set("Cache-Control", "no-store")
		jsonOut(w, 200, map[string]any{"rows": d.Rows, "total": d.Total, "page": d.Page, "pages": d.Pages})
	}))
	back := func(w http.ResponseWriter, r *http.Request, msg string) {
		section := map[string]string{"deleted": "files", "payloads-cleaned": "files", "revoked": "devices", "revoke-failed": "devices", "approved": "devices", "rejected": "devices", "approval-failed": "devices", "renamed": "devices", "rename-conflict": "devices", "rename-failed": "devices", "cleaned": "maintenance", "syncing": "updates"}[msg]
		location := "/admin?m=" + url.QueryEscape(msg)
		if section != "" {
			location += "#" + section
		}
		http.Redirect(w, r, location, http.StatusSeeOther)
	}

	m.HandleFunc("GET /admin", func(w http.ResponseWriter, r *http.Request) {
		adminHeaders(w)
		if !s.adminEnabled() {
			w.WriteHeader(http.StatusServiceUnavailable)
			_ = adminDisabledTpl.Execute(w, pageData{Title: "管理后台"})
			return
		}
		session, ok := s.adminSession(r)
		if !ok {
			_ = adminLoginTpl.Execute(w, pageData{SecureTransport: secureRequest(r), Title: "管理后台"})
			return
		}
		flash := ""
		switch r.URL.Query().Get("m") {
		case "payloads-cleaned":
			flash = "已清理符合条件的文件内容，传输历史保留"
		case "deleted":
			flash = "已删除"
		case "cleaned":
			flash = "已执行清理"
		case "revoked":
			flash = "设备已删除，原凭证已失效。再次使用请重新注册。"
		case "revoke-failed":
			flash = "注销失败，请检查二次确认、设备标识和存储状态"
		case "approved":
			flash = "设备申请已批准"
		case "rejected":
			flash = "设备申请已拒绝"
		case "approval-failed":
			flash = "审批失败，未保存修改"
		case "renamed":
			flash = "设备名称已更新"
		case "rename-conflict":
			flash = "设备名称已存在，请使用其他名称"
		case "rename-failed":
			flash = "设备重命名失败，未保存修改"
		case "syncing":
			flash = "已开始同步更新，稍后刷新本页查看结果"
		}
		d := s.buildAdminData(s.csrfFor(session), flash)
		d.SecureTransport = secureRequest(r)
		w.Header().Set("Content-Security-Policy", w.Header().Get("Content-Security-Policy")+"; script-src 'self' 'nonce-"+d.Nonce+"'; connect-src 'self'")
		if err := adminTpl.Execute(w, d); err != nil {
			log.Print("admin template failed")
		}
	})

	m.HandleFunc("POST /admin/login", func(w http.ResponseWriter, r *http.Request) {
		adminHeaders(w)
		if !s.adminEnabled() {
			w.WriteHeader(http.StatusServiceUnavailable)
			_ = adminDisabledTpl.Execute(w, pageData{Title: "管理后台"})
			return
		}
		ip := clientIP(r)
		if !s.limits.take("admin:"+ip, 5, 15*time.Minute) {
			w.WriteHeader(http.StatusTooManyRequests)
			_ = adminLoginTpl.Execute(w, pageData{SecureTransport: secureRequest(r), Title: "管理后台", Error: "登录失败次数过多，请 15 分钟后再试"})
			return
		}
		r.Body = http.MaxBytesReader(w, r.Body, 8192)
		if r.ParseForm() != nil {
			http.Error(w, "invalid login", 400)
			return
		}
		cfg := s.conf()
		userOK := sameSecret(strings.TrimSpace(r.PostForm.Get("user")), cfg.AdminUser)
		passOK := sameSecret(r.PostForm.Get("password"), cfg.AdminPassword)
		if !(userOK && passOK) {
			time.Sleep(400 * time.Millisecond)
			w.WriteHeader(http.StatusUnauthorized)
			_ = adminLoginTpl.Execute(w, pageData{SecureTransport: secureRequest(r), Title: "管理后台", Error: "账号或密码错误"})
			return
		}
		s.limits.reset("admin:" + ip)
		// A successful login replaces this browser's previous session. Do not
		// issue a replacement if the previous credential cannot be revoked.
		if previous, ok := s.adminSession(r); ok {
			if err := os.WriteFile(s.adminRevocationPath(previous), nil, 0600); err != nil {
				http.Error(w, "could not revoke previous session", http.StatusInternalServerError)
				return
			}
		}
		http.SetCookie(w, &http.Cookie{Name: adminCookie, Value: s.newSessionValue(), Path: "/admin", HttpOnly: true, SameSite: http.SameSiteStrictMode, Secure: secureRequest(r), MaxAge: int(adminSessionTTL.Seconds())})
		http.Redirect(w, r, "/admin", http.StatusSeeOther)
	})

	m.HandleFunc("POST /admin/devices/recover", guard(func(w http.ResponseWriter, r *http.Request, session string) {
		adminHeaders(w)
		fail := func(code int, stage, message string) {
			s.audit("WARN", "身份恢复失败: "+stage)
			http.Error(w, message, code)
		}
		if !secureRequest(r) {
			fail(403, "transport", "身份恢复仅允许 HTTPS；如通过反向代理访问，请检查可信代理配置。")
			return
		}
		if r.PostForm.Get("confirm") != "yes" {
			fail(400, "confirmation", "请先确认恢复操作。")
			return
		}
		key := "recover:" + clientIP(r)
		if s.limits.blocked(key, 5, 15*time.Minute) {
			fail(429, "rate_limit", "尝试次数过多，请稍后再试。")
			return
		}
		if !sameSecret(r.PostForm.Get("password"), s.conf().AdminPassword) {
			s.limits.fail(key)
			fail(403, "password", "管理员密码不正确。")
			return
		}
		s.limits.reset(key)
		if !s.requestGate.TryLock() {
			w.Header().Set("Retry-After", "5")
			fail(503, "busy", "存在正在进行的传输或维护操作，请等待结束后重试。")
			return
		}
		defer s.requestGate.Unlock()
		if current, ok := s.adminSession(r); !ok || current != session {
			fail(403, "admin_session", "管理员登录已失效，请重新登录。")
			return
		}
		// Legacy admin callers without an operation ID continue to work. New UI forms
		// carry an ID, scoped to this session, to prevent accidental double rotation.
		operation := r.PostForm.Get("operation")
		var replayKey string
		if operation != "" {
			if len(operation) != 32 || !validID(operation) {
				fail(400, "operation", "无效恢复请求。")
				return
			}
			replayKey = s.sign("recover:" + session + ":" + operation)
			if s.recoveryAttempts == nil {
				s.recoveryAttempts = make(map[string]time.Time)
			}
			for k, at := range s.recoveryAttempts {
				if time.Since(at) > 30*time.Minute {
					delete(s.recoveryAttempts, k)
				}
			}
			if _, seen := s.recoveryAttempts[replayKey]; seen {
				fail(409, "repeat", "此恢复请求已处理。请使用之前显示的新凭证；如已丢失，请重新打开设备管理并确认恢复。")
				return
			}
			if len(s.recoveryAttempts) >= 4096 {
				fail(503, "operation_limit", "恢复请求过多，请稍后再试。")
				return
			}
		}
		credential, err := s.recoverOfflineDevice(r.PostForm.Get("device"))
		if err != nil {
			switch err {
			case errIdentityUnavailable, errIdentityNotFound, errIdentityAmbiguous:
				fail(409, "identity", "恢复失败：设备不存在、待审批或身份不唯一。")
			case errIdentityUpload:
				fail(409, "upload", "该设备还有未完成上传，请等待上传结束。")
			default:
				fail(500, "persistence", "无法保存恢复后的设备身份，请检查服务端存储与日志。")
			}
			return
		}
		if replayKey != "" {
			s.recoveryAttempts[replayKey] = time.Now()
		}
		s.audit("INFO", "在线身份恢复成功")
		nonce := randomHex(16)
		w.Header().Set("Content-Security-Policy", w.Header().Get("Content-Security-Policy")+"; script-src 'nonce-"+nonce+"'")
		w.Header().Set("Referrer-Policy", "no-referrer")
		_ = recoveryResultTpl.Execute(w, struct{ Credential, Nonce, ID string }{credential, nonce, r.PostForm.Get("device")})
	}))

	m.HandleFunc("POST /admin/logout", guard(func(w http.ResponseWriter, r *http.Request, session string) {
		if err := os.WriteFile(s.adminRevocationPath(session), []byte{}, 0600); err != nil {
			http.Error(w, "could not revoke session", http.StatusInternalServerError)
			return
		}
		http.SetCookie(w, &http.Cookie{Name: adminCookie, Value: "", Path: "/admin", HttpOnly: true, SameSite: http.SameSiteStrictMode, Secure: secureRequest(r), MaxAge: -1})
		http.Redirect(w, r, "/admin", http.StatusSeeOther)
	}))

	m.HandleFunc("POST /admin/updates/import/{platform}", guard(s.updateImport))
	m.HandleFunc("POST /admin/updates/sync", guard(func(w http.ResponseWriter, r *http.Request, session string) {
		go func() {
			if err := s.syncUpdates(); err != nil {
				log.Printf("updates: manual sync failed: %v", err)
			}
		}()
		back(w, r, "syncing")
	}))

	m.HandleFunc("GET /admin/maintenance", guard(s.maintenance))
	m.HandleFunc("GET /admin/logs", guard(s.auditLog))
	m.HandleFunc("GET /admin/config", guard(s.maintenance))
	m.HandleFunc("POST /admin/cleanup", guard(s.adminCleanup))
	m.HandleFunc("POST /admin/transfers/cleanup", guard(s.adminCleanup))
	m.HandleFunc("GET /admin/transfers/{id}/download", guard(func(w http.ResponseWriter, r *http.Request, session string) {
		id := r.PathValue("id")
		if !validID(id) {
			http.NotFound(w, r)
			return
		}

		// Open the payload while holding the read lock so cleanup cannot remove it
		// between the retention check and opening the file.
		s.mu.RLock()
		t, ok := s.transfers[id]
		allowed := ok && (t.Status == "orphaned" || (t.Status == "pending" && (t.CreatedAt.IsZero() || !s.transferExpired(t, time.Now()))))
		if ok && t.Status == "completed" && t.Kind == "universal-device" && t.EndedAt != nil {
			allowed = time.Now().Before(t.EndedAt.Add(24 * time.Hour))
		}
		if !allowed {
			s.mu.RUnlock()
			http.NotFound(w, r)
			return
		}
		f, err := os.Open(filepath.Join(s.dataDir, id+".bin"))
		if err != nil {
			s.mu.RUnlock()
			http.NotFound(w, r)
			return
		}
		info, err := f.Stat()
		s.mu.RUnlock()
		if err != nil || !info.Mode().IsRegular() {
			_ = f.Close()
			http.NotFound(w, r)
			return
		}

		name := safeFileName(t.Name)
		w.Header().Set("Content-Disposition", mime.FormatMediaType("attachment", map[string]string{"filename": name}))
		w.Header().Set("Content-Type", "application/octet-stream")
		w.Header().Set("X-Content-Type-Options", "nosniff")
		w.Header().Set("Cache-Control", "no-store")
		s.audit("INFO", "管理员下载普通文件")
		http.ServeContent(w, r, name, info.ModTime(), f)
		_ = f.Close()
	}))

	m.HandleFunc("POST /admin/transfers/{id}/delete", guard(func(w http.ResponseWriter, r *http.Request, session string) {
		id := r.PathValue("id")
		if !validID(id) {
			http.NotFound(w, r)
			return
		}
		if r.PostForm.Get("confirm") != "yes" {
			http.Error(w, "confirmation required", 400)
			return
		}
		s.mu.Lock()
		defer s.mu.Unlock()
		t, ok := s.transfers[id]
		if !ok {
			http.NotFound(w, r)
			return
		}
		if r.PostForm.Get("mode") == "record" {
			if t.Status != "removed" {
				http.Error(w, "remove payload first", 409)
				return
			}
			if _, err := os.Stat(filepath.Join(s.dataDir, id+".bin")); !os.IsNotExist(err) {
				http.Error(w, "payload still present", 409)
				return
			}
			delete(s.transfers, id)
		} else {
			cur := t
			now := time.Now().UTC()
			cur.Status = "removed"
			cur.EndedAt = &now
			cur.PickupToken = ""
			cur.PickupCode = ""
			s.transfers[id] = cur
		}
		if s.persistLocked() != nil {
			s.transfers[id] = t
			http.Error(w, "保存失败，未删除内容", 500)
			return
		}
		if s.durabilityRisk {
			http.Error(w, "状态待核对，未清除内容", 500)
			return
		}
		if e := os.Remove(filepath.Join(s.dataDir, id+".bin")); e != nil && !os.IsNotExist(e) {
			s.audit("WARN", "文件删除待重试")
			http.Error(w, "状态已提交，内容待清理重试", 500)
			return
		}
		back(w, r, "deleted")
	}))
	m.HandleFunc("POST /admin/devices/approval", guard(func(w http.ResponseWriter, r *http.Request, session string) {
		short, decision := r.PostForm.Get("device"), r.PostForm.Get("decision")
		if decision != "approve" && decision != "reject" {
			back(w, r, "approval-failed")
			return
		}
		s.mu.Lock()
		target, matches := "", 0
		for token := range s.tokens {
			if s.stableDeviceIDLocked(token) == short {
				target = token
				matches++
			}
		}
		old, exists := s.devices[target]
		if matches != 1 || !exists || !old.PendingApproval {
			s.mu.Unlock()
			back(w, r, "approval-failed")
			return
		}
		name := s.tokens[target]
		if decision == "approve" {
			for token, other := range s.tokens {
				if token != target && !s.devices[token].PendingApproval && strings.EqualFold(strings.TrimSpace(other), strings.TrimSpace(name)) {
					s.mu.Unlock()
					back(w, r, "approval-failed")
					return
				}
			}
			d := old
			d.PendingApproval = false
			d.LastSeen = time.Time{}
			s.devices[target] = d
		} else {
			delete(s.tokens, target)
			delete(s.devices, target)
		}
		if err := s.persistLocked(); err != nil {
			s.tokens[target] = name
			s.devices[target] = old
			s.mu.Unlock()
			back(w, r, "approval-failed")
			return
		}
		s.mu.Unlock()
		if decision == "approve" {
			back(w, r, "approved")
		} else {
			back(w, r, "rejected")
		}
	}))
	m.HandleFunc("POST /admin/devices/rename", guard(func(w http.ResponseWriter, r *http.Request, session string) {
		http.Error(w, "请从客户端修改设备名称", http.StatusGone)
	}))
	m.HandleFunc("GET /admin/devices/presence", guard(func(w http.ResponseWriter, r *http.Request, session string) {
		s.mu.RLock()
		rows := make([]adminDeviceRow, 0, len(s.tokens))
		for t := range s.tokens {
			mode, last := s.presenceLocked(t)
			row := adminDeviceRow{ShortID: s.stableDeviceIDLocked(t), Status: map[string]string{"online": "在线", "offline": "离线", "standby": "省电待机"}[mode], Online: mode == "online", LastSeen: "从未上线"}
			if !last.IsZero() {
				row.LastSeen = last.Local().Format("2006-01-02 15:04:05")
			}
			if s.devices[t].PendingApproval {
				row.Status = "待审批"
				row.PendingApproval = true
			}
			rows = append(rows, row)
		}
		s.mu.RUnlock()
		w.Header().Set("Cache-Control", "no-store")
		jsonOut(w, 200, rows)
	}))
	m.HandleFunc("POST /admin/devices/revoke", guard(func(w http.ResponseWriter, r *http.Request, session string) {
		short := r.PostForm.Get("device")

		s.mu.Lock()
		var target string
		for token := range s.tokens {
			if s.stableDeviceIDLocked(token) == short {
				if target != "" {
					s.mu.Unlock()
					back(w, r, "revoke-failed")
					return
				}
				target = token
			}
		}
		if target == "" || r.PostForm.Get("confirm") != "yes" {
			s.mu.Unlock()
			back(w, r, "revoke-failed")
			return
		}
		previous := s.dispatch
		next := s.nextDispatch()
		for _, a := range next.apps() {
			if a.Target == short {
				next.bind(roleForApp(a.ID), "")
				next.Revision++
			}
		}
		if next.BackupTarget == short {
			next.bind(backupRole, "")
			next.Plan.Enabled = false
			next.Plan.Next = time.Time{}
			next.Plan.Retry = time.Time{}
			next.Revision++
		}
		s.dispatch = next
		if target != "" {
			tokens, devices, pairs, paired, links, transfers, uploads := s.tokens, s.devices, s.pairs, s.paired, s.links, s.transfers, s.uploads
			s.tokens = maps.Clone(tokens)
			s.devices = maps.Clone(devices)
			s.pairs = maps.Clone(pairs)
			s.paired = maps.Clone(paired)
			s.transfers = maps.Clone(transfers)
			s.uploads = maps.Clone(uploads)
			// Preserve all pending bytes and the other endpoint's history. A new
			// registration, even with the same name, can never inherit a retired route.
			retired := "retired-" + randomHex(16)
			for id, v := range s.transfers {
				if v.RecipientToken == target {
					v.RecipientToken = retired
					if v.Status == "pending" {
						v.Status = "orphaned"
					}
				}
				if v.SenderToken == target {
					v.SenderToken = retired
				}
				s.transfers[id] = v
			}
			for id, u := range s.uploads {
				if u.RecipientToken == target {
					u.RecipientToken = retired
				}
				if u.SenderToken == target {
					u.SenderToken = retired
				}
				s.uploads[id] = u
			}
			s.links = maps.Clone(links)
			for k, v := range links {
				s.links[k] = maps.Clone(v)
			}
			for k, v := range s.pairs {
				if v.OwnerToken == target {
					delete(s.pairs, k)
				}
			}
			other := s.paired[target]
			delete(s.tokens, target)
			delete(s.devices, target)
			delete(s.links, target)
			for sender, targets := range s.links {
				delete(targets, target)
				if len(targets) == 0 {
					delete(s.links, sender)
				}
			}
			delete(s.paired, target)
			if other != "" && s.paired[other] == target {
				delete(s.paired, other)
			}
			if err := s.persistLocked(); err != nil {
				s.tokens, s.devices, s.pairs, s.paired, s.links, s.transfers, s.uploads = tokens, devices, pairs, paired, links, transfers, uploads
				s.dispatch = previous
				s.mu.Unlock()
				back(w, r, "revoke-failed")
				return
			}
		}
		s.seenMu.Lock()
		delete(s.seen, target)
		s.seenMu.Unlock()
		s.mu.Unlock()
		back(w, r, "revoked")
	}))
}
