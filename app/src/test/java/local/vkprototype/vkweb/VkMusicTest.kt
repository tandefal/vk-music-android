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

    @Test fun aPageByOffsetGoesOnUntilTheLastTrackVkCounted() {
        val response = JSONObject("""
            {"count":203,"items":[{"owner_id":1,"id":1,"title":"One","artist":"A","duration":61},
              {"owner_id":1,"id":2,"title":""},{"owner_id":1,"id":3,"title":"Three","artist":"A","duration":61}]}
        """.trimIndent())
        val page = parseVkAudioPage(response, 100)
        // A track without a title is left out but keeps its place in the count.
        assertEquals(listOf("1_1" to 100, "1_3" to 102), page.rows.map { it.key to it.index })
        assertEquals(103, page.nextPage?.offset)
        assertNull(page.nextPage?.block)

        assertNull(parseVkAudioPage(response, 200).nextPage)
        assertNull(parseVkAudioPage(JSONObject("""{"count":203,"items":[]}"""), 100).nextPage)
    }

    @Test fun trackIdsBelongToTheExactAudioVkReturned() {
        val ids = parseVkTrackIds(org.json.JSONArray("""
            [{"owner_id":-5,"id":7,"track_id":42},{"owner_id":1,"id":2},{"owner_id":1,"id":3,"track_id":0},{"id":4,"track_id":9}]
        """.trimIndent()))
        assertEquals(mapOf("-5_7" to 42L), ids)
    }

    @Test fun audioLinksOfVkAreKeptOnlyFromItsHostsAndSortedByKind() {
        val links = vkAudioLinks(JSONObject("""
            {"url":"https://psv4.vkuseraudio.ru/s/v1/amp2/abc.mp3?siren=1",
             "audio_streams":[{"type":"dash","url":"https://vkvd1.okcdn.ru/?expires=1&id=2"},
              {"type":"flac","url":"https://psv4.vkuseraudio.ru/s/v1/f/abc"},
              {"url":"https://psv4.vkuseraudio.ru/s/v1/ac/abc/index.m3u8?siren=1"},
              {"type":"dash","url":"https://example.com/manifest.mpd"},
              {"type":"text","url":"https://psv4.vkuseraudio.ru/s/v1/x/abc.txt"}]}
        """.trimIndent()))
        assertEquals(listOf(VkLinkKind.DASH, VkLinkKind.FILE, VkLinkKind.HLS, VkLinkKind.FILE), links.map { it.kind })
        assertEquals(listOf(false, true, false, false), links.map { it.lossless })
        assertEquals("https://psv4.vkuseraudio.ru/s/v1/amp2/abc.mp3?siren=1", links.last().uri.toString())
        assertTrue(vkAudioLinks(JSONObject().put("url", "https://vk.com/mp3/audio_api_unavailable.mp3")).isEmpty())
        assertTrue(vkAudioLinks(JSONObject().put("url", "http://psv4.vkuseraudio.ru/s/v1/amp2/abc.mp3")).isEmpty())
        assertTrue(vkAudioLinks(JSONObject()).isEmpty())
    }

    @Test fun aTrackPlaysAsOneLightFileWhenVkHasOneAndInPartsOtherwise(): Unit = kotlinx.coroutines.runBlocking {
        val mp3 = "https://psv4.vkuseraudio.ru/s/v1/amp2/abc.mp3"
        val hls = "https://psv4.vkuseraudio.ru/s/v1/ac/abc/index.m3u8"
        fun track(vararg links: String) = JSONObject().put("duration", 200)
            .put("audio_streams", org.json.JSONArray(links.map { JSONObject().put("url", it) }))
        val file = resolveSource(track("https://psv4.vkuseraudio.ru/s/v1/f/abc.flac", hls, mp3), "agent")
        assertEquals(mp3, file.uri.toString())
        assertNull(file.manifest)
        assertEquals(200_000L, file.duration)
        assertEquals(VkManifest.HLS, resolveSource(track(hls), "agent").manifest)
        assertTrue(runCatching { resolveSource(track(), "agent") }.exceptionOrNull() is java.io.IOException)
    }

    @Test fun addDeleteAndRestoreAnswersAreCheckedForTheTrack() {
        assertEquals("5_77", parseAddedVkAudio(JSONObject(
            """{"items_count":1,"errors_count":0,"items":[{"new_owner_id":5,"new_audio_id":77,"audio_raw_id":"-2_3"}],"errors":[]}""")))
        assertThrows(java.io.IOException::class.java) {
            parseAddedVkAudio(JSONObject("""{"items_count":0,"errors_count":1,"items":[{"new_owner_id":0,"new_audio_id":0}]}"""))
        }
        assertThrows(org.json.JSONException::class.java) { parseAddedVkAudio(JSONObject("""{"items":[]}""")) }

        assertTrue(vkAudioDeleted(1, "5_77"))
        assertTrue(vkAudioDeleted(JSONObject("""{"audio_ids":["5_77"]}"""), "5_77"))
        assertFalse(vkAudioDeleted(JSONObject("""{"audio_ids":["5_78"]}"""), "5_77"))
        assertFalse(vkAudioDeleted(0, "5_77"))

        assertTrue(vkAudioRestored(JSONObject("""{"id":77,"owner_id":5,"artist":"A","title":"T"}"""), "5_77"))
        assertFalse(vkAudioRestored(JSONObject("""{"id":78,"owner_id":5}"""), "5_77"))
        assertFalse(vkAudioRestored(JSONObject("{}"), "5_77"))
    }

    @Test fun lyricsComeWithTimesOrAsText() {
        val timed = parseVkLyrics(JSONObject("""
            {"lyrics":{"language":"en","timestamps":[{"line":"One","begin":1200,"end":3000},{"line":null,"interlude":true,"begin":3000,"end":9000},
              {"line":"Two","begin":9000,"end":11000}]}}
        """.trimIndent()))
        assertEquals(listOf("One" to 1_200L, "" to 3_000L, "Two" to 9_000L), timed?.lines?.map { it.text to it.startMs })

        val text = parseVkLyrics(JSONObject("""{"lyrics":{"language":"ru","text":["Раз","","Два"]}}"""))
        assertEquals(listOf("Раз" to null, "" to null, "Два" to null), text?.lines?.map { it.text to it.startMs })
        assertNull(parseVkLyrics(JSONObject("""{"credits":"Автор"}""")))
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
                {"owner_id":2,"id":2,"title":"Two","subtitle":"Axel Boman Mix","artist":"B","duration":3600,"like":false},
                {"owner_id":3,"id":3,"title":"Three","subtitle":null,"artist":"C","duration":0,"like":true}]}
        """.trimIndent())
        val rows = parseVkSearchRows(response)

        assertEquals(listOf("2_2", "1_1", "3_3"), rows.map { it.key })
        assertEquals(listOf(0, 1, 2), rows.map { it.index })
        assertEquals(listOf("Two (Axel Boman Mix)", "One", "Three"), rows.map { it.title })
        assertEquals(listOf("60:00", "1:01", "0:00"), rows.map { it.duration })
        assertEquals(listOf(false, true, true), rows.map { it.saved })
    }

    @Test fun playlistsOpenThroughTheirOriginalAndKeepTheirKeyInTheListKey() {
        val playlists = parseVkPlaylists(org.json.JSONArray("""
            [{"id":5,"owner_id":7,"title":" Own ","count":12,"access_key":"abc1","photo":{"photo_300":"https://sun9-1.userapi.com/p.jpg"}},
             {"id":9,"owner_id":7,"title":"Added","count":3,"original":{"playlist_id":2735,"owner_id":-147845620,"access_key":"c3c8"},
              "thumbs":[{"photo_300":"https://sun9-2.userapi.com/t.jpg"}]},
             {"id":10,"owner_id":7,"title":"No key","access_key":"bad key"},
             {"id":11,"owner_id":7,"title":"  "}]
        """.trimIndent()))

        assertEquals(listOf("7_5_abc1", "-147845620_2735_c3c8"), playlists.map { it.key })
        assertEquals(listOf("Own", "Added"), playlists.map { it.title })
        assertEquals(listOf(12, 3), playlists.map { it.count })
        assertEquals(listOf("https://sun9-1.userapi.com/p.jpg", "https://sun9-2.userapi.com/t.jpg"), playlists.map { it.cover })
        assertEquals("7_5_abc1", MusicListKey.of(MusicSource.PLAYLIST, "7_5_abc1").query)
    }

}
