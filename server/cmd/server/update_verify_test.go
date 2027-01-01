package main

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"mime/multipart"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestUpdateOrdering(t *testing.T) {
	old := updateIndex{Android: &androidUpdate{VersionCode: 8, SHA256: "a"}, Windows: &windowsUpdate{Version: "1.2.3", SHA256: "w"}}
	for _, part := range []updateIndex{{Android: &androidUpdate{VersionCode: 7}}, {Android: &androidUpdate{VersionCode: 8, SHA256: "b"}}, {Windows: &windowsUpdate{Version: "1.2.3", SHA256: "z"}}, {Windows: &windowsUpdate{Version: "1.1.9"}}} {
		if _, e := mergeIndex(old, part); e == nil {
			t.Fatal("rollback")
		}
	}
	n, e := mergeIndex(old, updateIndex{Windows: &windowsUpdate{Version: "1.2.4"}})
	if e != nil || n.Android != old.Android {
		t.Fatal("lost other platform")
	}
	s, _ := testServer(t)
	s.updates = old
	s.cacheLoaded = true
	if s.saveUpdates(n) == nil || s.updates.Windows.Version != "1.2.3" {
		t.Fatal("memory switched on failure")
	}
}
func invoke(t *testing.T, dir, bin string, args ...string) string {
	t.Helper()
	cmd := exec.Command(bin, args...)
	cmd.Dir = dir
	out, err := cmd.CombinedOutput()
	if err != nil {
		t.Fatalf("%s failed: %v %s", bin, err, out)
	}
	return string(out)
}
func TestRealMinisignEnvelope(t *testing.T) {
	if _, e := exec.LookPath("minisign"); e != nil {
		t.Skip("minisign unavailable")
	}
	d := t.TempDir()
	f := filepath.Join(d, "sample")
	os.WriteFile(f, []byte("test data"), 0600)
	invoke(t, d, "minisign", "-G", "-W", "-s", "private", "-p", "public")
	invoke(t, d, "minisign", "-S", "-s", "private", "-m", "sample")
	enc := func(n string) string {
		b, _ := os.ReadFile(filepath.Join(d, n))
		return base64.StdEncoding.EncodeToString(b)
	}
	sig, pub := enc("sample.minisig"), enc("public")
	if verifyEnvelope(f, sig, pub) != nil || verifyEnvelope(f, sig, publicKey) == nil {
		t.Fatal("identity verification")
	}
	os.WriteFile(f, []byte("changed"), 0600)
	if verifyEnvelope(f, sig, pub) == nil {
		t.Fatal("tamper")
	}
}
func TestAPKImportRoundTrip(t *testing.T) {
	framework := os.Getenv("TEST_FRAMEWORK_RES")
	if framework == "" {
		t.Skip("set TEST_FRAMEWORK_RES for real apk verification")
	}
	d := t.TempDir()
	manifest := `<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.lotus.homedrop" android:versionCode="1042" android:versionName="0.3.2-alpha"><uses-sdk android:minSdkVersion="26" android:targetSdkVersion="35"/><application android:hasCode="false"/></manifest>`
	os.WriteFile(filepath.Join(d, "AndroidManifest.xml"), []byte(manifest), 0600)
	invoke(t, d, "aapt", "package", "-M", "AndroidManifest.xml", "-I", framework, "-F", "unsigned.apk")
	t.Setenv("HD_TEST_PASS", randomHex(12))
	invoke(t, d, "keytool", "-genkeypair", "-keystore", "temporary.p12", "-alias", "sample", "-keyalg", "RSA", "-dname", "CN=Test", "-storepass:env", "HD_TEST_PASS")
	invoke(t, d, "apksigner", "sign", "--ks", "temporary.p12", "--ks-pass", "env:HD_TEST_PASS", "--out", "signed.apk", "unsigned.apk")
	cert := certPattern.FindStringSubmatch(invoke(t, d, "apksigner", "verify", "--print-certs", "signed.apk"))
	if len(cert) < 2 {
		t.Fatal("no certificate")
	}
	apk := filepath.Join(d, "signed.apk")
	t.Setenv("HOMEDROP_ANDROID_SIGNER_SHA256", strings.Repeat("0", 64))
	if verifyAPK(apk, "0.3.2-alpha", 1042) == nil {
		t.Fatal("untrusted")
	}
	t.Setenv("HOMEDROP_ANDROID_SIGNER_SHA256", cert[1])
	if verifyAPK(apk, "0.3.2-alpha", 1043) == nil {
		t.Fatal("version mismatch")
	}
	n, hash, _ := checksum(apk)
	payload, _ := os.ReadFile(apk)
	s, h := testServer(t)
	s.cfg.AdminPassword = randomHex(12)
	session := s.newSessionValue()
	path := "/admin/updates/import/android"
	var buf bytes.Buffer
	form := multipart.NewWriter(&buf)
	part, _ := form.CreateFormFile("files", "homedrop-android.apk")
	part.Write(payload)
	part, _ = form.CreateFormFile("files", "homedrop-android.json")
	fmt.Fprintf(part, `{"versionName":"0.3.2-alpha","versionCode":1042,"size":%d,"sha256":"%s"}`, n, hash)
	form.Close()
	post := func(suffix string, b []byte) []byte {
		w := call(h, "POST", path+suffix, "", b, "Cookie", adminCookie+"="+session, "X-CSRF-Token", s.csrfFor(session), "Content-Type", form.FormDataContentType())
		if w.Code != 200 {
			t.Fatalf("%d %s", w.Code, w.Body.String())
		}
		return w.Body.Bytes()
	}
	var v map[string]string
	json.Unmarshal(post("", buf.Bytes()), &v)
	if s.loadUpdates().Android != nil || v["batch"] == "" {
		t.Fatal("staging")
	}
	post("?publish="+v["batch"], nil)
	s2 := &server{dataDir: s.dataDir}
	s2.initMaps()
	s2.tokens["device"] = "A"
	h2 := s2.routes()
	info := s2.loadUpdates().Android
	if info == nil || info.SHA256 != hash || time.Since(info.Imported) > time.Minute {
		t.Fatal("reload")
	}
	u := "/api/v1/updates/android/download"
	if w := call(h2, "GET", u, "device", nil, "Range", "bytes=0-9"); w.Code != 206 || w.Body.Len() != 10 {
		t.Fatal("range", w.Code)
	}
	// Exercise a real signed fixture through the Release API, independently of local import.
	meta := []byte(fmt.Sprintf(`{"versionName":"0.3.2-alpha","versionCode":1042,"size":%d,"sha256":"%s"}`, n, hash))
	gh, _ := testServer(t)
	gh.cfg.GitHubToken = randomHex(20)
	remote := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if bearerToken(r) != gh.cfg.GitHubToken {
			http.Error(w, "auth", 401)
			return
		}
		switch {
		case strings.HasSuffix(r.URL.Path, "/releases"):
			jsonOut(w, 200, []ghRelease{{TagName: "test", Assets: []ghAsset{{ID: 1, Name: "homedrop-android.apk", Size: n}, {ID: 2, Name: "homedrop-android.json", Size: int64(len(meta))}}}})
		case strings.HasSuffix(r.URL.Path, "/assets/1"):
			w.Write(payload)
		case strings.HasSuffix(r.URL.Path, "/assets/2"):
			w.Write(meta)
		default:
			http.NotFound(w, r)
		}
	}))
	defer remote.Close()
	gh.cfg.GitHubAPI = remote.URL
	if e := gh.syncUpdates(); e != nil {
		t.Fatal(e)
	}
	if a := gh.loadUpdates().Android; a == nil || a.Source != "github" || a.SHA256 != hash {
		t.Fatal("release verification")
	}
	os.WriteFile(filepath.Join(s2.updatesDir(), info.File), []byte("bad"), 0600)
	if call(h2, "GET", u, "device", nil).Code != 409 {
		t.Fatal("tamper")
	}
}
