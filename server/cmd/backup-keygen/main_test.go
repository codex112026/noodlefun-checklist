package main

import (
	"crypto/rsa"
	"crypto/sha256"
	"crypto/x509"
	"encoding/pem"
	"fmt"
	"os"
	"path/filepath"
	"runtime"
	"testing"
)

func TestOfflineGeneration(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "keys")
	id, e := generate(dir)
	if e != nil {
		t.Fatal(e)
	}
	if _, e = generate(dir); e == nil {
		t.Fatal("overwriting output")
	}
	path := filepath.Join(dir, "backup-private.pem")
	fi, e := os.Stat(path)
	if e != nil || runtime.GOOS != "windows" && fi.Mode().Perm() != 0600 {
		t.Fatal("unsafe permissions")
	}
	priv, _ := os.ReadFile(path)
	pub, _ := os.ReadFile(filepath.Join(dir, "backup-public.pem"))
	a, _ := pem.Decode(priv)
	b, _ := pem.Decode(pub)
	x, e := x509.ParsePKCS8PrivateKey(a.Bytes)
	if e != nil {
		t.Fatal(e)
	}
	y, e := x509.ParsePKIXPublicKey(b.Bytes)
	if e != nil {
		t.Fatal(e)
	}
	k := x.(*rsa.PrivateKey)
	if !k.PublicKey.Equal(y) || k.N.BitLen() < 3072 || id != fmt.Sprintf("%x", sha256.Sum256(x509.MarshalPKCS1PublicKey(&k.PublicKey))) {
		t.Fatal("identity mismatch")
	}
}
