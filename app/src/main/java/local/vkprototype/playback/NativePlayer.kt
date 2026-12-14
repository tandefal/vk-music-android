package local.vkprototype.playback

import android.content.Context
import android.media.audiofx.Equalizer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import local.vkprototype.vkweb.MusicRow
import local.vkprototype.vkweb.VkStream
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import local.vkprototype.data.EqualizerSettings
import local.vkprototype.data.OfflineTrack
import local.vkprototype.vkweb.OnlinePlayer
import local.vkprototype.vkweb.VkPlayerCommand
import java.util.Locale
import kotlin.math.roundToInt

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class NativePlayer(
    private val context: Context,
    private val move: (delta: Int, wrap: Boolean, shuffle: Boolean) -> Boolean,
    private val onFailure: () -> Unit,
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
    private var repeat = false
    var track by mutableStateOf<OfflineTrack?>(null)
        private set
    var state by mutableStateOf<OnlinePlayer?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    private val update = object : Runnable {
        override fun run() {
            refresh()
            if (engine?.isPlaying == true) handler.postDelayed(this, 350)
        }
    }

    fun play(item: OfflineTrack, coverUrl: String? = null, start: Boolean = true) =
        prepare(item.title, item.artist, item, null, coverUrl, start)

    fun stream(row: MusicRow, source: VkStream, start: Boolean, mix: Boolean) =
        prepare(row.title, row.artist, null, source, row.cover, start, mix)

    private var bass: StreamBass? = null
    fun streamPulse(): Float = bass?.pulse() ?: 0f

    private fun prepare(
        title: String, artist: String, file: OfflineTrack?, stream: VkStream?,
        coverUrl: String?, start: Boolean, mix: Boolean = false,
    ) {
        releaseEngine()
        error = null
        this.title = title
        this.artist = artist
        this.coverUrl = coverUrl
        track = file
        try {
            val builder = ExoPlayer.Builder(context)
            if (mix) {
                val meter = StreamBass()
                bass = meter
                builder.setRenderersFactory(meter.renderers(context))
            }
            val uri = if (stream == null) Uri.fromFile(requireNotNull(file).audio) else {
                val http = DefaultHttpDataSource.Factory().setUserAgent(stream.userAgent)
                builder.setMediaSourceFactory(DefaultMediaSourceFactory(http))
                Uri.parse(stream.uri.toString())
            }
            val player = builder.build()
            engine = player
            player.setAudioAttributes(AudioAttributes.DEFAULT, true)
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

                override fun onEvents(player: Player, events: Player.Events) {
                    if (engine !== player) return
                    handler.removeCallbacks(update)
                    update.run()
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (engine === player) fail()
                }
            })
            player.setMediaItem(MediaItem.fromUri(uri))
            player.playWhenReady = start
            player.prepare()
            refresh()
        } catch (_: RuntimeException) {
            fail()
        }
    }

    private fun repeatMode() = if (repeat) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF

    fun command(command: VkPlayerCommand, percent: Int) {
        when (command) {
            VkPlayerCommand.PLAY, VkPlayerCommand.PLAY_FIRST -> resume()
            VkPlayerCommand.TOGGLE_PLAYBACK -> if (engine?.playWhenReady == true) engine?.pause() else resume()
            VkPlayerCommand.PAUSE -> engine?.pause()
            VkPlayerCommand.PREVIOUS -> move(-1, true, shuffle)
            VkPlayerCommand.NEXT -> move(1, true, shuffle)
            VkPlayerCommand.SEEK -> engine?.takeIf { ready }?.let {
                it.seekTo(it.duration * percent.coerceIn(0, 100) / 100)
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
        equalizer?.release()
        equalizer = null
        val old = engine
        engine = null
        old?.release()
        bass = null
    }

    private fun resume() {
        val player = engine ?: return
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
        player.play()
    }

    private fun fail() {
        stop()
        onFailure()
        error = "Не удалось воспроизвести трек"
    }

    private fun refresh() {
        if (engine == null) return
        val player = engine?.takeIf { ready }
        val duration = player?.duration?.toInt()?.coerceAtLeast(0) ?: 0
        val position = player?.currentPosition?.toInt()?.coerceIn(0, duration) ?: 0
        val fraction = if (duration > 0) position.toFloat() / duration else null
        state = OnlinePlayer(title, artist, fraction, player?.bufferedPercentage?.div(100f),
            time(position), "−${time(duration - position)}", duration > 0, engine?.playWhenReady == true && engine?.playbackState != Player.STATE_ENDED,
            false, coverUrl, shuffle, repeat, duration.toLong().takeIf { it > 0 }, position.toLong().takeIf { duration > 0 })
    }

    private fun time(ms: Int): String = String.format(Locale.ROOT, "%d:%02d", ms / 60_000, ms / 1_000 % 60)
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
