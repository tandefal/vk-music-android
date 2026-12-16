package local.vkprototype.playback

import local.vkprototype.vkweb.MusicSource
import org.junit.Assert.*
import org.junit.Test

class AutoLibraryTest {
    @Test fun listIdsCarryServiceSourceAndQuery() {
        assertEquals(Triple("vk", MusicSource.CHART, ""), parseAutoList("vk:CHART:"))
        assertEquals(Triple("yandex", MusicSource.COLLECTION, "123:3"), parseAutoList("yandex:COLLECTION:123:3"))
        assertEquals(Triple("vk", MusicSource.SEARCH, "a:b|c"), parseAutoList("vk:SEARCH:a:b|c"))
    }

    @Test fun idsTheAppDidNotMakeAreRefused() {
        assertNull(parseAutoList("vk:CHART"))
        assertNull(parseAutoList("spotify:CHART:"))
        assertNull(parseAutoList("vk:PODCASTS:"))
        assertNull(parseAutoList(""))
    }

    @Test fun trackIdSplitsBeforeSearchTextWithSeparators() {
        val id = autoTrackId("ym:42", "yandex:SEARCH:a|b")
        assertEquals("ym:42" to "yandex:SEARCH:a|b", splitAutoTrackId(id))
        assertEquals("" to "vk:MIX:", splitAutoTrackId("vk:MIX:"))
    }
}
