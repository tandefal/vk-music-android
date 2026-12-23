package main

// HYDRA-X autonomous bounded transport selection. The history is private and
// contains only locally generated genomes and aggregate measurements.
import (
	"crypto/sha256"
	"encoding/json"
	"fmt"
	"math"
	"math/rand"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"time"

	"github.com/quic-go/quic-go"
)

type genome struct {
	TCP                            bool
	Version                        uint8
	Packet, Crypto, Split, Address int
	NoSNI                          bool
	Family                         uint8
}

func (g genome) normalized() genome {
	g.Address = max(0, min(g.Address, 4))
	if g.Family != 4 && g.Family != 6 {
		g.Family = 0
	}
	if g.TCP {
		g.Version = 0
		g.Packet = 0
		g.Crypto = 0
		g.Split = max(0, min(g.Split, 512))
	} else {
		if g.Version != 2 {
			g.Version = 1
		}
		g.Packet = max(1200, min(g.Packet, 1400))
		g.Crypto = max(0, min(g.Crypto, 768))
		g.Split = 0
	}
	return g
}
func (g genome) id() string {
	b, _ := json.Marshal(g.normalized())
	h := sha256.Sum256(b)
	return fmt.Sprintf("%x", h[:6])
}
func (g genome) profile() profile {
	g = g.normalized()
	q := quic.Version1
	if g.Version == 2 {
		q = quic.Version2
	}
	return profile{Name: "adaptive-" + g.id(), TCP: g.TCP, Version: q, Size: uint16(g.Packet), Crypto: uint16(g.Crypto), Split: g.Split, Alt: g.Address, Family: g.Family, NoSNI: g.NoSNI, TimeoutMs: 5500}
}

var baseGenome = genome{Version: 1, Packet: 1200}
var tcpGenome = genome{TCP: true}

type historyEntry struct {
	Genome                genome
	Parent, Changed       string
	Trials, Good, Streak  int
	Reward, Kbps, Latency float64
	Updated               int64
}
type memory struct {
	Schema  int
	Classes map[string]map[string]*historyEntry
}
type learner struct {
	path string
	m    memory
	rng  *rand.Rand
}

