package main

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"
)

// Client updates. The repository stays private: the server holds a read-only GitHub token, fetches the
// newest release, caches its files and serves them to paired devices. Clients never talk to GitHub.
//
// A release is expected to contain (names are fixed so CI can attach them):
//   homedrop-android.apk, homedrop-android.json   {"versionName":"0.3.2-alpha","versionCode":1042}
//   homedrop-windows-setup.exe, homedrop-windows-setup.exe.sig, homedrop-windows.json   {"version":"0.3.2"}

type androidUpdate struct {
	Source      string    `json:"source"`
	Imported    time.Time `json:"imported"`
	VersionName string    `json:"versionName"`
	VersionCode int64     `json:"versionCode"`
	File        string    `json:"file"`
	Size        int64     `json:"size"`
	SHA256      string    `json:"sha256"`
}

type windowsUpdate struct {
	Source    string    `json:"source"`
	Imported  time.Time `json:"imported"`
	Version   string    `json:"version"`
	File      string    `json:"file"`
	Signature string    `json:"signature"`
	Size      int64     `json:"size"`
	SHA256    string    `json:"sha256"`
}

type updateIndex struct {
	AndroidFloor *androidUpdate `json:"androidFloor,omitempty"`
	WindowsFloor *windowsUpdate `json:"windowsFloor,omitempty"`

	Tag         string         `json:"tag"`
	Notes       string         `json:"notes"`
	PublishedAt time.Time      `json:"publishedAt"`
	SyncedAt    time.Time      `json:"syncedAt"`
	LastError   string         `json:"lastError,omitempty"`
	Android     *androidUpdate `json:"android,omitempty"`
	Windows     *windowsUpdate `json:"windows,omitempty"`
}

type ghAsset struct {
	ID   int64  `json:"id"`
	Name string `json:"name"`
	Size int64  `json:"size"`
}

type ghRelease struct {
	TagName     string    `json:"tag_name"`
	Body        string    `json:"body"`
	Draft       bool      `json:"draft"`
	PublishedAt time.Time `json:"published_at"`
	Assets      []ghAsset `json:"assets"`
}

var unsafeName = regexp.MustCompile(`[^A-Za-z0-9._-]`)

func (s *server) updatesDir() string { return filepath.Join(s.dataDir, "updates") }

func (s *server) loadUpdates() updateIndex {
	s.updMu.Lock()
	defer s.updMu.Unlock()
	if !s.cacheLoaded {
		idx, e := readBounds(s.dataDir)
		if e == nil {
			s.updates = s.validateCache(idx)
		} else {
			s.updates.LastError = "更新索引不可用"
			s.indexBroken = true
		}
		s.cacheLoaded = true
	}
	return s.updates
}
func (s *server) saveUpdates(idx updateIndex) error {
	s.updMu.Lock()
	defer s.updMu.Unlock()
	b, e := json.Marshal(idx)
	if e != nil {
		return e
	}
	if e = atomicFile(filepath.Join(s.updatesDir(), "index.json"), b); e != nil {
		return e
	}
	s.updates = idx
	s.cacheLoaded = true
	return nil
}

// versionParts turns "0.3.1-alpha" into [0 3 1]; pre-release suffixes are ignored on purpose, the
// Android versionCode is the real ordering for APKs.
func versionParts(v string) [3]int {
	v = strings.TrimPrefix(strings.TrimSpace(v), "v")
	if i := strings.IndexAny(v, "-+"); i >= 0 {
		v = v[:i]
	}
	var out [3]int
	for i, p := range strings.Split(v, ".") {
		if i > 2 {
			break
		}
		out[i], _ = strconv.Atoi(p)
	}
	return out
}

func versionNewer(candidate, current string) bool {
	a, b := versionParts(candidate), versionParts(current)
	for i := 0; i < 3; i++ {
		if a[i] != b[i] {
			return a[i] > b[i]
		}
	}
	return false
}

