# Карта проекта

Личное Android-приложение с нативным интерфейсом для музыки ВКонтакте. Будущие разделы, например сообщения, смогут использовать общую сессию VK.

**Текущая стадия** — опубликован v0.2.9 с вкладкой «Загрузки», именем «Мой VK» и адаптивной иконкой. Приложение использует Kotlin, Compose, Material 3, Android WebView и AndroidX WebKit, минимум Android 8.0 (API 26). Стабильность онлайн-автоперехода с выключенным экраном остаётся открытым вопросом. [Последний опубликованный выпуск](https://github.com/tandefal/vk-music-android/releases/tag/v0.2.9)

В ветке `redesign` — новый интерфейс по референсу, действия с треком в плеере, перемешивание, автозагрузка и раздел загрузок в настройках. Ветка не выпущена, автозагрузка на телефоне ещё не проверена.

## Существующие файлы

| Путь | Назначение |
|---|---|
| [README.md](README.md) | Пользовательское описание функций, установки и обновления |
| [AGENTS.md](AGENTS.md) | Постоянные правила работы и обновления документации |
| [PROJECT_MAP.md](PROJECT_MAP.md) | Фактическое состояние и навигация |
| [docs/IMPLEMENTATION_PLAN.md](docs/IMPLEMENTATION_PLAN.md) | Требования, наблюдения, архитектура, критерии допуска и этапы |
| [settings.gradle.kts](settings.gradle.kts), [app/build.gradle.kts](app/build.gradle.kts) | Единственный модуль `app`, версии сборки, SDK и зависимости |
| [gradlew.bat](gradlew.bat), [gradlew](gradlew) | Gradle Wrapper 8.13. Сборка и проверки на Windows с JDK 17 и Android SDK 36 — `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` |
| [AndroidManifest.xml](app/src/main/AndroidManifest.xml) | Разрешения на интернет и установку обновлений, FileProvider и точка входа приложения `local.vkprototype` |
| [MainActivity.kt](app/src/main/java/local/vkprototype/ui/MainActivity.kt), [MusicScreen.kt](app/src/main/java/local/vkprototype/ui/MusicScreen.kt) | Подключение сервиса, нижняя навигация «Моя музыка», «Чарт», «Загрузки», «Поиск», шапка с настройками, действия трека, подтверждения и уведомления |
| [Theme.kt](app/src/main/java/local/vkprototype/ui/Theme.kt), [Icons.kt](app/src/main/java/local/vkprototype/ui/Icons.kt) | Светлая и тёмная палитры, типографика, формы и векторные иконки Material Symbols |
| [Tracks.kt](app/src/main/java/local/vkprototype/ui/Tracks.kt), [Player.kt](app/src/main/java/local/vkprototype/ui/Player.kt) | Строка трека с обложкой и отметкой загрузки, списки, заглушки состояний, мини-плеер и полноэкранный плеер |
| [Settings.kt](app/src/main/java/local/vkprototype/ui/Settings.kt) | Экран настроек |
| [data/Settings.kt](app/src/main/java/local/vkprototype/data/Settings.kt) | Общее хранилище DataStore для темы и автозагрузки |
| [ic_launcher.xml](app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml), [app/src/debug](app/src/debug) | Адаптивный значок приложения. Отладочная сборка ставится рядом с релизом как «Мой VK (тест)» |
| [VkWebSession.kt](app/src/main/java/local/vkprototype/vkweb/VkWebSession.kt) | WebView, видимый только при входе, прямая загрузка коллекции, штатный выход VK в фоне, команды плеера и обработка ошибок |
| [VkAdBlock.kt](app/src/main/java/local/vkprototype/vkweb/VkAdBlock.kt), [правила](app/src/main/assets/vk-adblock.txt) | Фильтр запросов музыкального WebView на базе adblock-client и AdGuard Russian filter |
| [VkPlayerCommand.kt](app/src/main/java/local/vkprototype/vkweb/VkPlayerCommand.kt) | DOM-команды и чтение доступных действий мобильного плеера VK |
| [VkMusic.kt](app/src/main/java/local/vkprototype/vkweb/VkMusic.kt) | Скрипт снимка музыкального раздела VK с обложками строк и позицией по ползунку VK, разбор пакета нативным клиентом. |
| [VkCollectionAction.kt](app/src/main/java/local/vkprototype/vkweb/VkCollectionAction.kt) | Действия со строками мобильного VK, проверка сохранённых треков и подтверждение изменений коллекции |
| [VkOfflineDownload.kt](app/src/main/java/local/vkprototype/vkweb/VkOfflineDownload.kt) | Получение DASH-манифеста выбранной записи без запуска веб-плеера и загрузка целого аудиообъекта |
| [OfflineLibrary.kt](app/src/main/java/local/vkprototype/data/OfflineLibrary.kt), [OfflinePlayer.kt](app/src/main/java/local/vkprototype/playback/OfflinePlayer.kt) | Хранение раздела «Загрузки» во внутренней папке приложения, локальное воспроизведение через `MediaPlayer` |
| [PlaybackProbeService.kt](app/src/main/java/local/vkprototype/playback/PlaybackProbeService.kt), [TrackArtwork.kt](app/src/main/java/local/vkprototype/data/TrackArtwork.kt) | Владелец WebView и локального плеера. Общая MediaSession и уведомление `mediaPlayback` для управления из шторки и с экрана блокировки. Сервис скачивает однозначно определённый играющий трек при включённой автозагрузке и повторяет неудачную попытку один раз. Обложки для системного и экранного плееров и списков загружает общий декодер с кэшем в памяти |
| [AppRelease.kt](app/src/main/java/local/vkprototype/data/AppRelease.kt), [android.yml](.github/workflows/android.yml) | Манифест обновления, скачивание и проверка APK, сборка, подпись и выпуск APK из тега |
| [UpdateFileProvider.kt](app/src/main/java/local/vkprototype/data/UpdateFileProvider.kt), [update_file_paths.xml](app/src/main/res/xml/update_file_paths.xml) | Временный доступ системного установщика к APK в кэше приложения |
| [AppNotice.kt](app/src/main/java/local/vkprototype/data/AppNotice.kt) | Отдельное событие для каждого показа сообщения плеера или интерфейса |
| [app/src/test](app/src/test) | Модульные проверки музыкальных снимков, склонения числа треков, манифеста и контрольной суммы обновления |

## Навигатор

| Задача | Раздел плана |
|---|---|
| Вход, выход, сессия и будущие сообщения | [Сессия и WebView](docs/IMPLEMENTATION_PLAN.md#сессия-и-webview) |
| Коллекция, поиск, чарт и мост | [Веб-адаптер](docs/IMPLEMENTATION_PLAN.md#веб-адаптер) |
| Плеер и фоновая работа | [Плеер и сервис](docs/IMPLEMENTATION_PLAN.md#плеер-и-сервис) |
| Загрузки и локальный плеер | [Офлайн](docs/IMPLEMENTATION_PLAN.md#офлайн) |
| Навигация, настройки и хранение | [Интерфейс и данные](docs/IMPLEMENTATION_PLAN.md#интерфейс-и-данные) |
| Проверки, сборка APK и релизы | [Проверка и выпуск](docs/IMPLEMENTATION_PLAN.md#проверка-и-выпуск) |

Отладочный APK собирается в `app/build/outputs/apk/debug/app-debug.apk` с пакетом `local.vkprototype.debug` и именем «Мой VK (тест)». Выпуск называется «Мой VK».
