package local.vkprototype.vkweb

import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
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

internal suspend fun downloadVkTrack(track: JSONObject, row: MusicRow, audio: File, cover: File?, userAgent: String): Long {
    val (source, duration) = resolveSource(track, userAgent)
    downloadFile(source, audio, "audio/mp4", 100_000_000, userAgent)
    if (cover != null) downloadVkCover(row, cover, userAgent)
    return duration
}

/** A track is kept without its cover when the picture cannot be downloaded. */
internal suspend fun downloadVkCover(row: MusicRow, cover: File, userAgent: String) {
    val picture = row.cover?.let { offlineUrl(it, setOf("vkuserphoto.ru", "userapi.com")) } ?: return
    try {
        downloadFile(picture, cover, "image/", 2_000_000, userAgent)
    } catch (_: IOException) {
        cover.delete()
    }
}

private suspend fun readManifest(uri: URI, expectedSeconds: Long, userAgent: String): Pair<URI, Long> {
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

internal fun parseVkManifest(bytes: ByteArray, uri: URI, expectedSeconds: Long): Pair<URI, Long> {
    val xml = Xml.newPullParser()
    xml.setInput(bytes.inputStream(), null)
    var duration = 0L
    var periods = 0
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
                "Representation" -> if (attribute("mimeType") == "audio/mp4" && attribute("codecs") == "mp4a.40.2") {
                    representation = AudioRepresentation(attribute("bandwidth")?.toLongOrNull() ?: Long.MAX_VALUE)
                }
                "BaseURL" -> representation?.let { it.base = xml.nextText().trim() }
                "SegmentBase" -> representation?.segmentBase = true
            }
            XmlPullParser.END_TAG -> if (xml.name == "Representation") {
                val current = representation
                if (current?.segmentBase == true && !current.base.isNullOrBlank() &&
                    (selected == null || current.bandwidth < selected.bandwidth)
                ) selected = current
                representation = null
            }
        }
        xml.nextToken()
    }
    if (periods != 1 || duration <= 0 || expectedSeconds <= 0 || abs(duration - expectedSeconds * 1_000) > 2_000) {
        throw IOException("VK audio duration does not match the track")
    }
    val source = selected?.base?.let { offlineUrl(uri.resolve(it).toString(), audioHosts) }
        ?: throw IOException("VK audio file is unavailable")
    if (source.rawQuery.orEmpty().split('&').any { it.substringBefore('=') == "bytes" }) {
        throw IOException("VK returned a partial audio file")
    }
    return source to duration
}

private data class AudioRepresentation(val bandwidth: Long, var base: String? = null, var segmentBase: Boolean = false)

private val audioHosts = setOf("vkuser.net", "okcdn.ru")

private fun offlineUrl(text: String, hosts: Set<String>): URI? {
    val uri = runCatching { URI(text) }.getOrNull() ?: return null
    val host = uri.host?.lowercase() ?: return null
    return uri.takeIf {
        it.scheme == "https" && it.userInfo == null && it.fragment == null && it.port in listOf(-1, 443) &&
            hosts.any { domain -> host == domain || host.endsWith(".$domain") }
    }
}

private suspend fun downloadFile(uri: URI, target: File, contentType: String, limit: Long, userAgent: String) = withContext(Dispatchers.IO) {
    val connection = uri.toURL().openConnection() as HttpURLConnection
    try {
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 8_000
        connection.readTimeout = 8_000
        connection.setRequestProperty("Accept-Encoding", "identity")
        connection.setRequestProperty("User-Agent", userAgent)
        val type = connection.contentType?.substringBefore(';').orEmpty()
        val matches = if (contentType.endsWith('/')) type.startsWith(contentType) else type == contentType
        val length = connection.contentLengthLong
        if (connection.responseCode != 200 || !matches || length !in 1..limit ||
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
    } finally {
        connection.disconnect()
    }
}

internal class VkStream(val uri: URI, val duration: Long, val userAgent: String)

internal suspend fun resolveSource(track: JSONObject, userAgent: String): Pair<URI, Long> {
    val streams = track.getJSONArray("audio_streams")
    val manifest = (0 until streams.length()).firstNotNullOfOrNull { index ->
        streams.optJSONObject(index)?.takeIf { it.optString("type") == "dash" }
            ?.optString("url")?.let { offlineUrl(it, audioHosts) }
    } ?: throw IOException("VK audio source is unavailable")
    return withContext(Dispatchers.IO) {
        readManifest(manifest, track.getLong("duration"), userAgent)
    }
}