func newLearner(path string, seed int64) *learner {
	l := &learner{path: path, rng: rand.New(rand.NewSource(seed)), m: memory{Schema: 1, Classes: map[string]map[string]*historyEntry{}}}
	if path != "" {
		if b, e := os.ReadFile(path); e == nil && len(b) <= 256*1024 {
			var old memory
			if json.Unmarshal(b, &old) == nil && old.Schema == 1 && old.Classes != nil {
				for _, kind := range []string{"api", "media"} {
					for _, v := range old.Classes[kind] {
						if v != nil && v.Trials >= 0 && v.Good >= 0 && v.Good <= v.Trials && v.Trials <= 100000 && v.Streak >= 0 && !math.IsNaN(v.Reward) && !math.IsInf(v.Reward, 0) && v.Genome == v.Genome.normalized() {
							l.class(kind)[v.Genome.id()] = v
						}
					}
					l.prune(kind)
				}
			}
		}
	}
	return l
}
func (l *learner) class(kind string) map[string]*historyEntry {
	if l.m.Classes[kind] == nil {
		l.m.Classes[kind] = map[string]*historyEntry{}
	}
	return l.m.Classes[kind]
}
func (l *learner) add(kind string, g genome, parent, changed string) *historyEntry {
	g = g.normalized()
	id := g.id()
	m := l.class(kind)
	if v := m[id]; v != nil {
		return v
	}
	m[id] = &historyEntry{Genome: g, Parent: parent, Changed: changed}
	return m[id]
}
func (l *learner) rank(kind string, v *historyEntry) float64 {
	if v.Trials == 0 {
		return -0.5
	}
	reliability := float64(v.Good+1) / float64(v.Trials+2)
	age := time.Now().Unix() - v.Updated
	freshness := 1.0
	if age > 24*3600 {
		freshness = 0.65
	}
	recentPenalty := 0.6 * float64(min(v.Streak, 5))
	return freshness*(2*reliability+v.Reward) - recentPenalty
}
func (l *learner) sorted(kind string) []*historyEntry {
	var a []*historyEntry
	for _, v := range l.class(kind) {
		a = append(a, v)
	}
	sort.Slice(a, func(i, j int) bool {
		aScore, bScore := l.rank(kind, a[i]), l.rank(kind, a[j])
		if aScore == bScore {
			return a[i].Genome.id() < a[j].Genome.id()
		}
		return aScore > bScore
	})
	return a
}
func (l *learner) best(kind string) *historyEntry {
	for _, v := range l.sorted(kind) {
		if v.Good > 0 && v.Streak < 2 {
			return v
		}
	}
	return l.add(kind, baseGenome, "", "baseline")
}
func (l *learner) mutate(kind string, base *historyEntry) *historyEntry {
	// One dimension per experiment. Values are generated within safe protocol bounds,
	// not selected from a hard-coded list of complete strategies.
	for attempt := 0; attempt < 30; attempt++ {
		g := base.Genome
		var gene string
		choice := l.rng.Intn(8)
		switch choice {
		case 0:
			g.TCP = !g.TCP
			gene = "transport"
		case 1:
			g.NoSNI = !g.NoSNI
			gene = "sni"
		case 2:
			g.Address = l.rng.Intn(5)
			gene = "address"
		case 3:
			if g.TCP {
				g.Split = 1 + l.rng.Intn(512)
				gene = "tls_fragment"
			} else {
				g.Packet = 1200 + l.rng.Intn(201)
				gene = "datagram"
			}
		case 4:
			if g.TCP {
				g.Split = 0
				gene = "tls_fragment"
			} else {
				g.Crypto = 64 + l.rng.Intn(705)
				gene = "crypto_fragment"
			}
		case 5:
			if g.TCP {
				g.Split = 16 + l.rng.Intn(240)
				gene = "tls_fragment"
			} else {
				g.Version = 3 - g.Version
				gene = "quic_version"
			}
		case 7:
			g.Family = []uint8{0, 4, 6}[l.rng.Intn(3)]
			gene = "address_family"
		case 6:
			if g.TCP {
				g.Split = 0
				gene = "tls_fragment"
			} else {
				g.Crypto = 0
				gene = "crypto_fragment"
			}
		}
		g = g.normalized()
		if g.id() != base.Genome.id() && l.class(kind)[g.id()] == nil {
			return l.add(kind, g, base.Genome.id(), gene)
		}
	}
	return l.add(kind, tcpGenome, "", "fallback")
}
func (l *learner) pick(kind string, explore bool, excluded map[string]bool) *historyEntry {
	a := l.add(kind, baseGenome, "", "baseline")
	b := l.add(kind, tcpGenome, "", "fallback")
	c := l.add(kind, genome{Version: 1, Packet: 1200, NoSNI: true}, "", "bootstrap")
	d := l.add(kind, genome{TCP: true, Split: 128}, "", "bootstrap")
	f := l.add(kind, genome{Version: 1, Packet: 1200, Address: 1}, "", "bootstrap")
	if explore {
		v := l.mutate(kind, l.best(kind))
		if !excluded[v.Genome.id()] {
			return v
		}
	}
	// A cold start uses ordinary QUIC, then TCP; known successes take priority.
	ranked := l.sorted(kind)
	for _, v := range ranked {
		if v.Good > 0 && !excluded[v.Genome.id()] && v.Streak < 2 {
			return v
		}
	}
	for _, v := range []*historyEntry{a, b, c, d, f} {
		if v.Trials == 0 && !excluded[v.Genome.id()] {
			return v
		}
	}
	for _, v := range ranked {
		if !excluded[v.Genome.id()] && v.Streak == 0 {
			return v
		}
	}
	v := l.mutate(kind, l.best(kind))
	if !excluded[v.Genome.id()] {
		return v
	}
	for _, v = range ranked {
		if !excluded[v.Genome.id()] {
			return v
		}
	}
	return a
}
func (l *learner) observe(kind string, v *historyEntry, r result, ok, neutral bool) {
	if neutral {
		return
	}
	if l.path != "" {
		unlock, e := lockHistory(l.path)
		if e == nil {
			defer unlock()
			fresh := newLearner(l.path, time.Now().UnixNano())
			entry := fresh.add(kind, v.Genome, v.Parent, v.Changed)
			fresh.apply(kind, entry, r, ok, false)
			fresh.save()
			l.m = fresh.m
			*v = *entry
			return
		}
	}
	l.apply(kind, v, r, ok, neutral)
}
func (l *learner) apply(kind string, v *historyEntry, r result, ok, neutral bool) {
	if neutral {
		return
	}
	now := time.Now().Unix()
	weight := 0.28
	if v.Trials == 0 || now-v.Updated > 86400 {
		weight = 1
	}
	v.Trials++
	if v.Trials > 5000 {
		v.Trials = (v.Trials + 1) / 2
		v.Good = (v.Good + 1) / 2
	}
	ms := float64(max(r.Ms, 1))
	kbps := float64(r.Bytes) * 8 / ms
	reward := -2.0
	if ok {
		v.Good++
		v.Streak = 0
		if kind == "media" && r.Bytes >= 16384 {
			reward = 0.8 + math.Min(2, math.Log2(math.Max(1, kbps/128))/3) - math.Min(1, ms/4000)
		} else {
			reward = 1.5 - math.Min(1, ms/3000)
		}
		v.Kbps = v.Kbps*(1-weight) + kbps*weight
		v.Latency = v.Latency*(1-weight) + ms*weight
	} else {
		v.Streak++
	}
	v.Reward = v.Reward*(1-weight) + reward*weight
	v.Updated = now
	l.prune(kind)
}
func (l *learner) prune(kind string) {
	m := l.class(kind)
	if len(m) <= 40 {
		return
	}
	for _, v := range l.sorted(kind)[40:] {
		delete(m, v.Genome.id())
	}
}
func (l *learner) save() {
	if l.path == "" {
		return
	}
	b, e := json.MarshalIndent(l.m, "", "  ")
	if e != nil {
		return
	}
	dir := filepath.Dir(l.path)
	f, e := os.CreateTemp(dir, ".hydra-state-")
	if e != nil {
		return
	}
	name := f.Name()
	defer os.Remove(name)
	if _, e = f.Write(b); e != nil {
		f.Close()
		return
	}
	if e = f.Sync(); e != nil {
		f.Close()
		return
	}
	if e = f.Close(); e == nil {
		_ = os.Rename(name, l.path)
	}
}
func (l *learner) report(kind string, v *historyEntry, stage string) map[string]any {
	return map[string]any{"stage": stage, "class": kind, "genome": v.Genome, "profile": v.Genome.id(), "parent": v.Parent, "changed": v.Changed, "attempts": v.Trials, "successful": v.Good, "score": l.rank(kind, v), "kbps_ema": v.Kbps, "latency_ms_ema": v.Latency}
}
func isServerRefusal(r result) bool {
	return r.Status >= 400 && r.Status < 500 && r.Status != 408
}
func validAdaptiveState(path string) bool { return path == "" || strings.HasSuffix(path, ".json") }
