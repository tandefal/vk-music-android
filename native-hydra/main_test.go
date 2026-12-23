package main

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"math/big"
	"net/url"
	"testing"
	"time"
)

func TestAllowed(t *testing.T) {
	for _, s := range []string{"https://www.youtube.com/youtubei/v1/search", "https://youtubei.googleapis.com", "https://r1.googlevideo.com/videoplayback"} {
		u, _ := url.Parse(s)
		if !allowed(u) {
			t.Fatal(s)
		}
	}
	for _, s := range []string{"https://music.youtube.com", "https://www.youtube.com.evil.example", "http://googlevideo.com", "https://vk.com", "https://music.yandex.ru", "https://x@www.youtube.com", "https://googlevideo.com:444"} {
		u, _ := url.Parse(s)
		if allowed(u) {
			t.Fatal(s)
		}
	}
}
func TestNoSNIAuthenticatesOriginalHost(t *testing.T) {
	key, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	now := time.Now()
	root := &x509.Certificate{SerialNumber: big.NewInt(1), NotBefore: now.Add(-time.Hour), NotAfter: now.Add(time.Hour), IsCA: true, BasicConstraintsValid: true, KeyUsage: x509.KeyUsageCertSign}
	rb, _ := x509.CreateCertificate(rand.Reader, root, root, &key.PublicKey, key)
	rc, _ := x509.ParseCertificate(rb)
	leaf := &x509.Certificate{SerialNumber: big.NewInt(2), DNSNames: []string{"r1.googlevideo.com"}, NotBefore: now.Add(-time.Hour), NotAfter: now.Add(time.Hour), ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}}
	lb, _ := x509.CreateCertificate(rand.Reader, leaf, rc, &key.PublicKey, key)
	lc, _ := x509.ParseCertificate(lb)
	pool := x509.NewCertPool()
	pool.AddCert(rc)
	state := tls.ConnectionState{PeerCertificates: []*x509.Certificate{lc}}
	if err := verifiedNoSNI(&tls.Config{RootCAs: pool}, "r1.googlevideo.com", "192.0.2.1").VerifyConnection(state); err != nil {
		t.Fatal(err)
	}
	if err := verifiedNoSNI(&tls.Config{RootCAs: pool}, "r2.googlevideo.com", "192.0.2.1").VerifyConnection(state); err == nil {
		t.Fatal("hostname mismatch accepted")
	}
	if err := verifiedNoSNI(&tls.Config{RootCAs: x509.NewCertPool()}, "r1.googlevideo.com", "192.0.2.1").VerifyConnection(state); err == nil {
		t.Fatal("untrusted CA accepted")
	}
}
