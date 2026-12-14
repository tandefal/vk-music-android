package local.vkprototype.playback

import android.content.Context
import androidx.media3.common.C
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteOrder
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Beat values a second: one per 20 ms of the track. */
internal const val BEAT_RATE = 50

/**
 * How hard the beat hits through [file], [BEAT_RATE] values a second from 0 to 1, or null if Android cannot decode it.
 * The file is decoded apart from playback, so the lights follow the music without access to the phone's audio output.
 */
internal suspend fun beatTrack(file: File): FloatArray? = withContext(Dispatchers.Default) {
    val extractor = MediaExtractor()
    var decoder: MediaCodec? = null
    try {
        extractor.setDataSource(file.path)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: return@withContext null
        val format = extractor.getTrackFormat(track)
        extractor.selectTrack(track)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        decoder = codec
        codec.configure(format, null, null, 0)
        codec.start()
        val info = MediaCodec.BufferInfo()
        var meter: BassMeter? = null
        var samples = ShortArray(0)
        var reading = true
        while (true) {
            ensureActive()
            if (reading) {
                val index = codec.dequeueInputBuffer(10_000)
                if (index >= 0) {
                    val size = extractor.readSampleData(codec.getInputBuffer(index)!!, 0)
                    if (size < 0) {
                        codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        reading = false
                    } else {
                        codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val index = codec.dequeueOutputBuffer(info, 10_000)
            if (index < 0) continue
            val bass = meter ?: codec.outputFormat.let {
                // Decoders give 16-bit samples unless asked otherwise; any other encoding is not worth guessing at.
                if (it.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                    it.getInteger(MediaFormat.KEY_PCM_ENCODING) != AudioFormat.ENCODING_PCM_16BIT) return@withContext null
                BassMeter(it.getInteger(MediaFormat.KEY_SAMPLE_RATE), it.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
            }.also { meter = it }
            val pcm = codec.getOutputBuffer(index)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
            val count = pcm.remaining()
            if (samples.size < count) samples = ShortArray(count)
            pcm.get(samples, 0, count)
            bass.add(samples, count)
            codec.releaseOutputBuffer(index, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        meter?.let { beats(it.levels()) }
    } catch (error: CancellationException) {
        throw error
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        // Broken files and decoders that refuse the format leave the lights without a beat.
        null
    } finally {
        decoder?.release()
        extractor.release()
    }
}

/** Bass loudness of interleaved 16-bit PCM, [BEAT_RATE] values a second. */
internal class BassMeter(sampleRate: Int, channels: Int, private val onLevel: ((Float) -> Unit)? = null) {
    private val channels = channels.coerceAtLeast(1)
    // Two one-pole low-passes at 120 Hz keep the kick drum and the bass line and drop most of the voice.
    private val smoothing = 1f - exp(-2f * PI.toFloat() * 120f / sampleRate)
    private val window = max(1, sampleRate / BEAT_RATE)
    private var first = 0f
    private var second = 0f
    private var energy = 0f
    private var filled = 0
    private val levels = ArrayList<Float>()

    fun add(samples: ShortArray, count: Int) {
        var index = 0
        while (index + channels <= count) {
            var sum = 0
            for (channel in 0 until channels) sum += samples[index + channel]
            first += smoothing * (sum / (channels * 32_768f) - first)
            second += smoothing * (first - second)
            energy += second * second
            if (++filled == window) {
                val level = sqrt(energy / window)
                if (onLevel == null) levels += level else onLevel.invoke(level)
                energy = 0f
                filled = 0
            }
            index += channels
        }
    }

    fun levels(): FloatArray = levels.toFloatArray()
}

/**
 * Turns bass loudness into pulses from 0 to 1. A rise over the last 0.3 s is a hit, and the bass itself keeps the lights
 * glowing at a third of the strength. Both are measured against the loud end of the track, so quiet masters pulse too.
 */
internal fun beats(levels: FloatArray): FloatArray {
    val span = BEAT_RATE * 3 / 10
    val rises = FloatArray(levels.size)
    var recent = 0f
    for (i in levels.indices) {
        val count = min(i, span)
        if (count > 0) rises[i] = max(0f, levels[i] - recent / count)
        recent += levels[i]
        if (i >= span) recent -= levels[i - span]
    }
    val loud = loudEnd(levels)
    val hard = loudEnd(rises)
    return FloatArray(levels.size) { max(min(1f, rises[it] / hard), 0.3f * min(1f, levels[it] / loud)) }
}

// The 95th percentile, so a few spikes do not shrink everything else.
private fun loudEnd(values: FloatArray): Float =
    if (values.isEmpty()) 1f else max(values.sortedArray()[values.size * 95 / 100], 1e-4f)

/** Read decoded PCM on the audio thread without downloading a second copy for the mix backdrop. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class StreamBass : TeeAudioProcessor.AudioBufferSink {
    private var meter: BassMeter? = null
    private var samples = ShortArray(0)
    private var peak = 0.001f
    private var average = 0f
    @Volatile private var pulse = 0f

    fun renderers(context: Context) = object : DefaultRenderersFactory(context) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean) =
            DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(TeeAudioProcessor(this@StreamBass))).build()
    }

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        pulse = 0f
        meter = if (encoding != C.ENCODING_PCM_16BIT) null else BassMeter(sampleRateHz, channelCount) { level ->
            peak = max(0.001f, max(peak * 0.996f, level))
            pulse = max(0.3f * level, level - average) / peak
            average += (level - average) / 15f
        }
    }

    override fun handleBuffer(buffer: java.nio.ByteBuffer) {
        val active = meter ?: return
        val pcm = buffer.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
        val count = pcm.remaining()
        if (samples.size < count) samples = ShortArray(count)
        pcm.get(samples, 0, count)
        active.add(samples, count)
    }

    fun pulse(): Float = pulse
}
