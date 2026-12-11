package local.vkprototype.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import local.vkprototype.R
import local.vkprototype.data.EqualizerSettings
import local.vkprototype.data.OfflineLibrary
import local.vkprototype.data.OfflineTrack
import local.vkprototype.data.autoDownloadKey
import local.vkprototype.data.equalizerKey
import local.vkprototype.data.loadTrackArtwork
import local.vkprototype.data.settingsStore
import local.vkprototype.ui.MainActivity
import local.vkprototype.vkweb.MusicListKey
import local.vkprototype.vkweb.MusicRow
import local.vkprototype.vkweb.MusicSource
import local.vkprototype.vkweb.OnlinePlayer
import local.vkprototype.vkweb.VkApiError
import local.vkprototype.vkweb.VkPlayerCommand
import local.vkprototype.vkweb.VkPlayerControls
import local.vkprototype.vkweb.VkWebSession
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

internal class PlaybackProbeService : Service() {
    data class OnlineTrack(val source: MusicSource, val query: String, val row: MusicRow)
    inner class LocalBinder : Binder() {
        val service: PlaybackProbeService get() = this@PlaybackProbeService
    }

    private val binder = LocalBinder()
    private val handler = Handler(Looper.getMainLooper())
    private val work = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val library by lazy { OfflineLibrary(this) }
    val player by lazy { NativePlayer(this, ::move) { equalizer } }
    var equalizer by mutableStateOf(EqualizerSettings())
        private set
    private var equalizerLoaded = false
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
    private var queueOffset: Int? = null
    private var queuePageJob: Job? = null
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
    private var autoSaved: String? = null

    private data class Card(val title: String, val artist: String, val duration: Long?,
                            val controls: VkPlayerControls, val artwork: Bitmap?)

    private val refreshControls = object : Runnable {
        override fun run() {
            val owner = mediaSession ?: return
            val playing = player.state
            if (autoDownload && playing?.playing == true) autoSave()
            val pending = online?.takeIf { playing == null && playbackJob?.isActive == true }
            val state = playing ?: pending?.row?.let { row ->
                OnlinePlayer(row.title, row.artist, null, null, "", "", false, false, false, row.cover, null, null)
            }
            val canSkip = if (online != null) onlineQueue.size > 1 || queueOffset != null else favorites.size > 1
            val controls = VkPlayerControls(playing?.canSeek == true && !playing.playing,
                playing?.playing == true, canSkip, canSkip)
            updateControls(owner, state, controls, player.track?.cover)
            if (mediaSession === owner) handler.postDelayed(this, 800)
        }
    }

    private var webContext: MutableContextWrapper? = null
    var session by mutableStateOf<VkWebSession?>(null)
        private set
    override fun onBind(intent: Intent?) = binder

