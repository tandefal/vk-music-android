package local.vkprototype.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.withResumed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import local.vkprototype.BuildConfig
import local.vkprototype.data.AvailableRelease
import local.vkprototype.data.EqualizerSettings
import local.vkprototype.data.OfflineTrack
import local.vkprototype.data.autoDownloadKey
import local.vkprototype.data.downloadReleaseApk
import local.vkprototype.data.mixLabelKey
import local.vkprototype.data.mixOptionsKey
import local.vkprototype.data.readLatestRelease
import local.vkprototype.data.settingsStore
import local.vkprototype.data.themeKey
import local.vkprototype.playback.PlaybackProbeService
import local.vkprototype.vkweb.MixSelection
import local.vkprototype.vkweb.MixSettings
import local.vkprototype.vkweb.MusicRow
import local.vkprototype.vkweb.MusicSource
import local.vkprototype.vkweb.OnlinePlayer
import local.vkprototype.vkweb.VkPlayerCommand
import local.vkprototype.vkweb.label
import local.vkprototype.vkweb.mixOptions
import local.vkprototype.vkweb.selection
import org.json.JSONException
import java.io.File
import java.io.IOException

private enum class Section(val title: String, val icon: ImageVector, val source: MusicSource?) {
    MIX("Главная", AppIcons.Home, MusicSource.MIX),
    COLLECTION("Моя музыка", AppIcons.MusicNote, MusicSource.COLLECTION),
    CHART("Чарт", AppIcons.BarChart, MusicSource.CHART),
    DOWNLOADS("Загрузки", AppIcons.Download, null),
    SEARCH("Поиск", AppIcons.Search, MusicSource.SEARCH),
}

