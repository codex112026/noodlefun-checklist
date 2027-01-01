package main

// Application uploads share the existing durable delivery queue. Only the
// application bearer credential can upload/query; device credentials can only
// claim jobs assigned to their stable identity.
import (
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"io"
	"net/http"
	"os"
	"regexp"
	"sort"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"
)

const applicationPrefix = "app:"

var applicationID = regexp.MustCompile(`^[a-z][a-z0-9_-]{0,47}$`)

type application struct {
	ID       string
	Name     string
	Target   string
	Enabled  bool
	KeepDays int    // zero means permanent
	KeyHash  string `json:",omitempty"`
	Deleted  bool   `json:",omitempty"`
}

type applicationView struct {
	ID            string `json:"id"`
	Name          string `json:"name"`
	Target        string `json:"target,omitempty"`
	Enabled       bool   `json:"enabled"`
	KeepDays      int    `json:"keepDays"`
	HasCredential bool   `json:"hasCredential"`
}

func (a application) view() applicationView {
	return applicationView{a.ID, a.Name, a.Target, a.Enabled, a.KeepDays, a.KeyHash != ""}
}
func roleForApp(id string) string {
	if id == document {
		return document
	}
	return applicationPrefix + id
}
func appForRole(role string) string {
	if role == document {
		return document
	}
	if strings.HasPrefix(role, applicationPrefix) {
		return strings.TrimPrefix(role, applicationPrefix)
	}
	return ""
}

// A legacy Checklist is migrated only when there is actual legacy configuration
// or historical document data. A fresh empty instance must not invent an app.
func (d dispatch) legacyChecklist() bool {
	if d.KeyHash != "" || d.DocumentTarget != "" || d.Fault {
		return true
	}
	for _, j := range d.Jobs {
		if j.Role == document {
			return true
		}
	}
	return false
}

// recordApp includes retired records for history and state validation only.
func (d dispatch) recordApp(id string) (application, bool) {
	if a, ok := d.Applications[id]; ok {
		return a, true
	}
	if id == document && d.Applications == nil && d.legacyChecklist() {
		return application{ID: document, Name: "Checklist", Target: d.DocumentTarget, Enabled: true, KeepDays: 30, KeyHash: d.KeyHash}, true
	}
	return application{}, false
}
func (d dispatch) app(id string) (application, bool) {
	a, ok := d.recordApp(id)
	return a, ok && !a.Deleted
}
func (d *dispatch) initApplications() {
	if d.Applications == nil {
		a, ok := d.recordApp(document)
		d.Applications = map[string]application{}
		if ok {
			d.Applications[document] = a
		}
	}
}
func (d *dispatch) setApp(a application) {
	d.initApplications()
	d.Applications[a.ID] = a
	// Retain legacy wire/config aliases for the old Checklist transport.
	if a.ID == document {
		d.DocumentTarget = a.Target
		d.KeyHash = a.KeyHash
	}
}
func (d dispatch) apps() []application {
	if d.Applications == nil {
		if a, ok := d.app(document); ok {
			return []application{a}
		}
		return []application{}
	}
	out := make([]application, 0, len(d.Applications))
	for _, a := range d.Applications {
		if !a.Deleted {
			out = append(out, a)
		}
	}
	sort.Slice(out, func(i, j int) bool { return out[i].ID < out[j].ID })
	return out
}
func (d dispatch) authenticatedApp(id, token string) (application, bool) {
	a, ok := d.app(id)
	return a, ok && a.Enabled && a.KeyHash != "" && token != "" && sameSecret(a.KeyHash, digestString(token))
}
func validApplication(a application) bool {
	if a.Deleted && (a.Enabled || a.Target != "" || a.KeyHash != "") {
		return false
	}
	if !applicationID.MatchString(a.ID) || a.ID == backupRole || strings.TrimSpace(a.Name) == "" || len(a.Name) > 120 || strings.IndexFunc(a.Name, unicode.IsControl) >= 0 || a.KeepDays < 0 || a.KeepDays > 3650 {
		return false
	}
	if a.KeyHash != "" {
		b, e := hex.DecodeString(a.KeyHash)
		if e != nil || len(b) != 32 {
			return false
		}
	}
	return true
}
func validApplicationFilename(name string) bool {
	if name == "" || !utf8.ValidString(name) || len(name) > 220 || strings.TrimSpace(name) != name || strings.HasSuffix(name, ".") || strings.ContainsAny(name, `/\:*?"<>|`) || strings.IndexFunc(name, func(r rune) bool { return unicode.IsControl(r) || unicode.In(r, unicode.Cf) }) >= 0 || strings.Contains(strings.ToLower(name), "%2e") || strings.Contains(strings.ToLower(name), "%2f") || strings.Contains(strings.ToLower(name), "%5c") {
		return false
	}
	base := strings.ToUpper(strings.TrimRight(strings.SplitN(name, ".", 2)[0], " "))
	switch base {
	case "", "CON", "PRN", "AUX", "NUL", "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9", "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9", "COM¹", "COM²", "COM³", "LPT¹", "LPT²", "LPT³":
		return false
	}
	return true
}
func validCategory(s string) bool { return s == "" || applicationID.MatchString(s) }
func (s *server) appHealth(w http.ResponseWriter, r *http.Request) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	a, ok := s.dispatch.authenticatedApp(r.PathValue("app"), bearerToken(r))
	if !ok {
		http.Error(w, "unauthorized", 401)
		return
	}
	jsonOut(w, 200, map[string]any{"applicationId": a.ID, "available": true})
}

