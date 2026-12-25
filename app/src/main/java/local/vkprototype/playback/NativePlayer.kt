package local.vkprototype.playback

import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.audiofx.Equalizer
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpUtil
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import local.vkprototype.vkweb.MusicRow
import local.vkprototype.vkweb.VkManifest
import local.vkprototype.vkweb.VkStream
import local.vkprototype.ytmusic.YouTubeMediaSource
import local.vkprototype.ytmusic.YouTubeTransport
import local.vkprototype.ytmusic.YouTubeConnectionProgress
import local.vkprototype.ytmusic.YouTubeConfigurationUnavailable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import local.vkprototype.data.EqualizerSettings
import local.vkprototype.data.OfflineTrack
import local.vkprototype.vkweb.OnlinePlayer
import local.vkprototype.vkweb.VkPlayerCommand
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.math.roundToInt

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class NativePlayer(
    private val context: Context,
    private val move: (delta: Int, wrap: Boolean, shuffle: Boolean) -> Boolean,
    /** Gets the download that would not play, or null for a stream. */
    private val onFailure: (OfflineTrack?) -> Unit,
    /** A stream cut off by the network keeps its place while this returns true and the service fetches a fresh link. */
    private val onStreamLost: () -> Boolean,
    private val equalizerSettings: () -> EqualizerSettings,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var engine: ExoPlayer? = null
    private var title = ""
    private var artist = ""
    private var equalizer: Equalizer? = null
    val isPlaying: Boolean get() = engine?.isPlaying == true
    private var ready = false
    private var coverUrl: String? = null
    private var shuffle = false
    val shuffled: Boolean get() = shuffle
    private var repeat = false
    /** The key of the streamed row and its link. */
    private var streaming: Pair<String, VkStream>? = null
    var track by mutableStateOf<OfflineTrack?>(null)
        private set
    var state by mutableStateOf<OnlinePlayer?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var original = false

    private val update = object : Runnable {
        override fun run() {
            refresh()
            if (engine?.isPlaying == true) handler.postDelayed(this, 350)
        }
    }

    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
    /** Requested and not lost for good; [interrupted] while another app has its turn, such as a call. */
    private var focused = false
    private var interrupted = false
    private var resumeOnGain = false
    private var ducked = false
    private val unduck = Runnable { duck(false) }

    /**
     * One request for all tracks: each track's own player gave the focus up between tracks, and Android Auto took it.
     * «Pauses when ducked» keeps Android from lowering the music by itself: the app lowers it and always brings it back.
     */
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(attributes.audioAttributesV21.audioAttributes)
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener(::focusChanged, handler)
        .build()

    /** With [source], its original, a download saved with the censorship plays that instead of its file. */
    fun play(item: OfflineTrack, coverUrl: String? = null, start: Boolean = true, startAt: Long = 0, source: VkStream? = null) {
        prepare(item.title, item.artist, item, source, coverUrl, start, whole = true, key = item.key, startAt = startAt)
        if (engine != null && source != null) streaming = item.key to source
    }

    /** Shows [item] while it is not known yet whether its file or its original plays. */
    fun announce(item: OfflineTrack) {
        stop()
        title = item.title
        artist = item.artist
        track = item
        state = OnlinePlayer(title, artist, null, null, "", "", false, playing = true, expanded = false, cover = null, shuffle, repeat)
    }

    /** The playing download has got the original as [item]: its file goes on from the same place in the new one. */
    fun replace(item: OfflineTrack) {
        if (streaming != null) track = item
        else play(item, coverUrl, start = engine?.playWhenReady == true, startAt = position().toLong())
    }

    /** [whole] fetches the full track at once for auto-download, which then copies it from the stream cache. */
    fun stream(row: MusicRow, source: VkStream, start: Boolean, whole: Boolean, startAt: Long = 0, progress: YouTubeConnectionProgress? = null) {
        prepare(row.title, row.artist, null, source, row.cover, start, whole, row.key, startAt, progress)
        if (engine != null) streaming = row.key to source
    }

    /** The link the player streams [row] with, so a download of the same row reads what the stream has cached. */
    fun streamOf(row: MusicRow): VkStream? = streaming?.takeIf { it.first == row.key }?.second

    /** The stream has fetched the whole track, so all of it is in the stream cache. */
    val streamLoaded: Boolean
        get() = engine?.takeIf { streaming != null }?.let { !it.isLoading && it.duration > 0 && it.bufferedPosition >= it.duration } == true

    /** Continues a broken stream from the same place with a fresh link; a paused track stays paused. */
    fun restream(source: VkStream, progress: YouTubeConnectionProgress? = null) {
        val player = engine ?: return
        val key = streaming?.first ?: return
        streaming = key to source
        original = source.original
        // With a source of its own: the link may be made for another app of YouTube, which the requests then have to name.
        player.setMediaSource(streamSources(context, source, progress).createMediaSource(streamItem(key, source)), player.currentPosition)
        player.prepare()
    }

    private var bass: StreamBass? = null
    fun streamPulse(): Float = bass?.pulse() ?: 0f

    private fun prepare(
        title: String, artist: String, file: OfflineTrack?, stream: VkStream?,
        coverUrl: String?, start: Boolean, whole: Boolean = false, key: String = "", startAt: Long = 0, progress: YouTubeConnectionProgress? = null,
    ) {
        releaseEngine()
        error = null
        this.title = title
        this.artist = artist
        this.coverUrl = coverUrl
        track = file
        original = stream?.original ?: (file?.original == true)
        try {
            val builder = ExoPlayer.Builder(context)
            // Every track feeds the bass meter, so the lights of the main screen follow whatever plays.
            val meter = StreamBass()
            bass = meter
            builder.setRenderersFactory(meter.renderers(context))
            val item = if (stream == null) MediaItem.fromUri(requireNotNull(file).uri) else {
                builder.setMediaSourceFactory(streamSources(context, stream, progress))
                // Playback still starts after a few seconds of audio while the rest keeps coming.
                if (whole) builder.setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(
                    WHOLE_TRACK_MS, WHOLE_TRACK_MS, DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS,
                    DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
                ).build())
                streamItem(key, stream)
            }
            val player = builder.build()
            // Only the sound plays, also of a file with a picture. Saving joins the parts of the lowest bitrate, so the player
            // takes the same and they come from the cache.
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).setForceLowestBitrate(stream?.manifest != null).build()
            engine = player
            player.setAudioAttributes(attributes, false)
            player.volume = if (ducked) DUCK_VOLUME else 1f
            player.setWakeMode(if (stream == null) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK)
            refreshEqualizer()
            player.setHandleAudioBecomingNoisy(true)
            player.repeatMode = repeatMode()
            player.addListener(object : Player.Listener {
                override fun onAudioSessionIdChanged(audioSessionId: Int) {
                    if (engine !== player) return
                    equalizer?.release()
                    equalizer = null
                    refreshEqualizer()
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (engine !== player) return
                    if (playbackState == Player.STATE_READY) {
                        if (stream != null && stream.duration > 0 && kotlin.math.abs(player.duration - stream.duration) > 2_000) {
                            fail()
                            return
                        }
                        ready = true
                    }
                    if (playbackState == Player.STATE_ENDED && !move(1, false, shuffle)) player.pause()
                }

                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    // The car or the headphones went away during a call: the music must not come back through the loudspeaker.
                    if (engine === player && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) resumeOnGain = false
                }

                override fun onEvents(player: Player, events: Player.Events) {
                    if (engine !== player) return
                    handler.removeCallbacks(update)
                    update.run()
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (engine !== player) return
                    // ExoPlayer has already retried the connection; past that the service resumes with a fresh link.
                    val network = error.errorCode in 2000..2999 || error.errorCode == PlaybackException.ERROR_CODE_TIMEOUT
                    if (YouTubeConfigurationUnavailable.inChain(error)) fail(YouTubeConfigurationUnavailable.MESSAGE)
                    else if (stream == null || !network || !onStreamLost()) fail()
                }
            })
            player.setMediaItem(item, startAt)
            player.playWhenReady = start && takeFocus()
            player.prepare()
            refresh()
        } catch (_: RuntimeException) {
            fail()
        }
    }

    private fun repeatMode() = if (repeat) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF

    /** [permille] is where [VkPlayerCommand.SEEK] goes, in tenths of a percent of the track: a whole percent is seconds. */
    fun command(command: VkPlayerCommand, permille: Int) {
        when (command) {
            VkPlayerCommand.PLAY, VkPlayerCommand.PLAY_FIRST -> resume()
            VkPlayerCommand.TOGGLE_PLAYBACK -> if (engine?.playWhenReady == true) pause() else resume()
            VkPlayerCommand.PAUSE -> pause()
            VkPlayerCommand.PREVIOUS -> move(-1, true, shuffle)
            VkPlayerCommand.NEXT -> move(1, true, shuffle)
            VkPlayerCommand.SEEK -> engine?.takeIf { ready }?.let {
                it.seekTo(it.duration * permille.coerceIn(0, 1000) / 1000)
            }
        }
    }

    fun mode(repeatMode: Boolean) {
        if (repeatMode) {
            repeat = !repeat
            engine?.repeatMode = repeatMode()
        } else shuffle = !shuffle
        refresh()
    }

    /** Where playback is now, in milliseconds, for visuals that follow the music; 0 before the track is ready. */
    fun position(): Int = engine?.takeIf { ready }?.currentPosition?.toInt() ?: 0

    /** Where playback is now as a share of the track, for the seek bars to read every frame; null until the length is known. */
    fun progress(): Float? {
        val player = engine?.takeIf { ready } ?: return null
        val duration = player.duration.takeIf { it > 0 } ?: return null
        return player.currentPosition.coerceIn(0, duration).toFloat() / duration
    }

    fun stop() {
        releaseEngine()
        track = null
        state = null
        error = null
    }

    fun refreshEqualizer() {
        val player = engine ?: return
        if (player.audioSessionId == C.AUDIO_SESSION_ID_UNSET) return
        val settings = equalizerSettings()
        if (!settings.enabled && equalizer == null) return
        try {
            val effect = equalizer ?: Equalizer(0, player.audioSessionId).also { equalizer = it }
            effect.applySettings(settings)
        } catch (_: RuntimeException) {
            // Some devices have no equalizer effect or let another app hold it; playback continues without it.
            equalizer?.release()
            equalizer = null
        }
    }

    private fun releaseEngine() {
        handler.removeCallbacks(update)
        ready = false
        streaming = null
        equalizer?.release()
        equalizer = null
        val old = engine
        engine = null
        old?.release()
        bass = null
    }

    private fun resume() {
        val player = engine ?: return
        if (!takeFocus()) return
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
        player.play()
    }

    /** A pause by hand stays after a call or another app's turn ends. */
    private fun pause() {
        resumeOnGain = false
        engine?.pause()
    }

    /** Asks again after another app's turn began: Android then refuses during a call, and gives the sound back otherwise. */
    private fun takeFocus(): Boolean {
        if (focused && !interrupted) return true
        if (audio.requestAudioFocus(focusRequest) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        focused = true
        interrupted = false
        resumeOnGain = false
        duck(false)
        return true
    }

    private fun focusChanged(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                interrupted = false
                duck(false)
                if (resumeOnGain) engine?.play()
                resumeOnGain = false
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> duck(true)
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                interrupted = true
                resumeOnGain = resumeOnGain || engine?.playWhenReady == true
                engine?.pause()
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                engine?.pause()
                releaseFocus()
            }
        }
    }

    private fun duck(on: Boolean) {
        ducked = on
        handler.removeCallbacks(unduck)
        // The sound comes back with the focus; the timer covers a navigator or a car that never gives the focus back.
        if (on) handler.postDelayed(unduck, DUCK_LIMIT_MS)
        engine?.volume = if (on) DUCK_VOLUME else 1f
    }

    /** The end of playback, not of a track: only then the app gives the sound up. */
    fun releaseFocus() {
        audio.abandonAudioFocusRequest(focusRequest)
        focused = false
        interrupted = false
        resumeOnGain = false
        duck(false)
    }

    fun fail(message: String = "Не удалось воспроизвести трек") {
        val failed = track
        stop()
        // Set first: a queue that skips the track starts the next one, which clears it.
        error = message
        onFailure(failed)
    }

    private fun refresh() {
        if (engine == null) return
        val player = engine?.takeIf { ready }
        val duration = player?.duration?.toInt()?.coerceAtLeast(0) ?: 0
        val position = player?.currentPosition?.toInt()?.coerceIn(0, duration) ?: 0
        val fraction = if (duration > 0) position.toFloat() / duration else null
        state = OnlinePlayer(title, artist, fraction, player?.bufferedPercentage?.div(100f),
            time(position), "−${time(duration - position)}", duration > 0, engine?.playWhenReady == true && engine?.playbackState != Player.STATE_ENDED,
            false, coverUrl, shuffle, repeat, duration.toLong().takeIf { it > 0 }, position.toLong().takeIf { duration > 0 }, original)
    }

    private fun time(ms: Int): String = String.format(Locale.ROOT, "%d:%02d", ms / 60_000, ms / 1_000 % 60)
}

