package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/pem"
	"fmt"
	"math/big"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// loadOrCreateCert keeps one self-signed key per server (data/tls.key, data/tls.crt).
// The apps pin its public-key fingerprint, so no CA is needed and a stolen
// CA cert cannot impersonate the server.
func loadOrCreateCert(dir string) (tls.Certificate, string, error) {
	certPath, keyPath := filepath.Join(dir, "tls.crt"), filepath.Join(dir, "tls.key")
	if _, err := os.Stat(keyPath); os.IsNotExist(err) {
		key, err := ecdsa.GenerateKey(elliptic.P256(), randReader{})
		if err != nil {
			return tls.Certificate{}, "", err
		}
		tmpl := &x509.Certificate{
			SerialNumber: new(big.Int).SetBytes(randomBytes(16)),
			Subject:      pkix.Name{CommonName: "PhoneIPNumber"},
			NotBefore:    time.Now().Add(-time.Hour),
			NotAfter:     time.Now().AddDate(100, 0, 0),
			KeyUsage:     x509.KeyUsageDigitalSignature,
			ExtKeyUsage:  []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
		}
		der, err := x509.CreateCertificate(randReader{}, tmpl, tmpl, &key.PublicKey, key)
		if err != nil {
			return tls.Certificate{}, "", err
		}
		kb, _ := x509.MarshalECPrivateKey(key)
		if err := os.WriteFile(keyPath, pem.EncodeToMemory(&pem.Block{Type: "EC PRIVATE KEY", Bytes: kb}), 0o600); err != nil {
			return tls.Certificate{}, "", err
		}
		if err := os.WriteFile(certPath, pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}), 0o600); err != nil {
			return tls.Certificate{}, "", err
		}
	}
	cert, err := tls.LoadX509KeyPair(certPath, keyPath)
	if err != nil {
		return tls.Certificate{}, "", err
	}
	leaf, err := x509.ParseCertificate(cert.Certificate[0])
	if err != nil {
		return tls.Certificate{}, "", err
	}
	return cert, fingerprint(leaf.RawSubjectPublicKeyInfo), nil
}

// fingerprint: SHA-256 of the public key, as "AB12 CD34 ..." (same format the apps show).
func fingerprint(spki []byte) string {
	h := sha256.Sum256(spki)
	hex := strings.ToUpper(fmt.Sprintf("%x", h))
	var parts []string
	for i := 0; i < len(hex); i += 4 {
		parts = append(parts, hex[i:i+4])
	}
	return strings.Join(parts, " ")
}

type randReader struct{}

func (randReader) Read(b []byte) (int, error) { copy(b, randomBytes(len(b))); return len(b), nil }
