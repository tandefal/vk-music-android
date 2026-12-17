package local.vkprototype.data

import android.content.Context
import android.media.MediaMetadataRetriever
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import local.vkprototype.vkweb.MusicRow
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

internal data class OfflineTrack(val key: String, val title: String, val artist: String, val audio: File, val trackId: Long? = null) {
    fun matches(row: MusicRow) = key == row.key || trackId != null && trackId == row.trackId

    val cover: File? get() = File(audio.parentFile, "cover").takeIf(File::isFile)
}

/** «Загрузки» keep each track in a subfolder of its own, with the audio, its details and the cover. */
internal fun downloadsFolder(context: Context) = File(context.noBackupFilesDir, "music")

internal class OfflineLibrary(private val folder: File) {
    constructor(context: Context) : this(downloadsFolder(context))

    suspend fun readAtStartup(): List<OfflineTrack> = withContext(Dispatchers.IO) {
        val files = folder.listFiles().orEmpty()
        // A killed process may leave an uncommitted save or a partially removed track.
        val pending = Regex("""\.[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}""")
        files.filter { it.isDirectory && pending.matches(it.name) && !java.nio.file.Files.isSymbolicLink(it.toPath()) }
            .forEach { it.deleteRecursively() }
        files.filter { it.isDirectory && !it.name.startsWith('.') }
            .sortedByDescending(File::lastModified).mapNotNull { entry ->
                runCatching {
                    val audio = File(entry, "track.m4a")
                    val metadata = JSONObject(File(entry, "track.json").readText())
                    if (audio.length() > 0) OfflineTrack(metadata.getString("key"), metadata.getString("title"),
                        metadata.getString("artist"), audio,
                        metadata.optLong("trackId").takeIf { it > 0 }) else null
                }.getOrNull()
            }
    }

    suspend fun save(row: MusicRow, download: suspend (audio: File, cover: File) -> Long): OfflineTrack {
        val name = UUID.randomUUID().toString()
        val pending = File(folder, ".$name")
        val completed = File(folder, name)
        try {
            withContext(Dispatchers.IO) {
                if (!pending.mkdirs()) throw IOException("Could not create track directory")
            }
            val audio = File(pending, "track.m4a")
            val cover = File(pending, "cover")
            val expectedDuration = download(audio, cover)
            return withContext(Dispatchers.IO) {
                val metadata = MediaMetadataRetriever()
                try {
                    metadata.setDataSource(audio.path)
                    val duration = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                    if (metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != "yes" || duration == null ||
                        duration <= 0 || kotlin.math.abs(duration - expectedDuration) > 2_000
                    ) throw IOException("Downloaded audio is invalid")
                    if (!cover.isFile) metadata.embeddedPicture?.takeIf { it.size <= 2_000_000 }?.let(cover::writeBytes)
                } finally {
                    metadata.release()
                }
                File(pending, "track.json").writeText(JSONObject().put("key", row.key).put("trackId", row.trackId)
                    .put("title", row.title).put("artist", row.artist).toString())
                if (!pending.renameTo(completed)) throw IOException("Could not commit track")
                OfflineTrack(row.key, row.title, row.artist, File(completed, "track.m4a"), row.trackId)
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { pending.deleteRecursively() }
        }
    }

    /** Adds VK's track id to a download saved without it; the audio stays as it is. */
    suspend fun setTrackId(track: OfflineTrack, trackId: Long): OfflineTrack = withContext(Dispatchers.IO) {
        val entry = track.audio.parentFile ?: throw IOException("Missing track directory")
        val metadata = File(entry, "track.json")
        val updated = File(entry, "track.json.tmp")
        val modified = entry.lastModified()
        updated.writeText(JSONObject(metadata.readText()).put("trackId", trackId).toString())
        if (!updated.renameTo(metadata)) throw IOException("Could not update track")
        // Downloads are listed by folder time, so the track keeps its place.
        entry.setLastModified(modified)
        track.copy(trackId = trackId)
    }

    suspend fun remove(track: OfflineTrack) = withContext(Dispatchers.IO) {
        val entry = track.audio.parentFile ?: throw IOException("Missing track directory")
        val deleted = File(folder, ".${entry.name}")
        if (!entry.renameTo(deleted)) throw IOException("Could not remove track")
        deleted.deleteRecursively()
    }
}
