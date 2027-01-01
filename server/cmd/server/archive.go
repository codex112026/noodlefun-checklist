package main

import (
	"archive/tar"
	"bufio"
	"crypto/aes"
	"crypto/cipher"
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha256"
	"crypto/x509"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"encoding/pem"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"time"
)

const magic = "HDROP5A1"
const frameSize = 1 << 20

var badArchive = errors.New("备份格式、密钥、摘要或完整性验证失败")

type archiveHeader struct {
	Format         int
	Version, KeyID string
	Created        time.Time
	Wrapped        []byte
}
type manifest struct {
	Format  int
	Version string
	Files   map[string]string
}

func keyID(key *rsa.PublicKey) string { return digestString(string(x509.MarshalPKCS1PublicKey(key))) }
func publicBackupKey() (*rsa.PublicKey, error) {
	b, e := os.ReadFile(os.Getenv("HOMEDROP_BACKUP_PUBLIC_KEY"))
	if e != nil {
		return nil, badArchive
	}
	p, _ := pem.Decode(b)
	if p == nil || p.Type != "PUBLIC KEY" {
		return nil, badArchive
	}
	v, e := x509.ParsePKIXPublicKey(p.Bytes)
	k, ok := v.(*rsa.PublicKey)
	if e != nil || !ok || k.N.BitLen() < 3072 || k.N.BitLen() > 8192 {
		return nil, badArchive
	}
	return k, nil
}
func privateKey(path string) (*rsa.PrivateKey, error) {
	fi, e := os.Lstat(path)
	if e != nil || !fi.Mode().IsRegular() || fi.Mode().Perm()&0077 != 0 {
		return nil, badArchive
	}
	b, e := os.ReadFile(path)
	if e != nil {
		return nil, badArchive
	}
	p, _ := pem.Decode(b)
	if p == nil {
		return nil, badArchive
	}
	k, e := x509.ParsePKCS8PrivateKey(p.Bytes)
	key, ok := k.(*rsa.PrivateKey)
	if !ok || e != nil || key.N.BitLen() < 3072 {
		return nil, badArchive
	}
	return key, key.Validate()
}
func readHeader(r io.Reader) (archiveHeader, []byte, error) {
	var h archiveHeader
	var size uint32
	m := make([]byte, len(magic))
	if _, e := io.ReadFull(r, m); e != nil || string(m) != magic || binary.Read(r, binary.BigEndian, &size) != nil || size > 8192 {
		return h, nil, badArchive
	}
	b := make([]byte, size)
	if _, e := io.ReadFull(r, b); e != nil || json.Unmarshal(b, &h) != nil || h.Format != 1 || !validVersion.MatchString(h.Version) || len(h.KeyID) != 64 || len(h.Wrapped) < 384 {
		return h, nil, badArchive
	}
	return h, b, nil
}
func nonceFor(i uint64) []byte { n := make([]byte, 12); binary.BigEndian.PutUint64(n[4:], i); return n }

// Each archive has its own random key. The authenticated empty frame terminates the stream.
func encryptArchive(w io.Writer, r io.Reader, pub *rsa.PublicKey) error {
	key := make([]byte, 32)
	if _, e := rand.Read(key); e != nil {
		return e
	}
	wrapped, e := rsa.EncryptOAEP(sha256.New(), rand.Reader, pub, key, []byte(magic))
	if e != nil {
		return e
	}
	header, _ := json.Marshal(archiveHeader{1, version, keyID(pub), time.Now().UTC(), wrapped})
	if _, e = io.WriteString(w, magic); e != nil {
		return e
	}
	if e = binary.Write(w, binary.BigEndian, uint32(len(header))); e != nil {
		return e
	}
	if _, e = w.Write(header); e != nil {
		return e
	}
	block, e := aes.NewCipher(key)
	if e != nil {
		return e
	}
	a, e := cipher.NewGCM(block)
	if e != nil {
		return e
	}
	buf := make([]byte, frameSize)
	for i := uint64(0); ; i++ {
		n, e := io.ReadFull(r, buf)
		if e != nil && e != io.EOF && e != io.ErrUnexpectedEOF {
			return e
		}
		sealed := a.Seal(nil, nonceFor(i), buf[:n], header)
		if e = binary.Write(w, binary.BigEndian, uint32(len(sealed))); e != nil {
			return e
		}
		if _, e = w.Write(sealed); e != nil {
			return e
		}
		if n == 0 {
			return nil
		}
	}
}

