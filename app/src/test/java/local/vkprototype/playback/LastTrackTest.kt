package local.vkprototype.playback

import local.vkprototype.vkweb.MusicArtist
import local.vkprototype.vkweb.MusicRow
import local.vkprototype.vkweb.MusicSource
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LastTrackTest {
    @get:Rule val folder = TemporaryFolder()

    private fun rows(count: Int) = List(count) { MusicRow("1_$it", it, "Song $it", "Artist", "3:00") }
    private fun last(count: Int, at: Int, next: Int?, shuffle: Boolean = false) =
        LastTrack(MusicSource.COLLECTION, "", rows(count), at, next, shuffle, 63_000, 180_000)

    @Test fun theLastTrackComesBackFromTheDiskAsItWasLeft() {
        val file = File(folder.root, "last.json")
        val full = MusicRow("-5_7", 3, "«Название»", "Исполнитель", "3:00", true, "https://example.com/c.jpg", "abc", 42, 180_123)
        val playlist = LastTrack(MusicSource.COLLECTION, "123:3", rows(3) + full, 3, 200, true, 63_000, 180_123)
        playlist.write(file)
        assertEquals(playlist, LastTrack.read(file))

        // The end of a list and «Загрузки» have nothing to load further; the second write replaces the first.
        val download = LastTrack(null, "", rows(1), 0, null, false, 0, 180_000)
        download.write(file)
        assertEquals(download, LastTrack.read(file))
        assertEquals(listOf("last.json"), folder.root.list()?.toList())
    }

    @Test fun theArtistsOfATrackAndTheNameOfItsListStay() {
        val file = File(folder.root, "last.json")
        val row = MusicRow("ym:7", 0, "Song", "A, B", "3:00", artists = listOf(MusicArtist("1", "A"), MusicArtist("2", "B")))
        val album = LastTrack(MusicSource.ALBUM, "24720439", listOf(row), 0, null, false, 0, 180_000, "Album")
        album.write(file)
        assertEquals(album, LastTrack.read(file))

        // Version 0.8.0 wrote neither.
        file.writeText("""{"source":"COLLECTION","query":"","rows":[{"key":"1_0","index":0,"title":"Song 0","artist":"Artist","duration":"3:00"}],
            "at":0,"next":200,"shuffle":false,"position":63000,"duration":180000}""")
        assertEquals(last(1, at = 0, next = 200), LastTrack.read(file))
    }

    @Test fun aMissingOrDamagedFileIsNoTrack() {
        val file = File(folder.root, "last.json")
        assertNull(LastTrack.read(file))
        for (text in listOf("", "{", "{}", """{"source":"PODCASTS","query":"","rows":[]}""")) {
            file.writeText(text)
            assertNull(LastTrack.read(file))
        }
        last(3, at = 5, next = null).write(file)
        assertNull(LastTrack.read(file))
    }

    @Test fun aLongQueueKeepsTheTracksAroundThePlayingOne() {
        val short = last(150, at = 90, next = 150)
        assertSame(short, short.trimmed())

        val long = last(1_000, at = 500, next = null).trimmed()
        assertEquals("1_500", long.row.key)
        assertEquals("1_400", long.rows.first().key)
        // The list goes on right after the last kept track.
        assertEquals("1_699", long.rows.last().key)
        assertEquals(700, long.next)

        val end = last(1_000, at = 990, next = 1_000).trimmed()
        assertEquals("1_990", end.row.key)
        assertEquals(1_000, end.next)

        // Shuffle has the whole list to play, so it is read from the start again.
        assertEquals(0, last(1_000, at = 990, next = null, shuffle = true).trimmed().next)
    }
}