// Upload success means the server has durably saved bytes and metadata, not
// that the assigned receiving device has acknowledged the file.
func appResult(j delivery) map[string]any {
	return map[string]any{"fileId": j.Task, "uploadId": j.ID, "name": j.Name, "size": j.Size, "sha256": j.SHA256, "category": j.Category, "uploaded": true}
}
func (s *server) appStatus(w http.ResponseWriter, r *http.Request) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	a, ok := s.dispatch.authenticatedApp(r.PathValue("app"), bearerToken(r))
	if !ok {
		http.Error(w, "unauthorized", 401)
		return
	}
	for _, j := range s.dispatch.Jobs {
		if j.Role == roleForApp(a.ID) && j.Task == r.PathValue("task") {
			if j.State != "delivered" {
				if st, e := os.Stat(s.jobPath(j.ID)); e != nil || !st.Mode().IsRegular() || st.Size() != j.Size {
					http.Error(w, "payload unavailable", 503)
					return
				}
			}
			if s.durabilityRisk {
				http.Error(w, "durability uncertain; retry", 503)
				return
			}
			jsonOut(w, 200, appResult(j))
			return
		}
	}
	http.NotFound(w, r)
}
func (s *server) receiveApplicationFile(w http.ResponseWriter, r *http.Request) {
	id, task, token := r.PathValue("app"), r.PathValue("task"), bearerToken(r)
	s.mu.RLock()
	_, ok := s.dispatch.authenticatedApp(id, token)
	s.mu.RUnlock()
	if !ok {
		http.Error(w, "unauthorized", 401)
		return
	}
	q := r.URL.Query()
	name, category := q.Get("name"), q.Get("category")
	digest := r.Header.Get("X-Content-SHA256")
	decoded, e := hex.DecodeString(digest)
	if !taskKey.MatchString(task) || !validApplicationFilename(name) || !validCategory(category) || e != nil || len(decoded) != 32 || strings.ToLower(digest) != digest || q.Get("target") != "" {
		http.Error(w, "invalid file metadata", 400)
		return
	}
	const maxSize = 64 << 20
	if r.ContentLength > maxSize {
		http.Error(w, "file size limit", 413)
		return
	}
	limit, release, code := s.reserveStage(r, maxSize)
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
	f, e := os.CreateTemp(s.serviceDir(), ".app-")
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
	ce := f.Close()
	var tooLarge *http.MaxBytesError
	if errors.As(e, &tooLarge) {
		http.Error(w, "file size limit", 413)
		return
	}
	if e != nil || ce != nil {
		http.Error(w, "upload interrupted or storage unavailable", 507)
		return
	}
	if size <= 0 || hex.EncodeToString(h.Sum(nil)) != digest {
		http.Error(w, "invalid digest or empty file", 422)
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	release()
	n := s.nextDispatch()
	a, ok := n.authenticatedApp(id, token) // rotation/revocation during upload
	if !ok {
		http.Error(w, "unauthorized", 401)
		return
	}
	role := roleForApp(a.ID)
	for _, j := range n.Jobs {
		if j.Role != role || j.Task != task {
			continue
		}
		if j.SHA256 != digest || j.Size != size || j.Name != name || j.Category != category {
			http.Error(w, "file ID conflict", 409)
			return
		}
		if j.State != "delivered" {
			st, err := os.Stat(s.jobPath(j.ID))
			if err != nil || !st.Mode().IsRegular() || st.Size() != size {
				http.Error(w, "payload unavailable; administrator repair required", 503)
				return
			}
		}
		if s.durabilityRisk {
			if syncDir(s.dataDir) != nil {
				http.Error(w, "durability uncertain; retry", 503)
				return
			}
			s.durabilityRisk = false
		}
		jsonOut(w, 200, appResult(j))
		return
	}
	if s.checkCapacityLocked(size) != nil {
		http.Error(w, "storage", 507)
		return
	}
	job := delivery{ID: randomHex(16), Role: role, Task: task, Name: name, Category: category, Target: a.Target, State: "waiting", Size: size, SHA256: digest, Created: time.Now().UTC(), Attempt: 1}
	path := s.jobPath(job.ID)
	// Link rather than overwrite any existing blob, even in the unlikely event
	// of an internal ID collision.
	if os.Link(f.Name(), path) != nil {
		http.Error(w, "storage", 507)
		return
	}
	if syncDir(s.serviceDir()) != nil {
		os.Remove(path)
		http.Error(w, "storage", 507)
		return
	}
	n.Jobs[job.ID] = job
	if s.commitDispatch(n) != nil {
		os.Remove(path)
		http.Error(w, "state", 500)
		return
	}
	if s.durabilityRisk {
		http.Error(w, "durability uncertain; retry", 503)
		return
	}
	s.audit("INFO", "应用文件已保存 "+job.ID)
	jsonOut(w, 201, appResult(job))
}
func (j delivery) retainContent(now time.Time) bool {
	return j.State != "delivered" || appForRole(j.Role) != "" && !j.PayloadRemoved && (j.RetainUntil == nil || now.Before(*j.RetainUntil))
}