func (s *server) ghRequest(cfg config, url, accept string) (*http.Request, error) {
	req, err := http.NewRequest("GET", url, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Authorization", "Bearer "+cfg.GitHubToken)
	req.Header.Set("Accept", accept)
	req.Header.Set("X-GitHub-Api-Version", "2022-11-28")
	req.Header.Set("User-Agent", "homedrop-server/"+version)
	return req, nil
}

func (s *server) ghDownload(client *http.Client, cfg config, assetID int64, dest string) (int64, string, error) {
	req, err := s.ghRequest(cfg, fmt.Sprintf("%s/repos/%s/releases/assets/%d", cfg.GitHubAPI, cfg.GitHubRepo, assetID), "application/octet-stream")
	if err != nil {
		return 0, "", err
	}
	resp, err := client.Do(req) // Go drops the Authorization header when GitHub redirects to its CDN
	if err != nil {
		return 0, "", err
	}
	defer resp.Body.Close()
	if resp.StatusCode != 200 {
		return 0, "", fmt.Errorf("GitHub answered %d for asset %d", resp.StatusCode, assetID)
	}
	tmp := dest + ".tmp"
	f, err := os.Create(tmp)
	if err != nil {
		return 0, "", err
	}
	h := sha256.New()
	limit := int64(maxPackage)
	if strings.HasSuffix(dest, "json") || strings.HasSuffix(dest, "sig") {
		limit = 65536
	}
	n, err := io.Copy(io.MultiWriter(f, h), io.LimitReader(resp.Body, limit+1))
	if n > limit {
		err = errVerify
	}
	if err == nil {
		err = f.Sync()
	}
	cerr := f.Close()
	if err != nil || cerr != nil {
		_ = os.Remove(tmp)
		return 0, "", fmt.Errorf("download failed: %v %v", err, cerr)
	}
	if err := os.Rename(tmp, dest); err != nil {
		return 0, "", err
	}
	return n, hex.EncodeToString(h.Sum(nil)), nil
}

// syncUpdates fetches the newest published release and caches the client files. Safe to call repeatedly.
func (s *server) syncUpdates() (err error) {
	s.publishMu.Lock()
	defer s.publishMu.Unlock()
	cfg := s.conf()
	defer func() {
		if err != nil {
			s.loadUpdates()
			s.updMu.Lock()
			s.updates.LastError = "同步失败，请核对网络、仓库授权、版本与签名"
			s.updMu.Unlock()
			err = errors.New("update sync failed")
		}
	}()
	if !strings.HasPrefix(cfg.GitHubAPI, "https://") && !strings.HasPrefix(cfg.GitHubAPI, "http://127.0.0.1:") {
		return errVerify
	}
	if cfg.GitHubToken == "" {
		return errors.New("HOMEDROP_GITHUB_TOKEN is not set")
	}
	client := &http.Client{
		Timeout: 10 * time.Minute,
		// Pre-signed CDN links need no credentials: never forward the token to a redirect target.
		CheckRedirect: func(req *http.Request, via []*http.Request) error {
			req.Header.Del("Authorization")
			if req.URL.Scheme != "https" && !(req.URL.Host == via[0].URL.Host && req.URL.Hostname() == "127.0.0.1") {
				return errVerify
			}
			if len(via) >= 5 {
				return errors.New("too many redirects")
			}
			return nil
		},
	}
	req, err := s.ghRequest(cfg, fmt.Sprintf("%s/repos/%s/releases?per_page=10", cfg.GitHubAPI, cfg.GitHubRepo), "application/vnd.github+json")
	if err != nil {
		return err
	}
	resp, err := client.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode != 200 {
		return fmt.Errorf("GitHub releases request answered %d (check the token and repository name)", resp.StatusCode)
	}
	var releases []ghRelease
	if err := json.NewDecoder(io.LimitReader(resp.Body, 8<<20)).Decode(&releases); err != nil {
		return err
	}
	var rel *ghRelease
	for i := range releases {
		if !releases[i].Draft {
			rel = &releases[i]
			break
		}
	}
	if rel == nil {
		return errors.New("no published release found")
	}
	available := map[string]ghAsset{}
	for _, a := range rel.Assets {
		if _, ok := available[a.Name]; ok {
			return errVerify
		}
		available[a.Name] = a
	}
	dir, e := s.newStage()
	if e != nil {
		return e
	}
	defer os.RemoveAll(dir)
	for _, names := range assets {
		found := false
		for _, name := range names {
			if _, ok := available[name]; ok {
				found = true
			}
		}
		if !found {
			continue
		}
		for _, name := range names {
			a, ok := available[name]
			if !ok || a.ID <= 0 || a.Size <= 0 || a.Size > maxPackage {
				return errVerify
			}
			n, _, e := s.ghDownload(client, cfg, a.ID, filepath.Join(dir, name))
			if e != nil || n != a.Size {
				return errVerify
			}
		}
	}
	_, err = s.publish(dir, "github", rel.TagName, rel.Body, rel.PublishedAt)
	return err
}
func (s *server) updateLoop() {
	time.Sleep(20 * time.Second)
	for {
		if s.conf().GitHubToken != "" {
			if err := s.syncUpdates(); err != nil {
				log.Printf("updates: sync failed: %v", err)
			}
		}
		time.Sleep(30 * time.Minute)
	}
}

func publicBase(r *http.Request) string {
	scheme := "http"
	if secureRequest(r) {
		scheme = "https"
	}
	host := ""
	if trustedProxy(r) {
		host = r.Header.Get("X-Forwarded-Host")
	}
	if host == "" {
		host = r.Host
	}
	return scheme + "://" + host
}

func (s *server) serveUpdateFile(w http.ResponseWriter, r *http.Request, rel, name, expected string) {
	clean := filepath.Clean(rel)
	if strings.HasPrefix(clean, "..") || filepath.IsAbs(clean) {
		http.NotFound(w, r)
		return
	}
	f, err := os.Open(filepath.Join(s.updatesDir(), clean))
	if err != nil {
		http.NotFound(w, r)
		return
	}
	defer f.Close()
	h := sha256.New()
	if n, e := io.Copy(h, io.LimitReader(f, maxPackage+1)); e != nil || n > maxPackage || hex.EncodeToString(h.Sum(nil)) != expected {
		http.Error(w, "integrity failure", 409)
		return
	}
	if _, e := f.Seek(0, 0); e != nil {
		http.Error(w, "read error", 500)
		return
	}
	w.Header().Set("Content-Type", "application/octet-stream")
	w.Header().Set("Content-Disposition", `attachment; filename="`+name+`"`)
	http.ServeContent(w, r, name, time.Time{}, f)
}

func (s *server) registerUpdateRoutes(m *http.ServeMux) {
	m.HandleFunc("GET /api/v1/updates/android", func(w http.ResponseWriter, r *http.Request) {
		if _, ok := s.authedToken(w, r); !ok {
			return
		}
		idx := s.loadUpdates()
		if idx.Android == nil {
			jsonOut(w, 200, map[string]any{"available": false})
			return
		}
		a := idx.Android
		jsonOut(w, 200, map[string]any{
			"available": true, "tag": idx.Tag, "versionName": a.VersionName, "versionCode": a.VersionCode,
			"size": a.Size, "sha256": a.SHA256, "notes": idx.Notes, "publishedAt": idx.PublishedAt,
		})
	})
	m.HandleFunc("GET /api/v1/updates/android/download", func(w http.ResponseWriter, r *http.Request) {
		if _, ok := s.authedToken(w, r); !ok {
			return
		}
		idx := s.loadUpdates()
		if idx.Android == nil {
			http.NotFound(w, r)
			return
		}
		s.serveUpdateFile(w, r, idx.Android.File, "homedrop-android.apk", idx.Android.SHA256)
	})
	// Tauri updater format: 204 when up to date, otherwise {version, notes, pub_date, url, signature}.
	m.HandleFunc("GET /api/v1/updates/windows", func(w http.ResponseWriter, r *http.Request) {
		if _, ok := s.authedToken(w, r); !ok {
			return
		}
		idx := s.loadUpdates()
		current := r.URL.Query().Get("current_version")
		if idx.Windows == nil || !versionNewer(idx.Windows.Version, current) {
			w.WriteHeader(http.StatusNoContent)
			return
		}
		jsonOut(w, 200, map[string]any{
			"version": idx.Windows.Version, "notes": idx.Notes, "pub_date": idx.PublishedAt.UTC().Format(time.RFC3339),
			"url": publicBase(r) + "/api/v1/updates/windows/download", "signature": idx.Windows.Signature,
		})
	})
	m.HandleFunc("GET /api/v1/updates/windows/download", func(w http.ResponseWriter, r *http.Request) {
		if _, ok := s.authedToken(w, r); !ok {
			return
		}
		idx := s.loadUpdates()
		if idx.Windows == nil {
			http.NotFound(w, r)
			return
		}
		s.serveUpdateFile(w, r, idx.Windows.File, "homedrop-windows-setup.exe", idx.Windows.SHA256)
	})
}
