package main

import (
	"bufio"
	"bytes"
	"context"
	"crypto/tls"
	"crypto/x509"
	"encoding/base64"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"time"

	"github.com/quic-go/quic-go"
	"github.com/quic-go/quic-go/http3"
)

type request struct {
	URL, Method, DNS, Preferred, Body string
	Headers                           map[string]string
}
type reply struct {
	Status                        int
	Headers                       http.Header
	URL, Profile, Protocol, Error string
}

func mediaHost(host string) bool {
	return host == "googlevideo.com" || strings.HasSuffix(host, ".googlevideo.com")
}
func allowed(u *url.URL) bool {
	if u == nil || u.Scheme != "https" || u.User != nil || u.Fragment != "" || (u.Port() != "" && u.Port() != "443") {
		return false
	}
	h := strings.ToLower(u.Hostname())
	return h == "www.youtube.com" || h == "youtubei.googleapis.com" || mediaHost(h)
}
func rootPool() *x509.CertPool {
	p, e := x509.SystemCertPool()
	if e != nil || p == nil {
		p = x509.NewCertPool()
	}
	for _, dir := range []string{"/apex/com.android.conscrypt/cacerts", "/system/etc/security/cacerts"} {
		fs, _ := os.ReadDir(dir)
		for _, f := range fs {
			if f.IsDir() {
				continue
			}
			b, e := os.ReadFile(filepath.Join(dir, f.Name()))
			if e == nil {
				if !p.AppendCertsFromPEM(b) {
					if c, e := x509.ParseCertificate(b); e == nil {
						p.AddCert(c)
					}
				}
			}
		}
	}
	return p
}
func verifiedNoSNI(base *tls.Config, host, ip string) *tls.Config {
	c := base.Clone()
	c.ServerName = ip
	c.InsecureSkipVerify = true
	c.VerifyConnection = func(s tls.ConnectionState) error {
		if len(s.PeerCertificates) == 0 {
			return errors.New("certificate absent")
		}
		pool := x509.NewCertPool()
		for _, cert := range s.PeerCertificates[1:] {
			pool.AddCert(cert)
		}
		_, e := s.PeerCertificates[0].Verify(x509.VerifyOptions{DNSName: host, Roots: c.RootCAs, Intermediates: pool, KeyUsages: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}})
		return e
	}
	return c
}
func resolve(ctx context.Context, r *net.Resolver, addr string, alt int) (string, error) {
	h, p, e := net.SplitHostPort(addr)
	if e != nil {
		return "", e
	}
	ips, e := r.LookupIP(ctx, "ip4", h)
	if e != nil || len(ips) == 0 {
		ips, e = r.LookupIP(ctx, "ip6", h)
	}
	if e != nil || len(ips) == 0 {
		return "", errors.New("dns unavailable")
	}
	return net.JoinHostPort(ips[alt%len(ips)].String(), p), nil
}
func transport(profile string, r *net.Resolver, roots *x509.CertPool) (http.RoundTripper, func()) {
	tc := &tls.Config{RootCAs: roots, MinVersion: tls.VersionTLS12}
	if profile == "TCP" {
		t := &http.Transport{TLSClientConfig: tc, ForceAttemptHTTP2: true, DialContext: func(ctx context.Context, n, addr string) (net.Conn, error) {
			dest, e := resolve(ctx, r, addr, 0)
			if e != nil {
				return nil, e
			}
			return (&net.Dialer{Timeout: 5 * time.Second}).DialContext(ctx, n, dest)
		}, TLSHandshakeTimeout: 5 * time.Second, ResponseHeaderTimeout: 8 * time.Second, DisableCompression: true}
		return t, t.CloseIdleConnections
	}
	t := &http3.Transport{TLSClientConfig: tc, QUICConfig: &quic.Config{Versions: []quic.Version{quic.Version1}, HandshakeIdleTimeout: 4 * time.Second, MaxIdleTimeout: 12 * time.Second, InitialPacketSize: 1200},
		Dial: func(ctx context.Context, addr string, tlsConf *tls.Config, qc *quic.Config) (quic.EarlyConnection, error) {
			alt := 0
			if profile == "H3-alt" {
				alt = 1
			}
			dst, e := resolve(ctx, r, addr, alt)
			if e != nil {
				return nil, e
			}
			if profile == "H3-noSNI" {
				h, _, _ := net.SplitHostPort(addr)
				ip, _, _ := net.SplitHostPort(dst)
				tlsConf = verifiedNoSNI(tlsConf, h, ip)
			}
			return quic.DialAddrEarly(ctx, dst, tlsConf, qc)
		}}
	return t, func() { _ = t.Close() }
}
func main() {
	out := json.NewEncoder(os.Stdout)
	fail := func() { _ = out.Encode(reply{Error: "HYDRA connection failed"}) }
	var q request
	if json.NewDecoder(io.LimitReader(bufio.NewReader(os.Stdin), 2<<20)).Decode(&q) != nil {
		fail()
		return
	}
	uri, e := url.Parse(q.URL)
	if e != nil || !allowed(uri) || (q.Method != "GET" && q.Method != "POST") {
		fail()
		return
	}
	body, e := base64.StdEncoding.DecodeString(q.Body)
	if e != nil {
		fail()
		return
	}
	if net.ParseIP(strings.Split(q.DNS, "%")[0]) == nil {
		fail()
		return
	}
	r := &net.Resolver{PreferGo: true, Dial: func(ctx context.Context, n, _ string) (net.Conn, error) {
		return (&net.Dialer{Timeout: 3 * time.Second}).DialContext(ctx, n, net.JoinHostPort(q.DNS, "53"))
	}}
	media := mediaHost(uri.Hostname())
	if media && (q.Method != "GET" || q.Headers["Cookie"] != "" || q.Headers["Authorization"] != "") {
		fail()
		return
	}
	profiles := []string{"H3", "H3-alt", "TCP"}
	if media {
		profiles = []string{"H3", "H3-noSNI", "H3-alt", "TCP"}
	}
	for i, p := range profiles {
		if p == q.Preferred {
			profiles[0], profiles[i] = profiles[i], profiles[0]
			break
		}
	}
	roots := rootPool()
	for i, p := range profiles {
		t, closeTransport := transport(p, r, roots)
		timeout := 12 * time.Second
		if media {
			timeout = 40 * time.Second
		}
		ctx, cancel := context.WithTimeout(context.Background(), timeout)
		client := &http.Client{Transport: t, CheckRedirect: func(next *http.Request, via []*http.Request) error {
			if !media || len(via) > 3 || !allowed(next.URL) || !mediaHost(next.URL.Hostname()) {
				return http.ErrUseLastResponse
			}
			return nil
		}}
		req, e := http.NewRequestWithContext(ctx, q.Method, q.URL, bytes.NewReader(body))
		if e != nil {
			cancel()
			closeTransport()
			fail()
			return
		}
		for k, v := range q.Headers {
			req.Header.Set(k, v)
		}
		req.Header.Set("Accept-Encoding", "identity")
		headerDeadline := time.AfterFunc(8*time.Second, cancel)
		resp, e := client.Do(req)
		headerDeadline.Stop()
		if e != nil {
			cancel()
			closeTransport()
			if q.Method == "POST" && strings.Contains(uri.Path, "/like/") {
				fail()
				return
			}
			continue
		}
		if media && i+1 < len(profiles) && (resp.StatusCode >= 500 || (req.Header.Get("Range") != "" && resp.StatusCode == 200)) {
			_ = resp.Body.Close()
			cancel()
			closeTransport()
			continue
		}
		_ = out.Encode(reply{Status: resp.StatusCode, Headers: resp.Header, URL: resp.Request.URL.String(), Profile: p, Protocol: resp.Proto})
		_, _ = io.Copy(os.Stdout, resp.Body)
		_ = resp.Body.Close()
		cancel()
		closeTransport()
		return
	}
	fail()
}
