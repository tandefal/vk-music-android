package local.vkprototype.vkweb

import android.util.Xml
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import local.vkprototype.data.COVER_HOSTS
import local.vkprototype.data.COVER_LIMIT
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.time.Duration
import kotlin.coroutines.coroutineContext
import kotlin.math.abs

/** A track is kept without its cover when the picture cannot be downloaded. */
internal suspend fun downloadCover(url: String?, cover: File, userAgent: String) {
    val picture = url?.let { offlineUrl(it, COVER_HOSTS) } ?: return
    try {
        downloadFile(picture, cover, listOf("image/"), COVER_LIMIT.toLong(), userAgent)
    } catch (_: IOException) {
        cover.delete()
    }
}

/** The one audio file of a DASH stream, or null when it comes only in parts. */
private suspend fun readManifest(uri: URI, expectedSeconds: Long, userAgent: String): Pair<URI, Long>? {
    val connection = uri.toURL().openConnection() as HttpURLConnection
    try {
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 8_000
        connection.readTimeout = 8_000
        connection.setRequestProperty("User-Agent", userAgent)
        if (connection.responseCode != 200 || connection.contentType?.substringBefore(';') != "application/dash+xml") {
            throw IOException("VK audio manifest is unavailable")
        }
        val manifest = connection.inputStream.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8_192)
            while (true) {
                coroutineContext.ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                if (output.size() + count > 256_000) throw IOException("VK audio manifest is too large")
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
        return parseVkManifest(manifest, uri, expectedSeconds)
    } finally {
        connection.disconnect()
    }
}

internal fun parseVkManifest(bytes: ByteArray, uri: URI, expectedSeconds: Long): Pair<URI, Long>? {
    val xml = Xml.newPullParser()
    xml.setInput(bytes.inputStream(), null)
    var duration = 0L
    var periods = 0
    var adaptationMime: String? = null
    var adaptationCodecs: String? = null
    var representation: AudioRepresentation? = null
    var selected: AudioRepresentation? = null
    fun attribute(name: String) = xml.getAttributeValue(null, name)
    while (xml.eventType != XmlPullParser.END_DOCUMENT) {
        when (xml.eventType) {
            XmlPullParser.DOCDECL -> throw IOException("Unexpected VK audio manifest declaration")
            XmlPullParser.START_TAG -> when (xml.name) {
                "MPD" -> {
                    if (xml.depth != 1 || attribute("type") != "static") throw IOException("Invalid VK audio manifest")
                    duration = Duration.parse(attribute("mediaPresentationDuration") ?: "").toMillis()
                }
                "Period" -> periods++
                "ContentProtection" -> throw IOException("VK audio source requires content protection")
                "AdaptationSet" -> {
                    adaptationMime = attribute("mimeType")
                    adaptationCodecs = attribute("codecs")
                }
                // Any audio codec plays; AAC-LC, which every phone decodes, goes first.
                "Representation" -> if ((attribute("mimeType") ?: adaptationMime)?.startsWith("audio/") == true) {
                    representation = AudioRepresentation(attribute("bandwidth")?.toLongOrNull() ?: Long.MAX_VALUE,
                        aac = (attribute("codecs") ?: adaptationCodecs) == "mp4a.40.2")
                }
                "BaseURL" -> representation?.let { it.base = xml.nextText().trim() }
                "SegmentBase" -> representation?.segmentBase = true
            }
            XmlPullParser.END_TAG -> if (xml.name == "Representation") {
                val current = representation
                if (current?.segmentBase == true && !current.base.isNullOrBlank() &&
                    (selected == null || compareValuesBy(current, selected, { !it.aac }, { it.bandwidth }) < 0)
                ) selected = current
                representation = null
            }
        }
        xml.nextToken()
    }
    if (periods != 1) return null
    if (duration <= 0 || expectedSeconds <= 0 || abs(duration - expectedSeconds * 1_000) > 2_000) {
        throw IOException("VK audio duration does not match the track")
    }
    val source = selected?.base?.let { offlineUrl(uri.resolve(it).toString(), audioHosts) } ?: return null
    if (source.rawQuery.orEmpty().split('&').any { it.substringBefore('=') == "bytes" }) {
        throw IOException("VK returned a partial audio file")
    }
    return source to duration
}

private data class AudioRepresentation(val bandwidth: Long, val aac: Boolean, var base: String? = null, var segmentBase: Boolean = false)

// DASH streams come from vkuser and okcdn, MP3 files and HLS parts from vkuseraudio.
internal val audioHosts = setOf("vkuser.net", "okcdn.ru", "vkuseraudio.ru", "vkuseraudio.net")

internal fun offlineUrl(text: String, hosts: Set<String>): URI? {
    val uri = runCatching { URI(text) }.getOrNull() ?: return null
    val host = uri.host?.lowercase() ?: return null
    return uri.takeIf {
        it.scheme == "https" && it.userInfo == null && it.fragment == null && it.port in listOf(-1, 443) &&
            hosts.any { domain -> host == domain || host.endsWith(".$domain") }
    }
}

