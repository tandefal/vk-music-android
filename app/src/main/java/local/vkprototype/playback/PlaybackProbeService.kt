package local.vkprototype.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.session.MediaSessionCompat
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.media.MediaBrowserServiceCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import local.vkprototype.R
import local.vkprototype.data.EqualizerSettings
import local.vkprototype.data.OfflineLibrary
import local.vkprototype.data.OfflineTrack
import local.vkprototype.data.SaveFolderUnavailable
import local.vkprototype.data.autoDownloadKey
import local.vkprototype.data.equalizerKey
import local.vkprototype.data.loadTrackArtwork
import local.vkprototype.data.saveFolderKey
import local.vkprototype.data.services
import local.vkprototype.data.settingsStore
import local.vkprototype.data.uncensoredKey
import local.vkprototype.modules.Lyrics
import local.vkprototype.modules.MusicModule
import local.vkprototype.modules.MusicService
import local.vkprototype.modules.OriginalsBase
import local.vkprototype.modules.ServiceRefusal
import local.vkprototype.modules.removed
import local.vkprototype.modules.service
import local.vkprototype.modules.serviceOf
import local.vkprototype.ui.MainActivity
import local.vkprototype.vkweb.MusicListKey
import local.vkprototype.vkweb.MusicRow
import local.vkprototype.vkweb.MusicSnapshot
import local.vkprototype.vkweb.MusicSource
import local.vkprototype.vkweb.OnlinePlayer
import local.vkprototype.vkweb.VkCursor
import local.vkprototype.vkweb.VkApiError
import local.vkprototype.vkweb.VkListPage
import local.vkprototype.vkweb.VkPlayerCommand
import local.vkprototype.vkweb.VkPlayerControls
import local.vkprototype.vkweb.VkWebSession
import local.vkprototype.vkweb.VkStream
import local.vkprototype.vkweb.downloadCover
import local.vkprototype.vkweb.sameRecording
import local.vkprototype.ymusic.YandexMusic
import local.vkprototype.ytmusic.YouTubeMusic
import local.vkprototype.ytmusic.YouTubeConnectionProgress
import local.vkprototype.ytmusic.YouTubeConfigurationUnavailable
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

/** The player of the app and, through the media browser, of Android Auto: its lists are in [AutoLibrary]. */
internal class PlaybackProbeService : MediaBrowserServiceCompat() {
    /** [listTitle] names the artist, the album or the person whose list plays, as the list may be gone by then. */
    data class OnlineTrack(val source: MusicSource, val query: String, val row: MusicRow, val listTitle: String? = null)
    inner class LocalBinder : Binder() {
        val service: PlaybackProbeService get() = this@PlaybackProbeService
    }

    private val binder = LocalBinder()
    private val handler = Handler(Looper.getMainLooper())
    private val work = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val auto = AutoLibrary(this, work)
    private val library by lazy { OfflineLibrary(this) }
    val player by lazy { NativePlayer(this, ::move, ::playerFailed, ::streamLost) { equalizer } }
    var equalizer by mutableStateOf(EqualizerSettings())
        private set
    private var equalizerLoaded = false
    var youtubeProgress by mutableStateOf<YouTubeConnectionProgress?>(null)
        private set
    var online by mutableStateOf<OnlineTrack?>(null)
        private set
    val currentDownload: OfflineTrack? get() = player.track.takeIf { online == null }
    private val playbackCache by lazy { File(cacheDir, "playback-audio") }
    private var playbackJob: Job? = null
    /** Not observable by itself: the job always ends together with a change of [online], the player state or a notice. */
    val preparing: Boolean get() = playbackJob?.isActive == true
    var mixStarting by mutableStateOf(false)
        private set
    private var playWhenReady = true
    private var onlineQueue = emptyList<MusicRow>()
    private var collectionSnapshot: MusicSnapshot? = null
    private var removedIndex: Int? = null
    private var queueCursor: VkCursor? = null
    private var queuePageJob: Job? = null
    /** A page asked for before the queue runs out: the next mix batch or, with shuffle, more of the list. */
    private var prefetchJob: Job? = null
    private var prefetchAt = 0L
    /** Keys played this round, so with shuffle no track repeats before the others have played. */
    private val played = mutableSetOf<String>()
    /** The link of the next mix track, fetched while the current one ends. */
    private var nextStream: Pair<String, VkStream>? = null
    private var nextStreamAt = 0L
    private var nextStreamKey: String? = null
    private var recovery: Job? = null
    private var recoveries = 0
    /** Where the queue went to reach the playing track, so one that cannot play is passed the same way; 0 when picked by hand. */
    private var skipDirection = 0
    private var skipped = 0
    private var lostAt = 0L
    private var linkingDownloads = false
    var favorites by mutableStateOf(emptyList<OfflineTrack>())
        private set
    var saving by mutableStateOf<String?>(null)
        private set
    var offlineNotice by mutableStateOf<String?>(null)
        private set
    private var mediaSession: MediaSession? = null
    private var emptySince = 0L
    private var shownCard: Card? = null
    private var artworkSource: Pair<String?, File?>? = null
    private var artwork: Bitmap? = null
    private var artworkJob: Job? = null
    private var autoDownload = false
    private var saveFolder: String? = null
    private lateinit var libraryStartup: Job
    private var retrySaveAt = 0L
    /** VK and the services whose modules are on. */
    private var services = listOf(MusicService.VK)
    private var last: LastTrack? = null
    private val lastFile by lazy { File(filesDir, "last-track.json") }
    /** The track, whether it plays and its half-minute when [last] was saved, so a killed app loses half a minute at most. */
    private var savedPlace: Triple<String?, Boolean, Long>? = null
    /** Outlives [work], so the place saved while the service closes still reaches the disk; one write at a time, in order. */
    private val saves = CoroutineScope(Dispatchers.IO.limitedParallelism(1))
    /** The originals of censored tracks, which play instead of the audio of the service. */
    val originals by lazy { OriginalsBase(File(cacheDir, "originals"), work, ::replaceDownloads) }
    /** Keys of the downloads whose audio is being replaced with the original. */
    private val replacing = mutableSetOf<String>()
    private val yandex by lazy { YandexMusic(applicationContext, work) { originals.tracks } }
    private val youtube by lazy { YouTubeMusic(applicationContext, work) }

    /** The module behind the tracks and lists of [service]; VK has none, its lists come from [session]. */
    fun module(service: MusicService): MusicModule<*>? = when (service) {
        MusicService.VK -> null
        MusicService.YANDEX -> yandex
        MusicService.YOUTUBE -> youtube
    }

    private data class Card(val title: String, val artist: String, val duration: Long?,
                            val controls: VkPlayerControls, val artwork: Bitmap?, val service: MusicService?)

