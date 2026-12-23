package local.vkprototype.playback

import local.vkprototype.modules.MusicService
import local.vkprototype.vkweb.MusicRow
import local.vkprototype.vkweb.MusicSource
import org.junit.Assert.*
import org.junit.Test

class AutoLibraryTest {
    @Test fun listIdsCarryServiceSourceAndQuery() {
        assertEquals(Triple(MusicService.VK, MusicSource.CHART, ""), parseAutoList("vk:CHART:"))
        assertEquals(Triple(MusicService.YANDEX, MusicSource.COLLECTION, "123:3"), parseAutoList("yandex:COLLECTION:123:3"))
        assertEquals(Triple(MusicService.VK, MusicSource.SEARCH, "a:b|c"), parseAutoList("vk:SEARCH:a:b|c"))
    }

    @Test fun idsTheAppDidNotMakeAreRefused() {
        assertNull(parseAutoList("vk:CHART"))
        assertNull(parseAutoList("deezer:CHART:"))
        assertNull(parseAutoList("vk:PODCASTS:"))
        assertNull(parseAutoList(""))
        // Rows that only tell something, such as an error, open as empty folders in Android Auto.
        assertNull(parseAutoList("error"))
    }

    @Test fun trackIdSplitsBeforeSearchTextWithSeparators() {
        val id = autoTrackId("ym:42", "yandex:SEARCH:a|b")
        assertEquals("ym:42" to "yandex:SEARCH:a|b", splitAutoTrackId(id))
        assertEquals("" to "vk:MIX:", splitAutoTrackId("vk:MIX:"))
    }

    @Test fun aLongListGoesOnInAFolderOfItsOwn() {
        assertEquals(200 to "vk:COLLECTION:", splitAutoMoreId(autoMoreId(200, "vk:COLLECTION:")))
        assertEquals(100 to "yandex:SEARCH:a|+b", splitAutoMoreId(autoMoreId(100, "yandex:SEARCH:a|+b")))
        assertEquals(0 to "vk:SEARCH:1|2", splitAutoMoreId("vk:SEARCH:1|2"))
    }

    @Test fun theDownloadButtonNamesWhatItsTapDoes() {
        assertEquals("Выключить скачивание при прослушивании", autoDownloadAction(on = true).name)
        assertEquals("Включить скачивание при прослушивании", autoDownloadAction(on = false).name)
        assertNotEquals(autoDownloadAction(on = true).icon, autoDownloadAction(on = false).icon)
    }

    @Test fun carButtonsFollowThePhonePlayer() {
        val vk = MusicRow("-1_2", 0, "Song", "Artist", "3:00")
        val yandex = vk.copy(key = "ym:42")
        fun names(row: MusicRow, marked: Boolean? = false, saved: Boolean = false) = carActions(row, marked, saved).map { it.name }

        // The plus also brings back a track just taken out of the My Music that plays.
        assertEquals(listOf("В мою музыку", "Скачать"), names(vk))
        assertEquals(listOf("Убрать из моей музыки", "Удалить с телефона"), names(vk, marked = true, saved = true))
        assertEquals(listOf("Мне нравится", "Скачать"), names(yandex))
        assertEquals(listOf("Убрать из «Мне нравится»", "Скачать"), names(yandex, marked = true))
        // Without an account there is nothing to mark the track in.
        assertEquals(listOf("Скачать"), names(yandex, marked = null))
        assertEquals(listOf(CAR_LIKE, CAR_SAVE), carActions(vk, marked = false, saved = true).map { it.action })
    }
}
