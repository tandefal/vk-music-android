package local.vkprototype.ymusic

import local.vkprototype.modules.MusicService
import local.vkprototype.modules.Playlist
import local.vkprototype.modules.parseOriginals
import local.vkprototype.modules.service
import local.vkprototype.modules.serviceId
import local.vkprototype.vkweb.ListHead
import local.vkprototype.vkweb.MusicArtist
import local.vkprototype.vkweb.MusicCard
import local.vkprototype.vkweb.MusicListKey
import local.vkprototype.vkweb.MusicSource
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

    @Test fun aTrackNamesTheArtistsThatHaveAPage() {
        // The ids come as numbers and as strings.
        val artists = JSONArray("""[{"id":10946087,"name":"CUPSIZE"},{"id":"36800","name":" Linkin Park "},{"name":"Без страницы"},{"id":0,"name":"Ноль"},{"id":5,"name":""}]""")
        val row = parseYandexTrack(JSONObject(track.toString()).put("artists", artists), 0)!!
        assertEquals("CUPSIZE, Linkin Park, Без страницы, Ноль", row.artist)
        assertEquals(listOf(MusicArtist("10946087", "CUPSIZE"), MusicArtist("36800", "Linkin Park")), row.artists)
        assertEquals(emptyList<MusicArtist>(), parseYandexTrack(track, 0)!!.artists)
    }

    // What the base had on 2026-12-26 of FACE, who has nothing left at Yandex Music, and of an album with one track left there.
    private val base = parseOriginals("""{"sources":[{
        "tracks":{
            "600000001000085":{"artists":[{"id":5330511,"name":"FACE"}],"title":"Forever Young"},
            "600000001000093":{"artists":[{"id":5330511,"name":"FACE"}],"title":"БУРГЕР"},
            "600000001000045":{"artists":[{"id":10946087,"name":"CUPSIZE"}],"title":"лиза, настя"},
            "110945085":{"artists":[{"id":10946087,"name":"CUPSIZE"},{"id":8176408,"name":"17 SEVENTEEN"}],"title":"Папик"},
            "110945089":{"artists":[{"id":10946087,"name":"CUPSIZE"}],"title":"Вирус"},
            "142464338":{"artists":[{"id":10946087,"name":"CUPSIZE"}],"title":"лиза, настя"},
            "600000001000211":{"artists":[{"id":3879764,"name":"kizaru"}],"title":"Удалённый"}
        },
        "albums":{
            "2000000008":{"artists":[{"id":5330511,"name":"FACE"}],"coverUri":"s3.spb.sprinthost.ru/b/covers/2000000008.jpg","releaseDate":"2016-03-07T00:00:00+03:00","title":"VLONE","volumes":[[{"id":"600000001000085"}]]},
            "2000000012":{"artists":[{"id":5330511,"name":"FACE"}],"coverUri":"s3.spb.sprinthost.ru/b/covers/2000000012.jpg","releaseDate":"2017-06-07T00:00:00+03:00","title":"БУРГЕР","volumes":[[{"id":"600000001000093"}]]},
            "2000000030":{"artists":[{"id":3879764,"name":"kizaru"}],"releaseDate":"2020-01-01T00:00:00+03:00","title":"Удалённый альбом","volumes":[[{"id":"600000001000211"}]]},
            "24720439":{"artists":[{"id":10946087,"name":"CUPSIZE"}],"coverUri":"s3.spb.sprinthost.ru/b/covers/2000000004.png","releaseDate":"2023-01-27T00:00:00+03:00","title":"Еби меня, малышка",
                "volumes":[[{"id":"110945085"},{"id":"600000001000045"},{"id":"110945088"},{"id":"110945089"}]]},
            "12760903":{"volumes":[[{"id":"73486485"},{"id":"600000001000211"}]]}
        },
        "artists":{"5330511":{"__fckCensor":{"popular":["600000001000093"]}}},
        "tracksStorages":[{"urlTemplate":"s3.spb.sprinthost.ru/b/tracks/%%","trackIds":[600000001000085,600000001000093,600000001000045,600000001000211,110945085]}]}]}""", "")
    private fun albums(ids: YandexIds) = ids.head!!.cards.map { Triple(it.list!!.query, it.title, it.note) }

    @Test fun anArtistWithNothingLeftHasTheTracksAndAlbumsOfTheBase() {
        val answer = JSONObject("""{"artist":{"id":"5330511","name":"FACE","cover":{"type":"from-artist-photos","uri":"avatars.yandex.net/get-music-content/4716681/130980d9.p.5330511/%%"},
            "counts":{"tracks":0}},"tracks":[]}""")
        val page = parseYandexArtist("5330511", answer, JSONArray(), base)
        assertEquals(listOf("600000001000093", "600000001000085"), page.ids)
        assertEquals("FACE", page.head?.title)
        assertEquals("https://avatars.yandex.net/get-music-content/4716681/130980d9.p.5330511/400x400", page.head?.cover)
        assertEquals(listOf(Triple("2000000012", "БУРГЕР", "2017"), Triple("2000000008", "VLONE", "2016")), albums(page))

        // Switched off, the base adds nothing.
        val off = parseYandexArtist("5330511", answer, JSONArray(), null)
        assertEquals(emptyList<String>(), off.ids)
        assertEquals(emptyList<Any>(), albums(off))
    }

    @Test fun anArtistWithAPartLeftHasTheRemovedTracksFirstAndTheAlbumsByYear() {
        val answer = JSONObject("""{"artist":{"id":"3879764","name":"kizaru"},"tracks":["129138833","73486485"]}""")
        val given = JSONArray("""[
            {"id":43866796,"title":"CA${'$'}HEY","version":"Deluxe","year":2026,"coverUri":"avatars.yandex.net/get-music-content/2/b/%%"},
            {"id":12760903,"title":"BORN TO TRAP","year":2020,"coverUri":"avatars.yandex.net/get-music-content/1/a/%%"},
            {"id":9532211,"title":"SAY NO MO","year":2019}]""")
        val page = parseYandexArtist("3879764", answer, given, base)
        assertEquals(listOf("600000001000211", "129138833", "73486485"), page.ids)
        assertEquals(listOf(Triple("43866796", "CA\$HEY (Deluxe)", "2026"), Triple("12760903", "BORN TO TRAP", "2020"),
            Triple("2000000030", "Удалённый альбом", "2020"), Triple("9532211", "SAY NO MO", "2019")), albums(page))
        // The base has no picture of an album Yandex Music still has.
        assertEquals("https://avatars.yandex.net/get-music-content/1/a/400x400", page.covers["600000001000211"])
        assertEquals(listOf("129138833", "73486485"), parseYandexArtist("3879764", answer, given, null).ids)
        // The albums did not load.
        assertEquals(listOf("2000000030"), albums(parseYandexArtist("3879764", answer, null, base)).map { it.first })
    }

    @Test fun aTrackUploadedAgainBySomeoneElseHasItsTrueTitleAndArtists() {
        fun at(id: Int, title: String) = JSONObject("""{"id":$id,"title":"$title","available":true,"durationMs":101000,"artists":[
            {"id":21,"name":"tkzwsize"},{"id":22,"name":"tgg1xenyasha"},{"id":23,"name":"Erun"}]}""")
        val row = parseYandexTrack(at(110945085, "Папик"), 0, base)!!
        assertEquals("CUPSIZE, 17 SEVENTEEN", row.artist)
        assertEquals(listOf(MusicArtist("10946087", "CUPSIZE"), MusicArtist("8176408", "17 SEVENTEEN")), row.artists)
        // The base has no file of this one and knows its names all the same.
        val other = parseYandexTrack(at(142464338, "Лиза, Настя"), 0, base)!!
        assertEquals("лиза, настя" to "CUPSIZE", other.title to other.artist)

        val off = parseYandexTrack(at(110945085, "Папик"), 0, null)!!
        assertEquals("tkzwsize, tgg1xenyasha, Erun", off.artist)
        assertEquals(listOf("21", "22", "23"), off.artists.map { it.id })
    }

    @Test fun anArtistHasTheTracksThatAreUnderOtherNamesAtYandexMusic() {
        val answer = JSONObject("""{"artist":{"id":"10946087","name":"CUPSIZE"},"tracks":["128462878","110945089"]}""")
        val page = parseYandexArtist("10946087", answer, JSONArray(), base)
        // «Вирус» is in the list of Yandex Music and stays at its place there; of «лиза, настя» the base has the track itself.
        assertEquals(listOf("110945085", "600000001000045", "128462878", "110945089"), page.ids)
        assertEquals(listOf("128462878", "110945089"), parseYandexArtist("10946087", answer, JSONArray(), null).ids)
    }

    @Test fun anAlbumIsBackInItsOrderAndWhatYandexHasAddedComesLast() {
        val answer = JSONObject("""{"id":24720439,"title":"Censored","year":2023,"coverUri":"avatars.yandex.net/get-music-content/17659240/6634021c.a.24720439-4/%%",
            "trackCount":2,"volumes":[[{"id":"110945089","title":"Вирус"}],[{"id":42,"title":"Новая"}]]}""")
        val page = parseYandexAlbum(answer, base.album("24720439"))
        assertEquals(listOf("110945085", "600000001000045", "110945088", "110945089", "42"), page.ids)
        assertEquals(ListHead("Еби меня, малышка", "https://s3.spb.sprinthost.ru/b/covers/2000000004.png"), page.head)

        val off = parseYandexAlbum(answer, null)
        assertEquals(listOf("110945089", "42"), off.ids)
        assertEquals(ListHead("Censored", "https://avatars.yandex.net/get-music-content/17659240/6634021c.a.24720439-4/400x400"), off.head)
        // Of an album without a track left Yandex Music is not asked.
        assertEquals(listOf("600000001000093"), parseYandexAlbum(null, base.album("2000000012")).ids)
        // The base leaves out the picture of an album Yandex Music has, also for the removed tracks in it.
        val cover = "https://avatars.yandex.net/get-music-content/1/a/400x400"
        val trap = parseYandexAlbum(JSONObject("""{"title":"BORN TO TRAP","coverUri":"avatars.yandex.net/get-music-content/1/a/%%"}"""), base.album("12760903"))
        assertEquals(ListHead("BORN TO TRAP", cover), trap.head)
        assertEquals(cover, trap.covers["600000001000211"])
    }

    @Test fun aSearchBringsTracksAndArtistsAndWhatTheBaseAdds() {
        val answer = JSONObject().put("tracks", JSONObject().put("results", JSONArray().put(track).put(JSONObject(track.toString()).put("id", 124).put("available", false))))
            .put("artists", JSONObject().put("results", JSONArray("""[{"id":999,"name":"Face","cover":{"uri":"avatars.yandex.net/get-music-content/9/f/%%"},"counts":{"tracks":3}},{"name":"Без номера"}]""")))
        val page = parseYandexSearch("face", answer, base)
        assertEquals(listOf("ym:123", "ym:600000001000085", "ym:600000001000093"), page.rows.map { it.key })
        assertEquals(listOf(0, 1, 2), page.rows.map { it.index })
        assertNull(page.nextPage)
        val shown = MusicCard(MusicListKey(MusicSource.ARTIST, "999"), "Face", "Исполнитель", "https://avatars.yandex.net/get-music-content/9/f/400x400")
        assertEquals(listOf(MusicListKey(MusicSource.ARTIST, "5330511"), shown.list), page.head?.cards?.map { it.list })
        assertEquals(shown, page.head?.cards?.last())
        assertEquals(listOf("ym:600000001000093", "ym:123"), parseYandexSearch("бургер", answer, base).rows.map { it.key })

        val off = parseYandexSearch("face", answer, null)
        assertEquals(listOf("ym:123"), off.rows.map { it.key })
        assertEquals(listOf(shown), off.head?.cards)
        // An artist Yandex Music shows itself is not there twice.
        val known = JSONObject("""{"artists":{"results":[{"id":5330511,"name":"FACE"}]}}""")
        assertEquals(1, parseYandexSearch("face", known, base).head?.cards?.size)
        assertEquals(emptyList<Any>(), parseYandexSearch("тишина", JSONObject("{}"), base).rows)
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
