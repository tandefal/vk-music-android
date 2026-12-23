# HYDRA (MusicHub, YouTube only)

The Android module uses ordinary YouTube (www.youtube.com, youtubei.googleapis.com),
not the regional YouTube Music product. Playback and offline copying share the
existing Media3 cache with a YouTube-only upstream for googlevideo.com. VK and
Yandex retain their original network clients and player upstream.

The ARM64 Go executable communicates over the app's local stdin/stdout pipes.
It uses the active Android network's DNS, direct QUIC v1 / HTTP/3 and direct TLS /
HTTP/2 fallback. A connection profile that delivers a successful response is
remembered for that network during the process lifetime. Media requests can
try ordinary H3, authenticated H3 without SNI, alternate DNS address and TCP.
Certificates must always validate against the original DNS hostname.
No root, VPN, proxy, global DNS changes or third-party relay. Redirects are
restricted to HTTPS Google media hosts, and media ranges are checked in Media3.
Non-ARM64 builds use standard HTTPS for YouTube; other services are unaffected.

Build native library (Go 1.23.1, from this directory, PowerShell):
```powershell
go test ./...
$env:GOOS='android'; $env:GOARCH='arm64'; $env:CGO_ENABLED='0'
go build -trimpath -ldflags '-s -w' -o ../app/src/main/jniLibs/arm64-v8a/libhydra_transport.so .
```
Then use the repository Gradle wrapper: assembleDebug testDebugUnitTest lintDebug.
The instrumentation smoke test exercises the real ordinary YouTube API and
shared Media3 upstream on an openly licensed sample; it lives in androidTest.

YouTube Music-specific synced lyrics are unavailable in ordinary YouTube.
The charts page is ordinary YouTube music discovery, not an official ranking.
Account sign-in remains in the normal Google WebView flow. Server restrictions,
unavailable formats and IP blocks can still prevent playback. No guarantee
across providers; report actual results only.

Dependencies: Go standard library and quic-go v0.50.1, with versions recorded
in go.mod/go.sum. quic-go and qpack are MIT licensed.