/** Far longer than a track, so with auto-download the player fetches the whole track (ExoPlayer still caps the bytes). */
private const val WHOLE_TRACK_MS = 30 * 60_000

/** The level ExoPlayer itself lowered the music to under a navigator's prompt. */
private const val DUCK_VOLUME = 0.2f

/** Longer than a navigator's prompt: lowered music comes back by then even if nobody returns the focus. */
private const val DUCK_LIMIT_MS = 8_000L

/** The cache key follows the recording, not its link: the services sign every link anew. */
internal fun streamKey(key: String, stream: VkStream) = "${stream.cacheKey ?: key}:${stream.duration}"

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun streamItem(key: String, stream: VkStream): MediaItem =
    MediaItem.Builder().setUri(stream.uri.toString()).setCustomCacheKey(streamKey(key, stream))
        .setMimeType(when (stream.manifest) {
            VkManifest.HLS -> MimeTypes.APPLICATION_M3U8
            VkManifest.DASH -> MimeTypes.APPLICATION_MPD
            null -> null
        }).build()

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun streamSources(context: Context, stream: VkStream, progress: YouTubeConnectionProgress?) = DefaultMediaSourceFactory(audioSource(context, stream, progress = progress)).apply {
    // The parts of a playlist are repeated each from its own start.
    if (stream.manifest == null) setLoadErrorHandlingPolicy(SeekErrors)
}

