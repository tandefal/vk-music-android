package local.vkprototype.ui

import androidx.compose.runtime.saveable.SaverScope
import local.vkprototype.modules.MusicService
import local.vkprototype.vkweb.ListHead
import local.vkprototype.vkweb.MusicCard
import local.vkprototype.vkweb.MusicListKey
import local.vkprototype.vkweb.MusicSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PagesTest {
    private val artist = MusicPage(MusicService.YANDEX, MusicListKey(MusicSource.ARTIST, "36800"), "Linkin Park")

    @Test fun aPlaylistOfAPersonIsNotAnAlbum() {
        val names = listOf("-2000144539_144539_b2" to "Альбом", "24720439" to "Альбом", "7_5_abc1" to "Плейлист", "-147845620_2735_c3c8" to "Плейлист")
        for ((query, name) in names) assertEquals(name, pageKind(MusicListKey(MusicSource.ALBUM, query)))
    }

    @Test fun thePageOfFriendsNamesThePeopleFoundAmongAll() {
        assertEquals("Друзья", pageKind(MusicListKey(MusicSource.PEOPLE)))
        assertEquals("Люди VK", pageKind(MusicListKey(MusicSource.PEOPLE, "олег")))
    }

    @Test fun theFullPlayerNamesThePageATrackPlaysFrom() {
        assertEquals("Исполнитель «Linkin Park»", playsFrom(artist.list, artist.title))
        assertEquals("Альбом «Meteora»", playsFrom(MusicListKey(MusicSource.ALBUM, "1"), "Meteora"))
        assertEquals("Музыка: Олег Открытов", playsFrom(MusicListKey(MusicSource.PERSON, "2"), "Олег Открытов"))
        assertEquals("Альбом", playsFrom(MusicListKey(MusicSource.ALBUM, "1"), null))
    }

    @Test fun thePagesComeBackAfterARotation() {
        val pages = listOf(artist, MusicPage(MusicService.VK, MusicListKey(MusicSource.ALBUM, "-2000144539_144539_b2"), "Human After All", "2005", "https://sun9-39.vkuserphoto.ru/h.jpg"))
        val saved = with(pagesSaver) { SaverScope { true }.save(pages) }!!
        assertEquals(pages, pagesSaver.restore(saved))
        // Of a version with other lists, only the known ones.
        assertEquals(listOf(artist), pagesSaver.restore((saved as List<*>).take(6) + listOf("VK", "PODCAST", "1", "", "", "")))
    }

    @Test fun aListWithoutAPageAndCardsHasNothingOnTop() {
        assertNull(listTop(null, null) {})
        assertNull(listTop(null, ListHead()) {})
        assertNotNull(listTop(artist, null) {})
        assertNotNull(listTop(null, ListHead(cards = listOf(MusicCard(artist.list, artist.title)))) {})
    }
}
