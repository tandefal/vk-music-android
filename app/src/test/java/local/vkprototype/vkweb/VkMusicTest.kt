package local.vkprototype.vkweb

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class VkMusicTest {
    @Test fun ordersLibraryRowsBySuffixedIdsWhenApiResultsAreOutOfOrder() {
        val first = MusicRow("7_11", 0, "First", "Artist", "1:00")
        val second = MusicRow("8_22", 1, "Second", "Artist", "2:00")

        val ordered = orderVkLibraryRows(
            listOf("8_22_AccessKey9", "7_11_xYz123", "9_33_missing"),
            mapOf(first.key to first, second.key to second),
        )

        assertEquals(listOf("8_22", "7_11"), ordered.map { it.key })
        assertEquals(listOf(0, 1), ordered.map { it.index })
    }

    @Test fun parsesLibraryPageInBlockOrderAndBuildsContinuationCursor() {
        val response = JSONObject("""
            {"audios":[{"owner_id":1,"id":1,"title":"One","artist":"A","duration":61},
              {"owner_id":2,"id":2,"title":"Two","artist":"B","duration":62}],
             "block":{"id":"block-7","audios_ids":["2_2_key","1_1_key"],"next_from":"cursor-next"}}
        """.trimIndent())
        val page = parseLibraryPage(response, response.getJSONObject("block"), null)

        assertEquals(listOf("2_2", "1_1"), page.rows.map { it.key })
        assertEquals(listOf(0, 1), page.rows.map { it.index })
        assertEquals(2, page.nextPage?.offset)
        assertEquals("block-7", page.nextPage?.block)
        assertEquals("cursor-next", page.nextPage?.from)
    }

    @Test fun libraryPageStopsWhenCursorRepeatsAndContinuesWhenItChanges() {
        val response = JSONObject("""
            {"audios":[{"owner_id":1,"id":1,"title":"One","artist":"A","duration":61}],
             "block":{"id":"block-7","audios_ids":["1_1"],"next_from":"same"}}
        """.trimIndent())
        val current = VkCursor(5, "block-7", "same")
        val repeated = parseLibraryPage(response, response.getJSONObject("block"), current)
        assertNull(repeated.nextPage)

        response.getJSONObject("block").put("next_from", "next")
        val continued = parseLibraryPage(response, response.getJSONObject("block"), current)
        assertEquals(6, continued.nextPage?.offset)
        assertEquals("block-7", continued.nextPage?.block)
        assertEquals("next", continued.nextPage?.from)
        assertEquals(5, continued.rows.single().index)
    }

    @Test fun libraryPageContinuesPastOneThousandTracks() {
        val response = JSONObject("""
            {"audios":[{"owner_id":1,"id":1,"title":"One","artist":"A","duration":61}],
             "block":{"id":"block-7","audios_ids":["1_1"],"next_from":"after-1000"}}
        """.trimIndent())
        val page = parseLibraryPage(response, response.getJSONObject("block"), VkCursor(1_000, "block-7", "at-1000"))
        assertEquals(1_000, page.rows.single().index)
        assertEquals(1_001, page.nextPage?.offset)
    }

    @Test fun trackIdsBelongToTheExactAudioVkReturned() {
        val ids = parseVkTrackIds(org.json.JSONArray("""
            [{"owner_id":-5,"id":7,"track_id":42},{"owner_id":1,"id":2},{"owner_id":1,"id":3,"track_id":0},{"id":4,"track_id":9}]
        """.trimIndent()))
        assertEquals(mapOf("-5_7" to 42L), ids)
    }

    @Test fun listErrorsNameTheirCause() {
        assertEquals("Нет связи с VK", listFailure(java.net.SocketTimeoutException()).title)
        assertEquals("VK прислал непонятный ответ", listFailure(org.json.JSONException("bad")).title)
        assertEquals("VK ограничил число запросов", listFailure(VkApiError(6)).title)
        assertEquals("VK просит пройти проверку", listFailure(VkApiError(14)).title)
        assertTrue(listFailure(VkApiError(100)).hint.contains("100"))
    }

    @Test fun parsesCatalogSectionOrderAndDeduplicatesAudioIds() {
        val response = JSONObject("""
            {"catalog":{"sections":[{"id":"other","blocks":[{"audios_ids":["1_1"]}]},
              {"id":"chosen","blocks":[{"audios_ids":["2_2","1_1","2_2"]},{"audios_ids":["3_3"]}]}],
              "default_section":"chosen"},
              "audios":[{"owner_id":1,"id":1,"title":"One","artist":"A","duration":61,"like":true},
                {"owner_id":2,"id":2,"title":"Two","artist":"B","duration":3600,"like":false},
                {"owner_id":3,"id":3,"title":"Three","artist":"C","duration":0,"like":true}]}
        """.trimIndent())
        val rows = parseVkSearchRows(response)

        assertEquals(listOf("2_2", "1_1", "3_3"), rows.map { it.key })
        assertEquals(listOf(0, 1, 2), rows.map { it.index })
        assertEquals(listOf("60:00", "1:01", "0:00"), rows.map { it.duration })
        assertEquals(listOf(false, true, true), rows.map { it.saved })
    }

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

}
