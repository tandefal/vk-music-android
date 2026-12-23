package local.vkprototype.modules

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import local.vkprototype.data.enabledKey
import local.vkprototype.data.service
import local.vkprototype.data.serviceKey
import local.vkprototype.data.services
import local.vkprototype.modules.MusicService.*
import org.junit.Assert.assertEquals
import org.junit.Test

class MusicServiceTest {
    @Test fun keysNameTheirService() {
        assertEquals(listOf(VK, VK, YANDEX, YOUTUBE), listOf("-2001_45", "12_34", "ym:123", "yt:dQw4w9WgXcQ").map(::serviceOf))
    }

    @Test fun theChosenServiceNeedsItsModule() {
        assertEquals(VK, preferencesOf().service)
        assertEquals(VK, preferencesOf(serviceKey to "YOUTUBE").service)
        assertEquals(YOUTUBE, preferencesOf(serviceKey to "YOUTUBE", enabledKey(YOUTUBE) to true).service)
        assertEquals(listOf(VK, YOUTUBE), preferencesOf(enabledKey(YOUTUBE) to true).services)
    }

    @Test fun theChoiceOfOlderVersionsStays() {
        val old = arrayOf(booleanPreferencesKey("yandex_enabled") to true, booleanPreferencesKey("yandex_selected") to true)
        assertEquals(YANDEX, preferencesOf(*old).service)
        assertEquals(VK, preferencesOf(*old, serviceKey to "VK").service)
    }
}
