package main

import (
	"bytes"
	"crypto/rand"
	"crypto/rsa"
	"crypto/x509"
	"encoding/json"
	"encoding/pem"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func pairOfKeys(t *testing.T) (string, string) {
	t.Helper()
	d := t.TempDir()
	k, e := rsa.GenerateKey(rand.Reader, 3072)
	if e != nil {
		t.Fatal(e)
	}
	pub, _ := x509.MarshalPKIXPublicKey(&k.PublicKey)
	priv, _ := x509.MarshalPKCS8PrivateKey(k)
	for name, b := range map[string][]byte{"PUBLIC KEY": pub, "PRIVATE KEY": priv} {
		if e := os.WriteFile(filepath.Join(d, name), pem.EncodeToMemory(&pem.Block{Type: name, Bytes: b}), 0600); e != nil {
			t.Fatal(e)
		}
	}
	return filepath.Join(d, "PUBLIC KEY"), filepath.Join(d, "PRIVATE KEY")
}
func TestBackupAndRecovery(t *testing.T) {
	for _, source := range []string{"0.6.0-alpha.1", "0.6.0-alpha.2", "0.6.0-alpha.3", version} {
		t.Run(source, func(t *testing.T) { checkRecovery(t, source) })
	}
	if supportedBackupVersion("0.6.0-alpha.99") {
		t.Fatal("unreviewed version")
	}
}
func checkRecovery(t *testing.T, source string) {
	current := version
	defer func() { version = current }()
	version = source
	pub, key := pairOfKeys(t)
	t.Setenv("HOMEDROP_BACKUP_PUBLIC_KEY", pub)
	s, h := testServer(t)
	s.cfg.AdminPassword = randomHex(16)
	a, b := pairDevices(t, h)
	older := s.instance()
	s.links[a] = map[string]bool{b: true}
	adminPost(t, s, h, "backup", url.Values{"revision": {"0"}, "device": {deviceID(a)}, "keep": {"3"}, "zone": {"Europe/Vienna"}, "clock": {"03:00"}, "day": {"-1"}, "enabled": {"true"}})
	file := strings.Repeat("a", 32)
	payload := bytes.Repeat([]byte("private data"), 100000)
	os.WriteFile(filepath.Join(s.dataDir, file+".bin"), payload, 0600)
	s.transfers[file] = transfer{fileMeta: fileMeta{ID: file, Size: int64(len(payload)), SHA256: digestString(string(payload)), CreatedAt: time.Now()}, Kind: "universal-device", Status: "pending", SenderToken: a, RecipientToken: b}
	s.uploads["temp"] = upload{}
	now := time.Now()
	s.dispatch.Plan.Next = now.Add(-3 * 24 * time.Hour)
	if s.runBackup(now, true) == nil || s.dispatch.Plan.Failures == 0 {
		t.Fatal("did not defer")
	}
	delete(s.uploads, "temp")
	if e := s.runBackup(now.Add(2*time.Minute), true); e != nil {
		t.Fatal(e)
	}
	if s.runBackup(now, true) != nil || len(s.dispatch.Jobs) != 1 || !s.dispatch.Plan.Next.After(now) {
		t.Fatal("catch-up")
	}
	if s.runBackup(now, false) == nil {
		t.Fatal("must not replace unacknowledged backup")
	}
	var j delivery
	for _, it := range s.dispatch.Jobs {
		j = it
	}
	path := baseURL + "/api/v1/delivery/" + j.ID
	if call(h, "GET", path+"/file", b, nil, "X-Destination-Ready", "true").Code != 404 {
		t.Fatal("wrong receiver")
	}
	w := call(h, "GET", path+"/file", a, nil, "X-Destination-Ready", "true")
	blob := w.Body.Bytes()
	if w.Code != 200 || bytes.Contains(blob, []byte(a)) || bytes.Contains(blob, []byte("private data")) || digestString(string(blob)) != j.SHA256 {
		t.Fatal("ciphertext")
	}
	archive := filepath.Join(t.TempDir(), "archive")
	os.WriteFile(archive, blob, 0600)
	receipt, _ := json.Marshal(map[string]string{"receipt": w.Header().Get("X-Receipt"), "sha256": j.SHA256, "result": "saved"})
	if call(h, "POST", path+"/receipt", a, receipt).Code != 200 {
		t.Fatal("backup ack")
	}
	if _, e := os.Stat(s.jobPath(j.ID)); !os.IsNotExist(e) {
		t.Fatal("payload remains")
	}
	version = current
	if _, e := prepareRestore(s.dataDir, archive, key, strings.Repeat("0", 64)); e == nil {
		t.Fatal("bad digest")
	}
	_, wrong := pairOfKeys(t)
	if _, e := prepareRestore(s.dataDir, archive, wrong, j.SHA256); e == nil {
		t.Fatal("wrong key")
	}
	for _, x := range [][]byte{blob[:len(blob)-20], append(bytes.Clone(blob), 0), bytes.Clone(blob)} {
		if len(x) == len(blob) {
			x[len(x)-200] ^= 42
		}
		os.WriteFile(archive, x, 0600)
		if _, e := prepareRestore(s.dataDir, archive, key, digestString(string(x))); e == nil {
			t.Fatal("malformed ciphertext")
		}
	}
	os.WriteFile(archive, blob, 0600)
	stage, e := prepareRestore(s.dataDir, archive, key, j.SHA256)
	if e != nil {
		t.Fatal(e)
	}
	later := randomHex(8)
	s.instanceID = later
	if e = s.persistLocked(); e != nil {
		t.Fatal(e)
	}
	prev, e := switchData(s.dataDir, stage)
	if e != nil {
		t.Fatal(e)
	}
	restored := &server{dataDir: s.dataDir}
	if e = restored.loadState(); e != nil || restored.instanceID != older || !restored.links[a][b] || restored.dispatch.BackupTarget != deviceID(a) {
		t.Fatal("lost identity or binding", e)
	}
	if x, e := os.ReadFile(filepath.Join(s.dataDir, file+".bin")); e != nil || !bytes.Equal(x, payload) {
		t.Fatal("file lost")
	}
	old, e := switchData(s.dataDir, prev)
	if e != nil {
		t.Fatal(e)
	}
	defer os.RemoveAll(old)
	if restored.loadState() != nil || restored.instanceID != later {
		t.Fatal("rollback")
	}
}
func TestScheduleTimezones(t *testing.T) {
	p := schedule{Enabled: true, Zone: "Europe/Vienna", Clock: "03:00", Weekday: 1}
	n, e := p.after(time.Date(2026, 3, 28, 21, 0, 0, 0, time.UTC))
	if e != nil || n.Weekday() != 1 || n.Hour() != 1 {
		t.Fatal(n, e)
	}
	p.Zone = "Invalid/Zone"
	if _, e = p.after(n); e == nil {
		t.Fatal("zone")
	}
}

func TestRestorePreservesTrustedVersion(t *testing.T) {
	before, archive, current := t.TempDir(), t.TempDir(), t.TempDir()
	a := &androidUpdate{VersionCode: 101, SHA256: "earlier"}
	w := &windowsUpdate{Version: "1.2.3", SHA256: "trusted"}
	if writeBounds(before, updateIndex{Android: a, Windows: w}) != nil || saveSnapshotFloors(before, archive) != nil {
		t.Fatal("snapshot bounds")
	}
	newer := &androidUpdate{VersionCode: 102, SHA256: "later"}
	if writeBounds(current, updateIndex{Android: newer}) != nil || preserveUpdateFloors(current, archive) != nil {
		t.Fatal("selection")
	}
	idx, e := readBounds(archive)
	if e != nil || idx.Android != nil || idx.Windows != nil || idx.AndroidFloor.VersionCode != 102 || idx.WindowsFloor.Version != "1.2.3" {
		t.Fatal("unsafe cache restoration")
	}
	if _, e := mergeIndex(idx, updateIndex{Android: a}); e == nil {
		t.Fatal("downgrade after restore")
	}
	if e = preserveUpdateFloors(archive, before); e != nil {
		t.Fatal(e)
	}
	if idx, e = readBounds(before); e != nil || idx.Android != nil || idx.Windows == nil {
		t.Fatal("rollback floor")
	}
	newer.SHA256 = "different"
	if writeBounds(current, updateIndex{Android: newer}) != nil || preserveUpdateFloors(current, archive) == nil {
		t.Fatal("same version conflict")
	}
}
