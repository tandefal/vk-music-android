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

    @Test fun removedCurrentTrackAdvancesAtRemovedIndexAndCanWrap() {
        val queue = listOf("a", "c")
        assertEquals("c", adjacent(queue, null, 1, false, false, removedIndex = 1))
        assertEquals("a", adjacent(queue, null, -1, false, false, removedIndex = 1))
        assertEquals("a", adjacent(queue, null, 1, true, false, removedIndex = 2))
        assertNull(adjacent(emptyList(), null, 1, false, false, removedIndex = 0))
    }

    @Test fun onlyMixQueueIsCappedAtOneHundredRows() {
        val initial = (0 until 95).map { MusicRow("$it", it, "T$it", "A", "1:00") }
        val added = (95 until 105).map { MusicRow("$it", it, "T$it", "A", "1:00") }
        assertEquals((5 until 105).map { "$it" }, appendQueuePage(MusicSource.MIX, initial, added).map { it.key })
        assertEquals(105, appendQueuePage(MusicSource.CHART, initial, added).size)
    }
}
