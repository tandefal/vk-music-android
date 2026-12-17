package local.vkprototype.data

import android.content.Context
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

internal data class AvailableRelease(val name: String, val code: Int, val sha256: String)

internal fun parseReleaseManifest(body: String): AvailableRelease {
    val json = JSONObject(body)
    val version = json.getString("version")
    val code = json.getInt("versionCode")
    val sha = json.getString("sha256")
    if (!version.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+")) || code <= 0 ||
        !sha.matches(Regex("[0-9a-f]{64}"))
    ) throw JSONException("Invalid release manifest")
    return AvailableRelease(version, code, sha)
}

internal suspend fun readLatestRelease(repository: String): AvailableRelease = withContext(Dispatchers.IO) {
    val url = URI("https://github.com/$repository/releases/latest/download/update.json").toURL()
    val connection = url.openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 5_000
        connection.readTimeout = 5_000
        if (connection.responseCode != 200) throw IOException("Release manifest is unavailable")
        val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
            val output = StringBuilder()
            val buffer = CharArray(512)
            while (true) {
                val count = reader.read(buffer)
                if (count < 0) break
                if (output.length + count > 4_096) throw IOException("Release manifest is too large")
                output.append(buffer, 0, count)
            }
            output.toString()
        }
        parseReleaseManifest(body)
    } finally {
        connection.disconnect()
    }
}

internal suspend fun downloadReleaseApk(
    context: Context,
    repository: String,
    release: AvailableRelease,
    onProgress: (Int) -> Unit,
): File = withContext(Dispatchers.IO) {
    val directory = File(context.cacheDir, "updates")
    directory.mkdirs()
    val apk = File(directory, "vk-music.apk")
    fun File.isRelease() = context.packageManager.getPackageArchiveInfo(path, 0)?.let {
        it.packageName == context.packageName && PackageInfoCompat.getLongVersionCode(it) == release.code.toLong()
    } == true
    // An update put off on an earlier visit is already here, checked when it was downloaded.
    if (apk.isRelease()) return@withContext apk
    val partial = File.createTempFile("update-", ".apk", directory)
    try {
        val url = URI("https://github.com/$repository/releases/download/v${release.name}/vk-music.apk").toURL()
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            if (connection.responseCode != HttpURLConnection.HTTP_OK) throw IOException("Update APK is unavailable")
            connection.inputStream.use { input ->
                partial.outputStream().use { output ->
                    copyVerifiedApk(input, output, release.sha256, connection.contentLengthLong, onProgress)
                }
            }
        } finally {
            connection.disconnect()
        }

        if (!partial.isRelease()) throw IOException("Update APK does not match the release")

        ensureActive()
        Files.move(partial.toPath(), apk.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        apk
    } finally {
        partial.delete()
    }
}

internal suspend fun copyVerifiedApk(
    input: InputStream,
    output: OutputStream,
    sha256: String,
    size: Long,
    onProgress: (Int) -> Unit,
) {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var downloaded = 0L
    var lastProgress = -1
    while (true) {
        coroutineContext.ensureActive()
        val count = input.read(buffer)
        if (count < 0) break
        output.write(buffer, 0, count)
        digest.update(buffer, 0, count)
        downloaded += count
        if (size > 0) {
            val progress = (downloaded.toDouble() / size * 100).toInt().coerceAtMost(100)
            if (progress != lastProgress) {
                lastProgress = progress
                onProgress(progress)
            }
        }
    }
    val actualSha256 = digest.digest().joinToString("") { "%02x".format(it) }
    if (actualSha256 != sha256) throw IOException("Update APK checksum mismatch")
}
