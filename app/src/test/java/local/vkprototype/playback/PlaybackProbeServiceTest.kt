package local.vkprototype.playback

import local.vkprototype.vkweb.MusicSource
import local.vkprototype.vkweb.MusicRow
import local.vkprototype.vkweb.VkPlayerCommand
import org.junit.Assert.*
import org.junit.Test

class PlaybackProbeServiceTest {
    @Test fun pendingPlaybackIntentReflectsExplicitAndToggleCommands() {
        assertEquals(true, pendingPlaybackIntent(VkPlayerCommand.PLAY, false))
        assertEquals(true, pendingPlaybackIntent(VkPlayerCommand.PLAY_FIRST, false))
        assertEquals(false, pendingPlaybackIntent(VkPlayerCommand.PAUSE, true))
        assertEquals(false, pendingPlaybackIntent(VkPlayerCommand.TOGGLE_PLAYBACK, true))
        assertEquals(true, pendingPlaybackIntent(VkPlayerCommand.TOGGLE_PLAYBACK, false))
        assertNull(pendingPlaybackIntent(VkPlayerCommand.NEXT, true))
    }

    @Test fun onlyFailuresOfTheTrackItselfAreSkipped() {
        assertTrue(trackFault(java.io.IOException("VK audio source is unavailable")))
        assertTrue(trackFault(org.json.JSONException("No value for audio_streams")))
        assertFalse(trackFault(java.net.UnknownHostException("api.vk.ru")))
        assertFalse(trackFault(java.net.ConnectException()))
        assertFalse(trackFault(java.net.SocketTimeoutException()))
        assertFalse(trackFault(local.vkprototype.vkweb.VkApiError(6)))
        assertFalse(trackFault(local.vkprototype.vkweb.VkListLoginRequired()))
    }

    @Test fun removedCurrentTrackAdvancesAtRemovedIndexAndCanWrap() {
        val queue = listOf("a", "c")
        assertEquals("c", adjacent(queue, null, 1, false, removedIndex = 1))
        assertEquals("a", adjacent(queue, null, -1, false, removedIndex = 1))
        assertEquals("a", adjacent(queue, null, 1, true, removedIndex = 2))
        assertNull(adjacent(emptyList(), null, 1, false, removedIndex = 0))
    }

    @Test fun onlyMixQueueIsCappedAtOneHundredRows() {
        val initial = (0 until 95).map { MusicRow("$it", it, "T$it", "A", "1:00") }
        val added = (95 until 105).map { MusicRow("$it", it, "T$it", "A", "1:00") }
        assertEquals((5 until 105).map { "$it" }, appendQueuePage(MusicSource.MIX, initial, added).map { it.key })
        assertEquals(105, appendQueuePage(MusicSource.CHART, initial, added).size)
    }

    @Test fun shufflePlaysEveryTrackOnceBeforeANewRound() {
        val queue = listOf("a", "b", "c")
        val played = mutableSetOf("a")
        val round = List(2) { shuffleNext(queue, null, played) { it }!!.also(played::add) }
        assertEquals(setOf("b", "c"), round.toSet())
        // All have played: a new round starts, and the current track does not repeat at once.
        assertNotEquals("c", shuffleNext(queue, "c", played) { it })
        assertEquals(setOf("c"), played)
        assertNull(shuffleNext(listOf("a"), "a", mutableSetOf("a")) { it })
    }

    @Test fun refreshedListKeepsTheLaterPagesOfTheQueue() {
        fun rows(vararg keys: String) = keys.map { MusicRow(it, 0, it, "A", "1:00") }
        val old = rows("a", "b", "c", "d", "e")
        // A track added on top: the queue keeps the pages it loaded after the refreshed first page.
        assertEquals(listOf("n", "a", "b", "c", "d", "e"), mergeQueue(rows("n", "a", "b"), old).map { it.key })
        // A moved track is not queued twice.
        assertEquals(listOf("d", "a", "b", "c", "e"), mergeQueue(rows("d", "a", "b", "c"), old).map { it.key })
        assertEquals(listOf("x", "y"), mergeQueue(rows("x", "y"), old).map { it.key })
    }
}
