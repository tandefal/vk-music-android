package main

import (
	"context"
	"io"
	"net"
	"net/http"
	"path/filepath"
	"strings"
	"sync"
	"testing"
)

func TestLearningPersistsAndRespondsToDegradation(t *testing.T) {
	path := filepath.Join(t.TempDir(), "state.json")
	l := newLearner(path, 12)
	h3 := l.add("media", baseGenome, "", "")
	tcp := l.add("media", tcpGenome, "", "")
	for i := 0; i < 5; i++ {
		l.observe("media", h3, result{Ms: 40, Bytes: 65536}, true, false)
	}
	for i := 0; i < 3; i++ {
		l.observe("media", tcp, result{Ms: 150, Bytes: 65536}, true, false)
	}
	if got := l.pick("media", false, map[string]bool{}); got.Genome != h3.Genome {
		t.Fatal("fast profile not selected")
	}
	for i := 0; i < 3; i++ {
		l.observe("media", h3, result{Ms: 5000}, false, false)
	}
	if got := l.pick("media", false, map[string]bool{}); got.Genome != tcp.Genome {
		t.Fatal("did not adapt to degradation")
	}
	again := newLearner(path, 55)
	if got := again.pick("media", false, map[string]bool{}); got.Genome != tcp.Genome {
		t.Fatal("history did not reload")
	}
	if len(again.class("api")) != 0 {
		t.Fatal("media measurements leaked into API")
	}
	other := newLearner(filepath.Join(t.TempDir(), "other.json"), 55)
	if len(other.class("media")) != 0 {
		t.Fatal("cross-network memory leaked")
	}
}
func TestConcurrentHistoryKeepsMeasurements(t *testing.T) {
	p := filepath.Join(t.TempDir(), "state.json")
	var wg sync.WaitGroup
	for i := 0; i < 8; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			l := newLearner(p, 9)
			v := l.add("media", baseGenome, "", "")
			l.observe("media", v, result{Ms: 30, Bytes: 65536}, true, false)
		}()
	}
	wg.Wait()
	l := newLearner(p, 9)
	if l.class("media")[baseGenome.id()].Trials != 8 {
		t.Fatal("lost concurrent observations")
	}
}
func TestGeneratedProfilesAndNeutralServerResponse(t *testing.T) {
	l := newLearner("", 7)
	base := l.add("media", baseGenome, "", "")
	ids := map[string]bool{}
	for i := 0; i < 80; i++ {
		v := l.mutate("media", base)
		if v.Genome != v.Genome.normalized() {
			t.Fatal("invalid mutation")
		}
		ids[v.Genome.id()] = true
	}
	if len(ids) < 15 {
		t.Fatal("no generated diversity")
	}
	l.observe("media", base, result{Status: 403, Ms: 100}, false, true)
	if base.Trials != 0 || base.Streak != 0 {
		t.Fatal("server response incorrectly penalized the profile")
	}
}
func TestIPv6SystemAddressAndFamilyChoice(t *testing.T) {
	a := addressSource{host: "r1.googlevideo.com", ips: []net.IP{net.ParseIP("2001:db8::1"), net.ParseIP("192.0.2.1")}}
	for _, x := range []struct {
		family uint8
		want   string
	}{{0, "[2001:db8::1]:443"}, {4, "192.0.2.1:443"}, {6, "[2001:db8::1]:443"}} {
		got, e := a.resolve(context.Background(), "r1.googlevideo.com:443", 0, x.family)
		if e != nil || got != x.want {
			t.Fatalf("family %d got %q %v", x.family, got, e)
		}
	}
	only6 := addressSource{host: "r1.googlevideo.com", ips: []net.IP{net.ParseIP("64:ff9b::c000:201")}}
	if _, e := only6.resolve(context.Background(), "r1.googlevideo.com:443", 0, 0); e != nil {
		t.Fatal("IPv6-only DNS64 address failed")
	}
}
func TestRealMediaValidation(t *testing.T) {
	for _, x := range []struct {
		cr, body, mime string
		status         int
		want           bool
	}{
		{"bytes 0-3/8", "abcd", "audio/mp4", 206, true},
		{"bytes 1-4/8", "abcd", "audio/mp4", 206, false},
		{"bytes 0-3/8", "abc", "audio/mp4", 206, false},
		{"bytes 0-3/8", "abcd", "text/html", 206, false},
		{"bytes 0-3/8", "abcd", "audio/mp4", 200, false},
		{"bytes 0-3/4", "abcd", "audio/mp4", 206, true},
	} {
		resp := &http.Response{StatusCode: x.status, Header: http.Header{"Content-Range": []string{x.cr}, "Content-Type": []string{x.mime}}, ContentLength: -1, Body: io.NopCloser(strings.NewReader(x.body))}
		b, e := verifiedMedia(resp, "bytes=0-3")
		if (e == nil && len(b) == 4) != x.want {
			t.Errorf("%+v => %v", x, e)
		}
	}
}
