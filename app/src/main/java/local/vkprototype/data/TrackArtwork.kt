package local.vkprototype.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import local.vkprototype.ymusic.YANDEX_COVER_HOSTS
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

// Track lists show dozens of covers at once; keep decoded bitmaps instead of downloading them on every scroll.
private val artworkCache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
    override fun sizeOf(key: String, value: Bitmap) = value.byteCount
}

private fun artworkKey(url: String?, local: File?, maxSize: Int) = "${local?.path ?: url}|$maxSize"

internal fun cachedTrackArtwork(url: String?, local: File?, maxSize: Int): Bitmap? =
    if (url == null && local == null) null else artworkCache.get(artworkKey(url, local, maxSize))

internal suspend fun loadTrackArtwork(url: String?, local: File?, maxSize: Int = 512): Bitmap? {
    if (url == null && local == null) return null
    val key = artworkKey(url, local, maxSize)
    artworkCache.get(key)?.let { return it }
    return withContext(Dispatchers.IO) { decodeArtwork(url, local, maxSize) }?.also { artworkCache.put(key, it) }
}

private fun decodeArtwork(url: String?, local: File?, maxSize: Int): Bitmap? {
    if (local != null) {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(local.path, options)
        if (options.outWidth !in 1..4096 || options.outHeight !in 1..4096) return null
        options.inJustDecodeBounds = false
        options.inSampleSize = (maxOf(options.outWidth, options.outHeight) / maxSize).coerceAtLeast(1)
        return BitmapFactory.decodeFile(local.path, options)
    }
    if (url == null) return null
    return try {
        val uri = URI(url)
        val host = uri.host.orEmpty()
        if (uri.scheme != "https" || uri.userInfo != null || uri.port !in setOf(-1, 443) ||
            !host.endsWith(".vkuserphoto.ru") && !host.endsWith(".userapi.com") && host !in YANDEX_COVER_HOSTS
        ) return null
        val connection = uri.toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 3_000
            connection.readTimeout = 3_000
            if (connection.responseCode != 200 || connection.contentType?.startsWith("image/") != true) return null
            val bytes = connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    if (output.size() + n > 1_000_000) return null
                    output.write(chunk, 0, n)
                }
                output.toByteArray()
            }
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            if (options.outWidth !in 1..4096 || options.outHeight !in 1..4096) return null
            options.inJustDecodeBounds = false
            options.inSampleSize = (maxOf(options.outWidth, options.outHeight) / maxSize).coerceAtLeast(1)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        } finally {
            connection.disconnect()
        }
    } catch (_: IOException) {
        null
    } catch (_: java.net.URISyntaxException) {
        null
    }
}
