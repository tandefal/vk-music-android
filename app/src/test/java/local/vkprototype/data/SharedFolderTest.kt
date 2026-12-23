package local.vkprototype.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedFolderTest {
    @Test fun fileNamesKeepTheTitleAndFitTheFileSystem() {
        assertEquals("AC_DC — Who Made Who_", trackFileName("AC/DC", "Who Made Who?"))
        assertEquals("Без исполнителя", trackFileName(" ", "Без исполнителя"))
        assertEquals("Трек", trackFileName("", "..."))
        val long = trackFileName("Я".repeat(60), "Ж".repeat(60))
        assertTrue(long.toByteArray().size <= 240)
        // Half of an emoji is not a character.
        assertEquals("a".repeat(79), trackFileName("", "a".repeat(79) + "\uD83C\uDFB5"))
    }

    @Test fun extensionsFollowTheAudioInTheFile() {
        assertEquals(listOf("mp3", "m4a", "webm", "m4a"), listOf("audio/mpeg", "audio/mp4", "audio/webm", null).map(::audioExtension))
    }
}
