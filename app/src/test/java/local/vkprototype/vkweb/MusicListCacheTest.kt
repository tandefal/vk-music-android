package local.vkprototype.vkweb

import org.junit.Assert.*
import org.junit.Test

class MusicListCacheTest {
    private val cache = MusicListCache()
    private val key = MusicListKey.of(MusicSource.CHART)
    private val row = MusicRow("track-1", 0, "Track", "Artist", "3:00")
    private fun snapshot() = MusicSnapshot(MusicSource.CHART, "", listOf(row), null)
    private val failure = ListFailure("Нет связи с VK", "Проверьте подключение к интернету")

    @Test fun retryNowSkipsThePauseAfterAnErrorAndTheMinuteOfALoadedList() {
        cache.failed(key, now = 10_000, failure)
        assertEquals(failure, cache.failure(key))
        cache.retryNow(key)
        assertTrue(cache.canRequest(key, 10_001))

        cache.put(key, snapshot().copy(rows = emptyList()), now = 20_000, refreshed = true)
        assertNull(cache.failure(key))
        assertFalse(cache.canRequest(key, 20_001))
        cache.retryNow(key)
        assertTrue(cache.canRequest(key, 20_001))
        assertEquals(emptyList<MusicRow>(), cache.snapshot(key)?.rows)
    }

    @Test fun refreshedSnapshotExpiresAfterSixtySecondsAndCanBeRefreshed() {
        cache.put(key, snapshot(), now = 1_000, refreshed = true)
        assertFalse(cache.canRequest(key, 60_999))
        assertTrue(cache.canRequest(key, 61_000))
        cache.put(key, snapshot(), now = 61_000, refreshed = true)
        assertFalse(cache.canRequest(key, 120_999))
        assertTrue(cache.canRequest(key, 121_000))
    }

    @Test fun failedRequestCanRetryAfterFiveSeconds() {
        cache.failed(key, now = 10_000, failure)
        assertFalse(cache.canRequest(key, 14_999))
        assertTrue(cache.canRequest(key, 15_000))
    }

    @Test fun unrefreshedUpdateKeepsExistingExpiryAndClearsPlayerFromCache() {
        val player = OnlinePlayer("Playing", "Artist", null, null, "", "", false, true,
            false, null, null, null)
        cache.put(key, snapshot().copy(player = player), now = 1_000, refreshed = true)
        cache.put(key, snapshot(), now = 20_000, refreshed = false)
        assertTrue(cache.canRequest(key, 61_000))
        assertFalse(cache.canRequest(key, 60_999))
        assertNull(cache.snapshot(key)?.player)
    }

    @Test fun searchCanBeRequestedImmediatelyAgainAndClearingSearchKeepsChart() {
        val searchKey = MusicListKey.of(MusicSource.SEARCH, "  jazz  ")
        val searchSnapshot = snapshot().copy(source = MusicSource.SEARCH, query = "jazz")
        cache.put(key, snapshot(), now = 1_000, refreshed = true)
        cache.put(searchKey, searchSnapshot, now = 1_000, refreshed = true)
        cache.failed(searchKey, now = 1_000, failure)

        assertTrue(cache.canRequest(searchKey, 1_001))
        assertEquals(searchSnapshot, cache.snapshot(searchKey))

        cache.clearSearchResults()

        assertNull(cache.snapshot(searchKey))
        assertEquals(snapshot(), cache.snapshot(key))
        assertFalse(cache.canRequest(key, 1_001))
    }

    @Test fun membershipChangesPropagateAcrossRecordingAliasesAndRefreshCollection() {
        val collectionKey = MusicListKey.of(MusicSource.COLLECTION)
        val chartRow = row.copy(trackId = 42L, saved = true)
        val alias = row.copy(key = "result-0", trackId = 42L, saved = true)
        cache.put(key, snapshot().copy(rows = listOf(chartRow)), now = 1_000, refreshed = true)
        cache.put(collectionKey, MusicSnapshot(MusicSource.COLLECTION, "", listOf(chartRow), null),
            now = 1_000, refreshed = true)
        val searchKey = MusicListKey.of(MusicSource.SEARCH, "track")
        cache.put(searchKey, MusicSnapshot(MusicSource.SEARCH, "track", listOf(alias), null),
            now = 1_000, refreshed = true)

        cache.changed(collectionKey, chartRow, now = 1_000)

        assertEquals(false, cache.snapshot(key)?.rows?.single()?.saved)
        assertEquals(false, cache.snapshot(searchKey)?.rows?.single()?.saved)
        assertTrue(cache.canRequest(collectionKey, 1_001))
        assertEquals(false, cache.membership(alias, now = 1_000))

        cache.changed(key, chartRow, now = 1_000)

        assertEquals(true, cache.snapshot(key)?.rows?.single()?.saved)
        assertEquals(true, cache.snapshot(searchKey)?.rows?.single()?.saved)
        assertEquals(true, cache.membership(alias, now = 1_000))

        val otherSearchKey = MusicListKey.of(MusicSource.SEARCH, "other")
        cache.put(otherSearchKey, MusicSnapshot(MusicSource.SEARCH, "other", emptyList(), null),
            now = 62_000, refreshed = true)
        assertNull(cache.snapshot(key))
        assertNull(cache.snapshot(searchKey))
        cache.changed(collectionKey, chartRow, now = 62_000)

        assertEquals(false, cache.membership(alias, now = 62_000))
    }