/** [types] are exact content types or, ending with '/', their prefixes; redirects are followed only to [redirects]. */
internal suspend fun downloadFile(
    uri: URI, target: File, types: List<String>, limit: Long, userAgent: String, redirects: Set<String> = emptySet(),
): Unit = withContext(Dispatchers.IO) {
    var source = uri
    repeat(4) {
        val connection = source.toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8_000
            connection.readTimeout = 8_000
            connection.setRequestProperty("Accept-Encoding", "identity")
            connection.setRequestProperty("User-Agent", userAgent)
            val code = connection.responseCode
            if (code in 300..399 && redirects.isNotEmpty()) {
                source = connection.getHeaderField("Location")
                    ?.let { runCatching { source.resolve(it).toString() }.getOrNull() }
                    ?.let { offlineUrl(it, redirects) } ?: throw IOException("Unexpected redirect for offline file")
                return@repeat
            }
            val type = connection.contentType?.substringBefore(';').orEmpty()
            val matches = types.any { if (it.endsWith('/')) type.startsWith(it) else type == it }
            val length = connection.contentLengthLong
            if (code != 200 || !matches || length !in 1..limit ||
                connection.getHeaderField("Content-Range") != null
            ) throw IOException("Unexpected response for offline file")
            connection.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(32_768)
                    var copied = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        copied += count
                        if (copied > length) throw IOException("Offline file exceeds the declared size")
                        output.write(buffer, 0, count)
                    }
                    if (copied != length) throw IOException("Offline file is incomplete")
                }
            }
            return@withContext
        } finally {
            connection.disconnect()
        }
    }
    throw IOException("Too many redirects for offline file")
}

/** A playlist of parts, which Media3 plays and saving joins into one file. */
internal enum class VkManifest { HLS, DASH }

/**
 * An audio link; [hosts] are the only ones allowed to serve it, also after a redirect. A server that slows longer requests
 * down is asked for [partBytes] at a time. A file with a [picture] is saved without it. [cacheKey] names the audio in the
 * stream cache when the key of the track is not enough, as the track has several files. [original] is the uncensored
 * recording from the base of F_ckCensor and not the audio of the service.
 */
internal data class VkStream(
    val uri: URI, val duration: Long, val userAgent: String, val hosts: Set<String>, val manifest: VkManifest? = null,
    val partBytes: Long? = null, val picture: Boolean = false, val cacheKey: String? = null,
    val original: Boolean = false,
)

internal enum class VkLinkKind { DASH, HLS, FILE }

internal class VkLink(val uri: URI, val kind: VkLinkKind, val lossless: Boolean)

private val audioFiles = setOf("mp3", "aac", "m4a", "mp4", "flac", "ogg", "opus", "webm")

/** The audio links VK gave for the track on its own hosts: `audio_streams` in its order, then `url`. */
internal fun vkAudioLinks(track: JSONObject): List<VkLink> {
    val streams = track.optJSONArray("audio_streams")
    val given = (0 until (streams?.length() ?: 0)).mapNotNull { streams?.optJSONObject(it) }
        .map { it.optString("type").lowercase() to it.optString("url") } + ("" to track.optString("url"))
    return given.mapNotNull { (type, text) ->
        val uri = offlineUrl(text, audioHosts) ?: return@mapNotNull null
        val extension = uri.path.orEmpty().substringAfterLast('/').substringAfterLast('.', "").lowercase()
        val kind = when {
            type == "dash" || extension == "mpd" -> VkLinkKind.DASH
            type == "hls" || extension == "m3u8" -> VkLinkKind.HLS
            type in audioFiles || extension in audioFiles -> VkLinkKind.FILE
            else -> return@mapNotNull null
        }
        VkLink(uri, kind, type == "flac" || extension == "flac")
    }
}

/**
 * The track as one file where VK has it so, which needs no joining: the file of a DASH stream first, then a plain audio
 * file, lossless last as the heaviest. Otherwise Media3 plays HLS or DASH in parts.
 */
internal suspend fun resolveSource(track: JSONObject, userAgent: String): VkStream {
    val seconds = track.getLong("duration")
    val links = vkAudioLinks(track)
    var failure: Exception? = null
    var parted: URI? = null
    for (link in links.filter { it.kind == VkLinkKind.DASH }) {
        try {
            val file = withContext(Dispatchers.IO) { readManifest(link.uri, seconds, userAgent) }
            if (file != null) return VkStream(file.first, file.second, userAgent, audioHosts)
            parted = parted ?: link.uri
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // A failed manifest leaves the other links a chance; with none left, its error tells why the track did not play.
            failure = failure ?: error
        }
    }
    val whole = seconds * 1_000
    links.filter { it.kind == VkLinkKind.FILE }.minByOrNull { it.lossless }
        ?.let { return VkStream(it.uri, whole, userAgent, audioHosts) }
    links.firstOrNull { it.kind == VkLinkKind.HLS }
        ?.let { return VkStream(it.uri, whole, userAgent, audioHosts, VkManifest.HLS) }
    parted?.let { return VkStream(it, whole, userAgent, audioHosts, VkManifest.DASH) }
    throw failure ?: IOException("VK audio source is unavailable")
}