// Previous R5 releases write the same format, manifest and data schema.
func supportedBackupVersion(v string) bool {
	return v == version || v == "0.6.0-alpha.3" || v == "0.6.0-alpha.2" || v == "0.6.0-alpha.1"
}
func decryptArchive(w io.Writer, r io.Reader, key *rsa.PrivateKey) error {
	h, raw, e := readHeader(r)
	if e != nil || !supportedBackupVersion(h.Version) || keyID(&key.PublicKey) != h.KeyID {
		return badArchive
	}
	plain, e := rsa.DecryptOAEP(sha256.New(), rand.Reader, key, h.Wrapped, []byte(magic))
	if e != nil || len(plain) != 32 {
		return badArchive
	}
	b, e := aes.NewCipher(plain)
	if e != nil {
		return badArchive
	}
	a, e := cipher.NewGCM(b)
	if e != nil {
		return badArchive
	}
	for i := uint64(0); ; i++ {
		var n uint32
		if binary.Read(r, binary.BigEndian, &n) != nil || n < 16 || n > frameSize+16 {
			return badArchive
		}
		enc := make([]byte, n)
		if _, e := io.ReadFull(r, enc); e != nil {
			return badArchive
		}
		p, e := a.Open(nil, nonceFor(i), enc, raw)
		if e != nil {
			return badArchive
		}
		if len(p) == 0 {
			var tail [1]byte
			if k, e := r.Read(tail[:]); k != 0 || e != io.EOF {
				return badArchive
			}
			return nil
		}
		if _, e = w.Write(p); e != nil {
			return e
		}
	}
}
func archivePaths(st persistedState, now time.Time) map[string]string {
	paths := map[string]string{"state.json": "", "configuration.json": "", "updates/index.json": ""}
	for id, x := range st.Transfers {
		t := x.Transfer
		if t.Status == "pending" || t.Kind == "universal-device" && t.Status == "completed" && t.EndedAt != nil && now.Before(t.EndedAt.Add(24*time.Hour)) {
			paths[id+".bin"] = t.SHA256
		}
	}
	for id, j := range st.Dispatch.Jobs {
		if (st.Schema < 6 && j.Role == document && j.State != "delivered") || (st.Schema >= 6 && appForRole(j.Role) != "" && j.retainContent(now)) {
			paths["private/"+id+".blob"] = j.SHA256
		}
	}
	return paths
}
func permitted(name string) bool {
	if name == "state.json" || name == "configuration.json" || name == "updates/index.json" {
		return true
	}
	if strings.HasPrefix(name, "private/") && strings.HasSuffix(name, ".blob") {
		return validID(strings.TrimSuffix(strings.TrimPrefix(name, "private/"), ".blob"))
	}
	return strings.HasSuffix(name, ".bin") && validID(strings.TrimSuffix(name, ".bin"))
}
func writeTar(w io.Writer, dir string, paths map[string]string) error {
	tw := tar.NewWriter(w)
	m := manifest{1, version, map[string]string{}}
	for name, expected := range paths {
		if !permitted(name) {
			return badArchive
		}
		f, e := os.Open(filepath.Join(dir, name))
		if e != nil {
			return e
		}
		st, e := f.Stat()
		if e != nil || !st.Mode().IsRegular() {
			f.Close()
			return badArchive
		}
		e = tw.WriteHeader(&tar.Header{Name: name, Mode: 0600, Size: st.Size()})
		if e != nil {
			f.Close()
			return e
		}
		h := sha256.New()
		_, e = io.Copy(io.MultiWriter(tw, h), f)
		f.Close()
		if e != nil {
			return e
		}
		v := hex.EncodeToString(h.Sum(nil))
		if expected != "" && expected != v {
			return badArchive
		}
		m.Files[name] = v
	}
	b, e := json.Marshal(m)
	if e != nil {
		return e
	}
	if e = tw.WriteHeader(&tar.Header{Name: "manifest.json", Mode: 0600, Size: int64(len(b))}); e != nil {
		return e
	}
	if _, e = tw.Write(b); e != nil {
		return e
	}
	return tw.Close()
}
func writeSnapshot(w io.Writer, dir string, paths map[string]string, key *rsa.PublicKey) error {
	r, p := io.Pipe()
	defer r.Close()
	go func() { p.CloseWithError(writeTar(p, dir, paths)) }()
	return encryptArchive(w, r, key)
}
func readSnapshot(r io.Reader, dir string) error {
	tr := tar.NewReader(r)
	var m manifest
	hashes := map[string]string{}
	if e := os.Mkdir(filepath.Join(dir, "private"), 0700); e != nil {
		return e
	}
	if e := os.Mkdir(filepath.Join(dir, "updates"), 0700); e != nil {
		return e
	}
	for {
		hdr, e := tr.Next()
		if e == io.EOF {
			break
		}
		if e != nil || hdr.Typeflag != tar.TypeReg || m.Format != 0 {
			return badArchive
		}
		name := hdr.Name
		if name == "manifest.json" {
			if hdr.Size > 32<<20 || json.NewDecoder(tr).Decode(&m) != nil || m.Format != 1 || !supportedBackupVersion(m.Version) {
				return badArchive
			}
			continue
		}
		if !permitted(name) || hashes[name] != "" {
			return badArchive
		}
		f, e := os.OpenFile(filepath.Join(dir, name), os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0600)
		if e != nil {
			return e
		}
		h := sha256.New()
		_, e = io.Copy(io.MultiWriter(f, h), tr)
		if e == nil {
			e = f.Sync()
		}
		ce := f.Close()
		if e != nil || ce != nil {
			return badArchive
		}
		hashes[name] = hex.EncodeToString(h.Sum(nil))
	}
	if n, e := io.Copy(io.Discard, r); n != 0 || e != nil || len(m.Files) != len(hashes) || hashes["state.json"] == "" {
		return badArchive
	}
	for n, d := range hashes {
		if m.Files[n] != d {
			return badArchive
		}
	}
	b, e := os.ReadFile(filepath.Join(dir, "state.json"))
	var st persistedState
	if e != nil || json.Unmarshal(b, &st) != nil || (st.Schema != 5 && st.Schema != 6) || len(st.Uploads) > 0 {
		return badArchive
	}
	for path, d := range archivePaths(st, time.Now()) {
		if hashes[path] == "" || d != "" && hashes[path] != d {
			return badArchive
		}
	}
	for k := range st.Tokens {
		if st.Devices[k].ID == "" {
			return badArchive
		}
	}
	for src, dests := range st.Links {
		if st.Tokens[src] == "" {
			return badArchive
		}
		for dst := range dests {
			if st.Tokens[dst] == "" {
				return badArchive
			}
		}
	}
	return (&server{dataDir: dir}).loadState()
}
func prepareRestore(dir, archive, keyPath, sum string) (string, error) {
	key, e := privateKey(keyPath)
	if e != nil {
		return "", e
	}
	f, e := os.Open(archive)
	if e != nil {
		return "", e
	}
	defer f.Close()
	h := sha256.New()
	if _, e = io.Copy(h, f); e != nil || !sameSecret(hex.EncodeToString(h.Sum(nil)), sum) {
		return "", badArchive
	}
	if _, e = f.Seek(0, 0); e != nil {
		return "", e
	}
	stage, e := os.MkdirTemp(filepath.Dir(dir), ".homedrop-verified-")
	if e != nil {
		return "", e
	}
	r, p := io.Pipe()
	defer r.Close()
	go func() { p.CloseWithError(decryptArchive(p, bufio.NewReader(f), key)) }()
	if e = readSnapshot(r, stage); e != nil {
		os.RemoveAll(stage)
		return "", e
	}
	return stage, nil
}

