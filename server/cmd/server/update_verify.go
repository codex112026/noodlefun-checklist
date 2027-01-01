package main

import (
	"bytes"
	"context"
	"crypto/sha256"
	"debug/pe"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strings"
	"time"
)

const publicKey = "dW50cnVzdGVkIGNvbW1lbnQ6IG1pbmlzaWduIHB1YmxpYyBrZXk6IDQyNUM3NDk5RjMyRDUxQUYKUldTdlVTM3ptWFJjUWpmVkN3VHE3ZnB5ek5jd3JHbVVPNEFhZFpxb0dwdkNjUy9nZjJPWmVnRzAK"
const maxPackage = 512 << 20

var validVersion = regexp.MustCompile(`^[0-9]{1,6}\.[0-9]{1,6}\.[0-9]{1,6}(-[a-zA-Z0-9.-]{1,32})?$`)
var certPattern = regexp.MustCompile(`(?m)^Signer #[0-9]+ certificate SHA-256 digest: ([0-9A-Fa-f]{64})\s*$`)
var errVerify = errors.New("校验失败，请检查安装包、版本、摘要、原始签名身份及验证工具")
var errRollback = errors.New("版本回退或同版本内容冲突")
var assets = map[string][]string{"android": {"homedrop-android.apk", "homedrop-android.json"}, "windows": {"homedrop-windows-setup.exe", "homedrop-windows.json", "homedrop-windows-setup.exe.sig"}}

func runVerifier(tool string, args ...string) (string, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 60*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, tool, args...)
	cmd.Env = []string{"PATH=" + os.Getenv("PATH"), "LC_ALL=C.UTF-8"}
	var out boundedOutput
	cmd.Stdout = &out
	if err := cmd.Run(); err != nil {
		return "", errVerify
	}
	return out.buf.String(), nil
}

type boundedOutput struct{ buf bytes.Buffer }