    override fun onCreate() {
        super.onCreate()
        playbackCache.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".m4a") }.forEach(File::delete)
        work.launch { favorites = library.read() }
        work.launch {
            try {
                settingsStore.data.collect { preferences ->
                    autoDownload = preferences[autoDownloadKey] == true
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
        val track = online?.takeIf { it.source == MusicSource.COLLECTION } ?: return
        if (saving != null || track.row.key == autoSaved) return
        autoSaved = track.row.key
        saveTrack(track.source, track.row, quiet = true)
    }

    fun saveTrack(source: MusicSource, row: MusicRow, quiet: Boolean = false) {
        val web = session ?: return
        if (source == MusicSource.SEARCH || saving != null || favorites.any { it.key == row.key }) return
        saving = row.key
        if (!quiet) offlineNotice = null
        // The playing track is already downloaded, so «Загрузки» get a copy of it and VK serves the audio once.
        val played = player.track?.audio?.takeIf { player.track?.key == row.key && it.isFile }
        val length = player.state?.durationMs
        work.launch {
            try {
                val saved = library.save(row) { audio, cover ->
                    if (played == null || length == null) web.downloadTrack(row, audio, cover)
                    else {
                        withContext(Dispatchers.IO) { played.copyTo(audio, overwrite = true) }
                        web.downloadCover(row, cover)
                        length
                    }
                }
                favorites = listOf(saved) + favorites
                if (!quiet) offlineNotice = "\u0422\u0440\u0435\u043a \u0441\u043e\u0445\u0440\u0430\u043d\u0451\u043d \u0432 \u00ab\u0417\u0430\u0433\u0440\u0443\u0437\u043a\u0438\u00bb"
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (!quiet) offlineNotice = "Не удалось сохранить трек. Попробуйте ещё раз"
            } finally {
                saving = null
            }
        }
    }

    fun playOffline(track: OfflineTrack) {
        clearPlayback()
        offlineNotice = null
        player.play(track)
        startMediaControls()
    }

    fun playOnline(source: MusicSource, query: String, row: MusicRow, onResult: (Boolean) -> Unit) {
        val web = session ?: return onResult(false)
        val snapshot = web.listSnapshot(source, query)
        onlineQueue = snapshot?.rows.orEmpty().ifEmpty { listOf(row) }
        queueOffset = snapshot?.nextOffset
        playOnlineTrack(OnlineTrack(source, query, row), onResult)
    }

    /** Starts VK Mix with [options] from its settings; an empty string plays the mix VK picks by itself. */
    fun playMix(options: String) {
        val web = session ?: return
        if (mixStarting) return
        queuePageJob?.cancel()
        offlineNotice = null
        mixStarting = true
        queuePageJob = work.launch {
            try {
                val page = web.loadQueuePage(MusicListKey.of(MusicSource.MIX, options), 0)
                ensureActive()
                val first = page.rows.firstOrNull() ?: throw IOException("VK returned an empty mix")
                onlineQueue = page.rows
                queueOffset = page.nextOffset
                queuePageJob = null
                playOnlineTrack(OnlineTrack(MusicSource.MIX, options, first))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                offlineNotice = "Не удалось запустить микс" + ((error as? VkApiError)?.let { " (код VK ${it.code})" } ?: "")
            } finally {
                mixStarting = false
            }
        }
    }

    private fun playOnlineTrack(track: OnlineTrack, onResult: (Boolean) -> Unit = {}) {
        val web = session ?: return onResult(false)
        queuePageJob?.cancel()
        queuePageJob = null
        playbackJob?.cancel()
        player.stop()
        online = track
        playWhenReady = true
        offlineNotice = null
        startMediaControls()
        val saved = favorites.firstOrNull { it.key == track.row.key }
        // A track already in «Загрузки» plays from its file instead of being downloaded from VK again.
        if (saved != null) {
            player.play(saved, coverUrl = track.row.cover)
            onResult(true)
        } else playbackJob = work.launch {
            var pending: File? = null
            try {
                if (!playbackCache.isDirectory && !playbackCache.mkdirs()) throw IOException("Playback cache is unavailable")
                val audio = File.createTempFile("track-", ".m4a", playbackCache)
                pending = audio
                val duration = web.downloadTrack(track.row, audio)
                ensureActive()
                val row = track.row
                player.play(OfflineTrack(row.key, row.title, row.artist, audio), temporary = true,
                    coverUrl = row.cover, start = playWhenReady, expectedDuration = duration)
                pending = null
                onResult(true)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                offlineNotice = "\u041d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c \u0437\u0430\u0433\u0440\u0443\u0437\u0438\u0442\u044c \u0442\u0440\u0435\u043a \u0434\u043b\u044f \u0432\u043e\u0441\u043f\u0440\u043e\u0438\u0437\u0432\u0435\u0434\u0435\u043d\u0438\u044f"
                onResult(false)
            } finally {
                pending?.delete()
            }
        }
        if (mediaSession != null) {
            handler.removeCallbacks(refreshControls)
            refreshControls.run()
        }
    }

    private fun move(delta: Int, wrap: Boolean, shuffle: Boolean): Boolean {
        val current = online
        if (current != null) {
            val recent = session?.listSnapshot(current.source, current.query)
            if (recent != null && recent.rows.size > onlineQueue.size && recent.rows.any { it.key == current.row.key }) {
                onlineQueue = recent.rows
                queueOffset = recent.nextOffset
            }
            // The mix is random already, and shuffling inside one batch would never ask VK for the next.
            val random = shuffle && current.source != MusicSource.MIX
            val index = onlineQueue.indexOfFirst { it.key == current.row.key }
            if (delta > 0 && !random && index == onlineQueue.lastIndex && queueOffset != null) {
                return loadNextForQueue(current)
            }
            val next = adjacent(onlineQueue, onlineQueue.getOrNull(index), delta, wrap, random) ?: return false
            playOnlineTrack(current.copy(row = next))
        } else {
            val next = adjacent(favorites, player.track, delta, wrap, shuffle) ?: return false
            playOffline(next)
        }
        return true
    }

    private fun loadNextForQueue(current: OnlineTrack): Boolean {
        val web = session ?: return false
        if (queuePageJob?.isActive == true) return true
        val offset = queueOffset ?: return false
        queuePageJob = work.launch {
            try {
                var cursor: Int? = offset
                val seen = onlineQueue.mapTo(mutableSetOf()) { it.key }
                // The mix never runs out, so batches of repeats stop after a few requests instead of looping.
                var attempts = if (current.source == MusicSource.MIX) 3 else Int.MAX_VALUE
                while (cursor != null && attempts-- > 0) {
                    val page = web.loadQueuePage(MusicListKey.of(current.source, current.query), cursor)
                    ensureActive()
                    if (online !== current) return@launch
                    queueOffset = page.nextOffset
                    val added = page.rows.filter { seen.add(it.key) }
                    if (added.isNotEmpty()) {
                        onlineQueue = onlineQueue + added
                        queuePageJob = null
                        playOnlineTrack(current.copy(row = added.first()))
                        return@launch
                    }
                    cursor = page.nextOffset
                }
                player.command(VkPlayerCommand.PAUSE, 0)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                offlineNotice = "\u041d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c \u0437\u0430\u0433\u0440\u0443\u0437\u0438\u0442\u044c \u0441\u043b\u0435\u0434\u0443\u044e\u0449\u0438\u0435 \u0442\u0440\u0435\u043a\u0438"
            }
        }
        return true
    }

    private fun clearPlayback() {
        queuePageJob?.cancel()
        queuePageJob = null
        queueOffset = null
        playbackJob?.cancel()
        playbackJob = null
        player.stop()
        online = null
        onlineQueue = emptyList()
    }

    fun command(command: VkPlayerCommand, percent: Int, onResult: (Boolean) -> Unit) {
        if (command == VkPlayerCommand.PLAY) startMediaControls()
        sendCommand(command, percent, onResult)
    }

    fun refreshVisibleMusic() {
        session?.refreshMusic()
    }

    fun removeOffline(tracks: List<OfflineTrack>) {
        val removing = tracks.filter { it in favorites }
        if (removing.isEmpty()) return
        if (currentDownload in removing) stopProbe()
        val single = removing.size == 1
        offlineNotice = null
        work.launch {
            try {
                for (track in removing) {
                    library.remove(track)
                    favorites = favorites - track
                }
                offlineNotice = if (single) "Трек удалён с телефона" else "Загрузки удалены"
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                offlineNotice = if (single) "Не удалось удалить сохранённый трек" else "Не удалось удалить все загрузки"
            }
        }
    }

    fun attach(host: FrameLayout) {
        val view = session ?: VkWebSession(
            MutableContextWrapper(host.context).also { webContext = it },
        ).also {
            session = it
        }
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
        clearPlayback()
        releaseMediaSession()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        work.cancel()
        clearPlayback()
        releaseMediaSession()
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

    private fun sendCommand(command: VkPlayerCommand, percent: Int, onResult: (Boolean) -> Unit) {
        if (playbackJob?.isActive == true) {
            when (command) {
                VkPlayerCommand.PLAY, VkPlayerCommand.PLAY_FIRST -> playWhenReady = true
                VkPlayerCommand.PAUSE -> playWhenReady = false
                VkPlayerCommand.TOGGLE_PLAYBACK -> playWhenReady = !playWhenReady
                else -> player.command(command, percent)
            }
        } else player.command(command, percent)
        onResult(true)
    }

    private fun dispatch(command: VkPlayerCommand, percent: Int = 0) {
        if (mediaSession != null) sendCommand(command, percent) {}
    }

    private fun startMediaControls() {
        if (mediaSession != null) return
        try {
            startForegroundService(Intent(this, PlaybackProbeService::class.java).setAction(START))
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
        val owner = MediaSession(this, CHANNEL_ID).apply {
            setSessionActivity(openApp())
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = dispatch(VkPlayerCommand.PLAY)
                override fun onPause() = dispatch(VkPlayerCommand.PAUSE)
                override fun onSkipToPrevious() = dispatch(VkPlayerCommand.PREVIOUS)
                override fun onSkipToNext() = dispatch(VkPlayerCommand.NEXT)
                override fun onStop() = stopProbe()
                override fun onCustomAction(action: String, extras: Bundle?) {
                    if (action == STOP) stopProbe()
                }
                override fun onSeekTo(pos: Long) {
                    val playing = player.state ?: return
                    val duration = playing.durationMs ?: return
                    if (playing.canSeek) dispatch(VkPlayerCommand.SEEK,
                        (pos.coerceIn(0, duration).toDouble() / duration * 100).roundToInt())
                }
            }, handler)
            isActive = true
        }
        mediaSession = owner
        emptySince = SystemClock.elapsedRealtime()
        startForeground(NOTIFICATION_ID, notification(owner, null))
        handler.post(refreshControls)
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
            .setSmallIcon(android.R.drawable.ic_media_play)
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
        val card = Card(player.title, player.artist, player.durationMs, state, artwork)
        val cardChanged = card != shownCard
        if (cardChanged) {
            shownCard = card
            owner.setMetadata(MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, card.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, card.artist)
                .apply {
                    card.duration?.let { putLong(MediaMetadata.METADATA_KEY_DURATION, it) }
                    card.artwork?.let {
                        putBitmap(MediaMetadata.METADATA_KEY_ART, it)
                        putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it)
                    }
                }.build())
        }
        var actions = PlaybackState.ACTION_STOP
        if (state.canPlay) actions = actions or PlaybackState.ACTION_PLAY
        if (state.canPause) actions = actions or PlaybackState.ACTION_PAUSE
        if (state.canPlay || state.canPause) actions = actions or PlaybackState.ACTION_PLAY_PAUSE
        if (state.canGoPrevious) actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        if (state.canGoNext) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
        if (player.canSeek && player.durationMs != null) actions = actions or PlaybackState.ACTION_SEEK_TO
        val playback = when {
            state.canPause -> PlaybackState.STATE_PLAYING
            state.canPlay -> PlaybackState.STATE_PAUSED
            else -> PlaybackState.STATE_BUFFERING
        }
        owner.setPlaybackState(PlaybackState.Builder()
            .setActions(actions)
            .addCustomAction(STOP, getString(R.string.stop_playback), STOP_ICON)
            .setState(playback, player.positionMs ?: PlaybackState.PLAYBACK_POSITION_UNKNOWN,
                if (playback == PlaybackState.STATE_PLAYING) 1f else 0f)
            .build())
        if (cardChanged) startForeground(NOTIFICATION_ID, notification(owner, card))
    }

    private fun releaseMediaSession() {
        handler.removeCallbacks(refreshControls)
        mediaSession?.release()
        mediaSession = null
        shownCard = null
        artworkSource = null
        artwork = null
        artworkJob?.cancel()
    }

    private companion object {
        const val CHANNEL_ID = "playback"
        const val NOTIFICATION_ID = 1
        const val START = "local.vkprototype.playback.START"
        const val STOP = "local.vkprototype.playback.STOP"
        const val STOP_ICON = android.R.drawable.ic_menu_close_clear_cancel
    }
}


internal fun <T> adjacent(items: List<T>, current: T?, delta: Int, wrap: Boolean, shuffle: Boolean): T? {
    val index = items.indexOf(current)
    if (index < 0) return null
    if (shuffle && items.size > 1) return items.filter { it != current }.random()
    return items.getOrNull(if (wrap) (index + delta + items.size) % items.size else index + delta)
}
