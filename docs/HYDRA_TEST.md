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

## 0.6.3 — полевые тесты мобильных сетей

После сообщения пользователя (поиск и списки YouTube на мобильной сети работают, воспроизведение не запускается) перенесён механизм обучения из HYDRA-X Lab. API и медиа оцениваются отдельно; профили генерируют допустимые вариации транспорта, адресного семейства, размера пакета, фрагментации и параметров TLS. Выбор сохраняется локально по приблизительному отпечатку сети, а параллельные процессы синхронизируют записи истории. Каждый медиа-запрос проверяет полный ограниченный диапазон до выдачи данных, а размер следующего блока автоматически меняется (64–512 КиБ). При сбое используется следующий измеренный/генерируемый профиль; серверные отказы не считаются доказательством DPI. Используются адреса системного DNS Android, включая доступные IPv6/DNS64, а при необходимости только объявленный сервером альтернативный CDN. VPN: обнаружение Android VPN отключает HYDRA для новых запросов YouTube; используется обычный HTTPS через системную сеть. VK и Яндекс не изменены.

Проверено: Go unit tests (адаптация после деградации, история после перезапуска, конкурентная запись, IPv6, валидация TLS и точного диапазона), Gradle testDebugUnitTest/lintDebug/assembleDebug/assembleDebugAndroidTest. Два физических теста на Xiaomi Android 15/ARM64 Wi‑Fi: поиск 20 строк, ExoPlayer 1526 и 1586 мс; каждое полное скачивание 10,271,496 байт. История после первого теста 4 медиа-профиля / 26 испытаний / 25 успешных; после повторного запуска 6 / 50 / 49. Автоматически исследованы четыре измерения параметров; зафиксирован успешный переключатель после неудачной попытки. Реальная мобильная сеть не проверена (тестовый телефон без SIM), реальный VPN не подключался; ветка отключения проверена модульным тестом. Результат на иных сетях остаётся экспериментальным.
