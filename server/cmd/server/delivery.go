package main

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"maps"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"
	"unicode"
)

const document = "checklist"
const backupRole = "backup"

type rules struct{ Date, Sep, Order, Folder string }
type delivery struct {
	ID, Role, Task, Name, Folder, Target, State, SHA256 string
	Size                                                int64
	Created                                             time.Time
	Delivered                                           *time.Time
	Attempt                                             int
	Receipt                                             string
	Category                                            string
	RetainUntil                                         *time.Time
	PayloadRemoved                                      bool
}
type dispatch struct {
	Plan                                  schedule
	Revision                              uint64
	KeyHash, DocumentTarget, BackupTarget string
	Fault                                 bool
	Rules                                 rules
	Jobs                                  map[string]delivery
	Applications                          map[string]application
}

func (s *server) serviceDir() string       { return filepath.Join(s.dataDir, "private") }
func (s *server) jobPath(id string) string { return filepath.Join(s.serviceDir(), id+".blob") }
func (s *server) nextDispatch() dispatch {
	n := s.dispatch
	n.Jobs = maps.Clone(n.Jobs)
	n.Applications = maps.Clone(n.Applications)
	n.initApplications()
	if n.Jobs == nil {
		n.Jobs = map[string]delivery{}
	}
	return n
}

// Called under mu. A revision only changes for configuration, not receipt traffic.
func (s *server) commitDispatch(n dispatch) error {
	old := s.dispatch
	s.dispatch = n
	if e := s.persistLocked(); e != nil {
		s.dispatch = old
		return e
	}
	return nil
}
func (d dispatch) target(role string) string {
	switch role {
	case backupRole:
		return d.BackupTarget
	}
	if a, ok := d.app(appForRole(role)); ok {
		return a.Target
	}
	return ""
}
func (s *server) entitled(t, role string) bool {
	id := s.dispatch.target(role)
	return id != "" && s.activeLocked(t) && s.resolveLocked(id) == t
}
func (d *dispatch) bind(role, to string) {
	if d.target(role) == to {
		return
	}
	if role == backupRole {
		d.BackupTarget = to
	} else if a, ok := d.app(appForRole(role)); ok {
		a.Target = to
		d.setApp(a)
	} else {
		return
	}
	for id, j := range d.Jobs {
		if j.Role != role || j.State == "delivered" {
			continue
		}
		if (j.State == "waiting" || j.State == "retry") && j.Receipt == "" {
			j.Target = to
		} else {
			j.State = "review"
		}
		d.Jobs[id] = j
	}
}
func digestString(s string) string { h := sha256.Sum256([]byte(s)); return hex.EncodeToString(h[:]) }
func (s *server) appAuth(t string) bool {
	_, ok := s.dispatch.authenticatedApp(document, t)
	return ok
}

var taskKey = regexp.MustCompile(`^[a-zA-Z0-9_-]{1,100}$`)