    private val refreshControls = object : Runnable {
        override fun run() {
            val owner = mediaSession ?: return
            val playing = player.state
            if (player.isPlaying) autoSave()
            if (player.isPlaying) prefetch()
            // Until its length is known a track has not started, and the place saved before stays.
            val place = playing?.takeIf { it.durationMs != null }
                ?.let { Triple(online?.row?.key ?: player.track?.key, it.playing, (it.positionMs ?: 0) / 30_000) }
            if (place != null && place != savedPlace) {
                savedPlace = place
                rememberPlace()
            }
            val pending = online?.takeIf { playing == null && playbackJob?.isActive == true }
            val state = playing ?: pending?.row?.let { row ->
                OnlinePlayer(row.title, row.artist, null, null, "", "", false, false, false, row.cover, null, null)
            }
            val canSkip = if (online != null) {
                onlineQueue.size > 1 || removedIndex != null && onlineQueue.isNotEmpty() || queueCursor != null
            } else favorites.size > 1
            val controls = VkPlayerControls(playing?.canSeek == true && !playing.playing,
                playing?.playing == true, canSkip, canSkip)
            updateControls(owner, state, controls, player.track?.cover)
            if (mediaSession === owner) handler.postDelayed(this, 800)
        }
    }

    private var webContext: MutableContextWrapper? = null
    var session by mutableStateOf<VkWebSession?>(null)
        private set

