package main

import (
	_ "embed"
	"fmt"
	"html/template"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

// ---- tiny failure limiter (per client address) -----------------------------------------

type limiter struct {
	mu    sync.Mutex
	fails map[string][]time.Time
}

func (l *limiter) prune(key string, window time.Duration) []time.Time {
	if l.fails == nil {
		l.fails = map[string][]time.Time{}
	}
	cut := time.Now().Add(-window)
	var keep []time.Time
	for _, t := range l.fails[key] {
		if t.After(cut) {
			keep = append(keep, t)
		}
	}
	if len(keep) == 0 {
		delete(l.fails, key)
	} else {
		l.fails[key] = keep
	}
	return keep
}

func (l *limiter) blocked(key string, max int, window time.Duration) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	return len(l.prune(key, window)) >= max
}

func (l *limiter) fail(key string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	l.prune(key, time.Hour)
	l.fails[key] = append(l.fails[key], time.Now())
}

func (l *limiter) reset(key string) {
	l.mu.Lock()
	defer l.mu.Unlock()
	delete(l.fails, key)
}

// Atomically reserve a request attempt, including concurrent callers.
func (l *limiter) take(key string, max int, window time.Duration) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	if len(l.prune(key, window)) >= max {
		return false
	}
	l.fails[key] = append(l.fails[key], time.Now())
	// Bound the in-memory address table.
	if len(l.fails) > 4096 {
		for k := range l.fails {
			if k != key {
				l.prune(k, time.Hour)
			}
		}
	}
	if len(l.fails) > 8192 {
		delete(l.fails, key)
		return false
	}
	return true
}

// Forwarded client addresses are disabled by default. Choose exactly one
// header only if the dedicated trusted ingress unconditionally overwrites it.
func forwardedClientIP(r *http.Request) (string, bool) {
	if !trustedProxy(r) {
		return "", false
	}
	header := strings.ToLower(strings.TrimSpace(os.Getenv("HOMEDROP_CLIENT_IP_HEADER")))
	if header != "x-forwarded-for" && header != "cf-connecting-ip" {
		return "", false
	}
	values := r.Header.Values(header)
	if len(values) != 1 {
		return "", false
	}
	ip := net.ParseIP(strings.TrimSpace(values[0]))
	if ip == nil {
		return "", false
	}
	return ip.String(), true
}

func clientIP(r *http.Request) string {
	if ip, ok := forwardedClientIP(r); ok {
		return ip
	}
	host, _, err := net.SplitHostPort(r.RemoteAddr)
	if err != nil {
		return r.RemoteAddr
	}
	return host
}

func humanBytes(n int64) string {
	const unit = 1024
	if n < unit {
		return fmt.Sprintf("%d B", n)
	}
	div, exp := int64(unit), 0
	for m := n / unit; m >= unit; m /= unit {
		div *= unit
		exp++
	}
	return fmt.Sprintf("%.1f %cB", float64(n)/float64(div), "KMGTPE"[exp])
}

// ---- public front page: pick up a file with a code ---------------------------------------

const pageCSS = `body{font-family:-apple-system,"Segoe UI","PingFang SC","Microsoft YaHei",sans-serif;background:#f3f5f9;color:#101828;margin:0;padding:24px}
main{max-width:560px;margin:8vh auto;background:#fff;border-radius:16px;padding:28px 28px 24px;box-shadow:0 6px 24px rgba(16,24,40,.08)}
h1{font-size:22px;margin:0 0 6px}p{line-height:1.6;color:#475467}.muted{color:#667085;font-size:13px}
input[type=text],input[type=password]{width:100%;box-sizing:border-box;font-size:20px;padding:12px 14px;border:1px solid #d0d5dd;border-radius:10px;letter-spacing:2px}
input[type=password]{letter-spacing:0;font-size:16px}
button,.btn{display:inline-block;background:#175cd3;color:#fff;border:0;border-radius:10px;padding:12px 22px;font-size:16px;font-weight:600;text-decoration:none;cursor:pointer}
button.danger{background:#d92d20}button.ghost{background:#eaecf0;color:#101828}
.file{background:#f9fafb;border:1px solid #eaecf0;border-radius:12px;padding:14px 16px;margin:16px 0;word-break:break-all}
.err{color:#b42318;background:#fef3f2;border-radius:10px;padding:10px 14px}`

var pageTpl = template.Must(template.New("page").Parse(`<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="robots" content="noindex"><link rel="icon" href="/logo-r4.svg" type="image/svg+xml"><title>{{.Title}} · HomeDrop</title><style>` + pageCSS + `</style></head>
<body><main>{{template "body" .}}</main></body></html>
{{define "body"}}{{end}}`))

