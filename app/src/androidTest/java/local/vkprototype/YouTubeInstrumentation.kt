package local.vkprototype

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.runBlocking
import local.vkprototype.playback.audioSource
import local.vkprototype.playback.copyStream
import local.vkprototype.ytmusic.YouTubeTransport
import local.vkprototype.ytmusic.YouTubeConnectionProgress
import local.vkprototype.ytmusic.YouTubeMusicClient
import java.io.File

/** Physical-device smoke test. Uses only Blender's openly licensed Big Buck Bunny. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class YouTubeInstrumentation : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }
    override fun onStart() {
        val result = Bundle()
        val tag = "YouTubeSmoke"
        var player: ExoPlayer? = null
        var file: File? = null
        try {
            val context = targetContext
            context.startActivity(android.content.Intent(context, local.vkprototype.ui.MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
            val until = SystemClock.elapsedRealtime() + 10_000
            while (cm.activeNetwork == null && SystemClock.elapsedRealtime() < until) SystemClock.sleep(250)
            Log.i(tag, "FOREGROUND_NETWORK=" + (cm.activeNetwork != null))
            val configCount = runCatching { runBlocking { local.vkprototype.ytmusic.ByeDpiConfigs.refresh(context) } }.getOrDefault(0)
            result.putInt("updated_strategies",configCount)
            Log.i(tag,"CONFIG_UPDATE count=$configCount")
            val client = YouTubeMusicClient { uri -> YouTubeTransport.connection(context, uri) }
            val page = client.search("Big Buck Bunny Blender Foundation", null)
            Log.i(tag, "SEARCH rows=${page.rows.size}")
            check(page.rows.isNotEmpty())
            result.putInt("search_rows", page.rows.size)
            val id = "aqz-KE-bpKQ"
            val progress = YouTubeConnectionProgress()
            val observed = java.util.concurrent.atomic.AtomicBoolean(false)
            val polling = java.util.concurrent.atomic.AtomicBoolean(true)
            val watcher = Thread {
                while (polling.get()) {
                    if (progress.attempt.value?.contains("Попытка") == true) observed.set(true)
                    SystemClock.sleep(10)
                }
            }.apply { start() }
            val stream = try {
                YouTubeTransport.withProgress(progress) { client.stream(id) }
                    .copy(cacheKey = "yt:$id:adaptive-smoke-${SystemClock.elapsedRealtime()}")
            } finally {
                polling.set(false)
                watcher.join()
            }
            check(observed.get() && progress.attempt.value == null) { "Connection progress was not published or cleared" }
            result.putBoolean("connection_progress", true)
            Log.i(tag, "STREAM_RESOLVED duration=${stream.duration}")
            runOnMainSync {
                player = ExoPlayer.Builder(context).setMediaSourceFactory(DefaultMediaSourceFactory(audioSource(context, stream))).build()
                player!!.volume = 0f
                player!!.setMediaItem(MediaItem.Builder().setUri(stream.uri.toString()).setCustomCacheKey(stream.cacheKey).build())
                player!!.prepare()
                player!!.play()
            }
            var position = 0L
            val deadline = SystemClock.elapsedRealtime() + 35_000
            while (SystemClock.elapsedRealtime() < deadline && position < 1500) {
                SystemClock.sleep(500)
                runOnMainSync {
                    position = player!!.currentPosition
                    player!!.playerError?.let { throw IllegalStateException("Media3 error ${it.errorCodeName}") }
                }
            }
            check(position >= 1500) { "Playback did not advance" }
            result.putLong("playback_position_ms", position)
            Log.i(tag, "PLAYING position_ms=$position")
            runOnMainSync { player!!.release(); player = null }
            file = File.createTempFile("youtube-open-audio-", ".m4a", context.cacheDir)
            val bytes = runBlocking { copyStream(context, "yt:$id", stream, file!!, 32L shl 20) }
            check(bytes > 1_000_000 && file!!.length() == bytes)
            result.putLong("download_bytes", bytes)
            result.putString("engine", "ByeDPI")
            Log.i(tag, "DOWNLOAD bytes=$bytes")
            result.putString("result", "PASS")
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            val detail = (e.message ?: "").takeIf { !it.contains("https://") }.orEmpty().take(180)
            Log.e(tag, "FAILED ${e.javaClass.simpleName}: $detail")
            result.putString("result", "FAIL ${e.javaClass.simpleName}: $detail")
            finish(Activity.RESULT_CANCELED, result)
        } finally {
            player?.let { runOnMainSync { it.release() } }
            file?.delete()
        }
    }
}