    // Android Auto connects through the media browser interface, the screen binds to the service itself.
    override fun onBind(intent: Intent?): IBinder? = if (intent?.action == SERVICE_INTERFACE) super.onBind(intent) else binder

    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?) =
        auto.root(clientPackageName, clientUid, rootHints)

    override fun onLoadChildren(parentId: String, result: Result<List<MediaBrowserCompat.MediaItem>>) =
        auto.loadChildren(parentId, result)

    override fun onSearch(query: String, extras: Bundle?, result: Result<List<MediaBrowserCompat.MediaItem>>) =
        auto.search(query, result)

    override fun onCreate() {
        super.onCreate()
        // The token carries only the platform session, so Android Auto reads its state directly, as the notification does.
        sessionToken = MediaSessionCompat.Token.fromToken(browserSession.sessionToken)
        showIdle()
        playbackCache.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".m4a") }.forEach(File::delete)
        libraryStartup = work.launch {
            favorites = library.readAtStartup()
            last = withContext(Dispatchers.IO) { LastTrack.read(lastFile) }
            // Read here too: Play may come before the settings below, and a track of a module plays only while it is on.
            val preferences = try {
                settingsStore.data.first()
            } catch (_: IOException) {
                emptyPreferences()
            }
            services = preferences.services
            originals.switch(preferences[uncensoredKey] != false)
            showIdle()
        }
        work.launch {
            try {
                settingsStore.data.collect { preferences ->
                    autoDownload = preferences[autoDownloadKey] == true
                    saveFolder = preferences[saveFolderKey]
                    originals.switch(preferences[uncensoredKey] != false)
                    val enabled = preferences.services
                    // Switching a module off takes its tracks out of the player at once.
                    if ((online?.row?.key ?: player.track?.key)?.let { serviceOf(it) in enabled } == false) stopProbe()
                    // Android Auto shows the tab of a module and a last track from there only while the module is on.
                    if (enabled != services) {
                        services = enabled
                        notifyChildrenChanged(AUTO_ROOT)
                        showIdle()
                    }
                    // Later writes come from this service, so only the stored value at start-up is read back.
                    if (!equalizerLoaded) {
                        equalizerLoaded = true
                        applyEqualizer(EqualizerSettings.decode(preferences[equalizerKey]))
                    }
                }
            } catch (_: IOException) {
                autoDownload = false
            }
        }
    }

    fun updateEqualizer(settings: EqualizerSettings, persist: Boolean) {
        equalizerLoaded = true
        applyEqualizer(settings)
        if (persist) work.launch {
            try {
                settingsStore.edit { it[equalizerKey] = settings.encode() }
            } catch (_: IOException) {
                offlineNotice = "Не удалось сохранить настройки эквалайзера"
            }
        }
    }

    private fun applyEqualizer(settings: EqualizerSettings) {
        equalizer = settings
        player.refreshEqualizer()
    }

    private fun autoSave() {
        // The save waits until the stream has fetched the whole track and then copies it from the stream cache.
        if (saving != null || SystemClock.elapsedRealtime() < retrySaveAt || !player.streamLoaded) return
        val track = online
        val copy = playingCopy()
        if (copy != null) {
            if (copy.original || player.state?.original != true) return
            retrySaveAt = SystemClock.elapsedRealtime() + 15_000
            work.launch { replaceCensored(copy) }
        } else if (autoDownload && track != null && track.source in keptLists && removedIndex == null) saveTrack(track.row, quiet = true)
    }

    /** The download of the playing track. */
    private fun playingCopy(): OfflineTrack? = player.track ?: online?.let { playing -> favorites.firstOrNull { it.matches(playing.row) } }

    /**
     * Downloads saved with the censorship become originals by themselves. All of them take hundreds of megabytes, so not over
     * mobile internet: there only the one that plays is replaced.
     */
    private suspend fun replaceDownloads() {
        libraryStartup.join()
        for (key in favorites.map { it.key }) favorites.firstOrNull { it.key == key }?.let { replaceCensored(it, overMobile = false) }
    }

    private suspend fun replaceCensored(track: OfflineTrack, overMobile: Boolean = true) {
        if (track.original || !replacing.add(track.key)) return
        try {
            val original = originals.find(track.row) { track.durationMs(applicationContext) } ?: return
            if (!overMobile && mobileInternet()) return
            val source = originals.stream(original) ?: return
            library.replace(track, { audio -> copyStream(applicationContext, track.key, source, audio, 300_000_000) }) { replaced ->
                favorites = favorites.map { if (it.key == track.key) replaced else it }
                if (player.track?.key == track.key) player.replace(replaced)
            }
            originals.words(original)?.let { library.setLyrics(track, it) }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // The censored copy stays and is tried again in a quarter of an hour.
        } finally {
            replacing -= track.key
        }
    }

    /** A VPN tells the network under it as well. */
    private fun mobileInternet(): Boolean {
        val networks = getSystemService(ConnectivityManager::class.java)
        return networks.getNetworkCapabilities(networks.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
    }

    fun saveTrack(row: MusicRow, quiet: Boolean = false) {
        if (row.service == MusicService.VK && session == null) return
        if (saving != null || favorites.any { it.matches(row) }) return
        saving = row.key
        if (!quiet) offlineNotice = null
        work.launch {
            try {
                libraryStartup.join()
                if (favorites.any { it.matches(row) }) return@launch
                // The playing link is reused only when everything is cached: a part still missing may need a fresh link.
                val source = player.streamOf(row)?.takeIf { player.streamLoaded } ?: stream(row)
                val saved = library.save(row, saveFolder, source.original) { audio, cover ->
                    download(row, source, audio, cover)
                }
                // A file deleted in the user's folder leaves its name, and with it its link, to the next one.
                favorites = listOf(saved) + favorites.filter { saved.external == null || it.external != saved.external }
                // The words come along; a track whose words did not load is saved all the same.
                work.launch {
                    try {
                        lyrics(row)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                    }
                }
                if (!quiet) offlineNotice = "\u0422\u0440\u0435\u043a \u0441\u043e\u0445\u0440\u0430\u043d\u0451\u043d \u0432 \u00ab\u0417\u0430\u0433\u0440\u0443\u0437\u043a\u0438\u00bb"
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val folderLost = error is SaveFolderUnavailable
                // The folder will not come back by itself, so the next try is the next track's.
                if (quiet && online?.row?.key == row.key) retrySaveAt = if (folderLost) Long.MAX_VALUE else SystemClock.elapsedRealtime() + 15_000
                if (!quiet || folderLost) offlineNotice = failure(error, "Не удалось сохранить трек. Попробуйте ещё раз", row.service)
            } finally {
                saving = null
            }
        }
    }

    /** The words of a track, or null when its service has none; a download keeps its own, to be read without a network. */
    suspend fun lyrics(row: MusicRow): Lyrics? {
        libraryStartup.join()
        val saved = favorites.firstOrNull { it.matches(row) }
        val kept = saved?.let { library.lyrics(it) }
        if (kept != null && saved.original) return kept
        val module = module(row.service)
        // The words kept with a censored copy are censored too.
        val original = originals.find(row) { row.durationMs ?: saved?.durationMs(applicationContext) }
        val words = original?.let { originals.words(it) } ?: kept
            ?: if (module != null) module.lyrics(row) else (session ?: throw IOException("VK session is closed")).lyrics(row)
        if (saved != null && words != null) try {
            library.setLyrics(saved, words)
        } catch (_: IOException) {
            // They are read again next time.
        }
        return words
    }

    fun playOffline(track: OfflineTrack, startAt: Long = 0) {
        played.clear()
        startOffline(track, startAt)
    }

    /** «Загрузки» as the app shows them: with a module off its tracks stay on the phone but out of sight. */
    private val shownDownloads: List<OfflineTrack> get() = favorites.filter { serviceOf(it.key) in services }

    suspend fun downloads(): List<OfflineTrack> {
        libraryStartup.join()
        return shownDownloads
    }

    private fun startOffline(track: OfflineTrack, startAt: Long = 0, skip: Int = 0) {
        clearPlayback()
        skipDirection = skip
        if (skip == 0) skipped = 0
        offlineNotice = null
        startMediaControls()
        played += track.key
        retrySaveAt = 0L
        if (track.original || !originals.mayHave(track.row)) return player.play(track, startAt = startAt)
        // A download saved with the censorship waits a moment for the answer whether its original can play instead.
        player.announce(track)
        playWhenReady = true
        playbackJob = work.launch {
            val original = originals.find(track.row) { track.durationMs(applicationContext) }
            val source = original?.let { originals.stream(it) }
            // Its file can have got the original meanwhile.
            val now = player.track ?: return@launch
            player.play(now, start = playWhenReady, startAt = startAt, source = source.takeUnless { now.original })
        }
    }

    /** [page] is the list Android Auto showed: the car's lists are not kept in the screen's cache. */
    fun playOnline(source: MusicSource, query: String, row: MusicRow, page: VkListPage? = null, startAt: Long = 0,
                   listTitle: String? = null, onResult: (Boolean) -> Unit = {}) {
        if (row.service == MusicService.VK && session == null) return onResult(false)
        val snapshot = listSnapshot(row.service, source, query)
        collectionSnapshot = snapshot.takeIf { source == MusicSource.COLLECTION }
        val playing = online
        if (playing == null || playing.source != source || playing.query != query || playing.row.service != row.service) {
            onlineQueue = emptyList()
            played.clear()
        }
        val list = page ?: snapshot?.let { VkListPage(it.rows, it.nextPage) }
        // Another track of the same list keeps the later pages the queue has already loaded.
        adoptList(list?.rows.orEmpty().ifEmpty { listOf(row) }, list?.nextPage)
        playOnlineTrack(OnlineTrack(source, query, row, listTitle), onResult, startAt = startAt)
    }

    /** Takes the fresh first pages of the playing list and keeps the later pages the queue has loaded after them. */
    private fun adoptList(rows: List<MusicRow>, cursor: VkCursor?) {
        val kept = if (cursor != null) mergeQueue(rows, onlineQueue) else rows
        if (kept.size == rows.size) queueCursor = cursor
        onlineQueue = kept
    }

    /** Starts the mix of [service]; [options] are those of VK Mix, where an empty string plays the mix VK picks by itself. */
    fun playMix(service: MusicService, options: String = "") {
        if (mixStarting || service == MusicService.VK && session == null) return
        queuePageJob?.cancel()
        offlineNotice = null
        mixStarting = true
        playWhenReady = true
        queuePageJob = work.launch {
            try {
                val page = queuePage(service, MusicSource.MIX, options, null)
                ensureActive()
                val first = page.rows.firstOrNull() ?: throw IOException("The mix is empty")
                collectionSnapshot = null
                onlineQueue = appendQueuePage(MusicSource.MIX, emptyList(), page.rows)
                queueCursor = page.nextPage
                queuePageJob = null
                playOnlineTrack(OnlineTrack(MusicSource.MIX, options, first), start = playWhenReady, skip = 1)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                offlineNotice = failure(error, "Не удалось запустить «${service.mix}»" +
                    ((error as? VkApiError)?.let { " (код VK ${it.code})" } ?: ""), service).also(::reportError)
            } finally {
                mixStarting = false
            }
        }
    }

    private fun playOnlineTrack(track: OnlineTrack, onResult: (Boolean) -> Unit = {}, start: Boolean = true, skip: Int = 0,
                                startAt: Long = 0) {
        if (track.row.service == MusicService.VK && session == null) return onResult(false)
        skipDirection = skip
        if (skip == 0) skipped = 0
        queuePageJob?.cancel()
        queuePageJob = null
        playbackJob?.cancel()
        recovery?.cancel()
        recoveries = 0
        player.stop()
        online = track
        youtubeProgress = if (track.row.service == MusicService.YOUTUBE) YouTubeConnectionProgress() else null
        val progress = youtubeProgress
        played += track.row.key
        removedIndex = null
        retrySaveAt = 0L
        playWhenReady = start
        offlineNotice = null
        startMediaControls()
        // A link fetched ahead saves a request; an old one may have expired.
        val prepared = nextStream?.takeIf { it.first == track.row.key && SystemClock.elapsedRealtime() - nextStreamAt < 300_000 }
        nextStream = null
        playbackJob = work.launch {
            try {
                libraryStartup.join()
                val saved = favorites.firstOrNull { it.matches(track.row) }?.takeIf {
                    // Deleted in the user's folder, it is streamed again and can be saved again.
                    library.has(it).also { found -> if (!found) favorites = favorites - it }
                }
                val stream = when {
                    saved == null -> prepared?.second ?: stream(track.row, progress)
                    saved.original -> null
                    // A censored copy plays only while the original is out of reach.
                    else -> originalStream(track.row)
                }
                ensureActive()
                if (stream != null) {
                    player.stream(track.row, stream, playWhenReady, whole = saved != null || autoDownload && track.source in keptLists, startAt = startAt, progress = progress)
                } else if (saved != null) {
                    player.play(saved, coverUrl = track.row.cover, start = playWhenReady, startAt = startAt)
                }
                onResult(player.error == null)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                ensureActive()
                if (skipFailed(error)) return@launch
                online = null
                youtubeProgress = null
                offlineNotice = failure(error, "Не удалось загрузить трек для воспроизведения", track.row.service).also(::reportError)
                onResult(false)
            }
        }
        if (mediaSession != null) {
            handler.removeCallbacks(refreshControls)
            refreshControls.run()
        }
    }

    fun changeCollection(from: MusicSource, query: String, row: MusicRow, add: Boolean = from != MusicSource.COLLECTION,
                         onResult: (Boolean) -> Unit) {
        session?.changeCollection(from, query, row, add) { success ->
            if (success) collectionChanged(row, add)
            onResult(success)
        }
    }

    /** The playing track as its VK list shows it now, with the latest My Music mark. */
    fun listedRow(playing: OnlineTrack): MusicRow =
        session?.listSnapshot(playing.source, playing.query)?.rows?.firstOrNull { it.key == playing.row.key } ?: playing.row

    fun inMyMusic(playing: OnlineTrack, row: MusicRow): Boolean =
        session?.collectionMembership(row) ?: (playing.source == MusicSource.COLLECTION || row.saved == true)

    private fun carButtons(): List<CarAction> {
        val playing = online ?: return emptyList()
        val row = listedRow(playing)
        val module = module(row.service)
        // Without an account of the service there is nobody to like the track for, and Yandex Music cannot like one it has removed.
        val marked = if (module == null) inMyMusic(playing, row) else (row.key in module.liked).takeIf { module.signedIn && !row.removed }
        return carActions(row, marked, favorites.any { it.matches(row) })
    }

    /** The like button of the car: the same steps as the phone player's, without the confirmation the car cannot show. */
    private fun carLike() {
        val playing = online ?: return
        val row = listedRow(playing)
        when {
            row.service != MusicService.VK -> module(row.service)?.toggleLike(row) {}
            inMyMusic(playing, row) -> changeCollection(MusicSource.COLLECTION, "", session?.collectionRow(row) ?: row) {}
            else -> changeCollection(playing.source, playing.query, row, add = true) {}
        }
    }

    /** The download button of the car: a second tap deletes the saved track, which the phone first asks to confirm. */
    private fun carSave() {
        val playing = online ?: return
        val row = listedRow(playing)
        favorites.firstOrNull { it.matches(row) }?.let { removeOffline(listOf(it)) } ?: saveTrack(row)
    }

    /** The switch «Скачивать при прослушивании» of the settings; the button follows it with the next refresh. */
    private fun toggleAutoDownload() {
        work.launch {
            try {
                settingsStore.edit { it[autoDownloadKey] = it[autoDownloadKey] != true }
            } catch (_: IOException) {
                // The button goes on showing the state that is still stored.
            }
        }
    }

    /** Saves what plays and where, for [resumeLast]. */
    private fun rememberPlace() {
        val state = player.state ?: return
        val duration = state.durationMs ?: return
        val playing = online
        val row = playing?.row ?: player.track?.row ?: return
        var rows = if (playing != null) onlineQueue else emptyList()
        var at = rows.indexOfFirst { it.sameRecording(row) }
        if (at < 0) {
            // A download has no queue of its own, and a track just taken out of My Music goes back to its place.
            at = removedIndex ?: 0
            rows = rows.take(at) + row + rows.drop(at)
        }
        // A track left at its very end starts again.
        val position = state.positionMs?.takeIf { it < duration - 3_000 } ?: 0
        val place = LastTrack(playing?.source, playing?.query.orEmpty(), rows, at, queueCursor?.offset, player.shuffled,
            position, duration, playing?.listTitle).trimmed()
        last = place
        saves.launch { place.write(lastFile) }
    }

    /** The last track while it can still play: not a deleted download and not one of a module that is off. */
    private val resumable: LastTrack? get() = last?.takeIf { place ->
        if (place.source == null) shownDownloads.any { it.key == place.row.key } else place.row.service in services
    }

    /** Play with nothing loaded, as after a long break: the last track goes on from its place with its queue. */
    private fun resumeLast() {
        val place = resumable ?: return
        if (place.shuffle != player.shuffled) player.mode(false)
        if (place.source == null) return playOffline(favorites.first { it.key == place.row.key }, place.positionMs)
        val module = module(place.row.service)
        if (module == null) vkSession() else work.launch {
            // The heart in the car needs the likes, which otherwise load only with the tab of the service.
            try {
                module.awaitPlaylists()
            } catch (_: IOException) {
                // The track plays all the same; the tab loads the likes later.
            }
        }
        playOnline(place.source, place.query, place.row, VkListPage(place.rows, place.next?.let { VkCursor(it) }), place.positionMs,
            place.listTitle)
    }

    private fun collectionChanged(row: MusicRow, added: Boolean) {
        val current = online?.takeIf { it.source == MusicSource.COLLECTION } ?: return
        val index = onlineQueue.indexOfFirst { it.sameRecording(row) }
        if (added && index < 0) {
            // VK puts a track it brings back at its old place and an added one on top.
            val back = removedIndex?.takeIf { current.row.sameRecording(row) }
            onlineQueue = if (back != null) onlineQueue.take(back) + row + onlineQueue.drop(back) else listOf(row) + onlineQueue
            removedIndex = if (current.row.sameRecording(row)) null else removedIndex?.plus(1)
        } else if (!added && index >= 0) {
            if (current.row.sameRecording(row)) {
                removedIndex = index
                if (player.state?.repeat == true) player.mode(true)
            } else {
                removedIndex = removedIndex?.let { if (index < it) it - 1 else it }
            }
            onlineQueue = onlineQueue.filterIndexed { i, _ -> i != index }
        }
    }

    /** [from] is the place in «Загрузки»: a download that failed has already left the player. */
    private fun move(delta: Int, wrap: Boolean, shuffle: Boolean, from: OfflineTrack? = player.track): Boolean {
        val current = online
        // A track that played resets the count; a skipped one never reached the player.
        if (player.state?.durationMs != null) skipped = 0
        if (current != null) {
            val recent = listSnapshot(current.row.service, current.source, current.query)
            if (current.source == MusicSource.COLLECTION && recent != null && recent !== collectionSnapshot) {
                collectionSnapshot = recent
                val oldIndex = removedIndex ?: onlineQueue.indexOfFirst { it.sameRecording(current.row) }
                val present = recent.rows.any { it.sameRecording(current.row) }
                // A refreshed first page cannot tell us where a track on a later page went.
                if (present || recent.nextPage == null || removedIndex != null && oldIndex < recent.rows.size) {
                    removedIndex = if (present) null else oldIndex.coerceIn(0, recent.rows.size)
                    adoptList(recent.rows, recent.nextPage)
                }
            }
            val more = queueCursor != null || prefetchJob?.isActive == true
            // The mix is random already, and shuffling inside one batch would never ask VK for the next.
            if (shuffle && current.source != MusicSource.MIX) {
                // Pages not loaded yet come before a new round, so every track of the list gets its turn.
                if (more && onlineQueue.all { it.key in played }) return loadNextForQueue(current, shuffled = true)
                playOnlineTrack(current.copy(row = shuffleNext(onlineQueue, current.row.key, played) { it.key } ?: return false), skip = 1)
                return true
            }
            val index = onlineQueue.indexOfFirst { it.key == current.row.key }.takeIf { it >= 0 }
                ?: onlineQueue.indexOfFirst { it.sameRecording(current.row) }
            val gap = removedIndex
            if (delta > 0 && (gap ?: (index + 1)) == onlineQueue.size && more) {
                return loadNextForQueue(current, shuffled = false)
            }
            val next = adjacent(onlineQueue, onlineQueue.getOrNull(index), delta, wrap, gap) ?: return false
            playOnlineTrack(current.copy(row = next), skip = delta)
        } else {
            val queue = shownDownloads
            val next = if (shuffle) shuffleNext(queue, from?.key, played) { it.key } else adjacent(queue, from, delta, wrap)
            startOffline(next ?: return false, skip = delta)
        }
        return true
    }

    private fun loadNextForQueue(current: OnlineTrack, shuffled: Boolean): Boolean {
        if (current.row.service == MusicService.VK && session == null) return false
        if (queuePageJob?.isActive == true) return true
        val pending = prefetchJob?.takeIf { it.isActive }
        if (pending == null && queueCursor == null) return false
        val last = onlineQueue.lastOrNull()?.key
        playWhenReady = true
        queuePageJob = work.launch {
            try {
                // A page the queue is already fetching is awaited instead of asked for twice.
                pending?.join()
                if (online !== current) return@launch
                var added: List<MusicRow> = when {
                    pending == null -> emptyList()
                    shuffled -> onlineQueue.filter { it.key !in played }
                    else -> onlineQueue.drop(onlineQueue.indexOfLast { it.key == last } + 1)
                }
                var cursor = queueCursor
                val seen = onlineQueue.mapTo(mutableSetOf()) { it.key }
                seen.add(current.row.key)
                // The mix never runs out, so batches of repeats stop after a few requests instead of looping.
                var attempts = if (current.source == MusicSource.MIX) 3 else Int.MAX_VALUE
                while (added.isEmpty() && cursor != null && attempts-- > 0) {
                    val page = retryNetwork { queuePage(current.row.service, current.source, current.query, cursor) }
                    ensureActive()
                    if (online !== current) return@launch
                    queueCursor = page.nextPage
                    added = page.rows.filter { row ->
                        seen.add(row.key) && !(current.source == MusicSource.COLLECTION &&
                            row.service == MusicService.VK && session?.recentlyRemoved(row) == true)
                    }
                    if (added.isNotEmpty()) onlineQueue = appendQueuePage(current.source, onlineQueue, added)
                    cursor = page.nextPage
                }
                val next = if (shuffled) added.randomOrNull() ?: shuffleNext(onlineQueue, current.row.key, played) { it.key }
                else added.firstOrNull()
                if (next == null) {
                    player.command(VkPlayerCommand.PAUSE, 0)
                    return@launch
                }
                queuePageJob = null
                playOnlineTrack(current.copy(row = next), start = playWhenReady, skip = 1)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                offlineNotice = "\u041d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c \u0437\u0430\u0433\u0440\u0443\u0437\u0438\u0442\u044c \u0441\u043b\u0435\u0434\u0443\u044e\u0449\u0438\u0435 \u0442\u0440\u0435\u043a\u0438"
            }
        }
        return true
    }

    /** Fetches a page before the queue runs out: the next mix batch when three tracks are left, with shuffle more of the list. */
    private fun prefetch() {
        val track = online ?: return
        val index = onlineQueue.indexOfFirst { it.key == track.row.key }
        if (track.source == MusicSource.MIX && index >= 0) prepareNextStream(onlineQueue.getOrNull(index + 1))
        val cursor = queueCursor ?: return
        if (prefetchJob?.isActive == true || queuePageJob?.isActive == true || SystemClock.elapsedRealtime() < prefetchAt) return
        val wanted = if (track.source == MusicSource.MIX) index >= 0 && onlineQueue.size - index - 1 <= 3
        else player.shuffled && onlineQueue.size < SHUFFLE_QUEUE_LIMIT
        if (!wanted) return
        prefetchJob = work.launch {
            try {
                val page = retryNetwork { queuePage(track.row.service, track.source, track.query, cursor) }
                // A queue replaced meanwhile has pages of its own.
                if (queueCursor !== cursor) return@launch
                queueCursor = page.nextPage
                val seen = onlineQueue.mapTo(mutableSetOf()) { it.key }
                onlineQueue = appendQueuePage(track.source, onlineQueue, page.rows.filter { row ->
                    seen.add(row.key) && !(track.source == MusicSource.COLLECTION &&
                        row.service == MusicService.VK && session?.recentlyRemoved(row) == true)
                })
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Nothing is lost: the end of the queue asks for the page again.
            } finally {
                // One page at a time with a pause, so a long list does not flood VK with requests.
                prefetchAt = SystemClock.elapsedRealtime() + 10_000
            }
        }
    }

    /** The next mix track gets its link while the current one ends, so it starts without a pause. */
    private fun prepareNextStream(next: MusicRow?) {
        val state = player.state ?: return
        val left = (state.durationMs ?: return) - (state.positionMs ?: return)
        if (next == null || left > 30_000 || nextStreamKey == next.key || favorites.any { it.matches(next) }) return
        nextStreamKey = next.key
        work.launch {
            try {
                val stream = stream(next)
                nextStream = next.key to stream
                nextStreamAt = SystemClock.elapsedRealtime()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // The track asks for its link when it starts.
            }
        }
    }

    /**
     * A track the queue reached by itself that cannot play is passed over, as the VK website does, a few in a row at most.
     * A lost connection, sign-in or a refusal of VK would fail every next track too, so the queue stops on them.
     */
    private fun skipFailed(error: Exception?, file: OfflineTrack? = null): Boolean {
        if (skipDirection == 0 || skipped >= SKIP_LIMIT || error != null && !trackFault(error)) return false
        skipped++
        return move(skipDirection, wrap = false, shuffle = player.shuffled, from = file)
    }

    /** The player gave up on a stream or on the download [file]. */
    private fun playerFailed(file: OfflineTrack?) {
        val noConfiguration = player.error == YouTubeConfigurationUnavailable.MESSAGE
        if (noConfiguration) offlineNotice = YouTubeConfigurationUnavailable.MESSAGE
        val skipped = !noConfiguration && skipFailed(null, file)
        if (!skipped) { online = null; youtubeProgress = null }
        if (file?.external != null) work.launch {
            if (library.has(file)) return@launch
            // The user has deleted it from their folder, so it can be saved again.
            favorites = favorites - file
            if (!skipped) offlineNotice = "Файла этого трека больше нет в вашей папке"
        }
    }

    /** A dropped connection gets two more tries; refusals and sign-in problems are final. */
    private suspend fun <T> retryNetwork(request: suspend () -> T): T {
        for (wait in longArrayOf(2_000, 5_000)) {
            try {
                return request()
            } catch (error: IOException) {
                if (error is VkApiError || error is ServiceRefusal) throw error
            }
            delay(wait)
        }
        return request()
    }

    /** A stream the network cut off continues from its place with a fresh link, a few times per track at most. */
    private fun streamLost(): Boolean {
        if (recovery?.isActive == true) return true
        val position = player.position().toLong()
        // The original was playing instead of a censored copy on the phone, which goes on without the network.
        playingCopy()?.let { saved ->
            player.play(saved, coverUrl = online?.row?.cover, start = player.state?.playing == true, startAt = position)
            return true
        }
        val track = online ?: return false
        // Playing on for a while after the last loss means the connection came back.
        if (position - lostAt > 10_000) recoveries = 0
        lostAt = position
        if (recoveries >= RECOVERY_DELAYS.size) return false
        if (recoveries == 0) offlineNotice = "Связь прервалась, пробуем продолжить"
        val wait = RECOVERY_DELAYS[recoveries++]
        val progress = youtubeProgress
        recovery = work.launch {
            delay(wait)
            try {
                val source = stream(track.row, progress)
                // A pause pressed meanwhile stays: the player keeps its own play state.
                if (online === track) player.restream(source, progress)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                recovery = null
                if (online === track) {
                    if (YouTubeConfigurationUnavailable.inChain(error)) player.fail(YouTubeConfigurationUnavailable.MESSAGE)
                    else if (!streamLost()) player.fail()
                }
            }
        }
        return true
    }

    /**
     * Downloads saved before track ids were kept get VK's id of the exact track they were saved from,
     * so a new copy of the same recording is recognised. Titles are never compared.
     */
    fun linkOldDownloads() {
        val vk = session ?: return
        if (linkingDownloads) return
        linkingDownloads = true
        work.launch {
            try {
                libraryStartup.join()
                val old = favorites.filter { it.trackId == null && serviceOf(it.key) == MusicService.VK }
                if (old.isEmpty()) return@launch
                val ids = vk.trackIds(old.map { it.key })
                for (track in old) {
                    val id = ids[track.key] ?: continue
                    try {
                        val linked = library.setTrackId(track, id)
                        favorites = favorites.map { if (it == track) linked else it }
                    } catch (_: IOException) {
                        // The download keeps working by its key.
                    }
                }
            } catch (error: CancellationException) {
                linkingDownloads = false
                throw error
            } catch (_: Exception) {
                // The next start of the screen tries again.
                linkingDownloads = false
            }
        }
    }

    /** The loaded part of a list of [service]. */
    private fun listSnapshot(service: MusicService, source: MusicSource, query: String): MusicSnapshot? =
        if (service == MusicService.VK) session?.listSnapshot(source, query)
        else module(service)?.snapshot(MusicListKey(source, query))

    private suspend fun queuePage(service: MusicService, source: MusicSource, query: String, cursor: VkCursor?): VkListPage =
        module(service)?.loadQueuePage(MusicListKey(source, query), cursor)
            ?: (session ?: throw IOException("VK session is closed")).loadQueuePage(MusicListKey.of(source, query), cursor)

    private suspend fun originalStream(row: MusicRow): VkStream? = originals.find(row)?.let { originals.stream(it) }

    private suspend fun stream(row: MusicRow, progress: YouTubeConnectionProgress? = null): VkStream = originalStream(row)
        ?: if (row.service == MusicService.YOUTUBE && progress != null) youtube.stream(row, progress) else module(row.service)?.stream(row) ?: (session ?: throw IOException("VK session is closed")).stream(row)

    /** Copies what the stream has cached and downloads only the rest; returns the duration the file must have, 0 for any. */
    private suspend fun download(row: MusicRow, source: VkStream, audio: File, cover: File): Long {
        // A link without a length, as from Yandex, is checked against the length in the list, which is not that of an original.
        val expected = if (source.original) 0 else source.duration.takeIf { it > 0 } ?: row.durationMs ?: throw IOException("The track has no duration")
        copyStream(applicationContext, row.key, source, audio, if (row.service == MusicService.VK) 100_000_000 else 300_000_000)
        downloadCover(row.cover, cover, source.userAgent)
        return expected
    }

    private fun failure(error: Exception, fallback: String, service: MusicService): String = when (error) {
        is YouTubeConfigurationUnavailable -> YouTubeConfigurationUnavailable.MESSAGE
        is ServiceRefusal -> error.message ?: fallback
        is SaveFolderUnavailable -> "Папка для треков недоступна. Выберите её заново в настройках"
        // Where YouTube is blocked, it is the connection that needs the user, not the track.
        else -> if (service == MusicService.YOUTUBE && !trackFault(error)) "$fallback. ${service.unreachable}" else fallback
    }

    private fun clearPlayback() {
        queuePageJob?.cancel()
        queuePageJob = null
        prefetchJob?.cancel()
        prefetchJob = null
        queueCursor = null
        playbackJob?.cancel()
        playbackJob = null
        recovery?.cancel()
        recovery = null
        nextStream = null
        nextStreamKey = null
        player.stop()
        online = null
        youtubeProgress = null
        onlineQueue = emptyList()
        collectionSnapshot = null
        removedIndex = null
    }

    fun command(command: VkPlayerCommand, permille: Int, onResult: (Boolean) -> Unit) {
        if (command == VkPlayerCommand.PLAY) startMediaControls()
        sendCommand(command, permille, onResult)
    }

    fun refreshVisibleMusic() {
        session?.refreshMusic()
    }

    fun removeOffline(tracks: List<OfflineTrack>) {
        // By the key: a download can have got its original since the screen showed it.
        val removing = favorites.filter { saved -> tracks.any { it.key == saved.key } }
        if (removing.isEmpty()) return
        if (player.track in removing) stopProbe()
        // Deleting an offline copy must not save it again while its stream is playing.
        else if (online?.row?.let { row -> removing.any { it.matches(row) } } == true) retrySaveAt = Long.MAX_VALUE
        val single = removing.size == 1
        offlineNotice = null
        work.launch {
            var failed = false
            for (track in removing) try {
                library.remove(track)
                favorites = favorites - track
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // The others go all the same.
                failed = true
            }
            library.removeHidden((removing - favorites.toSet()).map { it.key }.toSet(), favorites)
            showIdle()
            offlineNotice = when {
                !failed -> if (single) "Трек удалён с телефона" else "Загрузки удалены"
                single -> "Не удалось удалить сохранённый трек"
                else -> "Не удалось удалить все загрузки"
            }
        }
    }

    /** Android Auto can start the app without its screen: VK lists then need only the cookies of this session. */
    fun vkSession(context: Context = applicationContext): VkWebSession =
        session ?: VkWebSession(MutableContextWrapper(context).also { webContext = it }).also { session = it }

    /** A voice request from the phone's assistant plays like one in Android Auto. */
    fun playFromSearch(query: String) = auto.playFromSearch(query)

    fun attach(host: FrameLayout) {
        val view = vkSession(host.context)
        if (view.parent === host) return
        (view.parent as? ViewGroup)?.removeView(view)
        webContext?.baseContext = host.context
        host.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    fun detach(host: FrameLayout) {
        val view = session ?: return
        if (view.parent !== host) return
        host.removeView(view)
        webContext?.baseContext = applicationContext
    }

    fun discardSession() {
        session?.let { view ->
            (view.parent as? ViewGroup)?.removeView(view)
            view.close()
        }
        session = null
        webContext = null
    }

    fun stopProbe() {
        rememberPlace()
        clearPlayback()
        releaseMediaSession()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        work.cancel()
        rememberPlace()
        clearPlayback()
        releaseMediaSession()
        browserSession.release()
        discardSession()
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            START -> startMediaSession()
            STOP -> if (mediaSession != null) stopProbe() else stopSelf(startId)
            else -> {
                val command = VkPlayerCommand.entries.find { it.name == intent?.action }
                if (mediaSession != null && command != null) dispatch(command) else stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    private fun sendCommand(command: VkPlayerCommand, permille: Int, onResult: (Boolean) -> Unit) {
        val downloading = playbackJob?.isActive == true
        val intent = if (downloading || queuePageJob?.isActive == true) pendingPlaybackIntent(command, playWhenReady) else null
        if (intent == null) player.command(command, permille)
        else {
            playWhenReady = intent
            // While the next page loads the previous track can still be playing.
            if (!intent && !downloading) player.command(VkPlayerCommand.PAUSE, 0)
        }
        onResult(true)
    }

    private fun dispatch(command: VkPlayerCommand, permille: Int = 0) {
        if (mediaSession != null) sendCommand(command, permille) {}
    }

    private fun startMediaControls() {
        if (mediaSession != null) return
        try {
            startForegroundService(Intent(this, PlaybackProbeService::class.java).setAction(START))
            // At once and not when START arrives: in the background Android gives the sound only to a foreground service.
            startMediaSession()
        } catch (_: IllegalStateException) {
            // Android can deny a foreground start if the Activity has already left the screen.
        }
    }

    private fun startMediaSession() {
        if (mediaSession != null) return
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.playback_channel),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        val owner = browserSession.apply { isActive = true }
        startForeground(NOTIFICATION_ID, notification(owner, null))
        mediaSession = owner
        emptySince = SystemClock.elapsedRealtime()
        handler.post(refreshControls)
    }

    /** Lives as long as the service: Android Auto gets its token once. [mediaSession] is set while it shows a track. */
    private val browserSession: MediaSession by lazy {
        MediaSession(this, CHANNEL_ID).apply {
            setSessionActivity(openApp())
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    work.launch {
                        // With music autostart on, Android Auto presses Play before the last track has been read.
                        libraryStartup.join()
                        if (online == null && player.track == null && !mixStarting) resumeLast() else command(VkPlayerCommand.PLAY, 0) {}
                    }
                }
                override fun onPause() = dispatch(VkPlayerCommand.PAUSE)
                override fun onSkipToPrevious() = dispatch(VkPlayerCommand.PREVIOUS)
                override fun onSkipToNext() = dispatch(VkPlayerCommand.NEXT)
                override fun onStop() = stopProbe()
                override fun onCustomAction(action: String, extras: Bundle?) {
                    when (action) {
                        STOP -> stopProbe()
                        CAR_LIKE -> carLike()
                        CAR_SAVE -> carSave()
                        CAR_AUTO_DOWNLOAD -> toggleAutoDownload()
                    }
                }
                override fun onSeekTo(pos: Long) {
                    val playing = player.state ?: return
                    val duration = playing.durationMs ?: return
                    if (playing.canSeek) dispatch(VkPlayerCommand.SEEK,
                        (pos.coerceIn(0, duration).toDouble() / duration * 1000).roundToInt())
                }
                override fun onPlayFromMediaId(mediaId: String?, extras: Bundle?) {
                    auto.play(mediaId ?: return)
                }
                override fun onPlayFromSearch(query: String?, extras: Bundle?) = auto.playFromSearch(query.orEmpty())
            }, handler)
        }
    }

    /** While nothing plays, the car's card holds the last track, paused where it stopped, or offers to open the app. */
    private fun showIdle() {
        if (mediaSession != null) return
        val place = resumable
        artworkJob?.cancel()
        if (place == null) {
            browserSession.setMetadata(null)
            browserSession.setPlaybackState(PlaybackState.Builder().setActions(LIBRARY_ACTIONS)
                .setState(PlaybackState.STATE_NONE, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 0f).build())
            return
        }
        val row = place.row
        browserSession.setMetadata(metadata(row.title, row.artist, place.durationMs, null))
        browserSession.setPlaybackState(PlaybackState.Builder()
            .setActions(LIBRARY_ACTIONS or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE)
            .setState(PlaybackState.STATE_PAUSED, place.positionMs, 0f).build())
        artworkJob = work.launch {
            val cover = loadTrackArtwork(row.cover, favorites.firstOrNull { it.matches(row) }?.cover) ?: return@launch
            if (mediaSession == null) browserSession.setMetadata(metadata(row.title, row.artist, place.durationMs, cover))
        }
    }

    private fun metadata(title: String, artist: String, duration: Long?, artwork: Bitmap?): MediaMetadata = MediaMetadata.Builder()
        .putString(MediaMetadata.METADATA_KEY_TITLE, title)
        .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
        .apply {
            duration?.let { putLong(MediaMetadata.METADATA_KEY_DURATION, it) }
            artwork?.let {
                putBitmap(MediaMetadata.METADATA_KEY_ART, it)
                putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it)
            }
        }.build()

    /** Android Auto shows why a track did not start, then the last track again; the screen has the same words as its notice. */
    fun reportError(message: String) {
        browserSession.setPlaybackState(PlaybackState.Builder().setActions(LIBRARY_ACTIONS).setErrorMessage(message)
            .setState(PlaybackState.STATE_ERROR, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 0f).build())
        work.launch {
            delay(12_000)
            showIdle()
        }
    }

    private fun openApp(): PendingIntent =
        PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )

    private fun notification(owner: MediaSession, card: Card?): Notification {
        val state = card?.controls
        val builder = Notification.Builder(this, CHANNEL_ID)
            // The app's cat with the service the track comes from.
            .setSmallIcon(when (card?.service) {
                MusicService.VK -> R.drawable.ic_stat_vk
                MusicService.YANDEX -> R.drawable.ic_stat_yandex
                MusicService.YOUTUBE -> R.drawable.ic_stat_youtube
                null -> R.drawable.ic_stat_musichub
            })
            .setContentTitle(card?.title ?: getString(R.string.app_name))
            .setContentText(card?.artist)
            .setContentIntent(openApp())
            .setLargeIcon(card?.artwork)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehaviorIfSupported()
            .setOngoing(true)

        fun action(command: String, title: Int, icon: Int) {
            val intent = Intent(this, PlaybackProbeService::class.java).setAction(command)
            val click = PendingIntent.getService(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
            val action = Notification.Action.Builder(Icon.createWithResource(this, icon), getString(title), click)
            builder.addAction(action.build())
        }

        var actions = 0
        if (state?.canGoPrevious == true) {
            action(VkPlayerCommand.PREVIOUS.name, R.string.previous, android.R.drawable.ic_media_previous)
            actions++
        }
        if (state?.canPause == true) {
            action(VkPlayerCommand.PAUSE.name, R.string.pause_playback, android.R.drawable.ic_media_pause)
            actions++
        } else if (state?.canPlay == true) {
            action(VkPlayerCommand.PLAY.name, R.string.resume_playback, android.R.drawable.ic_media_play)
            actions++
        }
        if (state?.canGoNext == true) {
            action(VkPlayerCommand.NEXT.name, R.string.next, android.R.drawable.ic_media_next)
            actions++
        }
        val style = Notification.MediaStyle().setMediaSession(owner.sessionToken)
        if (actions > 0) style.setShowActionsInCompactView(*IntArray(actions) { it })
        if (card != null) action(STOP, R.string.stop_playback, STOP_ICON)
        return builder.setStyle(style).build()
    }

    private fun Notification.Builder.setForegroundServiceBehaviorIfSupported(): Notification.Builder = apply {
        if (android.os.Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
    }

    private fun updateControls(owner: MediaSession, player: OnlinePlayer?, controls: VkPlayerControls?, cover: File? = null) {
        if (player == null) {
            if (playbackJob?.isActive == true) {
                emptySince = 0L
                return
            }
            val now = SystemClock.elapsedRealtime()
            if (emptySince == 0L) emptySince = now
            if (now - emptySince >= 12_000) stopProbe()
            return
        }
        emptySince = 0L
        val state = controls ?: VkPlayerControls(!player.playing, player.playing, false, false)
        val requestedArtwork = player.cover to cover
        if (artworkSource != requestedArtwork) {
            artworkSource = requestedArtwork
            artwork = null
            artworkJob?.cancel()
            artworkJob = work.launch {
                val bitmap = loadTrackArtwork(requestedArtwork.first, requestedArtwork.second)
                if (mediaSession === owner && artworkSource == requestedArtwork) artwork = bitmap
            }
        }
        val card = Card(player.title, player.artist, player.durationMs, state, artwork,
            (online?.row?.key ?: this.player.track?.key)?.let(::serviceOf))
        val cardChanged = card != shownCard
        if (cardChanged) {
            shownCard = card
            owner.setMetadata(metadata(card.title, card.artist, card.duration, card.artwork))
        }
        var actions = PlaybackState.ACTION_STOP or LIBRARY_ACTIONS
        if (state.canPlay) actions = actions or PlaybackState.ACTION_PLAY
        if (state.canPause) actions = actions or PlaybackState.ACTION_PAUSE
        if (state.canPlay || state.canPause) actions = actions or PlaybackState.ACTION_PLAY_PAUSE
        if (state.canGoPrevious) actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        if (state.canGoNext) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
        if (player.canSeek && player.durationMs != null) actions = actions or PlaybackState.ACTION_SEEK_TO
        val playback = when {
            player.playing && !this.player.isPlaying -> PlaybackState.STATE_BUFFERING
            state.canPause -> PlaybackState.STATE_PLAYING
            state.canPlay -> PlaybackState.STATE_PAUSED
            else -> PlaybackState.STATE_BUFFERING
        }
        owner.setPlaybackState(PlaybackState.Builder()
            .setActions(actions)
            .apply { (carButtons() + autoDownloadAction(autoDownload)).forEach { addCustomAction(it.action, it.name, it.icon) } }
            .addCustomAction(STOP, getString(R.string.stop_playback), STOP_ICON)
            .setState(playback, player.positionMs ?: PlaybackState.PLAYBACK_POSITION_UNKNOWN,
                if (playback == PlaybackState.STATE_PLAYING) 1f else 0f)
            .build())
        if (cardChanged) startForeground(NOTIFICATION_ID, notification(owner, card))
    }

    private fun releaseMediaSession() {
        handler.removeCallbacks(refreshControls)
        mediaSession?.isActive = false
        mediaSession = null
        shownCard = null
        artworkSource = null
        artwork = null
        player.releaseFocus()
        // The session stays for Android Auto and goes on showing the last track.
        showIdle()
    }

    private companion object {
        const val CHANNEL_ID = "playback"
        const val NOTIFICATION_ID = 1
        const val START = "local.vkprototype.playback.START"
        const val STOP = "local.vkprototype.playback.STOP"
        const val STOP_ICON = android.R.drawable.ic_menu_close_clear_cancel
        /** The background loader of a shuffled list stops here to keep the queue's memory in check. */
        const val SHUFFLE_QUEUE_LIMIT = 10_000
        /** Waits before each attempt to resume a broken stream; the count limits the attempts. */
        val RECOVERY_DELAYS = longArrayOf(2_000, 5_000, 15_000)
        /** Tracks in a row the queue passes over before it stops with the error. */
        const val SKIP_LIMIT = 10
        /** Android Auto and voice requests can start a track at any time, even with nothing playing. */
        const val LIBRARY_ACTIONS = PlaybackState.ACTION_PLAY_FROM_MEDIA_ID or PlaybackState.ACTION_PLAY_FROM_SEARCH
    }
}


internal fun pendingPlaybackIntent(command: VkPlayerCommand, previous: Boolean): Boolean? = when (command) {
    VkPlayerCommand.PLAY, VkPlayerCommand.PLAY_FIRST -> true
    VkPlayerCommand.PAUSE -> false
    VkPlayerCommand.TOGGLE_PLAYBACK -> !previous
    else -> null
}

// The lists whose tracks «Скачивать при прослушивании» saves: My Music and the playlists, in VK and in Yandex Music.
private val keptLists = setOf(MusicSource.COLLECTION, MusicSource.PLAYLIST)

internal fun appendQueuePage(source: MusicSource, queue: List<MusicRow>, added: List<MusicRow>): List<MusicRow> =
    if (source == MusicSource.MIX) (queue + added).takeLast(100) else queue + added

internal fun <T> adjacent(items: List<T>, current: T?, delta: Int, wrap: Boolean, removedIndex: Int? = null): T? {
    if (removedIndex != null) {
        if (items.isEmpty()) return null
        val next = if (delta > 0) removedIndex else removedIndex - 1
        return items.getOrNull(if (wrap) Math.floorMod(next, items.size) else next)
    }
    val index = items.indexOf(current)
    if (index < 0) return null
    return items.getOrNull(if (wrap) (index + delta + items.size) % items.size else index + delta)
}

/** A random item not in [played]; once all have played a new round starts, without [current] coming first. */
internal fun <T> shuffleNext(items: List<T>, current: String?, played: MutableSet<String>, key: (T) -> String): T? =
    items.filter { key(it) !in played }.randomOrNull() ?: run {
        played.clear()
        current?.let(played::add)
        items.filter { key(it) !in played }.randomOrNull()
    }

/** A failure of this one track: not the connection, the sign-in or VK refusing requests, which every next track would hit too. */
internal fun trackFault(error: Exception): Boolean = when (error) {
    is java.net.SocketException, is java.net.UnknownHostException, is java.io.InterruptedIOException,
    is java.io.EOFException, is javax.net.ssl.SSLException,
    is VkApiError, is ServiceRefusal, is YouTubeConfigurationUnavailable -> false
    else -> true
}

/** The [fresh] first pages of a list, then the rows [old] had loaded after the last row both share. */
internal fun mergeQueue(fresh: List<MusicRow>, old: List<MusicRow>): List<MusicRow> {
    val keys = fresh.mapTo(HashSet()) { it.key }
    val last = old.indexOfLast { it.key in keys }
    return if (last < 0) fresh else fresh + old.subList(last + 1, old.size).filter { it.key !in keys }
}
