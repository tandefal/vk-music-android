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

## 26.12.2026 — повторная проверка входа и обновлений

- В Android 36 x86_64 (одноразовый read-only эмулятор) временно проверен официальный ByeDPI v0.17.3 x86_64, архив которого совпал с опубликованным SHA-256. Нативный SOCKS с именем accounts.google.com вернул ошибку 04, с IP из Android DNS установил TLS 1.3. Поэтому в приложение добавлен локальный HTTPS CONNECT-адаптер с разрешением имён через активную сеть Android, разрешёнными доменами Google/YouTube и передачей числовых адресов в SOCKS. В APK по-прежнему только исходный ARM64 ByeDPI.
- В финальной APK на том же эмуляторе кнопка «Войти в YouTube» открыла настоящую форму Google (HTTP 302 пробы, до семи установленных локальных соединений с ByeDPI). После «К музыке» исчезли оба слушающих порта и процесс ByeDPI, настройки остались доступны. Реальные логин, пароль и редирект после входа не проверялись. Независимая проба YouTube generate_204 на сети эмулятора давала тайм-аут, поэтому не блокирует форму Google; prior API-конфигурация остаётся предпочтительной.
- 152 модульных теста Android без ошибок, lintDebug и assembleDebug прошли. Кнопка «Проверить обновление» после закрытия входа показала «Обновлений нет» в версии 0.9.0. Полные APK и EXE выпуска скачаны по старому и новому адресу GitHub, все четыре SHA-256 совпали с манифестами. В Windows-коде изменены только две строки адресов; сборка Windows не запускалась (Docker не запущен).
