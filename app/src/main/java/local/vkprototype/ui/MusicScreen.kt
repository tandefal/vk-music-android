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
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.customActions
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
import local.vkprototype.data.yandexEnabledKey
import local.vkprototype.data.yandexSelectedKey
import local.vkprototype.playback.PlaybackProbeService
import local.vkprototype.vkweb.MixSelection
import local.vkprototype.vkweb.MixSettings
import local.vkprototype.vkweb.MusicListKey
import local.vkprototype.vkweb.MusicRow
import local.vkprototype.vkweb.MusicSource
import local.vkprototype.vkweb.OnlinePlayer
import local.vkprototype.vkweb.VkPlayerCommand
import local.vkprototype.vkweb.label
import local.vkprototype.vkweb.mixOptions
import local.vkprototype.vkweb.selection
import local.vkprototype.ymusic.isYandex
import local.vkprototype.ymusic.isYandexKey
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

// Tabs showing Yandex Music get their own content, so their lists and scroll positions never mix with the VK ones.
private val yandexTabs = Section.entries.map { it.name + ":ym" }

@Composable
internal fun MusicScreen(owner: PlaybackProbeService?, lifecycle: Lifecycle) {
    val uiContext = LocalContext.current
    val context = uiContext.applicationContext
    val preferences by remember(context) { context.settingsStore.data.catch { emit(emptyPreferences()) } }
        .collectAsState(emptyPreferences())
    val theme = preferences[themeKey] ?: "Системная"
    val autoDownload = preferences[autoDownloadKey] == true
    val yandexOn = preferences[yandexEnabledKey] == true
    val showYandex = yandexOn && preferences[yandexSelectedKey] == true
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
    val ym = if (yandexOn) owner?.yandex else null
    // With the Yandex module off, its downloads stay on the phone but out of sight.
    val favorites = owner?.favorites.orEmpty().let { all -> if (yandexOn) all else all.filterNot { isYandexKey(it.key) } }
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
    var yandexPlaylist by rememberSaveable { mutableStateOf("") }
    var yandexLoginOpen by rememberSaveable { mutableStateOf(false) }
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
        if (showYandex) ym?.cancelLoad() else session?.cancelSearch()
        draft = ""
        query = ""
    }

    fun yandexKey(list: MusicSource) = MusicListKey(list, when (list) {
        MusicSource.SEARCH -> query
        MusicSource.COLLECTION -> yandexPlaylist
        else -> ""
    })

    fun select(next: MusicSource, refresh: Boolean = false) {
        // Navigating now would drop the collection change VK is still confirming.
        if (session?.trackActionPending == true) return
        if (next != MusicSource.SEARCH) clearSearch()
        favoritesSelected = false
        source = next
        notice = null
        if (showYandex) {
            ym?.selectList(yandexKey(next), refresh)
            return
        }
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
        if (showYandex) ym?.cancelLoad() else session?.cancelSearch()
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

    fun like(row: MusicRow) {
        notice = null
        ym?.toggleLike(row) { if (!it) notice = "Яндекс Музыка не приняла изменение" }
    }

    fun chooseService(yandex: Boolean) {
        if (yandex != showYandex) savePreference(yandexSelectedKey, yandex)
    }

    fun save(from: MusicSource, row: MusicRow) {
        if (from == MusicSource.SEARCH && !row.isYandex) notice = "Из поиска скачать нельзя: добавьте трек в «Мою музыку» и скачайте его там"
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

    LaunchedEffect(session, loginInProgress, loginRequired, showYandex, ym?.signedIn) {
        if (!favoritesSelected && (showYandex || session?.status == null)) select(source)
        // Downloads saved before track ids were kept get them once VK is signed in.
        if (session != null && !loginInProgress && !loginRequired) owner?.linkOldDownloads()
    }

    LaunchedEffect(ym, ym?.signedIn) { ym?.refresh() }

    LaunchedEffect(session) {
        if (session == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                owner?.refreshVisibleMusic()
                delay(800)
            }
        }
    }

    BackHandler(yandexLoginOpen || showPlayer || settingsOpen || favoritesSelected || loginInProgress) {
        when {
            yandexLoginOpen -> yandexLoginOpen = false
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
        if (showYandex) ym?.isLoading(yandexKey(MusicSource.SEARCH)) == true
        else session?.isLoadingList(MusicSource.SEARCH, query) == true

    val playingOnline = owner?.online
    // Every tab marks the same track, whether it came from a VK list or from «Загрузки».
    val currentKey = playingOnline?.row?.key ?: localTrack?.key
    val currentRow = playingOnline?.let { playing ->
        session?.listSnapshot(playing.source, playing.query)?.rows?.firstOrNull { it.key == playing.row.key }
            ?: playing.row
    }
    val currentSaved = localTrack ?: currentRow?.let { row -> favorites.firstOrNull { it.matches(row) } }
    val listSource = playingOnline?.source
    val playingYandex = currentKey?.let(::isYandexKey) == true
    val mixPlaying = listSource == MusicSource.MIX
    // The full player names the list the track plays from, so a playlist is told apart from a search or the mix.
    val playingFrom = playingOnline?.let { playing ->
        when (playing.source) {
            MusicSource.MIX -> if (playingYandex) "Моя волна" else "VK Микс"
            MusicSource.CHART -> "Чарт"
            MusicSource.SEARCH -> "Поиск «${playing.query}»"
            MusicSource.COLLECTION -> when {
                !playingYandex -> "Моя музыка"
                playing.query.isEmpty() -> "Мне нравится"
                else -> ym?.playlists?.firstOrNull { it.id == playing.query }?.let { "Плейлист «${it.title}»" } ?: "Плейлист"
            }
        }
    } ?: "Загрузки".takeIf { localTrack != null }
    // The main screen shows the mix of the chosen service, so the other one plays in the mini player.
    val mixCurrent = mixPlaying && playingYandex == showYandex
    // The main screen shows the playing mix track itself, so the mini player steps aside there.
    val mixHero = section == Section.MIX && !settingsOpen && mixCurrent
    val mixPreparing = owner?.mixStarting == true || mixCurrent && player == null && owner?.preparing == true
    val inCollection = currentRow?.let {
        session?.collectionMembership(it) ?: (listSource == MusicSource.COLLECTION || it.saved == true)
    } == true
    val playerActions = listOf(
        when {
            playingYandex -> {
                val liked = currentRow != null && ym != null && currentRow.key in ym.liked
                PlayerAction(if (liked) AppIcons.Favorite else AppIcons.FavoriteBorder,
                    if (liked) "В «Мне нравится»" else "Мне нравится", active = liked,
                    enabled = currentRow != null && ym?.likePending == null,
                    busy = currentRow != null && ym?.likePending == currentRow.key) { currentRow?.let(::like) }
            }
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

    val serviceSwitch: (@Composable () -> Unit)? = if (yandexOn) ({ ServiceSwitch(showYandex, { chooseService(it) }) }) else null
    // «Скачать на телефон» or «Удалить с телефона» in the menu of a track.
    val offlineItem: @Composable (MusicSource, MusicRow, () -> Unit) -> Unit = { list, row, close ->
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
                            AnimatedVisibility(yandexOn && !settingsOpen && section != Section.DOWNLOADS && section != Section.MIX) {
                                ServiceSwitch(showYandex, { chooseService(it) },
                                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
                            }
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                AnimatedContent(
                                    when {
                                        settingsOpen -> "settings"
                                        showYandex && section != Section.DOWNLOADS -> section.name + ":ym"
                                        else -> section.name
                                    },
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
                                                canClearCache = session?.available == true && !loginInProgress && !loginRequired && !signingOut ||
                                                    ym?.signedIn == true,
                                                onClearCache = {
                                                    if (session?.available == true && !loginInProgress && !loginRequired && !signingOut) {
                                                        session.clearListCache()
                                                    }
                                                    ym?.clearCache()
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
                                                yandexEnabled = yandexOn,
                                                onYandexEnabled = { savePreference(yandexEnabledKey, it) },
                                                yandexAccount = ym?.takeIf { it.signedIn }?.let { yandex ->
                                                    yandex.account?.let {
                                                        it.login.ifEmpty { "Аккаунт Яндекса" } + " · " +
                                                            if (it.plus) "Плюс активен" else "без Плюса треки не играют"
                                                    } ?: if (yandex.accountFailed) "Не удалось проверить аккаунт" else "Проверяем аккаунт…"
                                                },
                                                onYandexAccount = {
                                                    if (ym?.signedIn == true) {
                                                        if (playingYandex) owner?.stopProbe()
                                                        ym.signOut()
                                                        notice = "Вы вышли из Яндекс Музыки"
                                                    } else yandexLoginOpen = true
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
                                                favorites, downloads, currentKey, player?.playing == true, yandexOn,
                                                onRowClick = { track, current -> if (current) fullPlayer(true) else owner?.playOffline(track) },
                                                remove = { pendingOfflineRemoval = it },
                                            )
                                        }
                                        in yandexTabs -> {
                                            val list = Section.valueOf(target.substringBefore(':')).source ?: MusicSource.COLLECTION
                                            val yandex = ym
                                            val listKey = yandexKey(list)
                                            val snapshot = yandex?.snapshot(listKey)
                                            LaunchedEffect(yandex, listKey, yandex?.signedIn) { yandex?.selectList(listKey) }
                                            when {
                                                yandex == null || !yandex.ready -> if (list != MusicSource.MIX) SkeletonList()
                                                list == MusicSource.MIX -> MixScreen(
                                                    title = "Моя волна",
                                                    label = if (yandex.signedIn) "Рекомендации Яндекс Музыки для вас"
                                                    else "Войдите в Яндекс Музыку, чтобы слушать волну",
                                                    yandex = true,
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
                                                            !yandex.signedIn -> yandexLoginOpen = true
                                                            mixCurrent && player != null -> command(
                                                                if (player.playing) VkPlayerCommand.PAUSE else VkPlayerCommand.PLAY)
                                                            !mixPreparing -> owner?.playMix("", yandexWave = true)
                                                        }
                                                    },
                                                    onOpenPlayer = { fullPlayer(true) },
                                                    onNext = { command(VkPlayerCommand.NEXT) },
                                                    onSettings = null,
                                                    service = serviceSwitch,
                                                )
                                                !yandex.signedIn -> StateMessage(AppIcons.MusicNote, "Войдите в Яндекс Музыку",
                                                    "Музыка загрузится из вашего аккаунта Яндекса") {
                                                    Button(onClick = { yandexLoginOpen = true }) { Text("Войти в Яндекс Музыку") }
                                                }
                                                list == MusicSource.SEARCH && query.isBlank() -> StateMessage(AppIcons.Search,
                                                    "Найдите музыку", "Введите название трека или исполнителя")
                                                else -> Column(Modifier.fillMaxSize()) {
                                                    if (list == MusicSource.COLLECTION) {
                                                        PlaylistCards(yandex.playlists, yandex.liked.size, yandexPlaylist) {
                                                            yandexPlaylist = it
                                                            select(MusicSource.COLLECTION)
                                                        }
                                                    }
                                                    Box(Modifier.weight(1f)) {
                                                        when {
                                                            snapshot != null && snapshot.rows.isNotEmpty() -> savedStates.SaveableStateProvider(
                                                                target + "/" + listKey.query.takeIf { list == MusicSource.COLLECTION }.orEmpty(),
                                                            ) {
                                                                MusicList(
                                                                    list, snapshot.rows, snapshot.query, player,
                                                                    currentKey, false, savedKeys, savedIds, owner?.saving,
                                                                    hasMore = snapshot.nextPage != null,
                                                                    loadingMore = yandex.isLoading(listKey),
                                                                    moreFailed = yandex.failed(listKey),
                                                                    loadMore = { yandex.loadMore(listKey) },
                                                                    onRowClick = { row, current ->
                                                                        if (current) fullPlayer(true)
                                                                        else {
                                                                            notice = null
                                                                            // A failure comes as the player's own notice, which names the reason.
                                                                            owner?.playOnline(list, listKey.query, row) {}
                                                                        }
                                                                    },
                                                                ) { row, close ->
                                                                    val liked = row.key in yandex.liked
                                                                    DropdownMenuItem(
                                                                        text = { Text(if (liked) "Убрать из «Мне нравится»" else "Мне нравится") },
                                                                        leadingIcon = { Icon(if (liked) AppIcons.Favorite else AppIcons.FavoriteBorder, null) },
                                                                        enabled = yandex.likePending == null,
                                                                        onClick = {
                                                                            close()
                                                                            like(row)
                                                                        },
                                                                    )
                                                                    offlineItem(list, row, close)
                                                                }
                                                            }
                                                            yandex.isLoading(listKey) || snapshot == null && !yandex.failed(listKey) -> SkeletonList()
                                                            else -> StateMessage(
                                                                when {
                                                                    snapshot == null -> AppIcons.CloudOff
                                                                    list == MusicSource.SEARCH -> AppIcons.SearchOff
                                                                    else -> AppIcons.MusicOff
                                                                },
                                                                when {
                                                                    snapshot == null -> "Не удалось получить список Яндекс Музыки"
                                                                    list == MusicSource.SEARCH -> "Ничего не найдено"
                                                                    else -> "В списке пока нет треков"
                                                                },
                                                                if (snapshot == null) "Проверьте подключение к интернету" else null,
                                                            ) {
                                                                OutlinedButton(onClick = { select(list, refresh = true) }) { Text("Повторить") }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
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
                                                // With Yandex on, the main screen stays to switch services, and its play button signs in to VK.
                                                list == MusicSource.MIX && (yandexOn || !loginRequired && session.bridgeAvailable) -> MixScreen(
                                                    title = "VK Микс",
                                                    label = if (loginRequired) "Войдите в VK, чтобы слушать микс" else preferences[mixLabelKey].orEmpty(),
                                                    yandex = false,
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
                                                            loginRequired -> openLogin()
                                                            mixCurrent && player != null -> command(
                                                                if (player.playing) VkPlayerCommand.PAUSE else VkPlayerCommand.PLAY)
                                                            !mixPreparing -> owner?.playMix(preferences[mixOptionsKey].orEmpty())
                                                        }
                                                    },
                                                    onOpenPlayer = { fullPlayer(true) },
                                                    onNext = { command(VkPlayerCommand.NEXT) },
                                                    onSettings = if (loginRequired) null else ({ mixSettingsOpen = true }),
                                                    service = serviceSwitch,
                                                )
                                                loginRequired -> StateMessage(AppIcons.MusicNote, "Войдите в VK",
                                                    "Музыка загружается из вашего аккаунта ВКонтакте") {
                                                    Button(onClick = { openLogin() }) { Text("Войти в VK") }
                                                }
                                                !session.bridgeAvailable -> StateMessage(AppIcons.CloudOff, "Обновите Android System WebView",
                                                    "Без новой версии WebView список музыки недоступен")
                                                list == MusicSource.SEARCH && query.isBlank() -> StateMessage(AppIcons.Search,
                                                    "Найдите музыку", "Введите название трека или исполнителя")
                                                listSnapshot != null && listSnapshot.rows.isNotEmpty() -> savedStates.SaveableStateProvider(target) {
                                                    MusicList(
                                                        list, listSnapshot.rows, listSnapshot.query, player,
                                                        currentKey, actionPending, savedKeys, savedIds, owner?.saving,
                                                        hasMore = session.hasMore(list),
                                                        loadingMore = session.isLoadingMore(list, listSnapshot.query),
                                                        moreFailed = session.loadMoreFailed(list, listSnapshot.query),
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
                                                        if (list != MusicSource.SEARCH) offlineItem(list, row, close)
                                                    }
                                                }
                                                session.isLoadingList(list, query) -> SkeletonList()
                                                else -> {
                                                    // A lost VK sign-in has its own screen above, so here only the cause and a retry are shown.
                                                    val failure = session.listFailure(list, query).takeIf { listSnapshot == null }
                                                    StateMessage(
                                                        when {
                                                            listSnapshot == null -> AppIcons.CloudOff
                                                            list == MusicSource.SEARCH -> AppIcons.SearchOff
                                                            else -> AppIcons.MusicOff
                                                        },
                                                        when {
                                                            list == MusicSource.SEARCH && listSnapshot != null -> "Ничего не найдено"
                                                            listSnapshot != null -> "В списке пока нет треков"
                                                            else -> failure?.title ?: "Не удалось получить список VK"
                                                        },
                                                        if (listSnapshot != null) null else failure?.hint ?: "Проверьте подключение к интернету",
                                                    ) {
                                                        OutlinedButton(onClick = { select(list, refresh = true) }) { Text("Повторить") }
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
                                        fromYandex = playingYandex.takeIf { yandexOn },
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
                        shownPlayer?.let { if (mixPlaying) it.copy(shuffle = null) else it }, nativePlayer?.track?.cover, playerActions,
                        onClose = { fullPlayer(false) },
                        onCommand = { action, percent -> command(action, percent) },
                        onToggleMode = { toggleMode(it) },
                        fromYandex = playingYandex.takeIf { yandexOn },
                        from = playingFrom,
                    )
                }

                if (yandexLoginOpen && ym != null) {
                    YandexLogin(
                        onToken = { token ->
                            yandexLoginOpen = false
                            notice = "Входим в Яндекс Музыку…"
                            ym.signIn(token) { notice = if (it) "Вы вошли в Яндекс Музыку" else "Не удалось войти в Яндекс Музыку" }
                        },
                        onCancel = { yandexLoginOpen = false },
                    )
                }

                NoticeBanner(
                    message?.takeIf { it !in dismissed },
                    Modifier.align(Alignment.BottomCenter).safeDrawingPadding()
                        .padding(bottom = if (showPlayer) 24.dp else if (player != null && !mixHero) 152.dp else 92.dp),
                ) {
                    dismissed += it
                    if (notice == it) notice = null
                }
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
private fun NoticeBanner(message: String?, modifier: Modifier, onDismiss: (String) -> Unit) {
    AnimatedContent(
        message,
        modifier,
        transitionSpec = { (slideInVertically { it } + fadeIn()) togetherWith (slideOutVertically { it } + fadeOut()) },
        label = "notice",
    ) { text ->
        if (text != null) {
            // A swipe to either side hides the notice at once; screen readers get the same as an action.
            SwipeToDismissBox(rememberSwipeToDismissBoxState(), backgroundContent = {}, onDismiss = { onDismiss(text) }) {
                Surface(
                    Modifier.padding(horizontal = 16.dp).fillMaxWidth().semantics {
                        liveRegion = LiveRegionMode.Polite
                        customActions = listOf(CustomAccessibilityAction("Скрыть") { onDismiss(text); true })
                    },
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.inverseSurface,
                    shadowElevation = 6.dp,
                ) {
                    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 14.dp), style = MaterialTheme.typography.bodyMedium)
                }
            }
        } else {
            Spacer(Modifier.fillMaxWidth())
        }
    }
}
