// Command backup-keygen runs on a trusted offline machine, never in the web service.
package main

import (
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha256"
	"crypto/x509"
	"encoding/pem"
	"fmt"
	"os"
	"path/filepath"
)

func writePEM(dir, name, kind string, der []byte, mode os.FileMode) error {
	f, err := os.OpenFile(filepath.Join(dir, name), os.O_WRONLY|os.O_CREATE|os.O_EXCL, mode)
	if err != nil {
		return err
	}
	err = pem.Encode(f, &pem.Block{Type: kind, Bytes: der})
	if err == nil {
		err = f.Sync()
	}
	if closeErr := f.Close(); err == nil {
		err = closeErr
	}
	return err
}
func generate(dir string) (string, error) {
	if err := os.Mkdir(dir, 0700); err != nil {
		return "", err
	}
	key, err := rsa.GenerateKey(rand.Reader, 3072)
	if err != nil {
		return "", err
	}
	private, err := x509.MarshalPKCS8PrivateKey(key)
	if err != nil {
		return "", err
	}
	public, err := x509.MarshalPKIXPublicKey(&key.PublicKey)
	if err != nil {
		return "", err
	}
	if err = writePEM(dir, "backup-private.pem", "PRIVATE KEY", private, 0600); err != nil {
		return "", err
	}
	if err = writePEM(dir, "backup-public.pem", "PUBLIC KEY", public, 0644); err != nil {
		return "", err
	}
	return fmt.Sprintf("%x", sha256.Sum256(x509.MarshalPKCS1PublicKey(&key.PublicKey))), nil
}
func main() {
	if len(os.Args) != 2 {
		fmt.Fprintln(os.Stderr, "usage: backup-keygen NEW_PRIVATE_DIRECTORY")
		os.Exit(2)
	}
	id, err := generate(os.Args[1])
	if err != nil {
		fmt.Fprintln(os.Stderr, "Generation failed. Use a new directory. Do not deploy incomplete output.", err)
		os.Exit(1)
	}
	fmt.Println("Keep backup-private.pem offline. Install only backup-public.pem. Public key SHA-256:", id)
}