func safePart(s string) string {
	var b strings.Builder
	for _, c := range strings.TrimSpace(s) {
		if b.Len() >= 56 {
			break
		}
		if unicode.IsLetter(c) || unicode.IsDigit(c) || c == '-' || c == '_' {
			b.WriteRune(c)
		} else {
			b.WriteByte('_')
		}
	}
	v := strings.Trim(b.String(), "_-")
	if v == "" {
		return "unknown"
	}
	switch strings.ToUpper(v) {
	case "CON", "PRN", "AUX", "NUL", "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9", "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9":
		return "_" + v
	}
	return v
}
func (n dispatch) filename(supplier, kind, number, task string, date time.Time) (string, string) {
	sup := safePart(supplier)
	num := safePart(number)
	if num == "unknown" {
		num = digestString(task)[:10]
	}
	d := date.Format(time.DateOnly)
	if n.Rules.Date == "DD-MM-YYYY" {
		d = date.Format("02-01-2006")
	}
	a, b := d, sup
	if n.Rules.Order == "1" {
		a, b = b, a
	}
	sep := "_"
	if n.Rules.Sep == "-" {
		sep = "-"
	}
	folder := map[string]string{"year": date.Format("2006"), "month": date.Format("2006/01"), "supplier": sup, "type": kind}[n.Rules.Folder]
	base := strings.Join([]string{a, b, kind + "-" + num}, sep)
	name := base + ".pdf"
	taken := map[string]bool{}
	for _, j := range n.Jobs {
		taken[strings.ToLower(j.Folder+"/"+j.Name)] = true
	}
	for i := 2; taken[strings.ToLower(folder+"/"+name)]; i++ {
		name = fmt.Sprintf("%s_%02d.pdf", base, i)
	}
	return name, folder
}
func (s *server) registerDelivery(m *http.ServeMux) {
	tls := func(h http.HandlerFunc) http.HandlerFunc {
		return func(w http.ResponseWriter, r *http.Request) {
			w.Header().Set("Cache-Control", "no-store")
			if !secureRequest(r) {
				http.Error(w, "HTTPS required", 403)
				return
			}
			h(w, r)
		}
	}
	m.HandleFunc("GET /api/v1/apps/{app}/health", tls(s.appHealth))
	m.HandleFunc("PUT /api/v1/apps/{app}/files/{task}", tls(s.receiveApplicationFile))
	m.HandleFunc("GET /api/v1/apps/{app}/files/{task}", tls(s.appStatus))
	m.HandleFunc("PUT /api/v1/checklist/tasks/{task}", tls(s.receivePDF))
	m.HandleFunc("GET /api/v1/checklist/tasks/{task}", tls(func(w http.ResponseWriter, r *http.Request) {
		s.mu.RLock()
		defer s.mu.RUnlock()
		if !s.appAuth(bearerToken(r)) {
			http.Error(w, "unauthorized", 401)
			return
		}
		for _, j := range s.dispatch.Jobs {
			if j.Role == document && j.Task == r.PathValue("task") {
				j.Receipt = ""
				jsonOut(w, 200, map[string]any{"job": j, "fault": s.dispatch.Fault, "retainOriginal": j.State != "delivered" || s.dispatch.Fault})
				return
			}
		}
		http.NotFound(w, r)
	}))
	m.HandleFunc("GET /api/v1/delivery", tls(s.deliveryList))
	m.HandleFunc("GET /api/v1/delivery/{id}/file", tls(s.deliver))
	m.HandleFunc("POST /api/v1/delivery/{id}/receipt", tls(s.confirmDelivery))
}
func (s *server) receivePDF(w http.ResponseWriter, r *http.Request) {
	token := bearerToken(r)
	s.mu.RLock()
	ok := s.appAuth(token)
	s.mu.RUnlock()
	if !ok {
		http.Error(w, "unauthorized", 401)
		return
	}
	q := r.URL.Query()
	task := r.PathValue("task")
	kind := q.Get("type")
	date, e := time.Parse(time.DateOnly, q.Get("date"))
	if e != nil || !taskKey.MatchString(task) || kind != "LS" && kind != "RN" || strings.TrimSpace(q.Get("supplier")) == "" || q.Get("target") != "" || r.Header.Get("Content-Type") != "application/pdf" {
		http.Error(w, "invalid PDF metadata", 400)
		return
	}
	limit, release, code := s.reserveStage(r, 64<<20)
	if code != 0 {
		http.Error(w, "storage or upload limit", code)
		return
	}
	defer func() { s.mu.Lock(); release(); s.mu.Unlock() }()
	defer uploadDeadline(w, 5*time.Minute)()
	if os.MkdirAll(s.serviceDir(), 0700) != nil {
		http.Error(w, "storage", 507)
		return
	}
	f, e := os.CreateTemp(s.serviceDir(), ".pdf-")
	if e != nil {
		http.Error(w, "storage", 507)
		return
	}
	defer os.Remove(f.Name())
	h := sha256.New()
	size, e := io.Copy(io.MultiWriter(f, h), http.MaxBytesReader(w, r.Body, limit))
	if e == nil {
		e = f.Sync()
	}
	header := make([]byte, 5)
	tail := make([]byte, min(int64(1024), size))
	_, e1 := f.ReadAt(header, 0)
	_, e2 := f.ReadAt(tail, size-int64(len(tail)))
	ce := f.Close()
	sum := hex.EncodeToString(h.Sum(nil))
	var oversize *http.MaxBytesError
	if errors.As(e, &oversize) {
		http.Error(w, "PDF size limit", 413)
		return
	}
	if e != nil || ce != nil {
		s.audit("WARN", "单据上传中断或写入失败，请检查可用空间")
		http.Error(w, "upload interrupted or storage unavailable", 507)
		return
	}
	if e1 != nil || e2 != nil || string(header) != "%PDF-" || !strings.Contains(string(tail), "%%EOF") || sum != r.Header.Get("X-Content-SHA256") {
		http.Error(w, "invalid PDF or digest", 422)
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	release()
	if !s.appAuth(token) {
		http.Error(w, "revoked", 401)
		return
	}
	n := s.nextDispatch()
	var job delivery
	for _, j := range n.Jobs {
		if j.Role == document && j.Task == task {
			if j.SHA256 != sum {
				http.Error(w, "task conflict", 409)
				return
			}
			j.Receipt = ""
			if j.State == "delivered" {
				jsonOut(w, 200, j)
				return
			}
			if _, err := os.Stat(s.jobPath(j.ID)); err == nil {
				jsonOut(w, 200, j)
				return
			}
			job = n.Jobs[j.ID]
			break
		}
	}
	if job.ID == "" {

		if s.checkCapacityLocked(size) != nil {
			s.audit("WARN", "单据存储容量不足")
			http.Error(w, "storage", 507)
			return
		}
		name, folder := n.filename(q.Get("supplier"), kind, q.Get("number"), task, date)
		job = delivery{ID: randomHex(16), Role: document, Task: task, Name: name, Folder: folder, Target: n.DocumentTarget, State: "waiting", Size: size, SHA256: sum, Created: time.Now().UTC(), Attempt: 1}
	}
	path := s.jobPath(job.ID)
	if os.Rename(f.Name(), path) != nil || syncDir(s.serviceDir()) != nil {
		http.Error(w, "storage", 507)
		return
	}
	n.Jobs[job.ID] = job
	if s.commitDispatch(n) != nil {
		os.Remove(path)
		http.Error(w, "state", 500)
		return
	}
	s.audit("INFO", "接收单据 "+job.ID)
	job.Receipt = ""
	jsonOut(w, 201, job)
}
func (s *server) deliveryList(w http.ResponseWriter, r *http.Request) {
	t := bearerToken(r)
	q := r.URL.Query()
	since, _ := strconv.ParseUint(q.Get("since"), 10, 64)
	deadline := time.Now().Add(20 * time.Second)
	for {
		s.mu.RLock()
		if !s.activeLocked(t) {
			s.mu.RUnlock()
			http.Error(w, "unauthorized", 401)
			return
		}
		n := s.dispatch
		docs, bak := s.entitled(t, document), s.entitled(t, backupRole)
		jobs := []delivery{}
		apps := []map[string]string{}
		for _, a := range n.apps() {
			if a.Target != "" && s.resolveLocked(a.Target) == t {
				apps = append(apps, map[string]string{"id": a.ID, "name": a.Name})
			}
		}
		for _, j := range n.Jobs {
			if q.Get("applications") != "1" && (j.Role != document && j.Role != backupRole || j.Role == document && !strings.HasSuffix(strings.ToLower(j.Name), ".pdf")) {
				continue
			}
			if j.State == "delivered" || j.State == "review" || j.Target != s.stableDeviceIDLocked(t) || !s.entitled(t, j.Role) {
				continue
			}
			j.Receipt = ""
			jobs = append(jobs, j)
		}
		s.mu.RUnlock()
		if q.Get("since") == "" || n.Revision != since || len(jobs) > 0 || time.Now().After(deadline) {
			jsonOut(w, 200, map[string]any{"revision": n.Revision, "checklist": docs, "backup": bak, "backupKeep": n.Plan.Keep, "jobs": jobs, "applications": apps})
			return
		}
		select {
		case <-r.Context().Done():
			return
		case <-time.After(500 * time.Millisecond):
		}
	}
}
func (s *server) jobAllowed(t string, j delivery) bool {
	return s.entitled(t, j.Role) && j.Target == s.dispatch.target(j.Role) && j.State != "review"
}
func (s *server) deliver(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	t := bearerToken(r)
	s.mu.Lock()
	j, ok := s.dispatch.Jobs[id]
	if !ok || !s.jobAllowed(t, j) || j.State == "delivered" {
		s.mu.Unlock()
		http.NotFound(w, r)
		return
	}
	if r.Method != "GET" {
		s.mu.Unlock()
		http.Error(w, "GET required", 405)
		return
	}
	if r.Header.Get("X-Destination-Ready") != "true" {
		if j.State == "waiting" {
			n := s.nextDispatch()
			j.State = "retry"
			n.Jobs[id] = j
			if s.commitDispatch(n) != nil {
				s.mu.Unlock()
				http.Error(w, "state", 500)
				return
			}
		}

		s.mu.Unlock()
		http.Error(w, "authorize dedicated directory first", 409)
		return
	}
	f, e := os.Open(s.jobPath(id))
	if e != nil {
		s.mu.Unlock()
		http.Error(w, "payload unavailable", 410)
		return
	}
	defer f.Close()
	if j.State != "downloading" {
		n := s.nextDispatch()
		j.State = "downloading"
		if j.Receipt == "" {
			j.Receipt = randomHex(24)
		}
		n.Jobs[id] = j
		if s.commitDispatch(n) != nil {
			s.mu.Unlock()
			http.Error(w, "state", 500)
			return
		}
	}
	s.mu.Unlock()
	w.Header().Set("X-Receipt", j.Receipt)
	w.Header().Set("X-Content-SHA256", j.SHA256)
	w.Header().Set("Content-Type", "application/octet-stream")
	w.Header().Set("Content-Disposition", "attachment")
	stream := &deliveryStream{f, func() bool {
		s.mu.RLock()
		defer s.mu.RUnlock()
		current := s.dispatch.Jobs[id]
		return s.jobAllowed(t, current) && current.State == "downloading" && current.Receipt == j.Receipt
	}}
	http.ServeContent(w, r, j.Name, j.Created, stream)
}
func (s *server) confirmDelivery(w http.ResponseWriter, r *http.Request) {
	var in struct{ Receipt, SHA256, Result string }
	if json.NewDecoder(http.MaxBytesReader(w, r.Body, 4096)).Decode(&in) != nil {
		http.Error(w, "invalid receipt", 400)
		return
	}
	id := r.PathValue("id")
	s.mu.Lock()
	defer s.mu.Unlock()
	n := s.nextDispatch()
	j, ok := n.Jobs[id]
	if !ok || !s.jobAllowed(bearerToken(r), j) {
		http.NotFound(w, r)
		return
	}
	if j.Receipt == "" || !sameSecret(j.Receipt, in.Receipt) || in.SHA256 != j.SHA256 || in.Result != "saved" && in.Result != "failed" {
		http.Error(w, "invalid receipt", 409)
		return
	}
	if j.State != "delivered" {
		j.State = "retry"
		if in.Result == "saved" {
			now := time.Now().UTC()
			j.Delivered = &now
			j.State = "delivered"
			if a, ok := n.app(appForRole(j.Role)); ok && a.KeepDays > 0 {
				expiry := now.AddDate(0, 0, a.KeepDays)
				j.RetainUntil = &expiry
			}
			if j.Role == backupRole {
				n.Plan.Last = "接收设备已确认保存与校验"
			}
		}
		n.Jobs[id] = j
		if s.commitDispatch(n) != nil {
			http.Error(w, "state", 500)
			return
		}
		s.audit("INFO", "接收回执 "+j.ID+" "+j.State)
	}
	if !s.durabilityRisk && j.State == "delivered" && j.Role == backupRole {
		if e := os.Remove(s.jobPath(id)); e != nil && !os.IsNotExist(e) {
			s.audit("WARN", "已确认文件待清理")
		}
	}
	jsonOut(w, 200, map[string]string{"state": j.State})
}

// Bound each read and recheck the grant even for long-running range transfers.
type deliveryStream struct {
	file    *os.File
	allowed func() bool
}

func (d *deliveryStream) Seek(n int64, whence int) (int64, error) { return d.file.Seek(n, whence) }
func (d *deliveryStream) Read(buf []byte) (int, error) {
	if !d.allowed() {
		return 0, os.ErrPermission
	}
	return d.file.Read(buf[:min(len(buf), 64<<10)])
}
