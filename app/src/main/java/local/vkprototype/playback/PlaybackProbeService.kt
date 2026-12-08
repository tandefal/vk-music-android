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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import local.vkprototype.R
import local.vkprototype.data.AppNotice
import local.vkprototype.data.OfflineLibrary
import local.vkprototype.data.OfflineTrack
import local.vkprototype.data.autoDownloadKey
import local.vkprototype.data.loadTrackArtwork
import local.vkprototype.data.settingsStore
import local.vkprototype.ui.MainActivity
import local.vkprototype.vkweb.MusicRow
import local.vkprototype.vkweb.MusicSource
import local.vkprototype.vkweb.OnlinePlayer
import local.vkprototype.vkweb.VkPlayerCommand
import local.vkprototype.vkweb.VkPlayerControls
import local.vkprototype.vkweb.VkWebSession
import local.vkprototype.vkweb.currentRow
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

internal class PlaybackProbeService : Service() {
    inner class LocalBinder : Binder() {
        val service: PlaybackProbeService get() = this@PlaybackProbeService
    }

    private val binder = LocalBinder()
    private val handler = Handler(Looper.getMainLooper())
    private val work = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val library by lazy { OfflineLibrary(this) }
    val offline by lazy { OfflinePlayer(this) { favorites } }
    var favorites by mutableStateOf(emptyList<OfflineTrack>())
        private set
    var saving by mutableStateOf<String?>(null)
        private set
    var offlineNotice by mutableStateOf<AppNotice?>(null)
        private set
    private var mediaSession: MediaSession? = null
    private var usingOffline = false
    private var emptySince = 0L
    private var shownCard: Card? = null
    private var artworkSource: Pair<String?, File?>? = null
    private var artwork: Bitmap? = null
    private var artworkJob: Job? = null
    private var autoDownload = false
    private var autoSaveAttempt: AutoSaveAttempt? = null

    private class AutoSaveAttempt(val key: String) {
        var count = 0
        var retryAfter = 0L
    }

    private data class Card(val title: String, val artist: String, val duration: Long?,
                            val controls: VkPlayerControls, val artwork: Bitmap?)

    private val refreshControls = object : Runnable {
        override fun run() {
            val owner = mediaSession ?: return
            val web = session
            if (usingOffline) {
                val state = offline.state
                val controls = VkPlayerControls(state != null && !state.playing, state?.playing == true,
                    favorites.isNotEmpty(), favorites.isNotEmpty())
                updateControls(owner, state, controls, offline.track?.cover)
            } else if (web != null) {
                web.refreshMusic()
                if (autoDownload) autoSave(web)
                web.readControls { result ->
                    if (mediaSession === owner && session === web && !usingOffline) {
                        updateControls(owner, web.music?.player, result)
                    }
                }
            } else {
                updateControls(owner, null, null)
            }
            if (mediaSession === owner) handler.postDelayed(this, 800)
        }
    }

    private var webContext: MutableContextWrapper? = null
    var session by mutableStateOf<VkWebSession?>(null)
        private set
    override fun onBind(intent: Intent?) = binder

    override fun onCreate() {
        super.onCreate()
        work.launch { favorites = library.read() }
        work.launch {
            try {
                settingsStore.data.collect { preferences ->
                    autoDownload = preferences[autoDownloadKey] == true
                }
            } catch (_: IOException) {
                autoDownload = false
            }
        }
    }

    private fun autoSave(web: VkWebSession) {
        val music = web.music ?: return
        if (music.player?.playing != true) return
        val source = music.source?.takeIf { it != MusicSource.SEARCH } ?: return
        val row = music.currentRow() ?: return
        val attempt = autoSaveAttempt?.takeIf { it.key == row.key }
            ?: AutoSaveAttempt(row.key).also { autoSaveAttempt = it }
        if (saving != null || attempt.count >= 2 || SystemClock.elapsedRealtime() < attempt.retryAfter) return
        if (favorites.any { it.key == row.key }) {
            attempt.count = 2
            return
        }
        attempt.count++
        saveTrack(source, row) { attempt.retryAfter = SystemClock.elapsedRealtime() + 5_000 }
    }

    fun dismissOfflineNotice(shown: AppNotice) {
        if (offlineNotice === shown) offlineNotice = null
    }

    fun saveTrack(source: MusicSource, row: MusicRow) = saveTrack(source, row, null)

    private fun saveTrack(source: MusicSource, row: MusicRow, onAutoFailure: (() -> Unit)?) {
        val web = session ?: return
        if (saving != null || favorites.any { it.key == row.key }) return
        saving = row.key
        if (onAutoFailure == null) offlineNotice = null
        work.launch {
            try {
                val saved = library.save(row) { audio, cover -> web.downloadTrack(source, row, audio, cover) }
                favorites = listOf(saved) + favorites
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (onAutoFailure != null) onAutoFailure()
                else offlineNotice = AppNotice("Не удалось сохранить трек. Попробуйте ещё раз")
            } finally {
                saving = null
            }
        }
    }

    fun playOffline(track: OfflineTrack) {
        offlineNotice = null
        session?.pauseForOffline()
        usingOffline = true
        offline.play(track)
        startMediaControls()
    }

    fun playOnline(source: MusicSource, query: String, row: MusicRow, onResult: (Boolean) -> Unit) {
        val web = session ?: return onResult(false)
        usingOffline = false
        offline.stop()
        startMediaControls()
        web.playRow(source, query, row, onResult = onResult)
    }

    fun command(command: VkPlayerCommand, percent: Int, onResult: (Boolean) -> Unit) {
        if (command == VkPlayerCommand.PLAY) startMediaControls()
        sendCommand(command, percent, onResult)
    }

    fun refreshVisibleMusic() {
        if (mediaSession == null || usingOffline) session?.refreshMusic()
    }

    fun removeOffline(track: OfflineTrack) {
        if (track !in favorites) return
        if (offline.track == track) stopProbe()
        offlineNotice = null
        work.launch {
            try {
                library.remove(track)
                favorites = favorites - track
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                offlineNotice = AppNotice("Не удалось удалить сохранённый трек")
            }
        }
    }

    fun attach(host: FrameLayout) {
        val view = session ?: VkWebSession(
            MutableContextWrapper(host.context).also { webContext = it },
            onRendererGone = { if (!usingOffline) stopProbe() },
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
        if (usingOffline) offline.stop() else session?.pauseForOffline()
        usingOffline = false
        releaseMediaSession()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        work.cancel()
        offline.stop()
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
        if (usingOffline) {
            offline.command(command, percent)
            onResult(true)
        } else {
            val web = session ?: return onResult(false)
            web.sendPlayerCommand(command, percent, onResult)
        }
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
                    val player = if (usingOffline) offline.state else session?.music?.player
                    val duration = player?.durationMs ?: return
                    if (player.canSeek) dispatch(VkPlayerCommand.SEEK,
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