    @Test fun membershipKeepsOwnChangesAndUsesCompleteCollectionOnlyForAbsence() {
        val collectionKey = MusicListKey.of(MusicSource.COLLECTION)
        val absent = row.copy(key = "absent", trackId = 99L)
        cache.put(collectionKey, MusicSnapshot(MusicSource.COLLECTION, "", listOf(row), null),
            now = 1_000, refreshed = true)
        assertEquals(false, cache.membership(absent, now = 1_001))

        cache.changed(key, absent, now = 2_000)
        assertEquals(true, cache.membership(absent, now = 61_999))
        // VK confirmed the change, so it still answers once the collection and the minute of the change are gone.
        assertEquals(true, cache.membership(absent, now = 62_000))
        assertNull(cache.membership(row.copy(key = "never", trackId = 5L), now = 62_000))

        val savedRow = row.copy(trackId = 42L)
        cache.put(collectionKey, MusicSnapshot(MusicSource.COLLECTION, "", listOf(savedRow), null),
            now = 62_000, refreshed = true)
        assertEquals(false, cache.membership(absent, now = 62_001))
        val alias = absent.copy(key = "result-99", trackId = 42L)
        assertEquals(true, cache.membership(alias, now = 62_001))

        cache.changed(collectionKey, savedRow, now = 62_100)
        assertEquals(false, cache.recentChange(alias, now = 62_101))
        assertNull(cache.recentChange(alias, now = 122_100))

        cache.put(collectionKey, MusicSnapshot(MusicSource.COLLECTION, "", listOf(row), null,
            nextPage = VkCursor(50, "block-7", "cursor")),
            now = 63_000, refreshed = true)
        assertEquals(true, cache.membership(absent, now = 63_001))
        assertEquals(false, cache.membership(row, now = 123_000))
        cache.clear()
        assertNull(cache.membership(absent, now = 123_000))
    }

    @Test fun aTrackPutBackIntoMyMusicCountsAsAdded() {
        val collectionKey = MusicListKey.of(MusicSource.COLLECTION)
        cache.changed(collectionKey, row, now = 1_000)
        assertEquals(false, cache.membership(row, now = 1_001))
        cache.changed(collectionKey, row, now = 2_000, added = true)
        assertEquals(true, cache.membership(row, now = 2_001))
    }

    @Test fun collectionKeepsOwnChangesOverStaleReloadForAMinute() {
        val collectionKey = MusicListKey.of(MusicSource.COLLECTION)
        val removed = row.copy(key = "removed")
        val kept = row.copy(key = "kept")
        val added = row.copy(key = "chart-7", trackId = 7L)
        fun reload(now: Long, rows: List<MusicRow>) = cache.put(collectionKey,
            MusicSnapshot(MusicSource.COLLECTION, "", rows, null), now, refreshed = true)
        fun keys() = cache.snapshot(collectionKey)?.rows?.map { it.key }
        reload(1_000, listOf(removed, kept))

        cache.changed(key, added, now = 2_000)
        cache.changed(collectionKey, removed, now = 2_000)
        assertEquals(listOf("chart-7", "kept"), keys())

        reload(3_000, listOf(removed, kept))
        assertEquals(listOf("chart-7", "kept"), keys())

        reload(4_000, listOf(row.copy(key = "copy-7", trackId = 7L), kept))
        assertEquals(listOf("copy-7", "kept"), keys())

        reload(62_000, listOf(removed, kept))
        assertEquals(listOf("removed", "kept"), keys())
    }

    @Test fun collectionRefreshKeepsVisibleSearchAndLeavesItImmediatelyRequestable() {
        val searchKey = MusicListKey.of(MusicSource.SEARCH, "jazz")
        val search = MusicSnapshot(MusicSource.SEARCH, "jazz", listOf(row), null)
        val collectionKey = MusicListKey.of(MusicSource.COLLECTION)
        cache.put(searchKey, search, now = 1_000, refreshed = true)
        cache.put(collectionKey, MusicSnapshot(MusicSource.COLLECTION, "", emptyList(), null),
            now = 62_000, refreshed = true, keep = listOf(searchKey))

        assertEquals(search, cache.snapshot(searchKey))
        assertTrue(cache.canRequest(searchKey, 62_001))
    }

    @Test fun theListsUnderAPageStayForBackHoweverOld() {
        val artist = MusicListKey(MusicSource.ARTIST, "justice")
        val album = MusicListKey(MusicSource.ALBUM, "-2000144539_144539_b2")
        val search = MusicListKey.of(MusicSource.SEARCH, "jazz")
        val head = ListHead("Justice", null, listOf(MusicCard(album, "Woman", "2016")))
        fun put(key: MusicListKey, now: Long, keep: List<MusicListKey?>) =
            cache.put(key, MusicSnapshot(key.source, key.query, listOf(row), null, head = head.takeIf { key == artist }), now, refreshed = true, keep = keep)
        put(search, 1_000, listOf(search))
        put(artist, 2_000, listOf(search, artist))
        put(album, 200_000, listOf(search, artist, album))
        assertEquals(head, cache.snapshot(artist)?.head)
        assertNotNull(cache.snapshot(search))
        // Closed, they go with the next list like any other.
        put(key, 300_000, listOf(key))
        assertNull(cache.snapshot(artist))
        assertNull(cache.snapshot(search))
    }
}
