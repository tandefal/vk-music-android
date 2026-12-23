package local.vkprototype.modules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsTest {
    @Test fun syncedLinesFollowTheirTimes() {
        val lyrics = lrcLyrics("[ti:Song]\n[00:12.34]First\n[01:02.5]Second\n[00:30.00][02:00]Again\n[02:10.120]\n")!!

        assertTrue(lyrics.synced)
        assertEquals(listOf("First" to 12_340L, "Again" to 30_000L, "Second" to 62_500L, "Again" to 120_000L, "" to 130_120L),
            lyrics.lines.map { it.text to it.startMs })
        assertEquals(listOf(-1, 0, 1, 4), listOf(0L, 12_340L, 45_000L, 500_000L).map(lyrics::lineAt))
    }

    @Test fun nextLineIsTheOneWithWords() {
        val lyrics = lrcLyrics("[00:01]One\n[00:02]\n[00:03]♪\n[00:04]Two\n[00:05]")!!
        assertEquals(listOf(0, 3, 3, 4), listOf(-1, 0, 2, 3).map(lyrics::nextAfter))
    }

    @Test fun textWithoutTimesIsPlain() {
        assertNull(lrcLyrics("First\nSecond"))
        val lyrics = plainLyrics("\n First \n\nSecond\n")!!
        assertFalse(lyrics.synced)
        assertEquals(listOf("First", "", "Second"), lyrics.lines.map { it.text })
        assertEquals(-1, lyrics.lineAt(10_000))
        assertNull(plainLyrics(" \n "))
    }

    @Test fun storedLyricsReadBackTheSame() {
        for (lyrics in listOf(lrcLyrics("[00:01.05]One\n[61:02.500]Two")!!, plainLyrics("One\n\nTwo")!!)) {
            assertEquals(lyrics, storedLyrics(lyrics.toText()))
        }
    }
}
