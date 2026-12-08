package local.vkprototype.vkweb

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class VkMusicTest {
    @Test fun preservesOrderDuplicatesAndOriginalIndexes() {
        val parsed = parseMusicSnapshot(JSONObject("""
            {"rows":[{"key":"7","title":"First"},{"key":"7","title":"Duplicate"},{"key":"9","title":"Third"}]}
        """))
        assertEquals(listOf("7", "7", "9"), parsed.rows.map { it.key })
        assertEquals(listOf(0, 1, 2), parsed.rows.map { it.index })
        assertEquals(listOf("First", "Duplicate", "Third"), parsed.rows.map { it.title })
    }

    @Test fun skipsMalformedRowsAndKeepsSourceIndexes() {
        val parsed = parseMusicSnapshot(JSONObject("""
            {"rows":[{"key":"1","title":"OK"},{"key":"","title":"No key"},{"key":"2","title":"  "},{"key":"3","title":"Also OK"}]}
        """))
        assertEquals(listOf("1", "3"), parsed.rows.map { it.key })
        assertEquals(listOf(0, 3), parsed.rows.map { it.index })
    }

    @Test fun parsesSavedStateAndPreservesIndexesAcrossDeletedNullRows() {
        val parsed = parseMusicSnapshot(JSONObject("""
            {"rows":[{"key":"1","title":"Saved","saved":true},null,
              {"key":"2","title":"Unknown"},{"key":"3","title":"Not saved","saved":false}]}
        """))
        assertEquals(listOf("1", "2", "3"), parsed.rows.map { it.key })
        assertEquals(listOf(0, 2, 3), parsed.rows.map { it.index })
        assertEquals(listOf(true, null, false), parsed.rows.map { it.saved })
    }

    @Test fun rejectsOutOfRangeFractionsAndUnknownModes() {
        val parsed = parseMusicSnapshot(JSONObject("""
            {"player":{"title":"Track","position":-0.1,"buffered":1.1,"shuffle":"on","repeat":null}}
        """))
        val player = requireNotNull(parsed.player)
        assertNull(player.position)
        assertNull(player.buffered)
        assertNull(player.shuffle)
        assertNull(player.repeat)
    }

    @Test fun parsesElapsedAndRemainingTime() {
        val parsed = parseMusicSnapshot(JSONObject("""
            {"player":{"title":"Track","elapsed":"1:23","remaining":"-2:34"}}
        """))
        val player = requireNotNull(parsed.player)
        assertEquals("1:23", player.elapsed)
        assertEquals("-2:34", player.remaining)
    }

    @Test fun keepsOnlyHttpsRowCovers() {
        val parsed = parseMusicSnapshot(JSONObject("""
            {"rows":[{"key":"1","title":"A","cover":"https://sun9-1.userapi.com/c.jpg"},
              {"key":"2","title":"B","cover":"http://sun9-1.userapi.com/c.jpg"},
              {"key":"3","title":"C","cover":null},{"key":"4","title":"D"}]}
        """))
        assertEquals(listOf("https://sun9-1.userapi.com/c.jpg", null, null, null), parsed.rows.map { it.cover })
    }

    @Test fun currentRowMatchesOnlyOneTitleAndArtistIdentity() {
        val parsed = parseMusicSnapshot(JSONObject("""
            {"rows":[{"key":"1","title":"Track","artist":"Artist"},
              {"key":"2","title":"Other","artist":"Artist"}],
             "player":{"title":"Track","artist":"Artist"}}
        """))
        assertEquals("1", parsed.currentRow()?.key)
    }

    @Test fun currentRowReturnsNullWhenIdentityIsAmbiguousOrMissing() {
        val duplicate = parseMusicSnapshot(JSONObject("""
            {"rows":[{"key":"1","title":"Track","artist":"Artist"},
              {"key":"2","title":"Track","artist":"Artist"}],
             "player":{"title":"Track","artist":"Artist"}}
        """))
        assertNull(duplicate.currentRow())

        val missing = parseMusicSnapshot(JSONObject("""
            {"rows":[{"key":"1","title":"Track","artist":"Artist"}],
             "player":{"title":"Not in list","artist":"Artist"}}
        """))
        assertNull(missing.currentRow())
    }

    @Test fun missingPositionStaysUnknownAndZeroOrKnownPositionIsPreserved() {
        fun parsedPlayer(playerJson: String) = parseMusicSnapshot(JSONObject("""{"player":$playerJson}""")).player

        val missing = requireNotNull(parsedPlayer("""{"title":"Track"}"""))
        assertNull(missing.position)
        assertNull(missing.positionMs)

        val zero = requireNotNull(parsedPlayer("""{"title":"Track","position":0,"positionMs":0}"""))
        assertEquals(0f, zero.position)
        assertEquals(0L, zero.positionMs)

        val known = requireNotNull(parsedPlayer("""{"title":"Track","position":0.5,"positionMs":125000}"""))
        assertEquals(0.5f, known.position)
        assertEquals(125000L, known.positionMs)
    }
}