@Composable
internal fun MusicScreen(owner: PlaybackProbeService?, lifecycle: Lifecycle) {
    val uiContext = LocalContext.current
    val context = uiContext.applicationContext
    val preferences by remember(context) { context.settingsStore.data.catch { emit(emptyPreferences()) } }
        .collectAsState(emptyPreferences())
    val theme = preferences[themeKey] ?: "Системная"
    val autoDownload = preferences[autoDownloadKey] == true
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val dark = theme == "Тёмная" || (theme == "Системная" && isSystemInDarkTheme())
    LaunchedEffect(dark) {
        val window = (uiContext as? Activity)?.window ?: return@LaunchedEffect
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
    val session = owner?.session
    val nativePlayer = owner?.player
    val localTrack = owner?.currentDownload
    val player = nativePlayer?.state
    val favorites = owner?.favorites.orEmpty()
    val loginInProgress = session?.loginInProgress == true
    val loginRequired = session?.loginRequired == true
    val signingOut = session?.signingOut == true
    val savedStates = rememberSaveableStateHolder()
    var source by rememberSaveable { mutableStateOf(MusicSource.MIX) }
    var favoritesSelected by rememberSaveable { mutableStateOf(false) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var mixSettingsOpen by rememberSaveable { mutableStateOf(false) }
    var mixSettings by remember { mutableStateOf<MixSettings?>(null) }
    var mixSettingsFailed by remember { mutableStateOf(false) }
    var mixSettingsAttempt by remember { mutableIntStateOf(0) }
    val showLogin = loginInProgress && session?.loginPageVisible == true && !settingsOpen && !favoritesSelected
    var showPlayer by rememberSaveable { mutableStateOf(false) }
    var equalizerOpen by rememberSaveable { mutableStateOf(false) }
    var clearDownloadsOpen by remember { mutableStateOf(false) }
    var draft by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var notice by remember { mutableStateOf<String?>(null) }
    var pendingRemoval by remember(session) { mutableStateOf<MusicRow?>(null) }
    var pendingOfflineRemoval by remember { mutableStateOf<OfflineTrack?>(null) }
    var generation by remember { mutableIntStateOf(0) }
    var availableRelease by remember { mutableStateOf<AvailableRelease?>(null) }
    var checkingRelease by remember { mutableStateOf(false) }

    var downloadProgress by remember { mutableStateOf<Int?>(null) }
    var updateApkPath by rememberSaveable { mutableStateOf<String?>(null) }
    val section = if (favoritesSelected) Section.DOWNLOADS else Section.entries.first { it.source == source }

    fun openUpdateInstaller() {
        val apk = updateApkPath?.let(::File)
        if (apk?.isFile != true) {
            updateApkPath = null
            notice = "Файл обновления недоступен. Скачайте его снова"
            return
        }
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
            uiContext.startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
        } catch (_: ActivityNotFoundException) {
            notice = "Установщик Android недоступен"
        } catch (_: SecurityException) {
            notice = "Android заблокировал запуск установки"
        }
    }

    val allowUpdateInstall = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (context.packageManager.canRequestPackageInstalls()) openUpdateInstaller()
        else notice = "Разрешите установку из этого приложения в настройках Android"
    }

    fun installUpdate() {
        if (context.packageManager.canRequestPackageInstalls()) {
            openUpdateInstaller()
        } else {
            try {
                allowUpdateInstall.launch(Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.fromParts("package", context.packageName, null),
                ))
            } catch (_: ActivityNotFoundException) {
                notice = "Настройки разрешения установки недоступны"
            } catch (_: SecurityException) {
                notice = "Android заблокировал запрос разрешения установки"
            }
        }
    }

    fun runUpdate() {
        notice = null
        val release = availableRelease
        when {
            updateApkPath != null -> installUpdate()
            release != null -> {
                downloadProgress = -1
                scope.launch {
                    try {
                        val apk = downloadReleaseApk(
                            context, BuildConfig.RELEASE_REPOSITORY, release,
                        ) { downloadProgress = it }
                        updateApkPath = apk.path
                        lifecycle.withResumed { installUpdate() }
                    } catch (_: IOException) {
                        notice = "Не удалось скачать или проверить обновление"
                    } finally {
                        downloadProgress = null
                    }
                }
            }
            else -> {
                checkingRelease = true
                scope.launch {
                    notice = try {
                        val latest = readLatestRelease(BuildConfig.RELEASE_REPOSITORY)
                        if (latest.code > BuildConfig.VERSION_CODE) {
                            availableRelease = latest
                            null
                        } else "Обновлений нет"
                    } catch (_: IOException) {
                        "Не удалось проверить обновление"
                    } catch (_: JSONException) {
                        "Сведения о выпуске повреждены"
                    } finally {
                        checkingRelease = false
                    }
                }
            }
        }
    }

    fun <T> savePreference(key: Preferences.Key<T>, value: T) {
        scope.launch {
            try {
                context.settingsStore.edit { it[key] = value }
            } catch (_: IOException) {
                notice = "Не удалось сохранить настройку"
            }
        }
    }

    fun clearSearch() {
        if (section != Section.SEARCH) return
        focus.clearFocus()
        session?.cancelSearch()
        draft = ""
        query = ""
    }

    fun select(next: MusicSource, refresh: Boolean = false) {
        // Navigating now would drop the collection change VK is still confirming.
        if (session?.trackActionPending == true) return
        if (next != MusicSource.SEARCH) clearSearch()
        favoritesSelected = false
        source = next
        notice = null
        // Without a VK session the tab still opens and shows the sign-in state; the effect below loads it after sign-in.
        if (loginInProgress || loginRequired || signingOut) return
        session?.selectList(next, query, refresh)
    }

    fun search() {
        if (session?.trackActionPending == true) return
        query = draft.trim()
        focus.clearFocus()
        if (query.isNotBlank()) select(MusicSource.SEARCH, refresh = true)
    }

    fun cancelSearch() {
        session?.cancelSearch()
        // The typed text stays in the field, so the search can be edited and started again.
        query = ""
    }

    fun openLogin() {
        notice = null
        session?.openLogin()
    }

    fun fullPlayer(open: Boolean) {
        showPlayer = open
    }

    fun command(command: VkPlayerCommand, percent: Int = 0) {
        notice = null
        owner?.command(command, percent) {
            if (!it) notice = "Команда VK сейчас недоступна"
        }
    }

    fun toggleMode(repeat: Boolean) {
        nativePlayer?.mode(repeat)
    }

    fun changeCollection(from: MusicSource, listQuery: String, track: MusicRow) {
        notice = null
        session?.changeCollection(from, listQuery, track) { success ->
            if (success) owner?.collectionChanged(track, added = from != MusicSource.COLLECTION)
            else notice = if (from == MusicSource.COLLECTION) "VK не подтвердил удаление трека"
            else "VK не подтвердил добавление трека"
        }
    }

    fun save(from: MusicSource, row: MusicRow) {
        if (from == MusicSource.SEARCH) notice = "Из поиска скачать нельзя: добавьте трек в «Мою музыку» и скачайте его там"
        else owner?.saveTrack(from, row)
    }

    fun applyMix(selection: MixSelection) {
        val settings = mixSettings ?: return
        val options = mixOptions(selection, System.currentTimeMillis())
        mixSettingsOpen = false
        notice = null
        scope.launch {
            try {
                context.settingsStore.edit {
                    it[mixOptionsKey] = options
                    it[mixLabelKey] = settings.label(selection)
                }
            } catch (_: IOException) {
                notice = "Не удалось сохранить настройку"
            }
        }
        owner?.playMix(options)
    }

    LaunchedEffect(mixSettingsOpen, mixSettingsAttempt, session) {
        if (!mixSettingsOpen || session == null) return@LaunchedEffect
        mixSettingsFailed = false
        try {
            mixSettings = session.loadMixSettings()
        } catch (_: IOException) {
            mixSettingsFailed = true
        } catch (_: JSONException) {
            mixSettingsFailed = true
        }
    }

    LaunchedEffect(session, loginInProgress, loginRequired) {
        if (!favoritesSelected && session?.status == null) select(source)
    }

    LaunchedEffect(session) {
        if (session == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                owner?.refreshVisibleMusic()
                delay(800)
            }
        }
    }

    BackHandler(showPlayer || settingsOpen || favoritesSelected || loginInProgress) {
        when {
            showPlayer -> fullPlayer(false)
            settingsOpen -> settingsOpen = false
            favoritesSelected -> select(source)
            loginInProgress -> session?.cancelLogin()
        }
    }

    // Keeps the last track on screen while the mini and full players animate out.
    var lastPlayer by remember { mutableStateOf<OnlinePlayer?>(null) }
    LaunchedEffect(player, owner?.online, owner) {
        if (player != null) lastPlayer = player
        else if (owner != null && owner.online == null) showPlayer = false
    }
    val shownPlayer = player ?: lastPlayer

    val downloadsSize by produceState<Long?>(null, favorites) {
        value = withContext(Dispatchers.IO) {
            favorites.sumOf { track -> track.audio.parentFile?.walk()?.filter(File::isFile)?.sumOf(File::length) ?: 0L }
        }
    }
    val downloads = downloadsSummary(context, favorites.size, downloadsSize)
    val savedKeys = remember(favorites) { favorites.mapTo(mutableSetOf()) { it.key } }
    val savedIds = remember(favorites) { favorites.mapNotNullTo(mutableSetOf()) { it.trackId } }
    val actionPending = session?.trackActionPending == true
    val searching = section == Section.SEARCH && !settingsOpen && query.isNotBlank() &&
        session?.isLoadingList(MusicSource.SEARCH, query) == true

    val playingOnline = owner?.online
    // Every tab marks the same track, whether it came from a VK list or from «Загрузки».
    val currentKey = playingOnline?.row?.key ?: localTrack?.key
    val currentRow = playingOnline?.let { playing ->
        session?.listSnapshot(playing.source, playing.query)?.rows?.firstOrNull { it.key == playing.row.key }
            ?: playing.row
    }
    val currentSaved = localTrack ?: currentRow?.let { row -> favorites.firstOrNull { it.matches(row) } }
    val listSource = playingOnline?.source
    val mixCurrent = listSource == MusicSource.MIX
    // The main screen shows the playing mix track itself, so the mini player steps aside there.
    val mixHero = section == Section.MIX && !settingsOpen && mixCurrent
    val mixPreparing = owner?.mixStarting == true || mixCurrent && player == null && owner?.preparing == true
    val inCollection = currentRow?.let {
        session?.collectionMembership(it) ?: (listSource == MusicSource.COLLECTION || it.saved == true)
    } == true
    val playerActions = listOf(
        when {
            currentRow == null || listSource == null ->
                PlayerAction(AppIcons.Add, "В мою музыку", enabled = false) {}
            inCollection && listSource == MusicSource.COLLECTION ->
                PlayerAction(AppIcons.Check, "В моей музыке", active = true, enabled = !actionPending) {
                    pendingRemoval = currentRow
                }
            // The check takes a track from another list out of My Music at once, so a stray tap is undone with the plus.
            inCollection -> PlayerAction(AppIcons.Check, "В моей музыке", active = true, enabled = !actionPending, busy = actionPending) {
                changeCollection(MusicSource.COLLECTION, "", session?.collectionRow(currentRow) ?: currentRow)
            }
            else -> PlayerAction(AppIcons.Add, "В мою музыку", enabled = !actionPending && listSource != MusicSource.COLLECTION, busy = actionPending) {
                changeCollection(listSource, playingOnline?.query.orEmpty(), currentRow)
            }
        },
        when {
            currentSaved != null -> PlayerAction(AppIcons.DownloadDone, "На телефоне", active = true) {
                pendingOfflineRemoval = currentSaved
            }
            currentRow != null && owner?.saving == currentRow.key -> PlayerAction(AppIcons.Downloading, "Скачиваем", busy = true) {}
            currentRow != null && listSource != null ->
                PlayerAction(AppIcons.Download, "Скачать", enabled = owner?.saving == null && !actionPending) {
                    save(listSource, currentRow)
                }
            else -> PlayerAction(AppIcons.Download, "Скачать", enabled = false) {}
        },
        PlayerAction(AppIcons.Tune, "Эквалайзер", active = owner?.equalizer?.enabled == true) { equalizerOpen = true },
    )

    val message = notice ?: owner?.offlineNotice ?: nativePlayer?.error
    // Service notices cannot be cleared from here, so shown ones are hidden until all notices are gone.
    val dismissed = remember { mutableStateListOf<String>() }
    LaunchedEffect(message) {
        if (message == null) {
            dismissed.clear()
        } else {
            delay(4_000)
            dismissed += message
            if (notice == message) notice = null
        }
    }

    AppTheme(dark) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                    if (owner != null) key(owner, generation) {
                        AndroidView(
                            factory = { FrameLayout(it).also(owner::attach) },
                            modifier = Modifier.fillMaxSize().padding(top = 56.dp),
                            update = { owner.session?.showWebContent(showLogin) },
                            onRelease = owner::detach,
                        )
                    }
                    if (showLogin) {
                        Surface(Modifier.fillMaxWidth()) {
                            Row(Modifier.height(56.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("ВКонтакте", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                                TextButton(onClick = { session?.cancelLogin() }) { Text("К музыке") }
                            }
                        }
                    } else {
                        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 64.dp)
                                    .padding(start = if (settingsOpen) 4.dp else 20.dp, end = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (settingsOpen) {
                                    IconButton(onClick = { settingsOpen = false }) { Icon(AppIcons.ArrowBack, "Назад") }
                                }
                                AnimatedContent(
                                    if (settingsOpen) "Настройки" else section.title,
                                    Modifier.weight(1f),
                                    transitionSpec = {
                                        (fadeIn(tween(220)) + slideInVertically { it / 3 }) togetherWith fadeOut(tween(150))
                                    },
                                    label = "title",
                                ) { title ->
                                    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium,
                                        maxLines = 1)
                                }
                                if (!settingsOpen) {
                                    IconButton(onClick = {
                                        clearSearch()
                                        settingsOpen = true
                                    }) { Icon(AppIcons.Settings, "Настройки") }
                                }
                            }
                            AnimatedVisibility(section == Section.SEARCH && !settingsOpen) {
                                TextField(
                                    draft, { draft = it.take(160) },
                                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                                    singleLine = true,
                                    placeholder = { Text("Трек или исполнитель") },
                                    leadingIcon = {
                                        IconButton(onClick = { search() }, enabled = draft.isNotBlank()) { Icon(AppIcons.Search, "Найти") }
                                    },
                                    trailingIcon = {
                                        if (draft.isNotEmpty() || query.isNotEmpty()) {
                                            IconButton(onClick = { clearSearch() }) { Icon(AppIcons.Close, "Очистить") }
                                        }
                                    },
                                    shape = CircleShape,
                                    colors = TextFieldDefaults.colors(
                                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                        focusedIndicatorColor = Color.Transparent,
                                        unfocusedIndicatorColor = Color.Transparent,
                                        disabledIndicatorColor = Color.Transparent,
                                    ),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                    keyboardActions = KeyboardActions(onSearch = { search() }),
                                )
                            }
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                AnimatedContent(
                                    if (settingsOpen) "settings" else section.name,
                                    Modifier.fillMaxSize(),
                                    transitionSpec = { fadeIn(tween(220, delayMillis = 60)) togetherWith fadeOut(tween(120)) },
                                    label = "content",
                                ) { target ->
                                    when (target) {
                                        "settings" -> {
                                            val release = availableRelease
                                            val progress = downloadProgress
                                            SettingsScreen(
                                                diagnostic = { session?.diagnose() },
                                                theme = theme,
                                                onTheme = { savePreference(themeKey, it) },
                                                equalizer = owner?.equalizer ?: EqualizerSettings(),
                                                onEqualizer = { equalizerOpen = true },
                                                downloads = downloads,
                                                onDownloads = {
                                                    settingsOpen = false
                                                    favoritesSelected = true
                                                    notice = null
                                                },
                                                autoDownload = autoDownload,
                                                onAutoDownload = { savePreference(autoDownloadKey, it) },
                                                canClearDownloads = favorites.isNotEmpty(),
                                                onClearDownloads = { clearDownloadsOpen = true },
                                                canClearCache = session?.available == true && !loginInProgress && !loginRequired && !signingOut,
                                                onClearCache = {
                                                    session?.clearListCache()
                                                    notice = "Кэш сброшен, списки загрузятся заново"
                                                },
                                                canSignOut = session?.available == true && !loginInProgress && !loginRequired && !signingOut,
                                                onSignOut = {
                                                    if (session?.openSignOut() == true) {
                                                        if (owner?.online != null) owner.stopProbe()
                                                        notice = null
                                                        settingsOpen = false
                                                    }
                                                },
                                                updateLabel = when {
                                                    checkingRelease -> "Проверяем обновления…"
                                                    progress == -1 -> "Скачиваем обновление…"
                                                    progress != null -> "Скачиваем обновление… $progress%"
                                                    updateApkPath != null -> "Установить обновление"
                                                    release != null -> "Скачать обновление ${release.name}"
                                                    else -> "Проверить обновление"
                                                },
                                                updateEnabled = !checkingRelease && progress == null,
                                                onUpdate = { runUpdate() },
                                            )
                                        }
                                        Section.DOWNLOADS.name -> if (favorites.isEmpty()) {
                                            StateMessage(AppIcons.Download, "Загрузок пока нет",
                                                "Скачайте трек из «Моей музыки» или чарта, и он будет играть без интернета")
                                        } else savedStates.SaveableStateProvider(target) {
                                            DownloadsList(
                                                favorites, downloads, currentKey, player?.playing == true,
                                                onRowClick = { track, current -> if (current) fullPlayer(true) else owner?.playOffline(track) },
                                                remove = { pendingOfflineRemoval = it },
                                            )
                                        }
                                        else -> {
                                            // Exiting content keeps its own source, so two lists never share a saved-state key.
                                            val list = Section.valueOf(target).source ?: MusicSource.COLLECTION
                                            val listSnapshot = session?.listSnapshot(list, query)
                                            when {
                                                session == null -> if (list != MusicSource.MIX) SkeletonList()
                                                signingOut -> StateMessage(null, "Выходим из аккаунта VK", progress = true)
                                                loginInProgress -> StateMessage(null, "Открываем вход VK", progress = true) {
                                                    TextButton(onClick = session::cancelLogin) { Text("Отмена") }
                                                }
                                                session.status != null -> StateMessage(AppIcons.CloudOff, session.status.orEmpty()) {
                                                    if (loginRequired && session.available) {
                                                        Button(onClick = { openLogin() }) { Text("Повторить вход") }
                                                    } else {
                                                        Button(onClick = {
                                                            owner?.discardSession()
                                                            generation++
                                                        }) { Text("Открыть заново") }
                                                    }
                                                }
                                                loginRequired -> StateMessage(AppIcons.MusicNote, "Войдите в VK",
                                                    "Музыка загружается из вашего аккаунта ВКонтакте") {
                                                    Button(onClick = { openLogin() }) { Text("Войти в VK") }
                                                }
                                                !session.bridgeAvailable -> StateMessage(AppIcons.CloudOff, "Обновите Android System WebView",
                                                    "Без новой версии WebView список музыки недоступен")
                                                list == MusicSource.MIX -> MixScreen(
                                                    label = preferences[mixLabelKey].orEmpty(),
                                                    playing = mixCurrent && player?.playing == true,
                                                    preparing = mixPreparing,
                                                    animate = !showPlayer,
                                                    track = currentRow.takeIf { mixCurrent },
                                                    audio = nativePlayer?.track?.audio?.takeIf { mixCurrent },
                                                    localCover = nativePlayer?.track?.cover,
                                                    position = { nativePlayer?.position() ?: 0 },
                                                    streamPulse = { nativePlayer?.streamPulse() ?: 0f },
                                                    collection = playerActions.first(),
                                                    onPlay = {
                                                        notice = null
                                                        when {
                                                            mixCurrent && player != null -> command(
                                                                if (player.playing) VkPlayerCommand.PAUSE else VkPlayerCommand.PLAY)
                                                            !mixPreparing -> owner?.playMix(preferences[mixOptionsKey].orEmpty())
                                                        }
                                                    },
                                                    onOpenPlayer = { fullPlayer(true) },
                                                    onNext = { command(VkPlayerCommand.NEXT) },
                                                    onSettings = { mixSettingsOpen = true },
                                                )
                                                list == MusicSource.SEARCH && query.isBlank() -> StateMessage(AppIcons.Search,
                                                    "Найдите музыку", "Введите название трека или исполнителя")
                                                listSnapshot != null && listSnapshot.rows.isNotEmpty() -> savedStates.SaveableStateProvider(target) {
                                                    MusicList(
                                                        list, listSnapshot.rows, listSnapshot.query, player,
                                                        currentKey, actionPending, savedKeys, savedIds, owner?.saving,
                                                        hasMore = session.hasMore(list),
                                                        loadMore = { session.loadMore(list, listSnapshot.query) },
                                                        onRowClick = { row, current ->
                                                            if (current) fullPlayer(true)
                                                            else {
                                                                notice = null
                                                                owner?.playOnline(list, listSnapshot.query, row) {
                                                                    if (!it) notice = "Трек сейчас недоступен в VK"
                                                                }
                                                            }
                                                        },
                                                    ) { row, close ->
                                                        when {
                                                            list == MusicSource.COLLECTION -> DropdownMenuItem(
                                                                text = { Text("Удалить из моей музыки") },
                                                                leadingIcon = { Icon(AppIcons.Delete, null) },
                                                                enabled = !actionPending,
                                                                onClick = {
                                                                    close()
                                                                    pendingRemoval = row
                                                                },
                                                            )
                                                            (session.collectionMembership(row) ?: row.saved) == true -> DropdownMenuItem(
                                                                text = { Text("В моей музыке") },
                                                                leadingIcon = { Icon(AppIcons.Check, null) },
                                                                enabled = false,
                                                                onClick = {},
                                                            )
                                                            else -> DropdownMenuItem(
                                                                text = { Text("Добавить в мою музыку") },
                                                                leadingIcon = { Icon(AppIcons.Add, null) },
                                                                enabled = !actionPending,
                                                                onClick = {
                                                                    close()
                                                                    changeCollection(list, listSnapshot.query, row)
                                                                },
                                                            )
                                                        }
                                                        if (list != MusicSource.SEARCH) {
                                                            val saved = favorites.firstOrNull { it.matches(row) }
                                                            if (saved != null) {
                                                                DropdownMenuItem(
                                                                    text = { Text("Удалить с телефона") },
                                                                    leadingIcon = { Icon(AppIcons.Delete, null) },
                                                                    onClick = {
                                                                        close()
                                                                        pendingOfflineRemoval = saved
                                                                    },
                                                                )
                                                            } else {
                                                                DropdownMenuItem(
                                                                    text = { Text(if (owner?.saving == row.key) "Скачиваем…" else "Скачать на телефон") },
                                                                    leadingIcon = { Icon(AppIcons.Download, null) },
                                                                    enabled = owner?.saving == null && !actionPending,
                                                                    onClick = {
                                                                        close()
                                                                        save(list, row)
                                                                    },
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                                session.isLoadingList(list, query) -> SkeletonList()
                                                else -> StateMessage(
                                                    when {
                                                        listSnapshot == null -> AppIcons.CloudOff
                                                        list == MusicSource.SEARCH -> AppIcons.SearchOff
                                                        else -> AppIcons.MusicOff
                                                    },
                                                    when {
                                                        list == MusicSource.SEARCH && listSnapshot != null -> "Ничего не найдено"
                                                        listSnapshot != null -> "В списке пока нет треков"
                                                        else -> "Не удалось получить список VK"
                                                    },
                                                    if (listSnapshot != null) null else "Проверьте подключение и вход в аккаунт",
                                                ) {
                                                    OutlinedButton(onClick = { select(list, refresh = true) }) { Text("Повторить") }
                                                    if (listSnapshot == null || list == MusicSource.COLLECTION) {
                                                        TextButton(onClick = { openLogin() }) { Text("Войти в VK") }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            AnimatedVisibility(player != null && !mixHero, enter = expandVertically() + fadeIn(),
                                exit = shrinkVertically() + fadeOut()) {
                                shownPlayer?.let { mini ->
                                    MiniPlayer(
                                        mini, nativePlayer?.track?.cover,
                                        onOpen = { fullPlayer(true) },
                                        onToggle = { command(if (mini.playing) VkPlayerCommand.PAUSE else VkPlayerCommand.PLAY) },
                                        onNext = { command(VkPlayerCommand.NEXT) },
                                    )
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            NavigationBar(containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp,
                                windowInsets = WindowInsets(0)) {
                                Section.entries.forEach { item ->
                                    val selected = !settingsOpen && section == item
                                    val scale by animateFloatAsState(if (selected) 1.15f else 1f,
                                        spring(dampingRatio = 0.4f, stiffness = Spring.StiffnessMedium), label = "tab")
                                    NavigationBarItem(
                                        selected = selected,
                                        // Call, not ::select: Compose remembers a local function reference without the
                                        // values it captured, so the tabs kept the pre-login flags until restart.
                                        onClick = {
                                            settingsOpen = false
                                            if (item == Section.DOWNLOADS) {
                                                clearSearch()
                                                favoritesSelected = true
                                                notice = null
                                            } else item.source?.let { select(it) }
                                        },
                                        icon = {
                                            Icon(item.icon, null, Modifier.graphicsLayer {
                                                scaleX = scale
                                                scaleY = scale
                                            })
                                        },
                                        label = {
                                            Text(item.title, maxLines = if (item == Section.COLLECTION) 2 else 1,
                                                textAlign = TextAlign.Center)
                                        },
                                        colors = NavigationBarItemDefaults.colors(
                                            selectedIconColor = MaterialTheme.colorScheme.primary,
                                            selectedTextColor = MaterialTheme.colorScheme.primary,
                                            indicatorColor = Color.Transparent,
                                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }

                AnimatedVisibility(
                    showPlayer && !showLogin,
                    enter = slideInVertically(spring(stiffness = Spring.StiffnessMediumLow)) { it } + fadeIn(),
                    exit = slideOutVertically(tween(250)) { it } + fadeOut(tween(250)),
                ) {
                    FullPlayer(
                        // The mix ignores shuffling, so its switch is shown as unavailable.
                        shownPlayer?.let { if (mixCurrent) it.copy(shuffle = null) else it }, nativePlayer?.track?.cover, playerActions,
                        onClose = { fullPlayer(false) },
                        onCommand = { action, percent -> command(action, percent) },
                        onToggleMode = { toggleMode(it) },
                    )
                }

                NoticeBanner(
                    message?.takeIf { it !in dismissed },
                    Modifier.align(Alignment.BottomCenter).safeDrawingPadding()
                        .padding(bottom = if (showPlayer) 24.dp else if (player != null && !mixHero) 152.dp else 92.dp),
                )
            }

            pendingRemoval?.let { track ->
                AlertDialog(
                    onDismissRequest = { pendingRemoval = null },
                    icon = { Icon(AppIcons.Delete, null) },
                    title = { Text("Удалить из моей музыки?") },
                    text = { Text(listOf(track.title, track.artist).filter { it.isNotBlank() }.joinToString(" — ")) },
                    confirmButton = {
                        TextButton(onClick = {
                            pendingRemoval = null
                            changeCollection(MusicSource.COLLECTION, "", track)
                        }) { Text("Удалить") }
                    },
                    dismissButton = { TextButton(onClick = { pendingRemoval = null }) { Text("Отмена") } },
                )
            }
            pendingOfflineRemoval?.let { track ->
                AlertDialog(
                    onDismissRequest = { pendingOfflineRemoval = null },
                    icon = { Icon(AppIcons.Delete, null) },
                    title = { Text("Удалить с телефона?") },
                    text = { Text("«${track.title}» больше не будет играть без интернета") },
                    confirmButton = {
                        TextButton(onClick = {
                            pendingOfflineRemoval = null
                            owner?.removeOffline(listOf(track))
                        }) { Text("Удалить") }
                    },
                    dismissButton = { TextButton(onClick = { pendingOfflineRemoval = null }) { Text("Отмена") } },
                )
            }
            if (clearDownloadsOpen) {
                AlertDialog(
                    onDismissRequest = { clearDownloadsOpen = false },
                    icon = { Icon(AppIcons.Delete, null) },
                    title = { Text("Удалить все загрузки?") },
                    text = { Text("С телефона удалятся все скачанные треки: $downloads. Без интернета они играть не будут") },
                    confirmButton = {
                        TextButton(onClick = {
                            clearDownloadsOpen = false
                            owner?.removeOffline(favorites)
                        }) { Text("Удалить") }
                    },
                    dismissButton = { TextButton(onClick = { clearDownloadsOpen = false }) { Text("Отмена") } },
                )
            }
            if (equalizerOpen && owner != null) {
                EqualizerSheet(owner.equalizer, owner::updateEqualizer) { equalizerOpen = false }
            }
            if (mixSettingsOpen) {
                MixSettingsSheet(
                    mixSettings, mixSettingsFailed, mixSettings?.selection(preferences[mixOptionsKey]).orEmpty(),
                    onRetry = { mixSettingsAttempt++ },
                    onApply = { applyMix(it) },
                    onDismiss = { mixSettingsOpen = false },
                )
            }
            // A modal wait: the search request cannot be interrupted, but it can be abandoned.
            if (searching) {
                Dialog(onDismissRequest = { cancelSearch() }, DialogProperties(dismissOnClickOutside = false)) {
                    Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Column(Modifier.padding(horizontal = 24.dp, vertical = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator()
                            Text("Ищем «$query»", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleMedium,
                                textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            TextButton(onClick = { cancelSearch() }, Modifier.padding(top = 8.dp)) { Text("Отмена") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NoticeBanner(message: String?, modifier: Modifier) {
    AnimatedContent(
        message,
        modifier,
        transitionSpec = { (slideInVertically { it } + fadeIn()) togetherWith (slideOutVertically { it } + fadeOut()) },
        label = "notice",
    ) { text ->
        if (text != null) {
            Surface(
                Modifier.padding(horizontal = 16.dp).fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.inverseSurface,
                shadowElevation = 6.dp,
            ) {
                Text(text, Modifier.padding(horizontal = 16.dp, vertical = 14.dp), style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            Spacer(Modifier.fillMaxWidth())
        }
    }
}
