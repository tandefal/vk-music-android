package local.vkprototype.playback

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.util.UriUtil
import androidx.media3.datasource.DataSourceUtil
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import kotlinx.coroutines.ensureActive
import local.vkprototype.vkweb.VkManifest
import local.vkprototype.vkweb.VkStream
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.coroutineContext

/** A byte range of one part of an HLS or DASH stream; an AES-128 part of HLS also has its [key] link and [iv]. */
private class StreamPart(val uri: Uri, val position: Long, val length: Long, val key: Uri? = null, val iv: String? = null)

/**
 * Joins the parts of an HLS or DASH stream into [target] through the stream cache, so the parts the player has
 * fetched are not downloaded again. Returns the file size.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal suspend fun joinParts(context: Context, stream: VkStream, target: File, limit: Long): Long {
    val source = audioSource(context, stream).createDataSource()
    fun read(uri: Uri): ByteArray = try {
        source.open(DataSpec(uri))
        DataSourceUtil.readToEnd(source)
    } finally {
        source.close()
    }
    val index = stream.uri.toString().toUri()
    val parts = if (stream.manifest == VkManifest.HLS) hlsParts(index, ::read) else dashParts(index, ::read)
    val keys = HashMap<Uri, ByteArray>()
    var size = 0L
    target.outputStream().use { output ->
        val buffer = ByteArray(32_768)
        for (part in parts) {
            val cipher = part.key?.let { hlsCipher(keys.getOrPut(it) { read(it) }, requireNotNull(part.iv)) }
            try {
                source.open(DataSpec.Builder().setUri(part.uri).setPosition(part.position).setLength(part.length).build())
                while (true) {
                    coroutineContext.ensureActive()
                    val count = source.read(buffer, 0, buffer.size)
                    if (count == C.RESULT_END_OF_INPUT) break
                    size += count
                    if (size > limit) throw IOException("Audio file is too large")
                    if (cipher == null) output.write(buffer, 0, count) else cipher.update(buffer, 0, count)?.let(output::write)
                }
                cipher?.doFinal()?.let(output::write)
            } finally {
                source.close()
            }
        }
    }
    remuxToMp4(target)
    return target.length()
}

/** AES-128 of HLS: CBC with PKCS#7 padding; [iv] is a hex number, the part's sequence number if the playlist names none. */
internal fun hlsCipher(key: ByteArray, iv: String): Cipher {
    val number = BigInteger(iv.removePrefix("0x").removePrefix("0X"), 16).toByteArray().takeLast(16)
    return Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
        init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ByteArray(16 - number.size) + number))
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun hlsParts(uri: Uri, read: (Uri) -> ByteArray): List<StreamPart> {
    val parser = HlsPlaylistParser()
    var playlist = parser.parse(uri, read(uri).inputStream())
    if (playlist is HlsMultivariantPlaylist) {
        // The player streams the lowest bitrate too, so these parts are already in the cache.
        val variant = playlist.variants.minByOrNull { it.format.bitrate }?.url ?: throw IOException("HLS stream has no variants")
        playlist = parser.parse(variant, read(variant).inputStream())
    }
    val media = playlist as? HlsMediaPlaylist ?: throw IOException("HLS stream has no media playlist")
    val segments = media.segments
    // Parts with a gap, a timestamp break, DRM or a second init part do not join into one valid file.
    if (!media.hasEndTag || segments.isEmpty() || segments.map { it.initializationSegment }.distinct().size > 1 ||
        segments.any { it.hasGapTag || it.relativeDiscontinuitySequence != 0 || it.drmInitData != null }
    ) throw IOException("HLS stream cannot be joined")
    return (listOfNotNull(segments.first().initializationSegment) + segments).map {
        StreamPart(UriUtil.resolveToUri(media.baseUri, it.url), it.byteRangeOffset, it.byteRangeLength,
            it.fullSegmentEncryptionKeyUri?.let { key -> UriUtil.resolveToUri(media.baseUri, key) }, it.encryptionIV)
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun dashParts(uri: Uri, read: (Uri) -> ByteArray): List<StreamPart> {
    val manifest = DashManifestParser().parse(uri, read(uri).inputStream())
    val representation = manifest.takeIf { !it.dynamic && it.periodCount == 1 }?.getPeriod(0)?.adaptationSets
        ?.filter { it.type == C.TRACK_TYPE_AUDIO }?.flatMap { it.representations }
        // The player streams the lowest bitrate too, so these parts are already in the cache.
        ?.minByOrNull { it.format.bitrate }?.takeIf { it.format.drmInitData == null }
    val index = representation?.index ?: throw IOException("DASH stream cannot be joined")
    val count = index.getSegmentCount(manifest.getPeriodDurationUs(0))
    if (count <= 0) throw IOException("DASH stream cannot be joined")
    val base = representation.baseUrls.first().url
    return (listOfNotNull(representation.initializationUri) + (0 until count).map { index.getSegmentUrl(index.firstSegmentNum + it) })
        .map { StreamPart(it.resolveUri(base), it.start, it.length) }
}

/**
 * Rewrites the audio of joined parts or of a video as MP4, which keeps the length and seeks by its index. MediaMuxer
 * refuses MP3 and FLAC: such parts stay in their own container, which plays as well.
 */
internal fun remuxToMp4(file: File) {
    val mp4 = File("${file.path}.mp4")
    val extractor = MediaExtractor()
    var muxer: MediaMuxer? = null
    try {
        extractor.setDataSource(file.path)
        val track = (0 until extractor.trackCount)
            .first { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/") }
        extractor.selectTrack(track)
        val writer = MediaMuxer(mp4.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also { muxer = it }
        val output = writer.addTrack(extractor.getTrackFormat(track))
        writer.start()
        val buffer = ByteBuffer.allocate(1 shl 20)
        val sample = MediaCodec.BufferInfo()
        val start = extractor.sampleTime
        while (true) {
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            sample.set(0, size, extractor.sampleTime - start, MediaCodec.BUFFER_FLAG_KEY_FRAME)
            writer.writeSampleData(output, buffer, sample)
            extractor.advance()
        }
        writer.stop()
        if (!mp4.renameTo(file)) throw IOException("Could not replace the joined parts")
    } catch (_: Exception) {
        // The joined parts stay as they are; the library checks the saved track's length either way.
    } finally {
        runCatching { muxer?.release() }
        extractor.release()
        mp4.delete()
    }
}
