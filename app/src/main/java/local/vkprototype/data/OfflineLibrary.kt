package local.vkprototype.data

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import local.vkprototype.modules.Lyrics
import local.vkprototype.modules.storedLyrics
import local.vkprototype.vkweb.MusicRow
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * A track of «Загрузки». Its audio is the file [audio] or, when the user has picked a folder of their own, the document
 * [external] of [externalSize] bytes there; the details and the cover are next to [audio] either way. [original] is false for
 * the audio of the service, also when the base of originals has the track.
 */
internal data class OfflineTrack(
    val key: String, val title: String, val artist: String, val audio: File, val trackId: Long? = null,
    val external: String? = null, val externalSize: Long = 0, val original: Boolean = false,
) {
    fun matches(row: MusicRow) = key == row.key || trackId != null && trackId == row.trackId

    val row: MusicRow get() = MusicRow(key, 0, title, artist, "", trackId = trackId)

    val cover: File? get() = File(audio.parentFile, "cover").takeIf(File::isFile)

    val uri: Uri get() = external?.toUri() ?: Uri.fromFile(audio)

    /** The length of the audio, which is not among the details: it is read from the file. */
    fun durationMs(context: Context): Long? {
        val metadata = MediaMetadataRetriever()
        return try {
            metadata.setDataSource(context, uri)
            metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        } catch (_: RuntimeException) {
            // Deleted in the user's folder or unreadable.
            null
        } finally {
            metadata.release()
        }
    }
}

/** «Загрузки» keep each track in a subfolder of its own, with the audio, its details and the cover. */
internal fun downloadsFolder(context: Context) = File(context.noBackupFilesDir, "music")

internal class OfflineLibrary(private val folder: File, private val shared: SharedFolder? = null) {
    constructor(context: Context) : this(downloadsFolder(context), SharedFolder(context.contentResolver))

    suspend fun readAtStartup(): List<OfflineTrack> = withContext(Dispatchers.IO) {
        val files = folder.listFiles().orEmpty()
        val tracks = files.filter { it.isDirectory && !it.name.startsWith('.') }
            .sortedByDescending(File::lastModified).mapNotNull { entry ->
                runCatching {
                    val metadata = JSONObject(File(entry, "track.json").readText())
                    OfflineTrack(metadata.getString("key"), metadata.getString("title"),
                        metadata.getString("artist"), File(entry, "track.m4a"),
                        metadata.optLong("trackId").takeIf { it > 0 }, metadata.optString("external").takeIf(String::isNotEmpty),
                        original = metadata.optBoolean("original"))
                }.getOrNull()
            }
        val documents = tracks.mapNotNull { it.external }
        // A killed process may leave an uncommitted save or a partially removed track.
        val pending = Regex("""\.[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}""")
        files.filter { it.isDirectory && pending.matches(it.name) && !Files.isSymbolicLink(it.toPath()) }
            .forEach { discard(it, documents) }
        val sizes = shared?.sizes(documents).orEmpty()
        // A track deleted in the user's folder is not listed; it comes back with its file, as from a memory card put in again.
        tracks.map { it.copy(externalSize = sizes[it.external] ?: 0) }
            .filter { if (it.external == null) it.audio.length() > 0 else it.externalSize > 0 }
            // The same track can be saved again while its first file is out of reach, and a deleted file leaves its name to
            // the next one with it. The newer one counts.
            .distinctBy { it.key }.distinctBy { it.external ?: it.key }
    }

    /**
     * Deletes an entry that is not complete. The note of a half-written document that cannot go now stays for the next start.
     * A document among [kept] stays: a deleted file leaves its address to the next one with its name.
     */
    private fun discard(entry: File, kept: List<String> = emptyList()) {
        val document = runCatching { JSONObject(File(entry, "track.json").readText()).optString("external").takeIf(String::isNotEmpty) }
            .getOrNull()
        if (document == null || document in kept || runCatching { shared?.delete(document) != false }.getOrDefault(false))
            entry.deleteRecursively()
        else entry.listFiles()?.filter { it.name != "track.json" }?.forEach(File::delete)
    }

    /** Whether the audio is still there: a file in the user's folder can be deleted behind the app's back. */
    suspend fun has(track: OfflineTrack): Boolean = withContext(Dispatchers.IO) {
        if (track.external == null) track.audio.length() > 0 else shared?.has(track.external) == true
    }

    /**
     * [target] is the folder the user has picked for the audio, or null for the app's own one. [download] returns the length
     * the audio must have, or 0 when nobody knows it.
     */
    suspend fun save(row: MusicRow, target: String?, original: Boolean, download: suspend (audio: File, cover: File) -> Long): OfflineTrack {
        val name = UUID.randomUUID().toString()
        val pending = File(folder, ".$name")
        val completed = File(folder, name)
        try {
            withContext(Dispatchers.IO) {
                if (target != null) requireNotNull(shared).check(target)
                if (!pending.mkdirs()) throw IOException("Could not create track directory")
            }
            val audio = File(pending, "track.m4a")
            val cover = File(pending, "cover")
            val expectedDuration = download(audio, cover)
            return withContext(Dispatchers.IO) {
                val extension = check(audio, expectedDuration, cover)
                val size = audio.length()
                val external = target?.let { shared?.create(it, trackFileName(row.artist, row.title), extension) }
                try {
                    // The document is noted before it is filled, so the next start deletes it if this save is killed.
                    File(pending, "track.json").writeText(JSONObject().put("key", row.key).put("trackId", row.trackId)
                        .put("title", row.title).put("artist", row.artist).put("external", external).put("original", original).toString())
                    if (external != null) {
                        requireNotNull(shared).write(external, audio)
                        audio.delete()
                    }
                    if (!pending.renameTo(completed)) throw IOException("Could not commit track")
                } catch (error: Exception) {
                    external?.let { runCatching { shared?.delete(it) } }
                    throw error
                }
                OfflineTrack(row.key, row.title, row.artist, File(completed, "track.m4a"), row.trackId, external,
                    if (external != null) size else 0, original)
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { discard(pending) }
        }
    }

    /** Refuses a file that is not the audio expected; returns its extension and keeps its own picture when there is no [cover]. */
    private fun check(audio: File, expectedDuration: Long, cover: File): String {
        val metadata = MediaMetadataRetriever()
        try {
            metadata.setDataSource(audio.path)
            val duration = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            if (metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != "yes" || duration == null ||
                duration <= 0 || expectedDuration > 0 && kotlin.math.abs(duration - expectedDuration) > 2_000
            ) throw IOException("Downloaded audio is invalid")
            if (!cover.isFile) metadata.embeddedPicture?.takeIf { it.size <= 2_000_000 }?.let(cover::writeBytes)
            return audioExtension(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE))
        } finally {
            metadata.release()
        }
    }

