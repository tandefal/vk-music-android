# MusicHub 0.6.4 — tests on 23.12.2026

- Official ByeDPI v0.17.3 ARM64 executable: asset archive SHA-256 matches GitHub. On-device help invocation succeeded. APK contains libbyedpi.so and no libhydra_transport.so; no VpnService added. Old HYDRA research remains in D:/agents/HYDRA and Git history.
- Updated configs directly from the published ByeByeDPI list with whitelist validation: 37 compatible strategies accepted and saved.
- Two physical debug smoke tests on Xiaomi Android 15 ARM64 on Wi-Fi: 20 search rows, playback position 1931 ms and 2004 ms, respectively; each downloaded 10271496 bytes of openly licensed Big Buck Bunny audio. Actual byte ranges 206 received with official ByeDPI. No proxy processes remaining after test.
- Android default-network VPN detection fixed; another user's/work-profile/second-space VPN is not a reason to disable this app's transport. Active VPN uses ordinary HTTPS. Unit test covers routing decision, compatible configuration parsing and rejected listener/file options, selection rotation, exact audio range validation. Real second-space VPN/standalone-app coexistence and mobile network are not verified on this SIM-less phone.
- Real carrier restrictions can still make playback fail; no universal guarantee.
- VK and Yandex Music source code and transport remain unchanged.

- Playback progress follow-up: 113 JVM tests passed (including isolated attempt state and exhausted-configuration error propagation). Xiaomi Wi-Fi smoke test confirmed actual attempt state appeared and cleared, 20 search rows, playback advanced 1816 ms, and full audio download of 10271496 bytes. Kiosk restored and no local proxy process remained. Mobile data and the failure banner on a real filtered connection remain unverified.

## 0.6.5 — configuration warning and list-loading status

- 114 JVM tests passed, including absent, invalid and valid downloaded configuration lists. Lint and debug APK build succeeded.
- Xiaomi Android 15 Wi-Fi instrumentation: persisted warning state changed from 0 to 37 strategies on refresh, chart published and cleared loading/attempt state and returned 19 rows, search returned 20, playback advanced 1757 ms, full audio download 10271496 bytes. Kiosk remained locked. Tests exercised the same state consumed by the UI; physical screen layout and a real mobile-network transition were not checked.
