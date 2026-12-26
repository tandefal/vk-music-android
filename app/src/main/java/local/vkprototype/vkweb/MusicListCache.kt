package local.vkprototype.vkweb

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf

internal data class MusicListKey(val source: MusicSource, val query: String = "") {
    companion object {
        fun of(source: MusicSource, query: String = "") = MusicListKey(source, when (source) {
            MusicSource.SEARCH -> query.trim().take(160)
            MusicSource.COLLECTION, MusicSource.CHART -> ""
            // The mix settings go with every batch of the mix; a playlist and the pages over the tabs are their ids.
            else -> query
        })
    }
}

internal val MusicSnapshot.listKey: MusicListKey?
    get() = source?.let { MusicListKey.of(it, query) }

internal fun MusicRow.sameRecording(other: MusicRow): Boolean =
    key == other.key || trackId != null && trackId == other.trackId

internal class MusicListCache {
    private data class Entry(val snapshot: MusicSnapshot, val expiresAt: Long)
    private data class Change(val row: MusicRow, val added: Boolean, val until: Long)

    private val entries = mutableStateMapOf<MusicListKey, Entry>()
    private val retryAt = mutableMapOf<MusicListKey, Long>()
    private val failures = mutableStateMapOf<MusicListKey, ListFailure>()
    // VK can return the old collection right after an add or remove, so the app's own changes stay on top for a minute.
    private val changes = mutableStateListOf<Change>()
    // The last change the app made to a track also answers later, when My Music is not at hand: the car never loads it.
    private val made = mutableStateListOf<Change>()

    fun recentChange(row: MusicRow, now: Long): Boolean? =
        changes.firstOrNull { it.until > now && it.row.sameRecording(row) }?.added

    fun membership(row: MusicRow, now: Long): Boolean? {
        recentChange(row, now)?.let { return it }
        val collection = entries[MusicListKey.of(MusicSource.COLLECTION)]?.takeIf { it.expiresAt > now }?.snapshot
        if (collection != null && collection.rows.any { it.sameRecording(row) }) return true
        // Absence from a partial collection says nothing about the remaining pages.
        if (collection != null && collection.nextPage == null) return false
        return made.lastOrNull { it.row.sameRecording(row) }?.added
    }

    fun snapshot(key: MusicListKey): MusicSnapshot? = entries[key]?.snapshot

    /** Why the last request for [key] failed, until a later one succeeds. */
    fun failure(key: MusicListKey): ListFailure? = failures[key]

    /** «Повторить» asks VK at once, past the pause after an error and the minute a loaded list is kept. */
    fun retryNow(key: MusicListKey) {
        retryAt.remove(key)
        entries[key]?.let { entries[key] = it.copy(expiresAt = 0) }
    }

    /** The row holding the same recording in the loaded part of My Music; VK can keep a saved copy under its own id. */
    fun collectionRow(row: MusicRow): MusicRow? =
        snapshot(MusicListKey.of(MusicSource.COLLECTION))?.rows?.firstOrNull { it.sameRecording(row) }

    fun canRequest(key: MusicListKey, now: Long): Boolean =
        now >= (entries[key]?.expiresAt ?: 0) && canRetry(key, now)

    private fun canRetry(key: MusicListKey, now: Long): Boolean = now >= (retryAt[key] ?: 0)

    fun clearSearchResults() {
        entries.keys.filter { it.source == MusicSource.SEARCH }.forEach(entries::remove)
        failures.keys.filter { it.source == MusicSource.SEARCH }.forEach(failures::remove)
    }

    fun put(
        key: MusicListKey, snapshot: MusicSnapshot, now: Long, refreshed: Boolean, keep: List<MusicListKey?> = emptyList(),
    ) {
        val existing = entries[key]
        val expiry = when {
            key.source == MusicSource.SEARCH -> 0L
            refreshed || existing == null -> now + 60_000
            else -> existing.expiresAt
        }
        val rows = if (key.source == MusicSource.COLLECTION) withChanges(snapshot.rows, now) else snapshot.rows
        val entry = Entry(snapshot.copy(rows = rows, player = null), expiry)
        failures.remove(key)
        if (existing == entry) return
        if (refreshed) {
            entries.entries.filter { it.key != key && it.key !in keep && it.value.expiresAt <= now }
                .map { it.key }.forEach(entries::remove)
            retryAt.remove(key)
        }
        entries[key] = entry
    }

    fun failed(key: MusicListKey, now: Long, failure: ListFailure) {
        failures[key] = failure
        if (key.source == MusicSource.SEARCH) return
        retryAt.entries.removeAll { it.value <= now }
        retryAt[key] = now + 5_000
    }

    fun changed(key: MusicListKey, row: MusicRow, now: Long, added: Boolean = key.source != MusicSource.COLLECTION) {
        changes.removeAll { it.until <= now || it.row.sameRecording(row) }
        changes += Change(row.copy(saved = added), added, now + 60_000)
        made.removeAll { it.row.sameRecording(row) }
        made += Change(row, added, Long.MAX_VALUE)
        val collection = MusicListKey.of(MusicSource.COLLECTION)
        retryAt.remove(collection)
        entries[collection]?.let { entries[collection] = it.copy(expiresAt = 0) }
        for ((entryKey, entry) in entries.toMap()) {
            val rows = if (entryKey.source == MusicSource.COLLECTION) withChanges(entry.snapshot.rows, now) else {
                val matchKeyOnly = !row.key.startsWith("result-")
                entry.snapshot.rows.map {
                    if (it.sameRecording(row) && (matchKeyOnly || entryKey == key && it.title == row.title && it.artist == row.artist)) {
                        it.copy(saved = added)
                    } else it
                }
            }
            if (rows != entry.snapshot.rows) entries[entryKey] = entry.copy(snapshot = entry.snapshot.copy(rows = rows))
        }
    }

    /** Removed tracks stay hidden and added ones stay on top until VK has had a minute to catch up. */
    private fun withChanges(rows: List<MusicRow>, now: Long): List<MusicRow> {
        changes.removeAll { it.until <= now }
        val kept = rows.filterNot { row -> changes.any { !it.added && it.row.sameRecording(row) } }
        val added = changes.filter { change -> change.added && kept.none { change.row.sameRecording(it) } }
        return added.asReversed().map { it.row } + kept
    }

    fun clear() {
        entries.clear()
        retryAt.clear()
        failures.clear()
        changes.clear()
        made.clear()
    }
}