    /**
     * Puts the original, which [download] fetches, in the place of the censored audio of [track], and hands the track over to
     * [done]; the cover, the words and the place in the list stay. The entry is whole at any moment: first with the old audio,
     * then with the new one in the app's own folder, and at last in the user's folder, if the old one was there.
     */
    suspend fun replace(track: OfflineTrack, download: suspend (audio: File) -> Unit, done: (OfflineTrack) -> Unit) {
        val entry = track.audio.parentFile ?: throw IOException("Missing track directory")
        val fresh = File(entry, "original.tmp")
        val modified = entry.lastModified()
        try {
            download(fresh)
            // Finished once begun, or the list would go on with what is no longer on the disk.
            withContext(NonCancellable) { done(withContext(Dispatchers.IO) {
                val extension = check(fresh, 0, File(entry, "cover"))
                Files.move(fresh.toPath(), track.audio.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                edit(entry) { put("original", true).remove("external") }
                var replaced = track.copy(external = null, externalSize = 0, original = true)
                if (track.external != null) try {
                    val folder = requireNotNull(shared)
                    // The old file goes first, so the new one gets its name.
                    folder.delete(track.external)
                    val document = folder.create(track.external, trackFileName(track.artist, track.title), extension)
                    folder.write(document, track.audio)
                    edit(entry) { put("external", document) }
                    replaced = replaced.copy(external = document, externalSize = track.audio.length())
                    track.audio.delete()
                } catch (_: SaveFolderUnavailable) {
                    // Without the folder the track stays in the app's own one.
                }
                replaced
            }) }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                fresh.delete()
                // Downloads are listed by folder time, so the track keeps its place.
                entry.setLastModified(modified)
            }
        }
    }

    /** Changes the details of the track in [entry] at once; one change at a time, as a track id can come during a replacement. */
    @Synchronized private fun edit(entry: File, change: JSONObject.() -> Unit) {
        val details = File(entry, "track.json")
        val updated = File(entry, "track.json.tmp")
        updated.writeText(JSONObject(details.readText()).apply(change).toString())
        // renameTo replaces no file on Windows, where the unit tests run too.
        Files.move(updated.toPath(), details.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    /** The words kept with the track. */
    suspend fun lyrics(track: OfflineTrack): Lyrics? = withContext(Dispatchers.IO) {
        lyricsFile(track).takeIf(File::isFile)?.let { storedLyrics(it.readText()) }
    }

    suspend fun setLyrics(track: OfflineTrack, lyrics: Lyrics) = withContext(Dispatchers.IO) {
        val modified = track.audio.parentFile?.lastModified()
        lyricsFile(track).writeText(lyrics.toText())
        // Downloads are listed by folder time, so the track keeps its place.
        if (modified != null) track.audio.parentFile?.setLastModified(modified)
    }

    private fun lyricsFile(track: OfflineTrack) = File(track.audio.parentFile, "lyrics.txt")

    /** Adds VK's track id to a download saved without it; the audio stays as it is. */
    suspend fun setTrackId(track: OfflineTrack, trackId: Long): OfflineTrack = withContext(Dispatchers.IO) {
        val entry = track.audio.parentFile ?: throw IOException("Missing track directory")
        val modified = entry.lastModified()
        edit(entry) { put("trackId", trackId) }
        // Downloads are listed by folder time, so the track keeps its place.
        entry.setLastModified(modified)
        track.copy(trackId = trackId)
    }

    suspend fun remove(track: OfflineTrack) = withContext(Dispatchers.IO) {
        val entry = track.audio.parentFile ?: throw IOException("Missing track directory")
        track.external?.let { shared?.delete(it) }
        val deleted = File(folder, ".${entry.name}")
        if (!entry.renameTo(deleted)) throw IOException("Could not remove track")
        deleted.deleteRecursively()
    }

    /**
     * Removes what the list has not shown of the removed [keys]: a track saved again while its first file was out of reach has
     * two entries, and the old one would come back at the next start. [kept] is the list without the removed tracks.
     */
    suspend fun removeHidden(keys: Set<String>, kept: List<OfflineTrack>) = withContext(Dispatchers.IO) {
        for (entry in folder.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith('.') }) {
            val key = runCatching { JSONObject(File(entry, "track.json").readText()).getString("key") }.getOrNull()
            val deleted = File(folder, ".${entry.name}")
            if (key in keys && entry.renameTo(deleted)) discard(deleted, kept.mapNotNull { it.external })
        }
    }
}