// The service must stay stopped. Both directories must be siblings and on the same filesystem.
func switchData(dir, stage string) (string, error) {
	dir = filepath.Clean(dir)
	stage = filepath.Clean(stage)
	if filepath.Dir(dir) != filepath.Dir(stage) || stage == dir || dir == "." || dir == "/" {
		return "", badArchive
	}
	fi, e := os.Lstat(stage)
	if e != nil || !fi.IsDir() {
		return "", badArchive
	}
	lock, e := lockDataDirectory(stage)
	if e != nil {
		return "", e
	}
	defer lock.Close()
	if _, e = os.Stat(filepath.Join(stage, "state.json")); e != nil {
		return "", badArchive
	}
	if e = (&server{dataDir: stage}).loadState(); e != nil {
		return "", e
	}
	saved := dir + ".rollback-" + randomHex(8)
	if e = preserveUpdateFloors(dir, stage); e != nil {
		return "", e
	}
	if e = os.Rename(dir, saved); e != nil {
		return "", e
	}
	if e = os.Rename(stage, dir); e != nil {
		if os.Rename(saved, dir) != nil {
			return "", fmt.Errorf("manual recovery required: %s", saved)
		}
		return "", e
	}
	return saved, nil
}
func offlineRestore(dir string, args []string) error {
	if len(args) == 0 || args[len(args)-1] != "--server-stopped" {
		return badArchive
	}
	var stage string
	var e error
	switch {
	case (args[0] == "restore" || args[0] == "verify-backup") && len(args) == 5:
		stage, e = prepareRestore(dir, args[1], args[2], args[3])
		if e != nil {
			return e
		}
		defer os.RemoveAll(stage)
		if args[0] == "verify-backup" {
			(&server{dataDir: dir}).audit("INFO", "离线备份已通过验证")
			fmt.Println("verified")
			return nil
		}
	case args[0] == "rollback" && len(args) == 3 && strings.HasPrefix(filepath.Clean(args[1]), filepath.Clean(dir)+".rollback-"):
		stage = args[1]
	default:
		return badArchive
	}
	saved, e := switchData(dir, stage)
	if e != nil {
		return e
	}
	(&server{dataDir: dir}).audit("INFO", "离线数据切换 "+args[0])
	fmt.Println("previous directory:", saved)
	return nil
}
