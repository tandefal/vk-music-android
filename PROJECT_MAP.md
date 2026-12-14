# Карта проекта

Личное Android-приложение с нативным интерфейсом для музыки ВКонтакте и, если включить модуль, Яндекс Музыки. Раздел сообщений в приложение не входит.

**Текущая стадия** — [v0.3.0](https://github.com/tandefal/vk-music-android/releases/tag/v0.3.0). Плеер сначала ищет сохранённый трек, затем при необходимости запускает поток через Media3 ExoPlayer. Чарт загружается как плейлист, «Моя музыка» — по страницам каталога VK. На «Главной» открывается VK Микс с настройками настроения, узнаваемости и языка. Приложение использует Kotlin, Compose, Material 3, Android WebView и AndroidX WebKit, минимум Android 8.0 (API 26). В ветке `yandex-music` собрана тестовая версия модуля Яндекс Музыки. В неё входят вход через Яндекс ID, «Моя музыка» с «Мне нравится» и плейлистами, Моя волна, чарт, поиск, лайки и загрузки. Треки Яндекса тоже играют потоком. Первую сборку проверили на телефоне: воспроизведение, лайк и переключатель сервиса работают.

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
| [MainActivity.kt](app/src/main/java/local/vkprototype/ui/MainActivity.kt), [MusicScreen.kt](app/src/main/java/local/vkprototype/ui/MusicScreen.kt) | Подключение сервиса, нижняя навигация «Главная», «Моя музыка», «Чарт», «Загрузки», «Поиск», шапка с настройками, действия трека, подтверждения, окно ожидания поиска с отменой и уведомления. Текущий трек отмечается во всех вкладках. При включённом модуле Яндекса здесь же переключатель «VK \| Яндекс», вкладки Яндекса с карточками плейлистов и окно входа |
| [Theme.kt](app/src/main/java/local/vkprototype/ui/Theme.kt), [Icons.kt](app/src/main/java/local/vkprototype/ui/Icons.kt) | Светлая и тёмная палитры, типографика, формы, векторные иконки Material Symbols и сердца Material Icons для лайков Яндекса |
| [Tracks.kt](app/src/main/java/local/vkprototype/ui/Tracks.kt), [Player.kt](app/src/main/java/local/vkprototype/ui/Player.kt) | Строка трека с обложкой и отметкой загрузки, списки, заглушки состояний, мини-плеер и полноэкранный плеер. Значок сервиса на обложке мини-плеера, в шапке полноэкранного плеера и в «Загрузках». В шапке полноэкранного плеера видно, что играет: плейлист, «Мне нравится», волна, микс, чарт, поиск или «Загрузки» |
| [Settings.kt](app/src/main/java/local/vkprototype/ui/Settings.kt), [Equalizer.kt](app/src/main/java/local/vkprototype/ui/Equalizer.kt) | Экран настроек со сбросом кэша списков, удалением всех загрузок и проверкой списков и потока в debug, разделом «Яндекс Музыка» с включением модуля, входом и выходом, шторка эквалайзера |
| [Mix.kt](app/src/main/java/local/vkprototype/ui/Mix.kt) | «Главная»: VK Микс или Моя волна Яндекса на фоне, пульсирующем в такт басам играющего трека, кнопка запуска, карточка играющего трека, переключатель сервиса под ней и шторка настроек VK Микса |
| [data/Settings.kt](app/src/main/java/local/vkprototype/data/Settings.kt), [EqualizerSettings.kt](app/src/main/java/local/vkprototype/data/EqualizerSettings.kt) | Общее хранилище DataStore для темы, автозагрузки, эквалайзера, настроек микса, включения модуля Яндекса, выбранного сервиса и токена Яндекса; полосы и пресеты эквалайзера |
| [ic_launcher.xml](app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml), [mipmap-*dpi](app/src/main/res/mipmap-xxxhdpi), [app/src/debug](app/src/debug) | Адаптивный значок приложения: кот в наушниках на фиолетовом градиенте. Кот и монохромный слой для тематических значков лежат PNG по плотностям, фон — вектор. Отладочная сборка ставится рядом с релизом как «MusicHub (тест)» |
| [VkWebSession.kt](app/src/main/java/local/vkprototype/vkweb/VkWebSession.kt) | WebView для входа и изменений коллекции, сессия нативных запросов списков, аудио и микса, отмена поиска, сброс кэша, выход из VK и обработка ошибок |
| [VkAdBlock.kt](app/src/main/java/local/vkprototype/vkweb/VkAdBlock.kt), [правила](app/src/main/assets/vk-adblock.txt) | Фильтр запросов музыкального WebView на базе adblock-client и AdGuard Russian filter |
| [VkPlayerCommand.kt](app/src/main/java/local/vkprototype/vkweb/VkPlayerCommand.kt) | Команды нативного плеера и MediaSession |
| [MusicListCache.kt](app/src/main/java/local/vkprototype/vkweb/MusicListCache.kt) | Минутный кэш коллекции и чарта с интервалом повтора после ошибки. «Моя музыка» перезагружается после каждой попытки её изменить, а изменения из приложения минуту держатся поверх ответа VK. Весь кэш сбрасывается из настроек. Крестик очищает поле, запрос и результаты. Выдача также очищается при новом поиске, переходе с поиска на другую вкладку или в настройки. Открытие плеера сохраняет поиск |
| [VkMusicListClient.kt](app/src/main/java/local/vkprototype/vkweb/VkMusicListClient.kt) | Страницы каталога «Моя музыка» с курсором VK, чарт через один запрос плейлиста, поиск, VK Микс и получение источника трека |
| [VkMix.kt](app/src/main/java/local/vkprototype/vkweb/VkMix.kt) | Разбор настроек VK Микса, правила выбора вариантов и параметр `options` для запросов микса |
| [VkMusic.kt](app/src/main/java/local/vkprototype/vkweb/VkMusic.kt) | Скрипт снимка музыкального раздела VK с обложками строк и прогрессом аудиоэлемента, разбор пакета нативным клиентом. |
| [VkCollectionAction.kt](app/src/main/java/local/vkprototype/vkweb/VkCollectionAction.kt) | Действия со строками мобильного VK, проверка сохранённых треков и подтверждение изменений коллекции. Трек микса добавляется из выдачи поиска VK |
| [VkOfflineDownload.kt](app/src/main/java/local/vkprototype/vkweb/VkOfflineDownload.kt) | Проверка DASH-манифеста и выбор источника MP4 для потока и скачивания. Сохранение полного файла и обложки. Общий загрузчик файлов проверяет тип и размер и следует редиректам только на разрешённые хосты |
| [OfflineLibrary.kt](app/src/main/java/local/vkprototype/data/OfflineLibrary.kt), [NativePlayer.kt](app/src/main/java/local/vkprototype/playback/NativePlayer.kt) | Хранение постоянных «Загрузок» и воспроизведение через Media3 ExoPlayer с эквалайзером Android audiofx. При запуске удаляются служебные каталоги прерванных загрузок и удалений. Онлайн-трек VK или Яндекса играет по сети с буферизацией без предварительной загрузки целиком |
| [Beats.kt](app/src/main/java/local/vkprototype/playback/Beats.kt) | Ритм для фона Микса. Для потока `TeeAudioProcessor` передаёт декодированные сэмплы измерителю басов, для сохранённого файла используется `MediaCodec`. Разрешение на запись звука не нужно |
| [PlaybackProbeService.kt](app/src/main/java/local/vkprototype/playback/PlaybackProbeService.kt), [TrackArtwork.kt](app/src/main/java/local/vkprototype/data/TrackArtwork.kt) | Владелец нативного онлайн- и офлайн-плеера, очереди и WebView для сессии VK. Общая MediaSession и уведомление `mediaPlayback` для управления из шторки и с экрана блокировки. При включённой автозагрузке сервис отдельно скачивает в фоне играющий трек из «Моей музыки». Трек, уже сохранённый в «Загрузках», играет из файла без повторной загрузки. Сервис учитывает паузу при подгрузке очереди, синхронизирует её с изменениями коллекции и хранит до 100 треков Микса. Обложки VK и Яндекса для системного и экранного плееров и списков загружает общий декодер с кэшем в памяти. Строки с ключом `ym:` сервис передаёт модулю Яндекса: очередь, Моя волна, поток и загрузка. Выключение модуля останавливает трек Яндекса |
| [YandexMusicClient.kt](app/src/main/java/local/vkprototype/ymusic/YandexMusicClient.kt), [YandexMusic.kt](app/src/main/java/local/vkprototype/ymusic/YandexMusic.kt), [Yandex.kt](app/src/main/java/local/vkprototype/ui/Yandex.kt) | Модуль Яндекс Музыки. Здесь запросы неофициального API, разбор треков и плейлистов, подписанная ссылка на MP3 для потока и загрузки и токен из ссылки входа. Состояние аккаунта хранит токен в DataStore и кэширует списки на минуту. Оно ведёт «Мне нравится», плейлисты, Мою волну и лайки. Сюда же входят окно входа Яндекс ID, переключатель сервиса, карточки плейлистов с обложками и значок сервиса |
| [AppRelease.kt](app/src/main/java/local/vkprototype/data/AppRelease.kt), [android.yml](.github/workflows/android.yml) | Манифест обновления, скачивание и проверка APK, сборка, подпись и выпуск APK из тега |
| [UpdateFileProvider.kt](app/src/main/java/local/vkprototype/data/UpdateFileProvider.kt), [update_file_paths.xml](app/src/main/res/xml/update_file_paths.xml) | Временный доступ системного установщика к APK в кэше приложения |
| [app/src/test](app/src/test) | Модульные проверки музыкальных снимков, кэша списков, очереди, очистки незавершённых загрузок, настроек эквалайзера и микса, разбора ритма, склонения числа треков, манифеста и контрольной суммы обновления, ответов Яндекс Музыки, обложек плейлистов, ссылки на MP3 и токена входа |

## Навигатор

| Задача | Раздел плана |
|---|---|
| Вход, выход, сессия и будущие сообщения | [Сессия и WebView](docs/IMPLEMENTATION_PLAN.md#сессия-и-webview) |
| Коллекция, поиск, чарт, микс и мост | [Веб-адаптер](docs/IMPLEMENTATION_PLAN.md#веб-адаптер) |
| Плеер и фоновая работа | [Плеер и сервис](docs/IMPLEMENTATION_PLAN.md#плеер-и-сервис) |
| Загрузки и локальный плеер | [Офлайн](docs/IMPLEMENTATION_PLAN.md#офлайн) |
| Навигация, настройки и хранение | [Интерфейс и данные](docs/IMPLEMENTATION_PLAN.md#интерфейс-и-данные) |
| Модуль Яндекс Музыки: вход, списки, волна и аудио | [Яндекс Музыка](docs/IMPLEMENTATION_PLAN.md#яндекс-музыка) |
| Проверки, сборка APK и релизы | [Проверка и выпуск](docs/IMPLEMENTATION_PLAN.md#проверка-и-выпуск) |

Отладочный APK собирается в `app/build/outputs/apk/debug/app-debug.apk` с пакетом `local.vkprototype.debug` и именем «MusicHub (тест)». Если есть неотслеживаемый `app/debug.keystore`, Gradle подписывает им отладочную сборку, и новая ставится поверх прошлой. Выпуск называется «MusicHub», файл выпуска по-прежнему `vk-music.apk`.
