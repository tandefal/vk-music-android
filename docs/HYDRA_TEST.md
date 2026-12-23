# MusicHub 0.6.2 – HYDRA, 23.12.2026

Device: Xiaomi 23021RAA2Y Android 15/API 35 ARM64, Wi-Fi, no VPN or proxy used.
Guest account only; no signed URLs, cookies, tokens, SSID or IP saved in this report.

## Verification

- Go: domain allowlist and certificate/hostname validation tests passed.
- Gradle: assembleDebug, assembleDebugAndroidTest, testDebugUnitTest (106 tests, 0 failures), lintDebug succeeded.
- Ordinary YouTube shell probe on device: visitor HTTP 200, search HTTP 200 via H3; 21 videoRenderer entries. Player API ordinary www.youtube.com HTTP 200, OK, ten plain audio formats, actual 206 bytes 0–15/10271496. No request to music.youtube.com.
- Initial background instrument run: Android reported no active network; netpolicy showed APP_BACKGROUND. No policy altered. Repeat started foreground activity, confirmed network available.
- Final real app instrumentation: result PASS. The ordinary YouTube search returned 20 playable rows. Resolved CC BY Big Buck Bunny (aqz-KE-bpKQ), audio duration 634624 ms. Actual Media3/ExoPlayer playback advanced to 1554 ms. Shared cache/offline-copy path completed 10271496 bytes. API and media logs reported H3 HTTP/3.0, status 200/206.
- Smoke test audio muted at player level only. No account login, no permanent phone settings changes. User's normal VK/Yandex modules untouched.

Results do not establish reliability for every provider, video, long background playback or Google signed-in library. The field test APK is a debug variant and can coexist with a production release.

Key log milestones:
FOREGROUND_NETWORK=true
SEARCH rows=20
STREAM_RESOLVED duration=634624
PLAYING position_ms=1554
DOWNLOAD bytes=10271496
INSTRUMENTATION_RESULT result=PASS
