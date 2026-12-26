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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import local.vkprototype.ytmusic.ByeDpiConfigs
import local.vkprototype.ytmusic.YouTubeMusic
import local.vkprototype.ytmusic.YouTubeConfigurationUnavailable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import local.vkprototype.BuildConfig
import local.vkprototype.data.AvailableRelease
import local.vkprototype.data.EqualizerSettings
import local.vkprototype.data.OfflineTrack
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import local.vkprototype.data.accentKey
import local.vkprototype.data.autoDownloadKey
import local.vkprototype.data.autoUpdateKey
import local.vkprototype.data.downloadReleaseApk
import local.vkprototype.data.enabledKey
import local.vkprototype.data.folderName
import local.vkprototype.data.hideTabLabelsKey
import local.vkprototype.data.mixLabelKey
import local.vkprototype.data.mixOptionsKey
import local.vkprototype.data.readLatestRelease
import local.vkprototype.data.saveFolderKey
import local.vkprototype.data.service
import local.vkprototype.data.serviceKey
import local.vkprototype.data.services
import local.vkprototype.data.settingsStore
import local.vkprototype.data.styleKey
import local.vkprototype.data.themeKey
import local.vkprototype.data.uncensoredKey
import local.vkprototype.data.vkPlaylistsKey
import local.vkprototype.modules.Lyrics
import local.vkprototype.modules.MusicService
import local.vkprototype.modules.Playlist
import local.vkprototype.modules.ServiceRefusal
import local.vkprototype.modules.removed
import local.vkprototype.modules.service
import local.vkprototype.modules.serviceOf
import local.vkprototype.playback.PlaybackProbeService
import local.vkprototype.vkweb.MixSelection
import local.vkprototype.vkweb.MixSettings
import local.vkprototype.vkweb.MusicCard
import local.vkprototype.vkweb.MusicListKey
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
import kotlin.math.roundToInt

private enum class Section(val title: String, val icon: ImageVector, val source: MusicSource?) {
    MIX("Главная", AppIcons.Home, MusicSource.MIX),
    COLLECTION("Моя музыка", AppIcons.MusicNote, MusicSource.COLLECTION),
    CHART("Чарт", AppIcons.BarChart, MusicSource.CHART),
    DOWNLOADS("Загрузки", AppIcons.Download, null),
    SEARCH("Поиск", AppIcons.Search, MusicSource.SEARCH),
}

// Tabs showing a module get their own content, so its lists and scroll positions never mix with those of another service.
private val moduleTabs = Section.entries.flatMap { tab -> MusicService.entries.map { "${tab.name}:${it.name}" } }

private const val EXIT_HINT = "Нажмите «Назад» ещё раз, чтобы закрыть приложение"

