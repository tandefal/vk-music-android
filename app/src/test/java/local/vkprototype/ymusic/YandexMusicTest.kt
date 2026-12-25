package local.vkprototype.ymusic

import local.vkprototype.modules.MusicService
import local.vkprototype.modules.Playlist
import local.vkprototype.modules.parseOriginals
import local.vkprototype.modules.service
import local.vkprototype.modules.serviceId
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class YandexMusicTest {
    private val track = JSONObject("""
        {"id":"123","title":" Song ","version":"Remix","durationMs":205000,"available":true,
         "artists":[{"name":"A"},{"name":" "},{"name":"B"}],"coverUri":"avatars.yandex.net/get-music-content/1/ab/%%"}
    """)

    @Test fun readsTrackAsRow() {
        val row = parseYandexTrack(track, 4)!!
        assertEquals("ym:123", row.key)
        assertEquals(4, row.index)
        assertEquals("Song (Remix)", row.title)
        assertEquals("A, B", row.artist)
        assertEquals("3:25", row.duration)
        assertEquals(205_000L, row.durationMs)
        assertEquals("https://avatars.yandex.net/get-music-content/1/ab/400x400", row.cover)
        assertEquals(MusicService.YANDEX, row.service)
        assertEquals("123", row.serviceId)
    }

    @Test fun dropsTracksThatCannotPlayAndForeignCovers() {
        assertNull(parseYandexTrack(JSONObject(track.toString()).put("available", false), 0))
        assertNull(parseYandexTrack(JSONObject(track.toString()).put("title", " "), 0))
        assertNull(parseYandexTrack(JSONObject(track.toString()).put("id", "1/../2"), 0))
        assertNull(parseYandexTrack(JSONObject(track.toString()).put("coverUri", "evil.example/x/%%"), 0)!!.cover)
        assertNull(parseYandexTrack(JSONObject(track.toString()).apply { remove("coverUri") }, 0)!!.cover)
        assertEquals("ym:77", parseYandexTrack(JSONObject(track.toString()).put("id", 77), 0)!!.key)
    }

    @Test fun aWithdrawnTrackWithAnOriginalComesBackUnderItsRealTitle() {
        val originals = parseOriginals("""{"sources":[{"tracks":{"123":{"title":"Real song"}},
            "tracksStorages":[{"trackIds":[123],"urlTemplate":"https://s3.spb.sprinthost.ru/b/%%"}]}]}""", "")
        val withdrawn = JSONObject(track.toString()).put("available", false)
        assertEquals("Real song (Remix)", parseYandexTrack(withdrawn, 0, originals)!!.title)
        assertNull(parseYandexTrack(withdrawn.put("id", "124"), 0, originals))
    }

    @Test fun readsCoversFromBothHostsAndRejectsOthers() {
        // Search, My Wave and playlists link covers on music-avatars, the chart on avatars.
        assertEquals("https://music-avatars.music.yandex.net/get-music-content/14299670/b26a082a.a.32639296-1/400x400",
            yandexCover("music-avatars.music.yandex.net/get-music-content/14299670/b26a082a.a.32639296-1/%%"))
        assertEquals("https://avatars.yandex.net/get-music-user-playlist/59900/chart-RU/400x400?1705042490135",
            yandexCover("avatars.yandex.net/get-music-user-playlist/59900/chart-RU/%%?1705042490135"))
        assertNull(yandexCover("evil.example/x/%%"))
        assertNull(yandexCover("avatars.yandex.net.evil.example/x/%%"))
        assertNull(yandexCover("avatars.yandex.net/x/%%?a=b"))
        assertNull(yandexCover("avatars.yandex.net/x/400x400"))
        assertNull(yandexCover(""))
        assertNull(yandexCover(null))
    }

    @Test fun readsWrappedTracksOnceEach() {
        val chart = JSONArray().put(JSONObject().put("track", track)).put(JSONObject().put("track", track)).put(JSONObject())
        assertEquals(listOf("ym:123"), parseYandexTracks(chart, nested = true).map { it.key })
        assertEquals(emptyList<Any>(), parseYandexTracks(null))
    }

    @Test fun picksBestFullMp3OrAsksForPlus() {
        val options = JSONArray("""[
            {"codec":"aac","preview":false,"bitrateInKbps":256,"downloadInfoUrl":"https://api.music.yandex.net/aac"},
            {"codec":"mp3","preview":false,"bitrateInKbps":192,"downloadInfoUrl":"https://api.music.yandex.net/192"},
            {"codec":"mp3","preview":false,"bitrateInKbps":320,"downloadInfoUrl":"https://api.music.yandex.net/320"},
            {"codec":"mp3","preview":true,"bitrateInKbps":128,"downloadInfoUrl":"https://api.music.yandex.net/preview"}]""")
        assertEquals("https://api.music.yandex.net/320", pickYandexDownload(options).toString())
        val previews = JSONArray().put(options.getJSONObject(3))
        assertThrows(YandexPlusRequired::class.java) { pickYandexDownload(previews) }
        val foreign = JSONArray("""[{"codec":"mp3","preview":false,"bitrateInKbps":320,"downloadInfoUrl":"https://evil.example/x"}]""")
        val error = assertThrows(IOException::class.java) { pickYandexDownload(foreign) }
        assertFalse(error is YandexPlusRequired)
    }

    @Test fun signsFileLinkFromDownloadInfo() {
        val xml = "<?xml version=\"1.0\"?><download-info><host>api.music.yandex.net</host><path>/abc/def.mp3</path>" +
            "<ts>1a2b</ts><region>-1</region><s>xyz_1</s></download-info>"
        assertEquals("https://api.music.yandex.net/get-mp3/260f8892bda962f93350da868d5c85d6/1a2b/abc/def.mp3",
            yandexMp3Url(xml).toString())
        assertThrows(IOException::class.java) { yandexMp3Url(xml.replace("api.music.yandex.net", "evil.example")) }
        assertThrows(IOException::class.java) { yandexMp3Url(xml.replace("<s>xyz_1</s>", "")) }
    }

    @Test fun takesTokenOnlyFromYandexMusicRedirect() {
        val token = "y0_AgAAAAAABCDEFGHIJKLMNOP-qrs"
        assertEquals(token, yandexToken("https://music.yandex.ru/#access_token=$token&token_type=bearer&expires_in=31535645"))
        assertNull(yandexToken("https://evil.example/#access_token=$token"))
        assertNull(yandexToken("http://music.yandex.ru/#access_token=$token"))
        assertNull(yandexToken("https://music.yandex.ru/?access_token=$token"))
        assertNull(yandexToken("https://music.yandex.ru/#access_token=short"))
    }

    @Test fun signsLyricsRequestsLikeTheApp() {
        assertEquals("PFye+yzcm5Z8NVmAiTKNtWKUN32UMt7+iML/1CZnY7Q=", yandexLyricsSign("38633706", 1_700_000_003))
    }

    @Test fun mergesOwnAndLikedPlaylists() {
        val own = JSONArray("""[{"uid":5,"kind":1001,"title":"Мой","trackCount":3},{"uid":5,"kind":7,"title":" "}]""")
        val liked = JSONArray("""[{"type":"playlist","playlist":{"owner":{"uid":9},"kind":3,"title":"Чужой","trackCount":10}},
            {"type":"playlist","playlist":{"uid":5,"kind":1001,"title":"Мой"}}]""")
        assertEquals(listOf(Playlist("5:1001", "Мой", 3, null), Playlist("9:3", "Чужой", 10, null)), parseYandexPlaylists(own, liked))
    }

    @Test fun readsPlaylistPictureOrFirstMosaicCover() {
        val own = JSONArray("""[
            {"uid":5,"kind":1,"title":"Своя","cover":{"type":"pic","uri":"avatars.yandex.net/get-music-user-playlist/1/a/%%?17"}},
            {"uid":5,"kind":2,"title":"Мозаика","cover":{"type":"mosaic","itemsUri":["music-avatars.music.yandex.net/get-music-content/2/b/%%","x/%%"]}},
            {"uid":5,"kind":3,"title":"Без обложки","cover":{"type":"mosaic"},"ogImage":"avatars.yandex.net/get-music-content/3/c/%%"},
            {"uid":5,"kind":4,"title":"Пустой"}]""")
        assertEquals(listOf(
            "https://avatars.yandex.net/get-music-user-playlist/1/a/400x400?17",
            "https://music-avatars.music.yandex.net/get-music-content/2/b/400x400",
            "https://avatars.yandex.net/get-music-content/3/c/400x400",
            null,
        ), parseYandexPlaylists(own, JSONArray()).map { it.cover })
    }
}
