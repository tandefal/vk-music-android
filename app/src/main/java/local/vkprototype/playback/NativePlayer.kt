package local.vkprototype.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.audiofx.Equalizer
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import local.vkprototype.data.EqualizerSettings
import local.vkprototype.data.OfflineTrack
import local.vkprototype.vkweb.OnlinePlayer
import local.vkprototype.vkweb.VkPlayerCommand
import java.io.IOException
import java.util.Locale
import kotlin.math.roundToInt

internal class NativePlayer(
    private val context: Context,
    private val move: (delta: Int, wrap: Boolean, shuffle: Boolean) -> Boolean,
    private val equalizerSettings: () -> EqualizerSettings,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes)
        .setWillPauseWhenDucked(true).setOnAudioFocusChangeListener { change ->
            if (change < 0 && engine?.isPlaying == true) pause()
        }.build()
    private var engine: MediaPlayer? = null
    private var equalizer: Equalizer? = null
    private var ready = false
    private var temporary = false
    private var wantPlayback = false
    private var coverUrl: String? = null
    private var hasFocus = false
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

    fun play(
        item: OfflineTrack,
        temporary: Boolean = false,
        coverUrl: String? = null,
        start: Boolean = true,
        expectedDuration: Long? = null,
    ) {
        releaseEngine()
        error = null
        this.temporary = temporary
        this.coverUrl = coverUrl
        wantPlayback = start
        track = item
        refresh()
        val player = MediaPlayer()
        engine = player
        refreshEqualizer()
        try {
            player.setAudioAttributes(attributes)
            player.setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK)
            player.setOnPreparedListener {
                if (engine === it) {
                    if (expectedDuration != null && kotlin.math.abs(it.duration - expectedDuration) > 2_000) {
                        fail()
                        return@setOnPreparedListener
                    }
                    ready = true
                    it.isLooping = repeat
                    if (wantPlayback) resume()
                    refresh()
                }
            }
            player.setOnSeekCompleteListener { if (engine === it) refresh() }
            player.setOnCompletionListener {
                if (engine === it && !move(1, false, shuffle)) {
                    pause()
                    refresh()
                }
            }
            player.setOnErrorListener { failed, _, _ ->
                if (engine === failed) fail()
                true
            }
            player.setDataSource(item.audio.path)
            player.prepareAsync()
        } catch (_: IOException) {
            fail()
        } catch (_: RuntimeException) {
            fail()
        }
    }

    fun command(command: VkPlayerCommand, percent: Int) {
        when (command) {
            VkPlayerCommand.PLAY, VkPlayerCommand.PLAY_FIRST -> resume()
            VkPlayerCommand.TOGGLE_PLAYBACK -> if (engine?.isPlaying == true) pause() else resume()
            VkPlayerCommand.PAUSE -> pause()
            VkPlayerCommand.PREVIOUS -> move(-1, true, shuffle)
            VkPlayerCommand.NEXT -> move(1, true, shuffle)
            VkPlayerCommand.SEEK -> engine?.takeIf { ready }?.let {
                it.seekTo(it.duration.toLong() * percent.coerceIn(0, 100) / 100, MediaPlayer.SEEK_CLOSEST)
            }
        }
    }

    fun mode(repeatMode: Boolean) {
        if (repeatMode) {
            repeat = !repeat
            if (ready) engine?.isLooping = repeat
        } else shuffle = !shuffle
        refresh()
    }

    /** Where playback is now, in milliseconds, for visuals that follow the music; 0 before the track is ready. */
    fun position(): Int = engine?.takeIf { ready }?.currentPosition ?: 0

    fun stop() {
        releaseEngine()
        abandonFocus()
        track = null
        state = null
        error = null
    }

    fun refreshEqualizer() {
        val player = engine ?: return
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
        engine?.release()
        engine = null
        if (temporary) track?.audio?.delete()
        temporary = false
    }

    private fun resume() {
        wantPlayback = true
        val player = engine?.takeIf { ready } ?: return
        if (!hasFocus) {
            hasFocus = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (!hasFocus) return
        }
        player.start()
        handler.removeCallbacks(update)
        update.run()
    }

    private fun pause() {
        wantPlayback = false
        engine?.takeIf { ready && it.isPlaying }?.pause()
        abandonFocus()
        handler.removeCallbacks(update)
        refresh()
    }

    private fun abandonFocus() {
        if (hasFocus) audio.abandonAudioFocusRequest(focus)
        hasFocus = false
    }

    private fun fail() {
        stop()
        error = "Не удалось воспроизвести сохранённый трек"
    }

    private fun refresh() {
        val item = track ?: return
        val player = engine?.takeIf { ready }
        val duration = player?.duration?.coerceAtLeast(0) ?: 0
        val position = player?.currentPosition?.coerceIn(0, duration) ?: 0
        val fraction = if (duration > 0) position.toFloat() / duration else null
        state = OnlinePlayer(item.title, item.artist, fraction, if (fraction != null) 1f else null,
            time(position), "−${time(duration - position)}", duration > 0, player?.isPlaying == true,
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
