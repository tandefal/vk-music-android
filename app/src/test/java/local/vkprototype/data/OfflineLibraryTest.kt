package local.vkprototype.data

import kotlinx.coroutines.runBlocking
import local.vkprototype.vkweb.MusicRow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class OfflineLibraryTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test fun offlineTrackMatchesByKeyOrSharedNonNullTrackIdOnly() {
        val audio = File(temporaryFolder.root, "track.m4a")
        val track = OfflineTrack("saved-1", "Title", "Artist", audio, trackId = 42L)

        assertTrue(track.matches(MusicRow("saved-1", 0, "Different title", "Different artist", "1:00")))
        assertTrue(track.matches(MusicRow("result-9", 0, "Title", "Artist", "1:00", trackId = 42L)))
        assertFalse(track.matches(MusicRow("result-9", 0, "Title", "Artist", "1:00")))
        assertFalse(track.matches(MusicRow("result-9", 0, "Other", "Artist", "1:00", trackId = 99L)))
    }

    @Test fun startupRemovesOnlyHiddenUuidDirectories() = runBlocking {
        val folder = temporaryFolder.newFolder("music")
        val abandoned = File(folder, ".12345678-1234-1234-1234-123456789abc")
        assertTrue(abandoned.mkdirs())
        File(abandoned, "unfinished").writeText("partial")
        val hiddenNonUuid = File(folder, ".keep")
        assertTrue(hiddenNonUuid.mkdirs())
        val visible = File(folder, "12345678-1234-1234-1234-123456789abc")
        assertTrue(visible.mkdirs())
        File(visible, "unfinished").writeText("keep")

        OfflineLibrary(folder).readAtStartup()

        assertFalse(abandoned.exists())
        assertTrue(hiddenNonUuid.isDirectory)
        assertTrue(visible.isDirectory)
        assertTrue(File(visible, "unfinished").isFile)
    }
}
