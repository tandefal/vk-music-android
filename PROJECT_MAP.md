# Карта проекта

Личное Android-приложение с нативным интерфейсом для музыки ВКонтакте. Раздел сообщений в приложение не входит.

**Текущая стадия** — опубликован v0.2.11 с возвращённым эквалайзером, отменой поиска, сбросом кэша списков и удалением всех загрузок. Автозагрузка ограничена «Моей музыкой» и не скачивает трек повторно. Приложение переименовано в «VK Music» с новым значком. На телефоне выпуск не проверялся. В работе 0.2.12: приложение открывается на «Главной» с VK Миксом — бесконечным потоком рекомендаций VK с настройками настроения, узнаваемости и языка на фоне, который пульсирует в такт басам. Кнопка «+» добавляет трек в «Мою музыку», а «✓» убирает его оттуда. Микс на телефоне не проверялся. Приложение использует Kotlin, Compose, Material 3, Android WebView и AndroidX WebKit, минимум Android 8.0 (API 26). Стабильность онлайн-автоперехода с выключенным экраном остаётся открытым вопросом. [Последний опубликованный выпуск](https://github.com/tandefal/vk-music-android/releases/tag/v0.2.11)

## Существующие файлы

| Путь | Назначение |
|---|---|
| [README.md](README.md), [docs/screenshots](docs/screenshots) | Пользовательское описание функций, установки и обновления, скриншоты интерфейса |
| [AGENTS.md](AGENTS.md) | Постоянные правила работы и обновления документации |
| [PROJECT_MAP.md](PROJECT_MAP.md) | Фактическое состояние и навигация |
| [docs/IMPLEMENTATION_PLAN.md](docs/IMPLEMENTATION_PLAN.md) | Требования, наблюдения, архитектура, критерии допуска и этапы |
| [settings.gradle.kts](settings.gradle.kts), [app/build.gradle.kts](app/build.gradle.kts) | Единственный модуль `app`, версии сборки, SDK и зависимости |
| [gradlew.bat](gradlew.bat), [gradlew](gradlew) | Gradle Wrapper 8.13. Сборка и проверки на Windows с JDK 17 и Android SDK 36 — `.\gradlew.bat testDebugUnitTest lintDebug assembleDebug` |
| [AndroidManifest.xml](app/src/main/AndroidManifest.xml) | Разрешения на интернет и установку обновлений, FileProvider и точка входа приложения `local.vkprototype` |
| [MainActivity.kt](app/src/main/java/local/vkprototype/ui/MainActivity.kt), [MusicScreen.kt](app/src/main/java/local/vkprototype/ui/MusicScreen.kt) | Подключение сервиса, нижняя навигация «Главная», «Моя музыка», «Чарт», «Загрузки», «Поиск», шапка с настройками, действия трека, подтверждения, окно ожидания поиска с отменой и уведомления. Текущий трек отмечается во всех вкладках |
| [Theme.kt](app/src/main/java/local/vkprototype/ui/Theme.kt), [Icons.kt](app/src/main/java/local/vkprototype/ui/Icons.kt) | Светлая и тёмная палитры, типографика, формы и векторные иконки Material Symbols |
| [Tracks.kt](app/src/main/java/local/vkprototype/ui/Tracks.kt), [Player.kt](app/src/main/java/local/vkprototype/ui/Player.kt) | Строка трека с обложкой и отметкой загрузки, списки, заглушки состояний, мини-плеер и полноэкранный плеер |
| [Settings.kt](app/src/main/java/local/vkprototype/ui/Settings.kt), [Equalizer.kt](app/src/main/java/local/vkprototype/ui/Equalizer.kt) | Экран настроек со сбросом кэша списков и удалением всех загрузок, шторка эквалайзера |
| [Mix.kt](app/src/main/java/local/vkprototype/ui/Mix.kt) | «Главная»: VK Микс на фоне, пульсирующем в такт басам играющего трека, кнопка запуска, карточка играющего трека и шторка настроек микса |
| [data/Settings.kt](app/src/main/java/local/vkprototype/data/Settings.kt), [EqualizerSettings.kt](app/src/main/java/local/vkprototype/data/EqualizerSettings.kt) | Общее хранилище DataStore для темы, автозагрузки, эквалайзера и настроек микса, полосы и пресеты эквалайзера |
| [ic_launcher.xml](app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml), [app/src/debug](app/src/debug) | Адаптивный значок приложения: две ноты на синем градиенте и монохромный слой для тематических значков. Отладочная сборка ставится рядом с релизом как «VK Music (тест)» |
| [VkWebSession.kt](app/src/main/java/local/vkprototype/vkweb/VkWebSession.kt) | WebView для входа и изменений коллекции, сессия нативных запросов списков, аудио и микса, отмена поиска, сброс кэша, выход из VK и обработка ошибок |
| [VkAdBlock.kt](app/src/main/java/local/vkprototype/vkweb/VkAdBlock.kt), [правила](app/src/main/assets/vk-adblock.txt) | Фильтр запросов музыкального WebView на базе adblock-client и AdGuard Russian filter |
| [VkPlayerCommand.kt](app/src/main/java/local/vkprototype/vkweb/VkPlayerCommand.kt) | Команды нативного плеера и MediaSession |
| [MusicListCache.kt](app/src/main/java/local/vkprototype/vkweb/MusicListCache.kt) | Минутный кэш коллекции и чарта с интервалом повтора после ошибки. «Моя музыка» перезагружается после каждой попытки её изменить, а изменения из приложения минуту держатся поверх ответа VK. Весь кэш сбрасывается из настроек. Выдача поиска хранится для отображения до следующего поиска |
| [VkMusicListClient.kt](app/src/main/java/local/vkprototype/vkweb/VkMusicListClient.kt) | Нативные запросы коллекции, чарта, поиска и VK Микса с сессией VK, без навигации WebView |
| [VkMix.kt](app/src/main/java/local/vkprototype/vkweb/VkMix.kt) | Разбор настроек VK Микса, правила выбора вариантов и параметр `options` для запросов микса |
| [VkMusic.kt](app/src/main/java/local/vkprototype/vkweb/VkMusic.kt) | Скрипт снимка музыкального раздела VK с обложками строк и прогрессом аудиоэлемента, разбор пакета нативным клиентом. |
| [VkCollectionAction.kt](app/src/main/java/local/vkprototype/vkweb/VkCollectionAction.kt) | Действия со строками мобильного VK, проверка сохранённых треков и подтверждение изменений коллекции. Трек микса добавляется из выдачи поиска VK |
| [VkOfflineDownload.kt](app/src/main/java/local/vkprototype/vkweb/VkOfflineDownload.kt) | Нативная проверка DASH-манифеста, загрузка полного аудиообъекта и обложки |
| [OfflineLibrary.kt](app/src/main/java/local/vkprototype/data/OfflineLibrary.kt), [NativePlayer.kt](app/src/main/java/local/vkprototype/playback/NativePlayer.kt) | Хранение постоянных «Загрузок» и воспроизведение через `MediaPlayer` с эквалайзером Android audiofx. Временные файлы онлайн-треков находятся в каталоге кэша и удаляются при смене трека или остановке |
| [Beats.kt](app/src/main/java/local/vkprototype/playback/Beats.kt) | Ритм для фона микса: файл играющего трека декодируется через `MediaCodec`, громкость басов считается 50 раз в секунду, и её рост отмечает удары. Разрешение на запись звука не нужно |
| [PlaybackProbeService.kt](app/src/main/java/local/vkprototype/playback/PlaybackProbeService.kt), [TrackArtwork.kt](app/src/main/java/local/vkprototype/data/TrackArtwork.kt) | Владелец нативного онлайн- и офлайн-плеера, очереди и WebView для сессии VK. Общая MediaSession и уведомление `mediaPlayback` для управления из шторки и с экрана блокировки. При включённой автозагрузке сервис копирует в «Загрузки» уже скачанный файл играющего трека из «Моей музыки». Трек, уже сохранённый в «Загрузках», играет из файла без повторной загрузки. Микс начинается с первой порции треков и в конце очереди запрашивает следующую. Обложки для системного и экранного плееров и списков загружает общий декодер с кэшем в памяти |
| [AppRelease.kt](app/src/main/java/local/vkprototype/data/AppRelease.kt), [android.yml](.github/workflows/android.yml) | Манифест обновления, скачивание и проверка APK, сборка, подпись и выпуск APK из тега |
| [UpdateFileProvider.kt](app/src/main/java/local/vkprototype/data/UpdateFileProvider.kt), [update_file_paths.xml](app/src/main/res/xml/update_file_paths.xml) | Временный доступ системного установщика к APK в кэше приложения |
| [app/src/test](app/src/test) | Модульные проверки музыкальных снимков, кэша списков, настроек эквалайзера и микса, разбора ритма, склонения числа треков, манифеста и контрольной суммы обновления |

## Навигатор

| Задача | Раздел плана |
|---|---|
| Вход, выход, сессия и будущие сообщения | [Сессия и WebView](docs/IMPLEMENTATION_PLAN.md#сессия-и-webview) |
| Коллекция, поиск, чарт, микс и мост | [Веб-адаптер](docs/IMPLEMENTATION_PLAN.md#веб-адаптер) |
| Плеер и фоновая работа | [Плеер и сервис](docs/IMPLEMENTATION_PLAN.md#плеер-и-сервис) |
| Загрузки и локальный плеер | [Офлайн](docs/IMPLEMENTATION_PLAN.md#офлайн) |
| Навигация, настройки и хранение | [Интерфейс и данные](docs/IMPLEMENTATION_PLAN.md#интерфейс-и-данные) |
| Проверки, сборка APK и релизы | [Проверка и выпуск](docs/IMPLEMENTATION_PLAN.md#проверка-и-выпуск) |

Отладочный APK собирается в `app/build/outputs/apk/debug/app-debug.apk` с пакетом `local.vkprototype.debug` и именем «VK Music (тест)». Выпуск называется «VK Music».