@Composable
internal fun MusicScreen(owner: PlaybackProbeService?, lifecycle: Lifecycle) {
    val uiContext = LocalContext.current
    val context = uiContext.applicationContext
    val savedSettings = remember(context) { context.settingsStore.data.catch { emit(emptyPreferences()) } }
    val preferences by savedSettings.collectAsState(emptyPreferences())
    val theme = preferences[themeKey] ?: "Системная"
    val style = AppStyle.entries.find { it.name == preferences[styleKey] } ?: AppStyle.GLASS
    val accent = Accent.entries.find { it.name == preferences[accentKey] } ?: Accent.BLUE
    val glass = style == AppStyle.GLASS
    val hideTabLabels = preferences[hideTabLabelsKey] == true
    val vkPlaylistsOn = preferences[vkPlaylistsKey] != false
    val autoDownload = preferences[autoDownloadKey] == true
    val autoUpdate = preferences[autoUpdateKey] != false
    val uncensored = preferences[uncensoredKey] != false
    // VK and the modules that are on, and the one the tabs show.
    val services = preferences.services
    val service = preferences.service
    val vk = service == MusicService.VK
    var youtubeConfigCount by remember(context) { mutableIntStateOf(ByeDpiConfigs.downloadedCount(context)) }
    DisposableEffect(context) {
        val unsubscribe = ByeDpiConfigs.observeDownloads(context) { youtubeConfigCount = it }
        onDispose { unsubscribe() }
    }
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
    val module = owner?.module(service)
    // With a module off, its downloads stay on the phone but out of sight.
    val favorites = remember(owner?.favorites, services) { owner?.favorites.orEmpty().filter { serviceOf(it.key) in services } }
    val loginInProgress = session?.loginInProgress == true
    val loginRequired = session?.loginRequired == true
    val signingOut = session?.signingOut == true
    val savedStates = rememberSaveableStateHolder()
    var source by rememberSaveable { mutableStateOf(MusicSource.MIX) }
    var favoritesSelected by rememberSaveable { mutableStateOf(false) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    // «Оформление» opens from the settings and goes back to them.
    var appearanceOpen by rememberSaveable { mutableStateOf(false) }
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
    val searchFocus = remember { FocusRequester() }
    var focusSearch by remember { mutableStateOf(false) }
    var modulePlaylists by rememberSaveable { mutableStateOf(emptyMap<MusicService, String>()) }
    var vkPlaylist by rememberSaveable { mutableStateOf("") }
    /** Artists, albums and people opened over the tabs, the last one on top. */
    var pages by rememberSaveable(stateSaver = pagesSaver) { mutableStateOf(emptyList()) }
    val page = pages.lastOrNull()
    /** What the page of friends has looked for among all people of VK. */
    var people by rememberSaveable { mutableStateOf("") }
    /** The list on screen was gone back to, so it stays as it was left. */
    var back by remember { mutableStateOf(false) }
    /** An artist without a page to look for, and the service to look in, which the tabs may have to switch to first. */
    var wanted by remember { mutableStateOf<Pair<MusicService, String>?>(null) }
    /** The full player shows the words in place of the cover; so it stays for the next tracks. */
    var lyricsOpen by rememberSaveable { mutableStateOf(false) }
    /** The module whose sign-in page is open. */
    var moduleLogin by rememberSaveable { mutableStateOf<MusicService?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    // Service notices cannot be cleared from here, so shown ones are hidden until all notices are gone.
    val dismissed = remember { mutableStateListOf<String>() }
    var pendingRemoval by remember(session) { mutableStateOf<MusicRow?>(null) }
    var pendingOfflineRemoval by remember { mutableStateOf<OfflineTrack?>(null) }
    var generation by remember { mutableIntStateOf(0) }
    var availableRelease by remember { mutableStateOf<AvailableRelease?>(null) }
    var checkingRelease by remember { mutableStateOf(false) }

    var downloadProgress by remember { mutableStateOf<Int?>(null) }
    var updateApkPath by rememberSaveable { mutableStateOf<String?>(null) }
    // «Позже» hides the bar of a downloaded update until the app is opened again.
    var updateLater by remember { mutableStateOf(false) }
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

    // With auto-update on, each visit looks for a release and downloads it quietly; the bar at the bottom then offers it.
    fun updateQuietly() {
        if (checkingRelease || downloadProgress != null || updateApkPath != null) return
        checkingRelease = true
        scope.launch {
            // Offline or a broken release: the next visit tries again, and the settings still offer the update by hand.
            try {
                val release = availableRelease ?: readLatestRelease(BuildConfig.RELEASE_REPOSITORY)
                    .takeIf { it.code > BuildConfig.VERSION_CODE } ?: return@launch
                availableRelease = release
                checkingRelease = false
                downloadProgress = -1
                updateApkPath = downloadReleaseApk(context, BuildConfig.RELEASE_REPOSITORY, release) { downloadProgress = it }.path
            } catch (_: IOException) {
            } catch (_: JSONException) {
            } finally {
                checkingRelease = false
                downloadProgress = null
            }
        }
    }

    LaunchedEffect(autoUpdate) {
        // A test build has a package of its own, which the release cannot update.
        if (!autoUpdate || BuildConfig.DEBUG) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // The first frames do not see the saved settings yet, so the stored switch decides.
            if (savedSettings.first()[autoUpdateKey] != false) {
                updateLater = false
                updateQuietly()
            }
        }
    }

    /** Without a [value] the setting goes back to its default. */
    fun <T : Any> savePreference(key: Preferences.Key<T>, value: T?) {
        scope.launch {
            try {
                context.settingsStore.edit { if (value != null) it[key] = value else it.remove(key) }
            } catch (_: IOException) {
                notice = "Не удалось сохранить настройку"
            }
        }
    }

    // The persisted access outlives the app's restarts; a folder left for another one keeps it for the tracks saved there.
    val pickSaveFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder ->
        if (folder != null) try {
            context.contentResolver.takePersistableUriPermission(folder,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            savePreference(saveFolderKey, folder.toString())
        } catch (_: SecurityException) {
            notice = "Android не дал доступ к этой папке. Выберите другую"
        }
    }

    fun clearSearch() {
        if (section != Section.SEARCH) return
        focus.clearFocus()
        if (vk) session?.cancelSearch() else module?.cancelLoad()
        draft = ""
        query = ""
    }

    fun moduleKey(from: MusicService, list: MusicSource) = MusicListKey(list, when (list) {
        MusicSource.SEARCH -> query
        MusicSource.COLLECTION -> modulePlaylists[from].orEmpty()
        else -> ""
    })

    // The VK list a tab shows: a playlist chosen on its card takes the place of My Music.
    fun vkList(tab: MusicSource): MusicListKey =
        if (tab == MusicSource.COLLECTION && vkPlaylistsOn && vkPlaylist.isNotEmpty()) MusicListKey(MusicSource.PLAYLIST, vkPlaylist)
        else MusicListKey.of(tab, query)

    /** The list a page shows: the one of friends may show the people found among all of VK. */
    fun shownList(on: MusicPage) = if (on.list.source == MusicSource.PEOPLE) on.list.copy(query = people) else on.list

    /** Asks for the list on screen, of the page on top or of the tab. */
    fun load(refresh: Boolean = false) {
        val from = pages.lastOrNull()?.service ?: service
        val lists = listOf(if (vk) vkList(source) else moduleKey(service, source)) + pages.flatMap { listOf(it.list, shownList(it)).distinct() }
        val list = lists.last()
        if (from != MusicService.VK) owner?.module(from)?.selectList(list, refresh, back)
        // Without a VK session the tab still opens and shows the sign-in state; the effect below loads it after sign-in.
        else if (!loginInProgress && !loginRequired && !signingOut) session?.selectList(list.source, list.query, refresh, back, lists.dropLast(1))
    }

    /** The place of a page in the saved states; an artist opened twice has two. */
    fun pageId(index: Int) = pages[index].let { "page $index ${it.service} ${it.list.source} ${it.list.query}" }

    fun openPage(next: MusicPage) {
        showPlayer = false
        settingsOpen = false
        notice = null
        val top = pages.lastOrNull()
        if (top?.service == next.service && top.list == next.list) return
        focus.clearFocus()
        if (next.list.source == MusicSource.PEOPLE) people = ""
        back = false
        pages = pages + next
        load()
    }

    fun openCard(from: MusicService, card: MusicCard) {
        openPage(MusicPage(from, card.list ?: return, card.title, card.note, card.cover))
    }

    /** Closes the pages from the one at [first] on; opened again, they start from the top. */
    fun closePages(first: Int) {
        for (index in first..pages.lastIndex) savedStates.removeState(pageId(index))
        pages = pages.take(first)
    }

    fun goBack() {
        closePages(pages.lastIndex)
        back = true
        if (pages.isNotEmpty() || !favoritesSelected) load()
    }

    fun select(next: MusicSource, refresh: Boolean = false) {
        // Navigating now would drop the collection change VK is still confirming.
        if (session?.trackActionPending == true) return
        if (next != MusicSource.SEARCH) clearSearch()
        favoritesSelected = false
        source = next
        notice = null
        back = false
        load(refresh)
    }

    fun search() {
        if (session?.trackActionPending == true) return
        query = draft.trim()
        focus.clearFocus()
        if (query.isNotBlank()) select(MusicSource.SEARCH, refresh = true)
    }

    fun cancelSearch() {
        if (vk) session?.cancelSearch() else module?.cancelLoad()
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

    fun command(command: VkPlayerCommand, permille: Int = 0) {
        notice = null
        owner?.command(command, permille) {
            if (!it) notice = "Команда VK сейчас недоступна"
        }
    }

    fun toggleMode(repeat: Boolean) {
        nativePlayer?.mode(repeat)
    }

    fun changeCollection(from: MusicSource, listQuery: String, track: MusicRow, add: Boolean = from != MusicSource.COLLECTION) {
        notice = null
        owner?.changeCollection(from, listQuery, track, add) { success ->
            if (!success) notice = if (add) "VK не подтвердил добавление трека" else "VK не подтвердил удаление трека"
        }
    }

    fun like(row: MusicRow) {
        val from = owner?.module(row.service) ?: return
        notice = if (from.signedIn) null else "Войдите в ${row.service.to}, чтобы отмечать треки"
        if (from.signedIn) from.toggleLike(row) { if (!it) notice = "Не удалось изменить «Мне нравится»" }
    }

    fun chooseService(next: MusicService) {
        back = false
        if (next != service) savePreference(serviceKey, next.name)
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
        owner?.playMix(MusicService.VK, options)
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

    LaunchedEffect(session, loginInProgress, loginRequired, service, module?.signedIn, vkPlaylistsOn) {
        if (page != null) load()
        else if (!favoritesSelected && (!vk || session?.status == null)) select(source)
        // Downloads saved before track ids were kept get them once VK is signed in.
        if (session != null && !loginInProgress && !loginRequired) owner?.linkOldDownloads()
    }

    LaunchedEffect(service, wanted) {
        val (from, artist) = wanted ?: return@LaunchedEffect
        if (from != service) return@LaunchedEffect chooseService(from)
        wanted = null
        settingsOpen = false
        closePages(0)
        draft = artist.take(160)
        search()
    }

    // The VK playlists load when «Моя музыка» shows them; a failed load is tried again when the tab opens next time.
    val vkCards = vk && section == Section.COLLECTION && !settingsOpen && page == null && session != null &&
        session.status == null && !loginInProgress && !loginRequired && !signingOut
    LaunchedEffect(session, vkCards, vkPlaylistsOn) {
        if (vkCards && vkPlaylistsOn) session?.loadPlaylists { notice = "Не удалось загрузить плейлисты VK" }
    }

    // The player marks a liked track on any tab, so every module that is on reads its likes.
    services.forEach { item ->
        key(item) { owner?.module(item)?.let { LaunchedEffect(it, it.signedIn) { it.refresh() } } }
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

    // On a tab the first Back only warns, so a habitual swipe does not close the app; while the warning shows, Android takes Back.
    BackHandler(moduleLogin != null || showPlayer || settingsOpen || page != null || favoritesSelected || loginInProgress || notice != EXIT_HINT) {
        when {
            moduleLogin != null -> moduleLogin = null
            showPlayer -> fullPlayer(false)
            settingsOpen && appearanceOpen -> appearanceOpen = false
            settingsOpen -> settingsOpen = false
            page != null && !loginInProgress -> goBack()
            favoritesSelected && page == null -> select(source)
            loginInProgress -> session?.cancelLogin()
            else -> {
                dismissed -= EXIT_HINT
                notice = EXIT_HINT
            }
        }
    }

    // Keeps the last track on screen while the mini and full players animate out.
    var lastPlayer by remember { mutableStateOf<OnlinePlayer?>(null) }
    LaunchedEffect(player, owner?.online, owner) {
        if (player != null) lastPlayer = player
        else if (owner != null && owner.online == null) showPlayer = false
    }
    val shownPlayer = player ?: lastPlayer
    // What the seek bars read every frame: where playback is, whether sound comes out now, and its bass.
    val played = { nativePlayer?.progress() }
    val sounding = { nativePlayer?.isPlaying == true }
    val bass = { nativePlayer?.streamPulse() ?: 0f }

    val downloadsSize by produceState<Long?>(null, favorites) {
        value = withContext(Dispatchers.IO) {
            // A track folder holds only files. One deleted meanwhile lists as null and counts as empty, where a walk crashed.
            favorites.sumOf { track -> track.externalSize + (track.audio.parentFile?.listFiles()?.sumOf(File::length) ?: 0L) }
        }
    }
    val downloads = downloadsSummary(context, favorites.size, downloadsSize)
    val savedKeys = remember(favorites) { favorites.mapTo(mutableSetOf()) { it.key } }
    val savedIds = remember(favorites) { favorites.mapNotNullTo(mutableSetOf()) { it.trackId } }
    val actionPending = session?.trackActionPending == true
    val searching = section == Section.SEARCH && !settingsOpen && page == null && query.isNotBlank() &&
        if (vk) session?.isLoadingList(MusicSource.SEARCH, query) == true
        else module?.isLoading(moduleKey(service, MusicSource.SEARCH)) == true

    val playingOnline = owner?.online
    // Every tab marks the same track, whether it came from a VK list or from «Загрузки».
    val currentKey = playingOnline?.row?.key ?: localTrack?.key
    val currentRow = playingOnline?.let { owner?.listedRow(it) }
    val currentSaved = localTrack ?: currentRow?.let { row -> favorites.firstOrNull { it.matches(row) } }
    val listSource = playingOnline?.source
    val playingService = currentKey?.let(::serviceOf)
    val playingModule = playingService?.let { owner?.module(it) }
    val mixPlaying = listSource == MusicSource.MIX
    // The full player names the list the track plays from, so a playlist is told apart from a search or the mix.
    val playingFrom = playingOnline?.let { playing ->
        when (playing.source) {
            MusicSource.MIX -> playing.row.service.mix
            MusicSource.CHART -> "Чарт"
            MusicSource.SEARCH -> "Поиск «${playing.query}»"
            MusicSource.COLLECTION -> when {
                playingModule == null -> "Моя музыка"
                playing.query.isEmpty() -> "Мне нравится"
                else -> playingModule.playlists?.firstOrNull { it.id == playing.query }?.let { "Плейлист «${it.title}»" } ?: "Плейлист"
            }
            MusicSource.PLAYLIST -> session?.playlists?.firstOrNull { it.key == playing.query }?.let { "Плейлист «${it.title}»" }
                ?: "Плейлист"
            else -> playsFrom(MusicListKey(playing.source, playing.query), playing.listTitle)
        }
    } ?: "Загрузки".takeIf { localTrack != null }
    // The main screen shows the mix of the chosen service, so the other one plays in the mini player.
    val mixCurrent = mixPlaying && playingService == service
    // The main screen shows the playing mix track itself, so the mini player steps aside there.
    val mixHero = section == Section.MIX && !settingsOpen && page == null && mixCurrent
    val mixPreparing = owner?.mixStarting == true || mixCurrent && player == null && owner?.preparing == true
    // Read when the page of the words is first open for a track; «Повторить» after a failure forgets the result.
    var lyrics by remember(currentKey) { mutableStateOf<Result<Lyrics?>?>(null) }
    if (lyricsOpen && showPlayer) LaunchedEffect(owner, currentKey, lyrics == null) {
        val row = currentRow ?: localTrack?.row
        if (lyrics != null || owner == null || row == null) return@LaunchedEffect
        lyrics = try {
            Result.success(owner.lyrics(row))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Result.failure(error)
        }
    }
    val inCollection = playingOnline != null && currentRow != null && owner?.inMyMusic(playingOnline, currentRow) == true
    val playerActions = listOf(
        when {
            playingModule != null -> {
                val liked = currentRow != null && currentRow.key in playingModule.liked
                PlayerAction(if (liked) AppIcons.Favorite else AppIcons.FavoriteBorder,
                    if (liked) "Нравится" else "Мне нравится", active = liked,
                    // Yandex Music cannot like a track it has removed.
                    enabled = currentRow != null && !currentRow.removed && playingModule.likePending == null,
                    busy = currentRow != null && playingModule.likePending == currentRow.key) { currentRow?.let(::like) }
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
            // A track taken out of the My Music that plays goes back to its place there, as with the plus of the VK website.
            else -> PlayerAction(AppIcons.Add, "В мою музыку", enabled = !actionPending, busy = actionPending) {
                changeCollection(listSource, playingOnline?.query.orEmpty(), currentRow, add = true)
            }
        },
        PlayerAction(AppIcons.Title, "Текст", active = lyricsOpen, enabled = currentKey != null) { lyricsOpen = !lyricsOpen },
        when {
            currentSaved != null -> PlayerAction(AppIcons.DownloadDone, "На телефоне", active = true) {
                pendingOfflineRemoval = currentSaved
            }
            currentRow != null && owner?.saving == currentRow.key -> PlayerAction(AppIcons.Downloading, "Скачиваем", busy = true) {}
            currentRow != null && listSource != null ->
                PlayerAction(AppIcons.Download, "Скачать", enabled = owner?.saving == null && !actionPending) {
                    owner?.saveTrack(currentRow)
                }
            else -> PlayerAction(AppIcons.Download, "Скачать", enabled = false) {}
        },
        PlayerAction(AppIcons.Tune, "Эквалайзер", active = owner?.equalizer?.enabled == true) { equalizerOpen = true },
    )

    val serviceSwitch: (@Composable () -> Unit)? =
        if (services.size > 1) ({ ServiceSwitch(services, service, { chooseService(it) }) }) else null
    // The artists of a track in its menu, but not the one whose page is [shown] under that name. A track without them, such as
    // an upload of a user, has only a line of text to look for.
    val artistItems: @Composable (MusicRow, String?, () -> Unit) -> Unit = { row, shown, close ->
        row.artists.filter { it.name != shown }.forEach { artist ->
            DropdownMenuItem(
                text = { Text("К исполнителю ${artist.name}", maxLines = 2, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(AppIcons.Person, null) },
                onClick = {
                    close()
                    openPage(MusicPage(row.service, MusicListKey(MusicSource.ARTIST, artist.id), artist.name))
                },
            )
        }
        if (row.artists.isEmpty() && row.artist.isNotBlank() && row.service in services) {
            DropdownMenuItem(
                text = { Text("Найти «${row.artist}»", maxLines = 2, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(AppIcons.Search, null) },
                enabled = !actionPending,
                onClick = {
                    close()
                    showPlayer = false
                    wanted = row.service to row.artist
                },
            )
        }
    }
    // «Скачать на телефон» or «Удалить с телефона» in the menu of a track.
    val offlineItem: @Composable (MusicRow, () -> Unit) -> Unit = { row, close ->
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
                    owner?.saveTrack(row)
                },
            )
        }
    }

    val youtubeAttempt = owner?.youtubeProgress?.attempt?.value?.takeUnless { nativePlayer?.isPlaying == true }
    val message = notice ?: owner?.offlineNotice ?: nativePlayer?.error
    LaunchedEffect(message) {
        if (message == null) {
            dismissed.clear()
        } else {
            delay(4_000)
            dismissed += message
            if (notice == message) notice = null
        }
    }

    // The glass bars float over the lists, which read their height without recomposing the whole screen.
    val barsHeight = remember { mutableStateOf(0.dp) }
    val screenHaze = rememberHazeState()
    // The mini player and the tabs: below the content in the standard style, panes of glass over it in the glass style.
    val bottomBars: @Composable ColumnScope.() -> Unit = {
        // Held by its top edge, the whole bar slides down behind the tabs, and the next track's bar rises from behind them.
        AnimatedVisibility(player != null && !mixHero, enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
            exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut()) {
            shownPlayer?.let { mini ->
                val swipe = rememberSwipeToDismissBoxState()
                // A track started while the swiped bar is still leaving brings the bar back.
                LaunchedEffect(player != null) { if (player != null) swipe.snapTo(SwipeToDismissBoxValue.Settled) }
                // A swipe to either side stops the music, as Stop in the notification does; screen readers get it as an action.
                SwipeToDismissBox(swipe, backgroundContent = {}, modifier = Modifier.semantics {
                    customActions = listOf(CustomAccessibilityAction("Остановить") { owner?.stopProbe(); true })
                }, onDismiss = { owner?.stopProbe() }) {
                    GlassBar(glass, screenHaze, RoundedCornerShape(24.dp)) {
                        MiniPlayer(
                            mini, nativePlayer?.track?.cover,
                            onOpen = { fullPlayer(true) },
                            onToggle = { command(if (mini.playing) VkPlayerCommand.PAUSE else VkPlayerCommand.PLAY) },
                            onNext = { command(VkPlayerCommand.NEXT) },
                            onSeek = { command(VkPlayerCommand.SEEK, (it * 1000).roundToInt()) },
                            progress = played,
                            sounding = sounding,
                            pulse = bass,
                            service = playingService.takeIf { services.size > 1 },
                            container = if (glass) Color.Transparent else MaterialTheme.colorScheme.surfaceContainerHigh,
                        )
                    }
                }
            }
        }
        if (!glass) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        GlassBar(glass, screenHaze, RoundedCornerShape(32.dp)) {
            // Icons alone need less height than the 80 dp of a bar with labels.
            NavigationBar(if (hideTabLabels) Modifier.height(64.dp) else Modifier,
                containerColor = if (glass) Color.Transparent else MaterialTheme.colorScheme.surface, tonalElevation = 0.dp,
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
                            closePages(0)
                            if (item == Section.DOWNLOADS) {
                                clearSearch()
                                favoritesSelected = true
                                notice = null
                            } else item.source?.let { select(it) }
                            // The search tab goes straight to typing while nothing is typed yet.
                            if (item == Section.SEARCH && source == MusicSource.SEARCH && draft.isEmpty()) focusSearch = true
                        },
                        icon = {
                            // Without its label the icon names the tab for screen readers.
                            Icon(item.icon, item.title.takeIf { hideTabLabels }, Modifier.graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                            })
                        },
                        label = if (hideTabLabels) null else ({
                            Text(item.title, maxLines = if (item == Section.COLLECTION) 2 else 1,
                                textAlign = TextAlign.Center)
                        }),
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = MaterialTheme.colorScheme.primary,
                            selectedTextColor = MaterialTheme.colorScheme.primary,
                            // On glass the chosen tab also gets a drop of the accent behind its icon.
                            indicatorColor = if (glass) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else Color.Transparent,
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ),
                    )
                }
            }
        }
    }

    AppTheme(dark, accent, glass, barsHeight) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Box(Modifier.fillMaxSize()) {
                // The lights of the glass style run under the system bars too, and the bars of the app blur them with the lists.
                if (glass) GlassBackdrop(Modifier.matchParentSize().hazeSource(screenHaze, zIndex = 0f))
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
                        // Covers the VK page, which stays loaded behind the app.
                        if (glass) GlassBackdrop(Modifier.matchParentSize())
                        Column(Modifier.fillMaxSize().then(if (glass) Modifier else Modifier.background(MaterialTheme.colorScheme.surface))) {
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 64.dp)
                                    .padding(start = if (settingsOpen || page != null) 4.dp else 20.dp, end = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (settingsOpen || page != null) {
                                    IconButton(onClick = {
                                        if (!settingsOpen) goBack()
                                        else if (appearanceOpen) appearanceOpen = false
                                        else settingsOpen = false
                                    }) {
                                        Icon(AppIcons.ArrowBack, "Назад")
                                    }
                                }
                                AnimatedContent(
                                    when {
                                        page != null -> pageKind(shownList(page))
                                        !settingsOpen -> section.title
                                        appearanceOpen -> "Оформление"
                                        else -> "Настройки"
                                    },
                                    Modifier.weight(1f),
                                    transitionSpec = {
                                        (fadeIn(tween(220)) + slideInVertically { it / 3 }) togetherWith fadeOut(tween(150))
                                    },
                                    label = "title",
                                ) { title ->
                                    Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium,
                                        maxLines = 1)
                                }
                                if (!settingsOpen && page == null) {
                                    IconButton(onClick = {
                                        clearSearch()
                                        settingsOpen = true
                                        appearanceOpen = false
                                        back = false
                                    }) { Icon(AppIcons.Settings, "Настройки") }
                                }
                            }
                            AnimatedVisibility(section == Section.SEARCH && !settingsOpen && page == null) {
                                LaunchedEffect(focusSearch) {
                                    if (focusSearch) searchFocus.requestFocus()
                                    focusSearch = false
                                }
                                SearchField(draft, { draft = it }, "Трек или исполнитель", clearable = draft.isNotEmpty() || query.isNotEmpty(),
                                    onClear = { clearSearch() }, onSearch = { search() }, Modifier.focusRequester(searchFocus))
                            }
                            AnimatedVisibility(services.size > 1 && !settingsOpen && page == null && section != Section.DOWNLOADS && section != Section.MIX) {
                                ServiceSwitch(services, service, { chooseService(it) },
                                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
                            }
                            if (service == MusicService.YOUTUBE && youtubeConfigCount == 0 && !settingsOpen && page == null && section != Section.DOWNLOADS) {
                                Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                                    shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.tertiaryContainer) {
                                    Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp)) {
                                        Text("Конфигурации YouTube не загружены", style = MaterialTheme.typography.titleSmall)
                                        Text("Обновите их в настройках, чтобы слушать без VPN.", style = MaterialTheme.typography.bodySmall)
                                        TextButton(onClick = { settingsOpen = true; appearanceOpen = false },
                                            modifier = Modifier.align(Alignment.End)) { Text("В настройки") }
                                    }
                                }
                            }
                            AnimatedVisibility(vkCards) {
                                PlaylistCards(MusicService.VK,
                                    session?.playlists?.takeIf { vkPlaylistsOn }?.map { Playlist(it.key, it.title, it.count, it.cover) }, null,
                                    vkPlaylist.takeIf { vkPlaylistsOn }.orEmpty(),
                                    onFriends = { openPage(MusicPage(MusicService.VK, MusicListKey(MusicSource.PEOPLE), "Друзья")) }) {
                                    vkPlaylist = it
                                    select(MusicSource.COLLECTION)
                                }
                            }
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                AnimatedContent(
                                    when {
                                        page != null -> pageId(pages.lastIndex)
                                        settingsOpen && appearanceOpen -> "appearance"
                                        settingsOpen -> "settings"
                                        !vk && section != Section.DOWNLOADS -> section.name + ":" + service.name
                                        else -> section.name
                                    },
                                    // In the glass style the bars below blur what scrolls under them.
                                    Modifier.fillMaxSize().then(if (glass) Modifier.hazeSource(screenHaze, zIndex = 1f) else Modifier),
                                    transitionSpec = { fadeIn(tween(220, delayMillis = 60)) togetherWith fadeOut(tween(120)) },
                                    label = "content",
                                ) { target ->
                                    // Exiting content keeps its own page, which is no longer on top.
                                    val shown = remember { page }
                                    val ofModule = if (shown != null) shown.service != MusicService.VK else target in moduleTabs
                                    when {
                                        target == "appearance" -> AppearanceScreen(
                                            style, { savePreference(styleKey, it.name) },
                                            theme, { savePreference(themeKey, it) },
                                            accent, { savePreference(accentKey, it.name) },
                                            hideTabLabels, { savePreference(hideTabLabelsKey, it) },
                                        )
                                        target == "settings" -> {
                                            val release = availableRelease
                                            val progress = downloadProgress
                                            SettingsScreen(
                                                diagnostic = { session?.diagnose() },
                                                appearance = "${style.title} · $theme · ${accent.title}",
                                                onAppearance = { appearanceOpen = true },
                                                equalizer = owner?.equalizer ?: EqualizerSettings(),
                                                onEqualizer = { equalizerOpen = true },
                                                uncensored = uncensored,
                                                onUncensored = {
                                                    savePreference(uncensoredKey, it)
                                                    // Its lists of the last minute still have the tracks of the base, or lack them.
                                                    owner?.module(MusicService.YANDEX)?.clearCache()
                                                },
                                                originals = owner?.originals?.tracks?.size,
                                                downloads = downloads,
                                                onDownloads = {
                                                    settingsOpen = false
                                                    favoritesSelected = true
                                                    notice = null
                                                },
                                                autoDownload = autoDownload,
                                                onAutoDownload = { savePreference(autoDownloadKey, it) },
                                                saveFolder = remember(preferences[saveFolderKey]) { preferences[saveFolderKey]?.let(::folderName) },
                                                onSaveFolder = {
                                                    try {
                                                        pickSaveFolder.launch(null)
                                                    } catch (_: ActivityNotFoundException) {
                                                        notice = "На телефоне нет приложения для выбора папки"
                                                    }
                                                },
                                                onOwnMemory = { savePreference(saveFolderKey, null) },
                                                canClearDownloads = favorites.isNotEmpty(),
                                                onClearDownloads = { clearDownloadsOpen = true },
                                                vkPlaylists = vkPlaylistsOn,
                                                onVkPlaylists = { savePreference(vkPlaylistsKey, it) },
                                                canClearCache = session?.available == true && !loginInProgress && !loginRequired && !signingOut ||
                                                    services.size > 1,
                                                onClearCache = {
                                                    if (session?.available == true && !loginInProgress && !loginRequired && !signingOut) {
                                                        session.clearListCache()
                                                    }
                                                    services.forEach { owner?.module(it)?.clearCache() }
                                                    notice = "Кэш сброшен, списки загрузятся заново"
                                                },
                                                canSignOut = session?.available == true && !loginInProgress && !loginRequired && !signingOut,
                                                onSignOut = {
                                                    if (session?.openSignOut() == true) {
                                                        // The other services play on: they have accounts of their own.
                                                        if (owner?.online?.row?.service == MusicService.VK) owner.stopProbe()
                                                        notice = null
                                                        settingsOpen = false
                                                        vkPlaylist = ""
                                                    }
                                                },
                                                modules = MusicService.entries.filter { it != MusicService.VK }.map { item ->
                                                    val account = owner?.module(item)?.takeIf { it.signedIn }
                                                    ModuleSetting(item, item in services,
                                                        account?.let {
                                                            it.account ?: if (it.accountFailed) "Не удалось проверить аккаунт" else "Проверяем аккаунт…"
                                                        },
                                                        onEnabled = { savePreference(enabledKey(item), it) },
                                                        onAccount = {
                                                            if (account != null) {
                                                                if (owner.online?.row?.service == item) owner.stopProbe()
                                                                account.signOut()
                                                                notice = "Вы вышли из ${item.of}"
                                                            } else moduleLogin = item
                                                        })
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
                                                autoUpdate = autoUpdate,
                                                onAutoUpdate = { savePreference(autoUpdateKey, it) },
                                            )
                                        }
                                        target == Section.DOWNLOADS.name -> if (favorites.isEmpty()) {
                                            StateMessage(AppIcons.Download, "Загрузок пока нет",
                                                "Скачайте трек из «Моей музыки» или чарта, и он будет играть без интернета")
                                        } else savedStates.SaveableStateProvider(target) {
                                            DownloadsList(
                                                favorites, downloads, currentKey, player?.playing == true, services.size > 1,
                                                onRowClick = { track, current -> if (current) fullPlayer(true) else owner?.playOffline(track) },
                                                artistItem = { row, close -> artistItems(row, null, close) },
                                                remove = { pendingOfflineRemoval = it },
                                            )
                                        }
                                        ofModule -> {
                                            // Exiting content keeps its own service and source, so two lists never share a saved-state key.
                                            val from = shown?.service ?: MusicService.valueOf(target.substringAfter(':'))
                                            val music = owner?.module(from)
                                            val listKey = shown?.list ?: moduleKey(from, Section.valueOf(target.substringBefore(':')).source ?: MusicSource.COLLECTION)
                                            val list = listKey.source
                                            val snapshot = music?.snapshot(listKey)
                                            val listAttempt = (music as? YouTubeMusic)?.visibleAttempt(listKey)
                                            val loadingLabel = when (list) {
                                                MusicSource.CHART -> "Загружаем чарт YouTube…"
                                                MusicSource.SEARCH -> "Ищем музыку на YouTube…"
                                                else -> "Загружаем список YouTube…"
                                            }
                                            val open = music != null && (music.signedIn || !music.needsSignIn(list))
                                            LaunchedEffect(music, listKey, music?.signedIn) { music?.selectList(listKey, back = back) }
                                            when {
                                                music == null || !music.ready -> if (list != MusicSource.MIX) {
                                                    if (from == MusicService.YOUTUBE) StateMessage(null, loadingLabel, progress = true)
                                                    else SkeletonList()
                                                }
                                                list == MusicSource.MIX -> MixScreen(
                                                    service = from,
                                                    label = when {
                                                        from == MusicService.YOUTUBE && mixPreparing -> "Загружаем микс YouTube…"
                                                        !open -> "Войдите в ${from.to}, чтобы слушать рекомендации"
                                                        music.signedIn -> "Рекомендации ${from.of} для вас"
                                                        else -> "Радио по чарту ${from.of}"
                                                    },
                                                    playing = mixCurrent && player?.playing == true,
                                                    music = player?.playing == true,
                                                    preparing = mixPreparing,
                                                    animate = !showPlayer,
                                                    track = currentRow.takeIf { mixCurrent },
                                                    uncensored = player?.original == true,
                                                    audio = nativePlayer?.track?.takeIf { it.external == null }?.audio,
                                                    localCover = nativePlayer?.track?.cover,
                                                    position = { nativePlayer?.position() ?: 0 },
                                                    streamPulse = { nativePlayer?.streamPulse() ?: 0f },
                                                    collection = playerActions.first(),
                                                    onPlay = {
                                                        notice = null
                                                        when {
                                                            !open -> moduleLogin = from
                                                            mixCurrent && player != null -> command(
                                                                if (player.playing) VkPlayerCommand.PAUSE else VkPlayerCommand.PLAY)
                                                            !mixPreparing -> owner.playMix(from)
                                                        }
                                                    },
                                                    onOpenPlayer = { fullPlayer(true) },
                                                    onNext = { command(VkPlayerCommand.NEXT) },
                                                    onSettings = null,
                                                    switch = serviceSwitch,
                                                )
                                                !open -> StateMessage(AppIcons.MusicNote, "Войдите в ${from.to}",
                                                    "Музыка загрузится из вашего аккаунта") {
                                                    Button(onClick = { moduleLogin = from }) { Text("Войти в ${from.to}") }
                                                }
                                                list == MusicSource.SEARCH && query.isBlank() -> StateMessage(AppIcons.Search,
                                                    "Найдите музыку", "Введите название трека или исполнителя")
                                                else -> Column(Modifier.fillMaxSize()) {
                                                    if (from == MusicService.YOUTUBE && music.isLoading(listKey) && snapshot?.rows?.isNotEmpty() == true) {
                                                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                                                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                                            Text(listAttempt ?: loadingLabel, style = MaterialTheme.typography.bodySmall)
                                                        }
                                                    }
                                                    if (list == MusicSource.COLLECTION) {
                                                        PlaylistCards(from, music.playlists, music.likedCount.takeIf { music.playlists != null },
                                                            modulePlaylists[from].orEmpty()) {
                                                            modulePlaylists = modulePlaylists + (from to it)
                                                            select(MusicSource.COLLECTION)
                                                        }
                                                    }
                                                    Box(Modifier.weight(1f)) {
                                                        when {
                                                            snapshot != null && (snapshot.rows.isNotEmpty() || !snapshot.head?.cards.isNullOrEmpty()) -> savedStates.SaveableStateProvider(
                                                                if (list == MusicSource.COLLECTION) target + "/" + listKey.query else target,
                                                            ) {
                                                                val title = shown?.let { snapshot.head?.title ?: it.title }
                                                                MusicList(
                                                                    list, snapshot.rows, player,
                                                                    currentKey, owner?.originals?.tracks, false, savedKeys, savedIds, owner?.saving,
                                                                    hasMore = snapshot.nextPage != null,
                                                                    loadingMore = music.isLoading(listKey),
                                                                    moreFailed = music.failure(listKey) != null,
                                                                    loadMore = { music.loadMore(listKey) },
                                                                    onRowClick = { row, current ->
                                                                        if (current) fullPlayer(true)
                                                                        else {
                                                                            notice = null
                                                                            // A failure comes as the player's own notice, which names the reason.
                                                                            owner?.playOnline(list, listKey.query, row, listTitle = title) {}
                                                                        }
                                                                    },
                                                                    top = listTop(shown, snapshot.head) { openCard(from, it) },
                                                                ) { row, close ->
                                                                    val liked = row.key in music.liked
                                                                    if (!row.removed) DropdownMenuItem(
                                                                        text = { Text(if (liked) "Убрать из «Мне нравится»" else "Мне нравится") },
                                                                        leadingIcon = { Icon(if (liked) AppIcons.Favorite else AppIcons.FavoriteBorder, null) },
                                                                        enabled = music.likePending == null,
                                                                        onClick = {
                                                                            close()
                                                                            like(row)
                                                                        },
                                                                    )
                                                                    artistItems(row, title.takeIf { list == MusicSource.ARTIST }, close)
                                                                    offlineItem(row, close)
                                                                }
                                                            }
                                                            music.isLoading(listKey) || snapshot == null && music.failure(listKey) == null ->
                                                                if (from == MusicService.YOUTUBE) StateMessage(null, loadingLabel, listAttempt, progress = true)
                                                                else PageFrame(shown) { SkeletonList() }
                                                            else -> PageFrame(shown) { StateMessage(
                                                                when {
                                                                    snapshot == null -> AppIcons.CloudOff
                                                                    list == MusicSource.SEARCH -> AppIcons.SearchOff
                                                                    else -> AppIcons.MusicOff
                                                                },
                                                                when {
                                                                    snapshot == null -> "Не удалось получить список ${from.of}"
                                                                    list == MusicSource.SEARCH -> "Ничего не найдено"
                                                                    else -> "В списке пока нет треков"
                                                                },
                                                                if (snapshot != null) null
                                                                else when (val error = music.failure(listKey)) {
                                                                    is YouTubeConfigurationUnavailable -> YouTubeConfigurationUnavailable.MESSAGE
                                                                    is ServiceRefusal -> error.message ?: from.unreachable
                                                                    else -> from.unreachable
                                                                },
                                                            ) {
                                                                OutlinedButton(onClick = { load(refresh = true) }) { Text("Повторить") }
                                                            } }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        else -> {
                                            // Exiting content keeps its own source, so two lists never share a saved-state key.
                                            val (list, listQuery) = shown?.list ?: vkList(Section.valueOf(target).source ?: MusicSource.COLLECTION)
                                            val listSnapshot = session?.listSnapshot(list, listQuery)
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
                                                // With a module on, the main screen stays to switch services, and its play button signs in to VK.
                                                list == MusicSource.MIX && (services.size > 1 || !loginRequired && session.bridgeAvailable) -> MixScreen(
                                                    service = MusicService.VK,
                                                    label = if (loginRequired) "Войдите в VK, чтобы слушать микс" else preferences[mixLabelKey].orEmpty(),
                                                    playing = mixCurrent && player?.playing == true,
                                                    music = player?.playing == true,
                                                    preparing = mixPreparing,
                                                    animate = !showPlayer,
                                                    track = currentRow.takeIf { mixCurrent },
                                                    uncensored = player?.original == true,
                                                    audio = nativePlayer?.track?.takeIf { it.external == null }?.audio,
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
                                                            !mixPreparing -> owner?.playMix(MusicService.VK, preferences[mixOptionsKey].orEmpty())
                                                        }
                                                    },
                                                    onOpenPlayer = { fullPlayer(true) },
                                                    onNext = { command(VkPlayerCommand.NEXT) },
                                                    onSettings = if (loginRequired) null else ({ mixSettingsOpen = true }),
                                                    switch = serviceSwitch,
                                                )
                                                loginRequired -> StateMessage(AppIcons.MusicNote, "Войдите в VK",
                                                    "Музыка загружается из вашего аккаунта ВКонтакте") {
                                                    Button(onClick = { openLogin() }) { Text("Войти в VK") }
                                                }
                                                !session.bridgeAvailable -> StateMessage(AppIcons.CloudOff, "Обновите Android System WebView",
                                                    "Без новой версии WebView список музыки недоступен")
                                                list == MusicSource.SEARCH && query.isBlank() -> StateMessage(AppIcons.Search,
                                                    "Найдите музыку", "Введите название трека или исполнителя")
                                                list == MusicSource.PEOPLE -> savedStates.SaveableStateProvider(target) {
                                                    PeopleScreen(session, people, onAsk = {
                                                        people = it
                                                        back = false
                                                        load()
                                                    }, onRetry = { load(refresh = true) }, onOpen = { openCard(MusicService.VK, it) })
                                                }
                                                listSnapshot != null && (listSnapshot.rows.isNotEmpty() || !listSnapshot.head?.cards.isNullOrEmpty()) -> savedStates.SaveableStateProvider(
                                                    if (list == MusicSource.PLAYLIST) target + "/" + listQuery else target,
                                                ) {
                                                    val title = shown?.let { listSnapshot.head?.title ?: it.title }
                                                    MusicList(
                                                        list, listSnapshot.rows, player,
                                                        currentKey, owner?.originals?.tracks, actionPending, savedKeys, savedIds, owner?.saving,
                                                        hasMore = session.hasMore(list, listSnapshot.query),
                                                        loadingMore = session.isLoadingMore(list, listSnapshot.query),
                                                        moreFailed = session.loadMoreFailed(list, listSnapshot.query),
                                                        loadMore = { session.loadMore(list, listSnapshot.query) },
                                                        onRowClick = { row, current ->
                                                            if (current) fullPlayer(true)
                                                            else {
                                                                notice = null
                                                                owner?.playOnline(list, listSnapshot.query, row, listTitle = title) {
                                                                    if (!it) notice = "Не удалось включить трек"
                                                                }
                                                            }
                                                        },
                                                        top = listTop(shown, listSnapshot.head) { openCard(MusicService.VK, it) },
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
                                                        artistItems(row, title.takeIf { list == MusicSource.ARTIST }, close)
                                                        offlineItem(row, close)
                                                    }
                                                }
                                                session.isLoadingList(list, listQuery) -> PageFrame(shown) { SkeletonList() }
                                                else -> {
                                                    // A lost VK sign-in has its own screen above, so here only the cause and a retry are shown.
                                                    val failure = session.listFailure(list, listQuery).takeIf { listSnapshot == null }
                                                    PageFrame(shown) { StateMessage(
                                                        when {
                                                            listSnapshot == null && failure?.closed != true -> AppIcons.CloudOff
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
                                                        if (failure?.closed != true) OutlinedButton(onClick = { load(refresh = true) }) { Text("Повторить") }
                                                    } }
                                                }
                                            }
                                        }
                                    }
                                }
                                if (glass) {
                                    val density = LocalDensity.current
                                    Column(
                                        Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                                            .onSizeChanged { barsHeight.value = with(density) { it.height.toDp() } },
                                        content = bottomBars,
                                    )
                                }
                            }
                            if (!glass) bottomBars()
                        }
                    }
                }

                AnimatedVisibility(
                    showPlayer && !showLogin,
                    enter = slideInVertically(spring(stiffness = Spring.StiffnessMediumLow)) { it } + fadeIn(),
                    exit = slideOutVertically(tween(250)) { it } + fadeOut(tween(250)),
                ) {
                    // The floating bars are under the full player, so it needs no room for them.
                    val row = currentRow ?: localTrack?.row
                    CompositionLocalProvider(LocalBottomInset provides noInset) { FullPlayer(
                        // The mix ignores shuffling, so its switch is shown as unavailable.
                        shownPlayer?.let { if (mixPlaying) it.copy(shuffle = null) else it }, nativePlayer?.track?.cover, playerActions,
                        onClose = { fullPlayer(false) },
                        onCommand = { action, permille -> command(action, permille) },
                        onToggleMode = { toggleMode(it) },
                        progress = played,
                        sounding = sounding,
                        pulse = bass,
                        service = playingService.takeIf { services.size > 1 },
                        from = playingFrom,
                        onArtist = row?.artists?.singleOrNull()?.let { artist ->
                            { openPage(MusicPage(row.service, MusicListKey(MusicSource.ARTIST, artist.id), artist.name)) }
                        },
                        artistMenu = if (row != null && row.service in services) ({ close -> artistItems(row, null, close) }) else null,
                        lyrics = if (lyricsOpen && playingService != null) ({
                            LyricsView(lyrics, playingService, { nativePlayer?.position() ?: 0 }, { start ->
                                // Rounded up: a tenth of a percent short is still the line before.
                                shownPlayer?.durationMs?.takeIf { it > 0 }?.let { command(VkPlayerCommand.SEEK, ((start * 1_000 + it - 1) / it).toInt()) }
                            }, onRetry = { lyrics = null })
                        }) else null,
                    ) }
                }

                val joining = moduleLogin
                if (joining != null && owner != null && joining in services) {
                    ModuleLogin(joining, onCancel = { moduleLogin = null }, onCredential = { credential ->
                        moduleLogin = null
                        notice = "Входим в ${joining.to}…"
                        owner.module(joining)?.signIn(credential) {
                            notice = if (it) "Вы вошли в ${joining.to}" else "Не удалось войти в ${joining.to}"
                        }
                    })
                }

                // Notices stand above the bar of a downloaded update; both keep clear of the mini player's seek bar.
                Column(
                    Modifier.align(Alignment.BottomCenter).safeDrawingPadding()
                        .padding(bottom = if (showPlayer) 24.dp
                            else (if (player != null && !mixHero) 180.dp else 92.dp) + if (glass) 12.dp else 0.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // The glass blurs only the lists, so over the full player or a login page a notice is a card.
                    val overLists = !showPlayer && !showLogin && moduleLogin == null
                    if (youtubeAttempt != null) {
                        BottomCard(screenHaze.takeIf { overLists }, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                            Row(Modifier.padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                Text(youtubeAttempt, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                    NoticeBanner(message?.takeIf { it !in dismissed }, screenHaze.takeIf { overLists }) {
                        dismissed += it
                        if (notice == it) notice = null
                    }
                    AnimatedVisibility(autoUpdate && updateApkPath != null && !updateLater && overLists,
                        enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
                        UpdateBar(availableRelease?.name, screenHaze, onLater = { updateLater = true }, onInstall = { installUpdate() })
                    }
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

/** A bar of the screen bottom: as it is in the standard style, on a floating pane of glass in the glass style. */
@Composable
private fun GlassBar(glass: Boolean, haze: HazeState, shape: Shape, content: @Composable () -> Unit) {
    if (glass) Glass(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp), shape, haze) { content() } else content()
}

/**
 * A card over the bottom of the screen, dressed like the mini player: a pane of glass in the glass style, a raised card in the
 * standard one. Without [haze] it is a card in both styles.
 */
@Composable
private fun BottomCard(haze: HazeState?, modifier: Modifier, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(24.dp)
    val card = modifier.padding(horizontal = 12.dp).fillMaxWidth()
    // Over the lists the glass needs its blur, or the rows behind would show through the text.
    if (LocalGlass.current && haze != null) Glass(card, shape, haze) { content() }
    else Surface(card, shape = shape, color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 6.dp) { content() }
}

/** A downloaded update waits here. «Позже» hides the bar until the app is opened again, «Установить» opens the installer. */
@Composable
private fun UpdateBar(version: String?, haze: HazeState, onLater: () -> Unit, onInstall: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val glass = LocalGlass.current
    BottomCard(haze, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        Column(Modifier.padding(start = 16.dp, top = 14.dp, end = 12.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(40.dp).background(if (glass) colors.primary.copy(alpha = 0.16f) else colors.primaryContainer, CircleShape),
                    contentAlignment = Alignment.Center) {
                    Icon(AppIcons.Update, null, Modifier.size(22.dp), tint = colors.primary)
                }
                Column(Modifier.weight(1f).padding(start = 14.dp)) {
                    Text("Обновление готово к установке", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                    Text(if (version != null) "Версия $version уже скачана" else "Новая версия уже скачана",
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
            }
            Row(Modifier.align(Alignment.End).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onLater, colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurfaceVariant)) {
                    Text("Позже")
                }
                Button(onClick = onInstall) { Text("Установить") }
            }
        }
    }
}

@Composable
private fun NoticeBanner(message: String?, haze: HazeState?, onDismiss: (String) -> Unit) {
    AnimatedContent(
        message,
        transitionSpec = { (slideInVertically { it } + fadeIn()) togetherWith (slideOutVertically { it } + fadeOut()) },
        label = "notice",
    ) { text ->
        if (text != null) {
            // A swipe to either side hides the notice at once; screen readers get the same as an action.
            SwipeToDismissBox(rememberSwipeToDismissBoxState(), backgroundContent = {}, onDismiss = { onDismiss(text) }) {
                BottomCard(haze, Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                    customActions = listOf(CustomAccessibilityAction("Скрыть") { onDismiss(text); true })
                }) {
                    Text(text, Modifier.padding(horizontal = 18.dp, vertical = 16.dp), style = MaterialTheme.typography.bodyMedium)
                }
            }
        } else {
            Spacer(Modifier.fillMaxWidth())
        }
    }
}
