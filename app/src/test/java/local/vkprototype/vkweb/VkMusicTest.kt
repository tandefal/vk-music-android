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
        // VK refuses the closed music of other people; the same codes in a list of the account stay codes.
        for (code in listOf(15, 18, 30, 201)) {
            assertEquals("Музыка закрыта", listFailure(VkApiError(code), MusicSource.PERSON).title)
            assertTrue(listFailure(VkApiError(code), MusicSource.PERSON).closed)
            assertTrue(listFailure(VkApiError(code), MusicSource.COLLECTION).hint.contains("$code"))
        }
        assertFalse(listFailure(VkApiError(6), MusicSource.PERSON).closed)
    }

    // The page of an artist as VK gave it on 2026-12-26, cut down to a few tracks and releases.
    private val artistPage = JSONObject("""
        {"catalog":{"default_section":"s","sections":[{"id":"s","title":"Daft Punk","url":"https://m.vk.ru/artist/daftpunk","blocks":[
            {"id":"b1","data_type":"artist","artists_ids":["6749485843676900230"]},
            {"id":"b2","data_type":"none","title":"Popular"},
            {"id":"b3","data_type":"music_audios","audios_ids":["-2001834597_5834597","-2001089981_79089981"],"next_from":"PUlQVA8","title":"Popular"},
            {"id":"b4","data_type":"music_playlists","playlists_ids":["-2000199109_199109","-2000144539_144539"],"title":"Releases"},
            {"id":"b5","data_type":"music_playlists","playlists_ids":["-2000522262_26522262","-2000540339_540339"],"title":"Appears on"}]}]},
         "audios":[
            {"artist":"Daft Punk feat. TRS-80","id":79089981,"owner_id":-2001089981,"title":"End Of Line (feat. TRS-80)","duration":283,"access_key":"4b6f","track_id":44494369,
             "main_artists":[{"name":"Daft Punk","domain":"6749485843676900230","id":"6749485843676900230"}],
             "featured_artists":[{"name":"TRS-80","domain":"2032080518812886728","id":"2032080518812886728"}],
             "thumb":{"photo_300":"https://sun1-20.vkuserphoto.ru/impg/a.jpg?size=300x300"}},
            {"artist":"Daft Punk","id":5834597,"owner_id":-2001834597,"title":"One More Time","subtitle":"Radio Edit","duration":320,
             "main_artists":[{"name":"Daft Punk","domain":"6749485843676900230","id":"6749485843676900230"}]}],
         "playlists":[
            {"id":199109,"owner_id":-2000199109,"type":"album","title":"Harder, Better, Faster, Stronger","subtitle":"Live","year":2010,"count":2,"access_key":"a1",
             "photo":{"photo_300":"https://sun9-39.vkuserphoto.ru/impg/h.jpg"},"main_artists":[{"name":"Daft Punk","id":"6749485843676900230"}],"album":{"type":"single","view":"main_only"}},
            {"id":144539,"owner_id":-2000144539,"type":"album","title":"Human After All","year":2005,"count":10,"access_key":"b2","main_artists":[{"name":"Daft Punk","id":"6749485843676900230"}]},
            {"id":26522262,"owner_id":-2000522262,"type":"album","title":"100% Dance vol. 13","year":2025,"count":18,"access_key":"c3","main_artists":[{"name":"Various Artists"}]},
            {"id":540339,"owner_id":-2000540339,"type":"album","title":"Starboy","year":2016,"count":18,"access_key":"d4","main_artists":[{"name":"The Weeknd","id":"1"}]}],
         "artists":[{"name":"Daft Punk","domain":"daftpunk","id":"6749485843676900230","photo":[
            {"url":"https://sun9-50.vkuserphoto.ru/impg/p1500.jpg","width":1500,"height":1500},{"url":"https://sun9-50.vkuserphoto.ru/impg/p375.jpg","width":375,"height":375},
            {"url":"https://sun9-50.vkuserphoto.ru/impg/p750.jpg","width":750,"height":750}]}]}
    """.trimIndent())

    @Test fun thePageOfAnArtistBringsTracksInOrderAlbumsNameAndPhoto() {
        val page = parseVkArtist(artistPage)
        assertEquals(listOf("-2001834597_5834597", "-2001089981_79089981"), page.rows.map { it.key })
        assertEquals("One More Time (Radio Edit)", page.rows.first().title)
        // The rest comes like the later pages of My Music.
        assertEquals(Triple(2, "b3", "PUlQVA8"), page.nextPage?.let { Triple(it.offset, it.block, it.from) })
        assertEquals("Daft Punk", page.head?.title)
        assertEquals("https://sun9-50.vkuserphoto.ru/impg/p375.jpg", page.head?.cover)
        // The releases of others the artist only appears on are left out.
        assertEquals(listOf(
            MusicCard(MusicListKey(MusicSource.ALBUM, "-2000199109_199109_a1"), "Harder, Better, Faster, Stronger (Live)", "2010", "https://sun9-39.vkuserphoto.ru/impg/h.jpg"),
            MusicCard(MusicListKey(MusicSource.ALBUM, "-2000144539_144539_b2"), "Human After All", "2005"),
        ), page.head?.cards)

        artistPage.getJSONObject("catalog").getJSONArray("sections").getJSONObject(0).getJSONArray("blocks").remove(2)
        assertEquals(emptyList<MusicRow>(), parseVkArtist(artistPage).rows)
        assertEquals(2, parseVkArtist(artistPage).head?.cards?.size)
    }

    @Test fun aTrackNamesItsArtistsUnlessAUserHasUploadedIt() {
        val rows = parseVkAudioRows(artistPage.getJSONArray("audios"), 0)
        assertEquals(listOf(MusicArtist("6749485843676900230", "Daft Punk"), MusicArtist("2032080518812886728", "TRS-80")), rows.first().artists)
        val upload = parseVkAudioRows(org.json.JSONArray("""[{"owner_id":7,"id":1,"title":"Live","artist":"Daft Punk","duration":60}]"""), 0).single()
        assertEquals("Daft Punk", upload.artist)
        assertEquals(emptyList<MusicArtist>(), upload.artists)
    }

    @Test fun aSearchLinksToItsArtistsAndNotToCurators() {
        val cards = parseVkArtistLinks(JSONObject("""
            {"links":[{"title":"Justice","subtitle":"","url":"https://m.vk.ru/artist/justice","meta":{"content_type":"artist"},"image":[
                {"url":"https://sun9-1.userapi.com/72.jpg","width":72},{"url":"https://sun9-1.userapi.com/270.jpg","width":270},{"url":"https://sun9-1.userapi.com/160.jpg","width":160}]},
              {"title":"Radio","url":"https://m.vk.ru/music/curator/radio","meta":{"content_type":"curator"}},
              {"title":"T & C","url":"https://m.vk.ru/artist/t_c_mtu0otq0njk5ma?from=search","meta":{"content_type":"artist"}},
              {"title":"Strange","url":"https://example.com/artist/../x","meta":{"content_type":"artist"}}]}
        """.trimIndent()))
        assertEquals(listOf(
            MusicCard(MusicListKey(MusicSource.ARTIST, "justice"), "Justice", "Исполнитель", "https://sun9-1.userapi.com/270.jpg"),
            MusicCard(MusicListKey(MusicSource.ARTIST, "t_c_mtu0otq0njk5ma"), "T & C", "Исполнитель"),
        ), cards)
        assertEquals(emptyList<MusicCard>(), parseVkArtistLinks(JSONObject("{}")))
    }

    @Test fun peopleWithClosedMusicComeLastAndOpenNothing() {
        // Invented people; VK leaves «can_see_audio» out for about a third of strangers.
        val people = parseVkPeople(org.json.JSONArray("""
            [{"id":1,"first_name":"Вера","last_name":"Закрытова","can_see_audio":0,"is_closed":false},
             {"id":2,"first_name":"Олег","last_name":"Открытов","can_see_audio":1,"is_closed":true,"photo_100":"https://sun9-81.userapi.com/2.jpg"},
             {"id":3,"first_name":"Инна","last_name":""},
             {"id":4,"first_name":"DELETED","last_name":"","deactivated":"deleted"},
             {"id":5,"first_name":"Вера","last_name":"Закрытова","can_see_audio":0},
             {"id":2,"first_name":"Олег","last_name":"Открытов","can_see_audio":1},{"id":0,"first_name":"Никто"},{"id":6}]
        """.trimIndent()))
        assertEquals(listOf("Олег Открытов", "Инна", "Вера Закрытова", "DELETED", "Вера Закрытова"), people.map { it.title })
        assertEquals(listOf(MusicListKey(MusicSource.PERSON, "2"), MusicListKey(MusicSource.PERSON, "3"), null, null, null), people.map { it.list })
        assertEquals(listOf("", "", "Музыка закрыта", "Музыка закрыта", "Музыка закрыта"), people.map { it.note })
        assertEquals("https://sun9-81.userapi.com/2.jpg", people.first().cover)
    }

    @Test fun aLinkAScreenNameOrAnIdNamesAPage() {
        for ((text, page) in listOf("https://vk.com/durov" to "durov", "http://vk.ru/id12" to "id12", "m.vk.ru/some.name_1/" to "some.name_1",
            "www.vk.com/durov?from=search" to "durov", "Vk.com/Durov#top" to "durov", "https://vk.com/audios123" to "123", "vk.com/audios1fan" to "audios1fan",
            "vk.com/audios123?section=all" to "123", "@durov" to "durov", "id123" to "id123", "Id123" to "id123", "123" to "123")) assertEquals(text, page, vkPageName(text))
        for (text in listOf("", "Иван Петров", "ivan", "id", "id12x", "@иван", "@ivan petrov", "https://vk.com/", "https://example.com/durov",
            "vk.com.example.com/durov", "vk.com/имя", "12 друзей", "vk.com/a&user_ids=1")) assertNull(text, vkPageName(text))
    }

    @Test fun thePagesOverTheTabsKeepTheirIds() {
        for (source in listOf(MusicSource.ARTIST, MusicSource.ALBUM, MusicSource.PERSON, MusicSource.PEOPLE)) assertEquals("x", MusicListKey.of(source, "x").query)
        assertEquals("", MusicListKey.of(MusicSource.CHART, "x").query)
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