/**
 * Media3 1.8 repeats a failed first request after a seek from where the loading had stopped before it, so the track goes on
 * from the wrong place or in silence. Without the repeat the service starts the stream anew, as after any lost connection.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private object SeekErrors : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(error: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
        if (YouTubeConfigurationUnavailable.inChain(error.exception) || error.loadEventInfo.bytesLoaded == 0L && error.loadEventInfo.dataSpec.position > 0) C.TIME_UNSET
        else super.getRetryDelayMsFor(error)
}

/** Streamed audio stays on disk for a while, so saving or replaying a track does not download it again. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object StreamCache {
    @Volatile private var cache: SimpleCache? = null

    fun get(context: Context): SimpleCache = cache ?: synchronized(this) {
        cache ?: SimpleCache(File(context.cacheDir, "stream-audio"), LeastRecentlyUsedCacheEvictor(200L shl 20),
            StandaloneDatabaseProvider(context.applicationContext)).also { cache = it }
    }
}

/** Network audio through the stream cache. Only [VkStream.hosts] may serve it, also after a redirect. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun audioSource(context: Context, stream: VkStream, http: DefaultHttpDataSource.Factory = DefaultHttpDataSource.Factory(), progress: YouTubeConnectionProgress? = null) =
    CacheDataSource.Factory().setCache(StreamCache.get(context))
        .setUpstreamDataSourceFactory(http.setUserAgent(stream.userAgent).let { factory ->
            DataSource.Factory {
                val youtube = YouTubeTransport.isMedia(stream.uri)
                val useByeDpi = youtube && !YouTubeTransport.vpnActive(context)
                val upstream = if (useByeDpi) YouTubeMediaSource(context, stream.userAgent, stream.picture, progress) else factory.createDataSource()
                val source = AllowedHostSource(upstream, stream.hosts)
                if (stream.partBytes == null) source else PartedSource(source, if (youtube && !useByeDpi) 10L shl 20 else stream.partBytes, if (useByeDpi) ({ YouTubeTransport.partBytes(context) }) else null)
            }
        })
        // A broken cache file fails one read; the next attempt goes to the network.
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class AllowedHostSource(private val upstream: DataSource, private val hosts: Set<String>) : DataSource by upstream {
    override fun open(dataSpec: DataSpec): Long {
        val length = upstream.open(dataSpec)
        val host = upstream.uri?.host?.lowercase()
        if (host == null || hosts.none { host == it || host.endsWith(".$it") }) {
            upstream.close()
            throw IOException("Audio came from an unexpected host")
        }
        return length
    }

    // Kotlin does not delegate the default methods of a Java interface.
    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders
}

/** Asks for a file in parts of [partBytes], while the cache and the player above read it as one. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private class PartedSource(private val upstream: DataSource, private val partBytes: Long, private val adaptivePart: (() -> Long)? = null) : DataSource by upstream {
    private lateinit var spec: DataSpec
    private var length = 0L
    private var done = 0L

    override fun open(dataSpec: DataSpec): Long {
        spec = dataSpec
        length = dataSpec.length
        done = 0
        openPart()
        if (length == C.LENGTH_UNSET.toLong()) {
            val size = HttpUtil.getDocumentSize(upstream.responseHeaders["Content-Range"]?.firstOrNull())
            if (size == C.LENGTH_UNSET.toLong()) throw IOException("The server does not give files in parts")
            length = size - dataSpec.position
        }
        return length
    }

    private fun openPart() {
        val part = adaptivePart?.invoke() ?: partBytes
        upstream.open(spec.subrange(done, if (length == C.LENGTH_UNSET.toLong()) part else minOf(part, length - done)))
    }

    override fun read(buffer: ByteArray, offset: Int, size: Int): Int {
        var count = upstream.read(buffer, offset, size)
        if (count == C.RESULT_END_OF_INPUT && done < length) {
            upstream.close()
            openPart()
            count = upstream.read(buffer, offset, size)
        }
        if (count > 0) done += count
        return count
    }

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders
}

/**
 * Saves the track behind [stream] to [target]: what the stream has cached is copied, only the rest is downloaded.
 * Returns the copied size.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal suspend fun copyStream(context: Context, key: String, stream: VkStream, target: File, limit: Long): Long =
    withContext(Dispatchers.IO) {
        if (stream.manifest != null) return@withContext joinParts(context, stream, target, limit)
        val http = DefaultHttpDataSource.Factory().setContentTypePredicate { type ->
            type.startsWith("audio/") || type.startsWith("application/octet-stream") || stream.picture && type.startsWith("video/")
        }
        val source = audioSource(context, stream, http).createDataSource()
        try {
            val length = source.open(DataSpec.Builder().setUri(stream.uri.toString()).setKey(streamKey(key, stream)).build())
            if (length > limit) throw IOException("Audio file is too large")
            var copied = 0L
            target.outputStream().use { output ->
                val buffer = ByteArray(32_768)
                while (true) {
                    ensureActive()
                    val count = source.read(buffer, 0, buffer.size)
                    if (count == C.RESULT_END_OF_INPUT) break
                    copied += count
                    if (copied > limit) throw IOException("Audio file is too large")
                    output.write(buffer, 0, count)
                }
            }
            if (copied == 0L || length != C.LENGTH_UNSET.toLong() && copied != length) throw IOException("Audio file is incomplete")
            if (stream.picture) remuxToMp4(target)
            copied
        } finally {
            source.close()
        }
    }

/** Device equalizers have their own band count and centres, so each band takes the interpolated gain. */
private fun Equalizer.applySettings(settings: EqualizerSettings) {
    val range = bandLevelRange
    for (band in 0 until numberOfBands.toInt()) {
        val hz = getCenterFreq(band.toShort()) / 1000f
        val level = (settings.gainAt(hz) * 100).roundToInt().coerceIn(range[0].toInt(), range[1].toInt())
        setBandLevel(band.toShort(), level.toShort())
    }
    setEnabled(settings.enabled)
}