//go:embed pickup.html
var pickupHTML string

//go:embed pickup.js
var pickupJS []byte

//go:embed logo-r4.svg
var logoR4 []byte
var pickupTpl = template.Must(template.New("pickup").Parse(pickupHTML))

type pageData struct {
	SecureTransport          bool
	Title, Nonce, ExpiresISO string
	Error                    string
	Name                     string
	Size                     string
	Sender                   string
	DownloadURL              string
	Expires                  string
	Downloaded               bool
	SHA                      string
}

func renderPage(w http.ResponseWriter, status int, data pageData) {
	data.Nonce = randomHex(16)
	w.Header().Set("Referrer-Policy", "no-referrer")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Content-Security-Policy", "default-src 'none'; img-src 'self'; script-src 'nonce-"+data.Nonce+"'; style-src 'unsafe-inline'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'")
	w.WriteHeader(status)
	_ = pickupTpl.Execute(w, data)
}

// pickupBlocked rate-limits guessing: a few failures per address, and a lower overall ceiling because
// the 4-digit code is short. Guessing only ever helps against files that are waiting for pickup right now.
func (s *server) pickupBlocked(ip string) bool {
	return s.limits.blocked("pickup:"+ip, 8, 10*time.Minute) || s.limits.blocked("pickup:*", 60, 10*time.Minute)
}

func (s *server) pickupFail(ip string) {
	s.limits.fail("pickup:" + ip)
	s.limits.fail("pickup:*")
}

