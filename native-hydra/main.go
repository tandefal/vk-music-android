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
	"strconv"
	"strings"
	"time"

	"github.com/quic-go/quic-go"
	"github.com/quic-go/quic-go/http3"
)

type request struct {
	URL, Method, DNS, Preferred, Body, State string
	Addresses, DNSs                          []string
	Explore                                  bool
	Headers                                  map[string]string
}
type reply struct {
	Status                        int
	Headers                       http.Header
	URL, Profile, Protocol, Error string
	BodyMs, ResponseBytes         int64
	Attempts, Learned             int
	Verified                      bool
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

type addressSource struct {
	host string
	ips  []net.IP
	dns  []string
}

func (a addressSource) resolve(ctx context.Context, addr string, alt int, family uint8) (string, error) {
	h, p, e := net.SplitHostPort(addr)
	if e != nil {
		return "", e
	}
	var ips []net.IP
	appendIP := func(ip net.IP) {
		if ip == nil || family == 4 && ip.To4() == nil || family == 6 && ip.To4() != nil {
			return
		}
		for _, old := range ips {
			if old.Equal(ip) {
				return
			}
		}
		ips = append(ips, ip)
	}
	if strings.EqualFold(h, a.host) {
		for _, ip := range a.ips {
			appendIP(ip)
		}
	}
	if len(ips) == 0 {
		for _, dns := range a.dns {
			resolver := &net.Resolver{PreferGo: true, Dial: func(ctx context.Context, n, _ string) (net.Conn, error) {
				return (&net.Dialer{Timeout: 1800 * time.Millisecond}).DialContext(ctx, n, net.JoinHostPort(dns, "53"))
			}}
			kind := "ip"
			if family == 4 {
				kind = "ip4"
			} else if family == 6 {
				kind = "ip6"
			}
			dc, cancel := context.WithTimeout(ctx, 2*time.Second)
			candidates, err := resolver.LookupIP(dc, kind, h)
			cancel()
			if err == nil {
				for _, ip := range candidates {
					appendIP(ip)
				}
			}
			if len(ips) > 0 {
				break
			}
		}
	}
	if alt >= len(ips) || alt < 0 {
		return "", errors.New("address unavailable")
	}
	return net.JoinHostPort(ips[alt].String(), p), nil
}

type splitConn struct {
	net.Conn
	split int
	first bool
}

func (c *splitConn) Write(b []byte) (int, error) {
	if !c.first && c.split > 0 && len(b) > c.split {
		c.first = true
		n, e := c.Conn.Write(b[:c.split])
		if e != nil {
			return n, e
		}
		if n != c.split {
			return n, io.ErrShortWrite
		}
		time.Sleep(10 * time.Millisecond)
		m, e := c.Conn.Write(b[c.split:])
		return n + m, e
	}
	c.first = true
	return c.Conn.Write(b)
}
func transport(p profile, addresses addressSource, roots *x509.CertPool) (http.RoundTripper, func()) {
	tc := &tls.Config{RootCAs: roots, MinVersion: tls.VersionTLS12}
	choose := func(ctx context.Context, addr string) (string, error) {
		return addresses.resolve(ctx, addr, p.Alt, p.Family)
	}
	if p.TCP {
		t := &http.Transport{TLSClientConfig: tc, ForceAttemptHTTP2: true, DialContext: func(ctx context.Context, n, addr string) (net.Conn, error) {
			d, e := choose(ctx, addr)
			if e != nil {
				return nil, e
			}
			return (&net.Dialer{Timeout: 3500 * time.Millisecond}).DialContext(ctx, n, d)
		}, TLSHandshakeTimeout: 4 * time.Second, ResponseHeaderTimeout: 5 * time.Second, DisableCompression: true}
		if p.Split != 0 || p.NoSNI {
			t.DialTLSContext = func(ctx context.Context, n, addr string) (net.Conn, error) {
				h, _, e := net.SplitHostPort(addr)
				if e != nil {
					return nil, e
				}
				d, e := choose(ctx, addr)
				if e != nil {
					return nil, e
				}
				conn, e := (&net.Dialer{Timeout: 3500 * time.Millisecond}).DialContext(ctx, n, d)
				if e != nil {
					return nil, e
				}
				if tcp, ok := conn.(*net.TCPConn); ok {
					_ = tcp.SetNoDelay(true)
				}
				cfg := tc.Clone()
				cfg.ServerName = h
				if p.NoSNI {
					ip, _, _ := net.SplitHostPort(d)
					cfg = verifiedNoSNI(cfg, h, ip)
				}
				cfg.NextProtos = []string{"h2", "http/1.1"}
				secure := tls.Client(&splitConn{Conn: conn, split: p.Split}, cfg)
				if e = secure.HandshakeContext(ctx); e != nil {
					_ = conn.Close()
					return nil, e
				}
				return secure, nil
			}
		}
		return t, t.CloseIdleConnections
	}
	// Versions and packet/CRYPTO sizes are real inputs, not labels for a fixed client.
	t := &http3.Transport{TLSClientConfig: tc, QUICConfig: &quic.Config{Versions: []quic.Version{p.Version}, HandshakeIdleTimeout: 3500 * time.Millisecond, MaxIdleTimeout: 12 * time.Second, InitialPacketSize: p.Size, InitialCryptoFrameSize: p.Crypto},
		Dial: func(ctx context.Context, addr string, tlsConf *tls.Config, qc *quic.Config) (quic.EarlyConnection, error) {
			dst, e := choose(ctx, addr)
			if e != nil {
				return nil, e
			}
			if p.NoSNI {
				h, _, _ := net.SplitHostPort(addr)
				ip, _, _ := net.SplitHostPort(dst)
				tlsConf = verifiedNoSNI(tlsConf, h, ip)
			}
			return quic.DialAddrEarly(ctx, dst, tlsConf, qc)
		}}
	return t, func() { _ = t.Close() }
}

const maxMediaRange = 512 * 1024

func parseRange(s string) (start, end int64, ok bool) {
	if !strings.HasPrefix(s, "bytes=") {
		return
	}
	a, b, yes := strings.Cut(strings.TrimPrefix(s, "bytes="), "-")
	if !yes {
		return
	}
	start, e1 := strconv.ParseInt(a, 10, 64)
	end, e2 := strconv.ParseInt(b, 10, 64)
	ok = e1 == nil && e2 == nil && start >= 0 && end >= start && end-start < int64(maxMediaRange)
	return
}
func verifiedMedia(resp *http.Response, rangeValue string) ([]byte, error) {
	first, last, ok := parseRange(rangeValue)
	if !ok || resp.StatusCode != 206 {
		return nil, errors.New("range unavailable")
	}
	cr := resp.Header.Get("Content-Range")
	if !strings.HasPrefix(cr, "bytes ") {
		return nil, errors.New("range missing")
	}
	actual, total, ok := strings.Cut(strings.TrimPrefix(cr, "bytes "), "/")
	if !ok {
		return nil, errors.New("invalid range")
	}
	a, b, ok := strings.Cut(actual, "-")
	if !ok {
		return nil, errors.New("invalid range")
	}
	f, e1 := strconv.ParseInt(a, 10, 64)
	l, e2 := strconv.ParseInt(b, 10, 64)
	n, e3 := strconv.ParseInt(total, 10, 64)
	if e1 != nil || e2 != nil || e3 != nil || n <= first || f != first || l != min(last, n-1) {
		return nil, errors.New("incorrect media range")
	}
	typ := strings.Split(resp.Header.Get("Content-Type"), ";")[0]
	if !strings.HasPrefix(typ, "audio/") && !strings.HasPrefix(typ, "video/") && typ != "application/octet-stream" {
		return nil, errors.New("incorrect media type")
	}
	if enc := resp.Header.Get("Content-Encoding"); enc != "" && !strings.EqualFold(enc, "identity") {
		return nil, errors.New("unexpected content encoding")
	}
	want := l - f + 1
	if resp.ContentLength >= 0 && resp.ContentLength != want {
		return nil, errors.New("incorrect media length")
	}
	data, e := io.ReadAll(io.LimitReader(resp.Body, want+1))
	if e != nil || int64(len(data)) != want {
		return nil, errors.New("incomplete media range")
	}
	return data, nil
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
	media := mediaHost(uri.Hostname())
	headers := make(http.Header)
	for k, v := range q.Headers {
		headers.Set(k, v)
	}
	if media && (q.Method != "GET" || headers.Get("Cookie") != "" || headers.Get("Authorization") != "") {
		fail()
		return
	}
	if media {
		if _, _, ok := parseRange(headers.Get("Range")); !ok {
			fail()
			return
		}
	}
	addresses := addressSource{host: uri.Hostname()}
	for _, s := range q.Addresses {
		if ip := net.ParseIP(strings.Split(s, "%")[0]); ip != nil && len(addresses.ips) < 16 {
			addresses.ips = append(addresses.ips, ip)
		}
	}
	for _, dns := range append(q.DNSs, q.DNS) {
		if net.ParseIP(strings.Split(dns, "%")[0]) != nil && len(addresses.dns) < 4 {
			addresses.dns = append(addresses.dns, dns)
		}
	}
	if len(addresses.ips) == 0 && len(addresses.dns) == 0 {
		fail()
		return
	}
	state := q.State
	if state != "" && (!filepath.IsAbs(state) || !strings.HasSuffix(state, ".json")) {
		fail()
		return
	}
	l := newLearner(state, time.Now().UnixNano())
	kind := "api"
	budget := 3
	if media {
		kind = "media"
		budget = 5
	}
	excluded := map[string]bool{}
	roots := rootPool()
	whole, wholeCancel := context.WithTimeout(context.Background(), 28*time.Second)
	defer wholeCancel()
	for i := 0; i < budget && whole.Err() == nil; i++ {
		v := l.pick(kind, q.Explore && i == 0, excluded)
		if excluded[v.Genome.id()] {
			break
		}
		excluded[v.Genome.id()] = true
		p := v.Genome.profile()
		begun := time.Now()
		t, closeTransport := transport(p, addresses, roots)
		timeout := 10 * time.Second
		if media {
			timeout = 18 * time.Second
		}
		ctx, cancel := context.WithTimeout(whole, timeout)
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
		req.Header = headers.Clone()
		req.Header.Set("Accept-Encoding", "identity")
		headerDeadline := time.AfterFunc(5*time.Second, cancel)
		resp, e := client.Do(req)
		headerDeadline.Stop()
		r := result{}
		var data []byte
		if e == nil {
			r.Status = resp.StatusCode
			if media && r.Status == 206 {
				data, e = verifiedMedia(resp, req.Header.Get("Range"))
			} else if r.Status >= 200 && r.Status < 300 && !media {
				data, e = io.ReadAll(io.LimitReader(resp.Body, 8<<20+1))
				if len(data) > 8<<20 {
					e = errors.New("API response too large")
				}
			} else if r.Status >= 300 && r.Status < 500 {
				data, _ = io.ReadAll(io.LimitReader(resp.Body, 65536))
			} else {
				e = errors.New("unusable response")
			}
			_ = resp.Body.Close()
		}
		r.Ms = time.Since(begun).Milliseconds()
		r.Bytes = int64(len(data))
		valid := e == nil && ((media && r.Status == 206) || (!media && r.Status >= 200 && r.Status < 300))
		neutral := r.Status >= 400 && r.Status < 500 && r.Status != 408
		l.observe(kind, v, r, valid, neutral)
		cancel()
		closeTransport()
		if valid || neutral || e == nil && r.Status >= 300 && r.Status < 400 {
			if resp == nil {
				fail()
				return
			}
			// Every successful media range has been completely received and checked before its header is published.
			hdr := resp.Header.Clone()
			if valid {
				hdr.Set("Content-Length", strconv.Itoa(len(data)))
			}
			_ = out.Encode(reply{Status: r.Status, Headers: hdr, URL: resp.Request.URL.String(), Profile: p.Name, Protocol: resp.Proto, BodyMs: r.Ms, ResponseBytes: r.Bytes, Attempts: i + 1, Verified: valid, Learned: v.Good})
			_, _ = os.Stdout.Write(data)
			return
		}
		if q.Method == "POST" && strings.Contains(uri.Path, "/like/") {
			fail()
			return
		}
	}
	fail()
}
