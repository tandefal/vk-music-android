package local.vkprototype.playback

import local.vkprototype.vkweb.MusicArtist
import local.vkprototype.vkweb.MusicRow
import local.vkprototype.vkweb.MusicSource
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The track played last and the queue around it, kept on disk: the car shows it after any break, and Play goes on from the
 * same place. [source] is null for «Загрузки», whose queue is the downloads themselves; [next] is the place in the list
 * where the queue goes on after [rows], or null at its end. [listTitle] names the artist, the album or the person of the list.
 */
internal data class LastTrack(
    val source: MusicSource?,
    val query: String,
    val rows: List<MusicRow>,
    val at: Int,
    val next: Int?,
    val shuffle: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val listTitle: String? = null,
) {
    val row: MusicRow get() = rows[at]

    /** Of a long queue only the tracks around the playing one are kept; the list gives the others again. */
    fun trimmed(): LastTrack {
        val from = (at - KEPT_BEFORE).coerceAtLeast(0)
        val to = (at + KEPT_AFTER).coerceAtMost(rows.size)
        if (from == 0 && to == rows.size) return this
        return copy(rows = rows.subList(from, to).toList(), at = at - from, next = when {
            // Shuffle also plays what came before the kept tracks, so the list is read from its start; known rows are skipped.
            shuffle -> 0
            to < rows.size -> rows[to - 1].index + 1
            else -> next
        })
    }

    fun write(file: File) {
        val json = JSONObject().put("source", source?.name).put("query", query).put("rows", JSONArray(rows.map { it.toJson() }))
            .put("at", at).put("next", next).put("shuffle", shuffle).put("position", positionMs).put("duration", durationMs)
            .put("listTitle", listTitle)
        try {
            val updated = File(file.path + ".tmp")
            updated.writeText(json.toString())
            // renameTo replaces no file on Windows, where the unit tests run too, and hides a failure behind its result.
            Files.move(updated.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: IOException) {
            // The car then shows the track kept before.
        }
    }

    companion object {
        /** Null when nothing has played yet or the file is damaged: the car then shows no track, as after the installation. */
        fun read(file: File): LastTrack? = runCatching {
            val json = JSONObject(file.readText())
            val rows = json.getJSONArray("rows")
            LastTrack(
                if (json.has("source")) MusicSource.valueOf(json.getString("source")) else null, json.getString("query"),
                List(rows.length()) { musicRow(rows.getJSONObject(it)) }, json.getInt("at"),
                if (json.has("next")) json.getInt("next") else null, json.getBoolean("shuffle"),
                json.getLong("position"), json.getLong("duration"), json.optString("listTitle").ifEmpty { null },
            ).takeIf { it.at in it.rows.indices }
        }.getOrNull()
    }
}

private const val KEPT_BEFORE = 100
private const val KEPT_AFTER = 200

private fun MusicRow.toJson() = JSONObject().put("key", key).put("index", index).put("title", title).put("artist", artist)
    .put("duration", duration).put("saved", saved).put("cover", cover).put("accessKey", accessKey).put("trackId", trackId)
    .put("durationMs", durationMs).put("artists", JSONArray(artists.map { JSONObject().put("id", it.id).put("name", it.name) }))

/** A file of a version up to 0.8.0 names no artists. */
private fun musicRow(json: JSONObject) = MusicRow(json.getString("key"), json.getInt("index"), json.getString("title"),
    json.getString("artist"), json.getString("duration"), json.opt("saved") as? Boolean,
    json.optString("cover").ifEmpty { null }, json.optString("accessKey").ifEmpty { null },
    json.optLong("trackId").takeIf { it > 0 }, json.optLong("durationMs").takeIf { it > 0 },
    json.optJSONArray("artists")?.let { artists ->
        List(artists.length()) { artists.getJSONObject(it).run { MusicArtist(getString("id"), getString("name")) } }
    }.orEmpty())