func (s *server) pickupExpiryOf(t transfer) time.Time {
	if t.Kind == "universal-device" && t.Status == "completed" && t.EndedAt != nil {
		return t.EndedAt.Add(24 * time.Hour)
	}
	return s.expiryOf(t)
}
func (s *server) pickupAvailable(t transfer, now time.Time) bool {
	if !now.Before(t.PickupUntil) {
		return false
	}
	if t.Kind == "universal-device" && t.Status == "completed" && t.EndedAt != nil {
		return now.Before(t.EndedAt.Add(24 * time.Hour))
	}
	return t.Status == "pending" && !now.After(s.expiryOf(t))
}
func (s *server) registerWebRoutes(m *http.ServeMux) {
	asset := func(path, contentType string, data []byte) {
		m.HandleFunc("GET "+path, func(w http.ResponseWriter, r *http.Request) {
			w.Header().Set("Content-Type", contentType)
			w.Header().Set("X-Content-Type-Options", "nosniff")
			w.Header().Set("Cache-Control", "public, max-age=3600")
			_, _ = w.Write(data)
		})
	}
	asset("/logo-r4.svg", "image/svg+xml", logoR4)
	asset("/pickup-r2.js", "text/javascript; charset=utf-8", pickupJS)
	m.HandleFunc("GET /{$}", func(w http.ResponseWriter, r *http.Request) {
		renderPage(w, 200, pageData{Title: "网页取件"})
	})
	m.HandleFunc("GET /pickup", func(w http.ResponseWriter, r *http.Request) {
		code := normalizePickupCode(r.URL.Query().Get("code"))
		if len(code) != 4 {
			renderPage(w, 400, pageData{Title: "网页取件", Error: "请输入 4 位取件码"})
			return
		}
		http.Redirect(w, r, "/p/"+code, http.StatusSeeOther)
	})

	// Two ways in: the 4-digit code typed by hand (/p/1234) and the QR code's long secret (/q/<token>).
	register := func(prefix, param string, normalize func(string) string, find func(key string) (transfer, bool)) {
		lookup := func(w http.ResponseWriter, r *http.Request) (transfer, string, bool) {
			ip := clientIP(r)
			if s.pickupBlocked(ip) {
				renderPage(w, 429, pageData{Title: "网页取件", Error: "尝试次数过多，请 10 分钟后再试"})
				return transfer{}, "", false
			}
			key := normalize(r.PathValue(param))
			s.mu.RLock()
			t, ok := find(key)
			s.mu.RUnlock()
			if !ok || !s.pickupAvailable(t, time.Now()) {
				s.pickupFail(ip)
				renderPage(w, 404, pageData{Title: "网页取件", Error: "取件码无效，或文件已过期 / 已被取走"})
				return transfer{}, "", false
			}
			return t, key, true
		}
		show := func(w http.ResponseWriter, r *http.Request) {
			t, key, ok := lookup(w, r)
			if !ok {
				return
			}
			until := t.PickupUntil
			if e := s.pickupExpiryOf(t); e.Before(until) {
				until = e
			}
			renderPage(w, 200, pageData{
				Title: "取件", Name: t.Name, Size: humanBytes(t.Size), Sender: t.SenderName,
				DownloadURL: "/" + prefix + "/" + url.PathEscape(key) + "/download",
				ExpiresISO:  until.Format(time.RFC3339), Expires: until.Local().Format("2006-01-02 15:04 MST"), Downloaded: t.FirstDownloadAt != nil, SHA: t.SHA256,
			})
		}
		m.HandleFunc("GET /"+prefix+"/{"+param+"}", show)
		if prefix == "p" {
			// Keep typed codes out of location history. Reuse the legacy lookup and limiter.
			m.HandleFunc("POST /pickup", func(w http.ResponseWriter, r *http.Request) {
				r.Body = http.MaxBytesReader(w, r.Body, 256)
				if err := r.ParseForm(); err != nil || len(r.PostForm["code"]) != 1 || len(r.PostForm.Get("code")) != 4 || len(normalizePickupCode(r.PostForm.Get("code"))) != 4 {
					renderPage(w, 400, pageData{Error: "请输入 4 位取件码"})
					return
				}
				r.SetPathValue(param, r.PostForm.Get("code"))
				show(w, r)
			})
		}
		m.HandleFunc("GET /"+prefix+"/{"+param+"}/download", func(w http.ResponseWriter, r *http.Request) {
			ip := clientIP(r)
			if s.pickupBlocked(ip) {
				http.Error(w, "too many attempts", http.StatusTooManyRequests)
				return
			}
			key := normalize(r.PathValue(param))
			s.mu.Lock()
			t, ok := find(key)
			if !ok || !s.pickupAvailable(t, time.Now()) {
				s.mu.Unlock()
				s.pickupFail(ip)
				http.NotFound(w, r)
				return
			}
			s.mu.Unlock()
			f, err := os.Open(filepath.Join(s.dataDir, t.ID+".bin"))
			if err != nil {
				http.NotFound(w, r)
				return
			}
			defer f.Close()
			w.Header().Set("Content-Type", "application/octet-stream")
			w.Header().Set("Content-Disposition", "attachment; filename*=UTF-8''"+url.PathEscape(t.Name))
			w.Header().Set("X-HomeDrop-SHA256", t.SHA256)
			w.Header().Set("Cache-Control", "no-store")
			tracked := &pickupResponseWriter{ResponseWriter: w}
			http.ServeContent(tracked, r, t.Name, t.CreatedAt, f)
			// A single full-span range is verifiable. Never aggregate separate requests.
			full := tracked.status == http.StatusOK || (tracked.status == http.StatusPartialContent &&
				t.Size > 0 && tracked.Header().Get("Content-Range") == fmt.Sprintf("bytes 0-%d/%d", t.Size-1, t.Size))
			if r.Method == http.MethodGet && full && !tracked.failed && tracked.bytes == t.Size && r.Context().Err() == nil {
				s.mu.Lock()
				if current, exists := s.transfers[t.ID]; exists && current.VerifiedDownloadAt == nil && s.pickupAvailable(current, time.Now()) {
					now := time.Now().UTC()
					current.VerifiedDownloadAt = &now
					if current.FirstDownloadAt == nil {
						current.FirstDownloadAt = &now
					}
					if current.Kind != "universal-device" {
						if limit := now.Add(s.conf().PickupAfterDownload); limit.Before(s.expiryOf(current)) {
							current.ExpiresAt = limit
						}
					}
					old := s.transfers[t.ID]
					s.transfers[t.ID] = current
					if s.persistLocked() != nil {
						s.transfers[t.ID] = old
						s.audit("WARN", "网页取件状态保存失败")
					}
				}
				s.mu.Unlock()
			}
		})
	}
	register("p", "code", normalizePickupCode, s.findPickupLocked)
	register("q", "token", func(in string) string { return strings.ToLower(strings.TrimSpace(in)) }, s.findPickupTokenLocked)
}

// pickupResponseWriter counts successful response writes; it does not prove client-side disk persistence.
type pickupResponseWriter struct {
	http.ResponseWriter
	status int
	bytes  int64
	failed bool
}

func (w *pickupResponseWriter) WriteHeader(status int) {
	if w.status == 0 {
		w.status = status
		w.ResponseWriter.WriteHeader(status)
	}
}

func (w *pickupResponseWriter) Write(p []byte) (int, error) {
	if w.status == 0 {
		w.WriteHeader(http.StatusOK)
	}
	n, err := w.ResponseWriter.Write(p)
	w.bytes += int64(n)
	if err != nil || n != len(p) {
		w.failed = true
	}
	return n, err
}