func (b *boundedOutput) Write(p []byte) (int, error) {
	if b.buf.Len()+len(p) > 2<<20 {
		return 0, errVerify
	}
	return b.buf.Write(p)
}
func verifyAPK(path, name string, code int64) error {
	pin := strings.ToLower(strings.TrimSpace(os.Getenv("HOMEDROP_ANDROID_SIGNER_SHA256")))
	if code < 1 || code > 2100000000 || len(pin) != 64 {
		return errVerify
	}
	out, e := runVerifier("apksigner", "verify", "--print-certs", path)
	m := certPattern.FindAllStringSubmatch(out, -1)
	if e != nil || len(m) != 1 || !sameSecret(strings.ToLower(m[0][1]), pin) {
		return errVerify
	}
	info, e := runVerifier("aapt", "dump", "badging", path)
	if e != nil || !strings.HasPrefix(info, fmt.Sprintf("package: name='com.lotus.homedrop' versionCode='%d' versionName='%s'", code, name)) {
		return errVerify
	}
	return nil
}
func verifyEnvelope(path, sig, key string) error {
	d, e := os.MkdirTemp("", "verify-")
	if e != nil {
		return errVerify
	}
	defer os.RemoveAll(d)
	for n, text := range map[string]string{"key": key, "sig": sig} {
		raw, e := base64.StdEncoding.DecodeString(strings.TrimSpace(text))
		if e != nil || len(raw) > 8192 || os.WriteFile(filepath.Join(d, n), raw, 0600) != nil {
			return errVerify
		}
	}
	_, e = runVerifier("minisign", "-Vm", path, "-p", filepath.Join(d, "key"), "-x", filepath.Join(d, "sig"))
	return e
}
func verifyWindows(path, v, sig string) error {
	if verifyEnvelope(path, sig, publicKey) != nil {
		return errVerify
	}
	f, e := pe.Open(path)
	if e != nil {
		return errVerify
	}
	defer f.Close()
	sec := f.Section(".rsrc")
	if sec == nil || sec.Size > 32<<20 {
		return errVerify
	}
	b, e := sec.Data()
	if e != nil {
		return errVerify
	}
	// The signed NSIS FileVersion resource carries the numeric upgrade tuple.
	marker := []byte{0xbd, 0x04, 0xef, 0xfe, 0, 0, 1, 0}
	i := bytes.Index(b, marker)
	if i < 0 || i+16 > len(b) || bytes.Count(b, marker) != 1 {
		return errVerify
	}
	hi := binary.LittleEndian.Uint32(b[i+8:])
	lo := binary.LittleEndian.Uint32(b[i+12:])
	if fmt.Sprintf("%d.%d.%d", hi>>16, hi&65535, lo>>16) != strings.Split(v, "-")[0] {
		return errVerify
	}
	return nil
}
func checksum(path string) (int64, string, error) {
	f, e := os.Open(path)
	if e != nil {
		return 0, "", e
	}
	defer f.Close()
	h := sha256.New()
	n, e := io.Copy(h, io.LimitReader(f, maxPackage+1))
	if n < 1 || n > maxPackage {
		return 0, "", errVerify
	}
	return n, hex.EncodeToString(h.Sum(nil)), e
}
func verifySet(dir, platform, source string) (updateIndex, error) {
	var idx updateIndex
	ns := assets[platform]
	if len(ns) == 0 {
		return idx, errVerify
	}
	path := filepath.Join(dir, ns[0])
	n, sum, e := checksum(path)
	if e != nil {
		return idx, errVerify
	}
	var meta struct {
		Version, VersionName, SHA256 string
		VersionCode, Size            int64
	}
	b, e := os.ReadFile(filepath.Join(dir, ns[1]))
	if e != nil || len(b) > 65536 || json.Unmarshal(b, &meta) != nil {
		return idx, errVerify
	}
	if source == "local" || meta.Size != 0 || meta.SHA256 != "" {
		if meta.SHA256 != sum || meta.Size != n {
			return idx, errVerify
		}
	}
	now := time.Now().UTC()
	if platform == "android" {
		if !validVersion.MatchString(meta.VersionName) || verifyAPK(path, meta.VersionName, meta.VersionCode) != nil {
			return idx, errVerify
		}
		idx.Android = &androidUpdate{VersionName: meta.VersionName, VersionCode: meta.VersionCode, Size: n, SHA256: sum, Source: source, Imported: now}
	} else {
		sig, e := os.ReadFile(filepath.Join(dir, ns[2]))
		if e != nil || !validVersion.MatchString(meta.Version) || verifyWindows(path, meta.Version, string(sig)) != nil {
			return idx, errVerify
		}
		idx.Windows = &windowsUpdate{Version: meta.Version, Signature: strings.TrimSpace(string(sig)), Size: n, SHA256: sum, Source: source, Imported: now}
	}
	return idx, nil
}
func mergeIndex(old, part updateIndex) (updateIndex, error) {
	if a := part.Android; a != nil {
		b := old.Android
		if b == nil {
			b = old.AndroidFloor
		}
		if b != nil && (a.VersionCode < b.VersionCode || a.VersionCode == b.VersionCode && (a.SHA256 != b.SHA256 || a.VersionName != b.VersionName)) {
			return old, errRollback
		}
		old.Android = a
		old.AndroidFloor = a
	}
	if a := part.Windows; a != nil {
		b := old.Windows
		if b == nil {
			b = old.WindowsFloor
		}
		if b != nil && !versionNewer(a.Version, b.Version) && (a.Version != b.Version || a.SHA256 != b.SHA256) {
			return old, errRollback
		}
		old.Windows = a
		old.WindowsFloor = a
	}
	return old, nil
}
func syncDir(path string) error {
	d, e := os.Open(path)
	if e != nil {
		return e
	}
	defer d.Close()
	return d.Sync()
}
func atomicFile(path string, body []byte) error {
	f, e := os.CreateTemp(filepath.Dir(path), ".write-")
	if e != nil {
		return e
	}
	defer os.Remove(f.Name())
	if _, e = f.Write(body); e == nil {
		e = f.Sync()
	}
	ce := f.Close()
	if e != nil {
		return e
	}
	if ce != nil {
		return ce
	}
	if e = os.Rename(f.Name(), path); e != nil {
		return e
	}
	if d, e := os.Open(filepath.Dir(path)); e == nil {
		defer d.Close()
		if d.Sync() != nil {
			println("directory sync failed after commit")
		}
	}
	return nil
}
func (s *server) validateCache(idx updateIndex) updateIndex {
	for _, p := range []string{"android", "windows"} {
		var file, sum, source string
		if p == "android" && idx.Android != nil {
			file, sum, source = idx.Android.File, idx.Android.SHA256, idx.Android.Source
		} else if p == "windows" && idx.Windows != nil {
			file, sum, source = idx.Windows.File, idx.Windows.SHA256, idx.Windows.Source
		} else {
			continue
		}
		ok := validID(filepath.Dir(file)) && filepath.Base(file) == assets[p][0] && (source == "local" || source == "github")
		if ok {
			part, e := verifySet(filepath.Join(s.updatesDir(), filepath.Dir(file)), p, source)
			ok = e == nil
			if ok && p == "android" {
				ok = part.Android.Size == idx.Android.Size && part.Android.SHA256 == sum && part.Android.VersionCode == idx.Android.VersionCode && part.Android.VersionName == idx.Android.VersionName
			} else if ok {
				ok = part.Windows.Size == idx.Windows.Size && part.Windows.SHA256 == sum && part.Windows.Version == idx.Windows.Version && idx.Windows.Signature == part.Windows.Signature
			}
		}
		if !ok {
			idx.LastError = "更新缓存未通过验证，已停止分发。请重新同步或导入"
			if p == "android" {
				idx.Android = nil
			} else {
				idx.Windows = nil
			}
		}
	}
	return idx
}
func (s *server) newStage() (string, error) {
	root := s.updatesDir()
	if e := os.MkdirAll(root, 0700); e != nil {
		return "", e
	}
	idx := s.loadUpdates()
	var total int64
	entries, err := os.ReadDir(root)
	if err != nil {
		return "", err
	}
	for _, d := range entries {
		if !d.IsDir() {
			continue
		}
		name := d.Name()
		if !validID(name) && !strings.HasPrefix(name, "stage-") {
			continue
		}
		live := idx.Android != nil && filepath.Dir(idx.Android.File) == name || idx.Windows != nil && filepath.Dir(idx.Windows.File) == name
		path := filepath.Join(root, name)
		fi, e := d.Info()
		if e == nil && !live && time.Since(fi.ModTime()) > time.Hour && (strings.HasPrefix(name, "stage-") || idx.LastError == "" && idx.Tag != "") {
			if os.RemoveAll(path) == nil {
				continue
			}
		}
		fs, _ := os.ReadDir(path)
		for _, f := range fs {
			if st, e := f.Info(); e == nil {
				total += st.Size()
			}
		}
	}
	if total > 3<<30 {
		return "", errors.New("更新缓存容量不足")
	}
	return os.MkdirTemp(root, "stage-")
}
func (s *server) publish(dir, source, tag, notes string, at time.Time) (updateIndex, error) {
	old := s.loadUpdates()
	if s.indexBroken {
		return old, errVerify
	}
	next := old
	folder := randomHex(16)
	count := 0
	for p, ns := range assets {
		if _, e := os.Stat(filepath.Join(dir, ns[1])); os.IsNotExist(e) {
			continue
		}
		part, e := verifySet(dir, p, source)
		if e != nil {
			return old, e
		}
		if p == "android" {
			part.Android.File = folder + "/" + ns[0]
		} else {
			part.Windows.File = folder + "/" + ns[0]
		}
		next, e = mergeIndex(next, part)
		if e != nil {
			return old, e
		}
		count++
	}
	if count == 0 {
		return old, errVerify
	}
	next.Tag = tag
	next.Notes = notes
	next.PublishedAt = at
	next.SyncedAt = time.Now().UTC()
	next.LastError = ""
	path := filepath.Join(s.updatesDir(), folder)
	if syncDir(dir) != nil || os.Rename(dir, path) != nil || syncDir(s.updatesDir()) != nil {
		return old, errors.New("无法保存更新包")
	}
	if e := s.saveUpdates(next); e != nil {
		os.RemoveAll(path)
		return old, e
	}
	return next, nil
}
func (s *server) updateImport(w http.ResponseWriter, r *http.Request, session string) {
	s.publishMu.Lock()
	defer s.publishMu.Unlock()
	p := r.PathValue("platform")
	ns := assets[p]
	if len(ns) == 0 {
		http.NotFound(w, r)
		return
	}
	w.Header().Set("Cache-Control", "no-store")
	if key := r.URL.Query().Get("publish"); key != "" {
		if !validID(key) {
			http.Error(w, "无效批次", 400)
			return
		}
		dir := filepath.Join(s.updatesDir(), "stage-"+key)
		b, e := os.ReadFile(filepath.Join(dir, "approval"))
		if e != nil || !sameSecret(string(b), s.sign(session+p+key)) {
			http.Error(w, "请重新验证", 403)
			return
		}
		if f, e := os.Stat(dir); e != nil || time.Since(f.ModTime()) > 30*time.Minute {
			http.Error(w, "验证过期", 409)
			return
		}
		if _, e = s.publish(dir, "local", "local", "本地更新", time.Now().UTC()); e != nil {
			http.Error(w, "发布失败，检查版本、签名和存储", 409)
			return
		}
		jsonOut(w, 200, map[string]bool{"published": true})
		return
	}
	tmp, e := s.newStage()
	if e != nil {
		http.Error(w, "更新空间不足", 507)
		return
	}
	defer os.RemoveAll(tmp)
	r.Body = http.MaxBytesReader(w, r.Body, maxPackage+1<<20)
	reader, e := r.MultipartReader()
	if e != nil {
		http.Error(w, "请上传完整更新包", 400)
		return
	}
	allowed := map[string]bool{}
	for _, n := range ns {
		allowed[n] = true
	}
	for {
		part, e := reader.NextPart()
		if e == io.EOF {
			break
		}
		if e != nil || !allowed[part.FileName()] || part.FormName() != "files" {
			http.Error(w, "文件不匹配或重复", 400)
			return
		}
		name := part.FileName()
		delete(allowed, name)
		limit := int64(65536)
		if name == ns[0] {
			limit = maxPackage
		}
		f, e := os.OpenFile(filepath.Join(tmp, name), os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0600)
		if e != nil {
			http.Error(w, "暂存失败", 507)
			return
		}
		n, e := io.Copy(f, io.LimitReader(part, limit+1))
		if e == nil {
			e = f.Sync()
		}
		ce := f.Close()
		if e != nil || ce != nil || n == 0 || n > limit {
			http.Error(w, "文件大小或上传无效", 400)
			return
		}
	}
	if len(allowed) != 0 {
		http.Error(w, "不完整的更新包", 400)
		return
	}
	idx, e := verifySet(tmp, p, "local")
	if e == nil {
		_, e = mergeIndex(s.loadUpdates(), idx)
	}
	if e != nil {
		http.Error(w, e.Error(), 409)
		return
	}
	key := randomHex(16)
	if os.WriteFile(filepath.Join(tmp, "approval"), []byte(s.sign(session+p+key)), 0600) != nil || os.Rename(tmp, filepath.Join(s.updatesDir(), "stage-"+key)) != nil {
		http.Error(w, "暂存失败", 507)
		return
	}
	version := ""
	sum := ""
	if idx.Android != nil {
		version = idx.Android.VersionName
		sum = idx.Android.SHA256
	} else {
		version = idx.Windows.Version
		sum = idx.Windows.SHA256
	}
	jsonOut(w, 200, map[string]string{"batch": key, "version": version, "sha256": sum})
}
