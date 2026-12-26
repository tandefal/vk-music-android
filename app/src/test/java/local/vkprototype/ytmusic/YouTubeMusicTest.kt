package local.vkprototype.ytmusic

import local.vkprototype.modules.Lyrics
import local.vkprototype.modules.MusicService
import local.vkprototype.modules.Playlist
import local.vkprototype.modules.ServiceLoginRequired
import local.vkprototype.modules.ServiceRefusal
import local.vkprototype.modules.service
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI

private const val ID = "BL-aIpCLWnU"
private const val COOKIES = "SID=g.a000; SAPISID=abc/DEF; __Secure-3PAPISID=other"
private const val CLOSED_PAGE = "<title>YouTube Music is not available in your area</title>"

/** The answers are cut from ones that open projects recorded in 2022–2026, with made-up links. */
class YouTubeMusicTest {
    private val artist = """"navigationEndpoint":{"browseEndpoint":{"browseId":"UCEdZAdnnKqbaHOlv8nM6OtA",
        "browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_ARTIST"}}}}"""

    private val foundSong = """{"musicResponsiveListItemRenderer":{"flexColumns":[
        {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Black Mamba"}]}}},
        {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"aespa",$artist},{"text":" • "},{"text":"Black Mamba"},
            {"text":" • "},{"text":"2:55"}]}}},
        {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"262M plays"}]}}}],
        "playlistItemData":{"videoId":"$ID"},"thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[
            {"url":"https://lh3.googleusercontent.com/MOL4_Ula9=w60-h60-l90-rj","width":60},
            {"url":"https://lh3.googleusercontent.com/MOL4_Ula9=w120-h120-l90-rj","width":120}]}}}}}"""

    private fun chartSong(id: String = "7p2hYjsNIg8", more: String = "") = """{"musicResponsiveListItemRenderer":{"flexColumns":[
        {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"MVLAN"}]}}},
        {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"YOVNGCHIMI",$artist},{"text":" & "},{"text":"JC Reyes",$artist}]}}},
        {"musicResponsiveListItemFlexColumnRenderer":{"text":{}}}],
        "fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":{"runs":[{"text":"3:35"}]}}}],
        "playlistItemData":{"videoId":"$id"}$more,"thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[
            {"url":"https://i.ytimg.com/vi/7p2hYjsNIg8/sddefault.jpg?sqp=-oaym&rs=AMzJL3l","width":400}]}}}}}"""

    private fun found(rows: String, more: String = "") = """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":
        {"content":{"sectionListRenderer":{"contents":[{"musicShelfRenderer":{"contents":[$rows]$more}}]}}}}]}}}"""

    private fun playlist(rows: String) = """{"contents":{"twoColumnBrowseResultsRenderer":{"secondaryContents":{"sectionListRenderer":
        {"contents":[{"musicPlaylistShelfRenderer":{"contents":[$rows]}},{"musicShelfRenderer":{"contents":[$foundSong]}}]}}}}}"""

    private fun tile(browse: String, title: String, subtitle: String) = """{"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"$title",
        "navigationEndpoint":{"browseEndpoint":{"browseId":"$browse"}}}]},"subtitle":{"runs":[$subtitle]},"thumbnailRenderer":
        {"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"https://yt3.googleusercontent.com/4MPPXGb=s576"}]}}}}}"""

    private fun queued(id: String, title: String, more: String = "") = """{"playlistPanelVideoRenderer":{"videoId":"$id",
        "title":{"runs":[{"text":"$title"}]},"lengthText":{"runs":[{"text":"3:30"}]},"longBylineText":{"runs":[
            {"text":"TAEYEON",$artist},{"text":" • "},{"text":"My Voice"},{"text":" • "},{"text":"2017"}]},
        "thumbnail":{"thumbnails":[{"url":"https://lh3.googleusercontent.com/3MyOm=w544-h544-l90-rj"}]}$more}}"""

    private fun queue(rows: String, next: String = """{"nextRadioContinuationData":{"continuation":"CAES%3D"}}""") =
        """{"contents":{"singleColumnMusicWatchNextResultsRenderer":{"x":[{"playlistPanelRenderer":
        {"contents":[$rows],"continuations":[$next]}}]}}}"""

    private fun format(itag: Int, type: String, link: String = "", more: String = "") = """{"itag":$itag,"mimeType":"$type",
        "bitrate":130268,"contentLength":"2640283","approxDurationMs":"163096"$more,
        "url":"https://rr1---sn-x.googlevideo.com/videoplayback?expire=1700000000&itag=$itag$link"}"""

    private fun player(audio: String, video: String = "", id: String = ID, details: String = "") = """{"playabilityStatus":{"status":"OK"},
        "videoDetails":{"videoId":"$id"$details},"streamingData":{"adaptiveFormats":[$audio],"formats":[$video]}}"""

    @Test fun readsFoundSongs() {
        val next = ""","continuations":[{"nextContinuationData":{"continuation":"Eq0D%3D%3D"}}]"""
        val page = parseYouTubeList(JSONObject(found(foundSong, next)), "musicShelf")
        val row = page.rows.single()
        assertEquals("yt:$ID", row.key)
        assertEquals(MusicService.YOUTUBE, row.service)
        assertEquals("Black Mamba", row.title)
        assertEquals("aespa", row.artist)
        assertEquals("2:55", row.duration)
        assertEquals(175_000L, row.durationMs)
        assertEquals("https://lh3.googleusercontent.com/MOL4_Ula9=w400-h400-l90-rj", row.cover)
        assertEquals("Eq0D%3D%3D", page.next)
    }

    @Test fun readsPlaylistWithoutWithdrawnTracksAndSuggestions() {
        val grey = chartSong("cJaGsk3e5ME", ""","musicItemRendererDisplayPolicy":"MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT"""")
        val rows = listOf(grey, chartSong(), chartSong(), chartSong("../evil"), chartSong("dQw4w9WgXcQ").replace("i.ytimg.com", "evil.example"))
        val page = parseYouTubeList(JSONObject(playlist(rows.joinToString(","))), "musicPlaylistShelf")
        assertEquals(listOf("yt:7p2hYjsNIg8", "yt:dQw4w9WgXcQ"), page.rows.map { it.key })
        val row = page.rows.first()
        assertEquals(1, row.index)
        assertEquals("YOVNGCHIMI, JC Reyes", row.artist)
        assertEquals(215_000L, row.durationMs)
        // The address of a video frame is signed together with its size.
        assertEquals("https://i.ytimg.com/vi/7p2hYjsNIg8/sddefault.jpg?sqp=-oaym&rs=AMzJL3l", row.cover)
        assertNull(page.rows.last().cover)
        assertNull(page.next)
    }

    @Test fun findsNextPageOfPlaylist() {
        val vote = """{"continuationCommand":{"token":"VOTE","request":"CONTINUATION_REQUEST_TYPE_WATCH"}}"""
        val more = """{"continuationCommand":{"token":"4qmFsg%3D","request":"CONTINUATION_REQUEST_TYPE_BROWSE"}}"""
        fun page(last: String) = parseYouTubeList(JSONObject("""{"onResponseReceivedActions":[{"appendContinuationItemsAction":
            {"continuationItems":[${chartSong()}$last]}}]}"""), "musicPlaylistShelf")
        assertEquals("4qmFsg%3D", page(""",{"continuationItemRenderer":{"continuationEndpoint":$more}}""").next)
        assertEquals("4qmFsg%3D",
            page(""",{"continuationItemRenderer":{"continuationEndpoint":{"commandExecutorCommand":{"commands":[$vote,$more]}}}}""").next)
        assertEquals(listOf("yt:7p2hYjsNIg8"), page("").rows.map { it.key })
        assertNull(page("").next)
        // A page without rows ends the list, whatever token comes with it.
        val empty = found("", ""","continuations":[{"nextContinuationData":{"continuation":"AA"}}]""")
        assertNull(parseYouTubeList(JSONObject(empty), "musicShelf").next)
    }

    @Test fun readsQueueWithoutVideosOfItsSongs() {
        val pair = """{"playlistPanelVideoWrapperRenderer":{"primaryRenderer":${queued("7nigXQS1Xb0", "INVU")},
            "counterpart":[{"counterpartRenderer":${queued("AbZH7XWDW_k", "INVU")}}]}}"""
        val gone = queued("aaaaaaaaaaa", "Gone", ""","unplayableText":{}""")
        val page = parseYouTubeQueue(JSONObject(queue("$pair,${queued("u1uvv_yKhH8", "Fine")},$gone")))
        assertEquals(listOf("yt:7nigXQS1Xb0", "yt:u1uvv_yKhH8"), page.rows.map { it.key })
        assertEquals("TAEYEON", page.rows[1].artist)
        assertEquals("3:30", page.rows[1].duration)
        assertEquals("https://lh3.googleusercontent.com/3MyOm=w400-h400-l90-rj", page.rows[1].cover)
        assertEquals("CAES%3D", page.next)
    }

    @Test fun readsPlaylistTiles() {
        val tiles = listOf(
            """{"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"New playlist"}]}}}""",
            tile("VLPL4fGSI1pDJn61unMfmrUSz68RT8IFFnks", "Top 100", """{"text":"Chart"},{"text":" • "},{"text":"YouTube Music"}"""),
            tile("VLPLw3RMAeQjSF", "Дорога", """{"text":"Владелец"},{"text":" • "},{"text":"1 062 трека"}"""),
            tile("MPREb_OpHWHwyNOuY", "Album", "")).joinToString(",")
        val cover = "https://yt3.googleusercontent.com/4MPPXGb=s576"
        assertEquals(listOf(
            Playlist("PL4fGSI1pDJn61unMfmrUSz68RT8IFFnks", "Top 100", null, cover),
            Playlist("PLw3RMAeQjSF", "Дорога", 1062, cover),
        ), parseYouTubePlaylists(JSONObject("""{"contents":[{"gridRenderer":{"items":[$tiles]}}]}""")))
    }

    @Test fun readsLyricsWithAndWithoutTimes() {
        val timed = JSONObject("""{"timedLyricsModel":{"lyricsData":{"timedLyricsData":[{"lyricLine":"♪","cueRange":{"endTimeMilliseconds":"1200"}},
            {"lyricLine":"First line","cueRange":{"startTimeMilliseconds":"1200","endTimeMilliseconds":"3400"}},{"lyricLine":"Last line"}]}}}""")
        assertEquals(Lyrics(listOf(Lyrics.Line("♪", 0), Lyrics.Line("First line", 1_200), Lyrics.Line("Last line", 1_200))), parseYouTubeLyrics(timed))
        val plain = JSONObject("""{"contents":[{"musicDescriptionShelfRenderer":{"description":{"runs":[{"text":"First line\r\nSecond line"}]},
            "footer":{"runs":[{"text":"Source: Musixmatch"}]}}}]}""")
        assertEquals(Lyrics(listOf(Lyrics.Line("First line"), Lyrics.Line("Second line"))), parseYouTubeLyrics(plain))
        assertNull(parseYouTubeLyrics(JSONObject("""{"contents":[{"messageRenderer":{}}]}""")))
    }

    @Test fun picksOriginalAacWithPlainLink() {
        val dub = format(140, "audio/mp4", "&dub", ""","audioTrack":{"audioIsDefault":false}""")
        val levelled = format(140, "audio/mp4", "&drc", ""","isDrc":true""")
        val opus = format(251, "audio/webm")
        fun itag(audio: String, video: String = "") = pickYouTubeAudio(JSONObject(player(audio, video)), ID).getInt("itag")
        val all = listOf(dub, levelled, opus, format(137, "video/mp4"), format(140, "audio/mp4", "&best")).joinToString(",")
        assertTrue(pickYouTubeAudio(JSONObject(player(all)), ID).getString("url").endsWith("&best"))
        assertEquals(251, itag("$dub,$opus"))
        assertEquals(251, itag("${format(139, "audio/mp4").replace("130268", "48894")},$opus"))
        // A link that must be deciphered first, or that another host serves, is as good as none.
        assertEquals(251, itag("${format(140, "audio/mp4", "&n=AbCd")},$opus"))
        assertEquals(251, itag("${format(140, "audio/mp4").replace("googlevideo.com", "evil.example")},$opus"))
        assertEquals(251, itag("""{"itag":140,"mimeType":"audio/mp4","signatureCipher":"s=x&url=y"},$opus"""))
        assertEquals(18, itag(format(137, "video/mp4"), format(18, "video/mp4")))
        assertThrows(ServiceRefusal::class.java) { itag(format(137, "video/mp4")) }
    }

    @Test fun tellsRefusedGuestFromClosedVideo() {
        fun refusal(answer: String) = assertThrows(IOException::class.java) { pickYouTubeAudio(JSONObject(answer), ID) } is ServiceRefusal
        fun status(status: String, reason: String, more: String = "") =
            """{"playabilityStatus":{"status":"$status","reason":"$reason"$more},"videoDetails":{"videoId":"$ID"}}"""
        assertTrue(refusal(status("LOGIN_REQUIRED", "Sign in to confirm you’re not a bot")))
        assertTrue(refusal(status("UNPLAYABLE", "Video unavailable", ""","errorScreen":{"playerErrorMessageRenderer":
            {"subreason":{"simpleText":"This content isn't available, try again later."}}}""")))
        assertTrue(refusal(player(format(140, "audio/mp4"), id = "aQvGIIdgFDM")))
        assertFalse(refusal(status("LOGIN_REQUIRED", "Sign in to confirm your age")))
        assertFalse(refusal(status("LOGIN_REQUIRED", "Please sign in")))
        assertFalse(refusal(status("LOGIN_REQUIRED", "This video is private")))
        assertFalse(refusal(status("ERROR", "This video is unavailable")))
        assertFalse(refusal(player("", details = ""","isLive":true""")))
    }

    @Test fun takesCookiesOnlyFromYouTube() {
        assertEquals(COOKIES, youtubeCookie("https://www.youtube.com/", COOKIES))
        assertEquals("a=b; __Secure-3PAPISID=x", youtubeCookie("https://www.youtube.com/?cbrd=1", "a=b; __Secure-3PAPISID=x"))
        assertNull(youtubeCookie("https://accounts.google.com/ServiceLogin?continue=https://www.youtube.com/", COOKIES))
        assertNull(youtubeCookie("https://www.youtube.com.evil.example/", COOKIES))
        assertNull(youtubeCookie("http://www.youtube.com/", COOKIES))
        assertNull(youtubeCookie("https://www.youtube.com/", "SOCS=CAI; SAPISID="))
        assertNull(youtubeCookie("https://www.youtube.com/", "$COOKIES\r\nX: y"))
        assertNull(youtubeCookie("https://www.youtube.com/", null))
        assertEquals("SAPISIDHASH 1700000000_5fd5d7d359feeca62c40f4787443c839988983b5", youtubeSignature(COOKIES, 1_700_000_000))
    }

    /** A connection that hands the request over and answers from memory. */
    private class FakeConnection(uri: URI, private val reply: (FakeConnection) -> Pair<Int, String>) : HttpURLConnection(uri.toURL()) {
        private val output = ByteArrayOutputStream()
        private val answer by lazy { reply(this) }
        val address = uri.toString()
        val sent get() = JSONObject(output.toString("UTF-8"))
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getOutputStream() = output
        override fun getResponseCode() = answer.first
        override fun getInputStream() = answer.second.byteInputStream()
    }

    private val requests = mutableListOf<FakeConnection>()

    private fun requested(part: String) = requests.filter { part in it.address }

    /** Every new guest gets another name: guest1, guest2… */
    private fun youtube(cookie: String? = null, reply: (FakeConnection) -> Pair<Int, String>) = YouTubeMusicClient(cookie) { uri ->
        FakeConnection(uri) { request ->
            if ("/visitor_id" in request.address) 200 to """{"responseContext":{"visitorData":"guest${requested("/visitor_id").size}"}}"""
            else reply(request)
        }.also(requests::add)
    }

    private fun ordinaryFound() = """{"contents":[{"videoRenderer":{"videoId":"7p2hYjsNIg8","title":{"simpleText":"Song"},"ownerText":{"simpleText":"Artist"},"lengthText":{"simpleText":"3:15"}}},{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"Eq0D%3D%3D"}}}}]}"""
    @Test fun refusedGuestComesBackAsNextApp() {
        val stream = youtube { request ->
            when (request.url.host) {
                "www.youtube.com" -> 200 to player(format(140, "audio/mp4", "&cut"))
                "youtubei.googleapis.com" -> 200 to player(format(140, "audio/mp4", "&whole"))
                else -> (if ("&cut" in request.address) 403 else 206) to ""
            }
        }.stream(ID)
        assertTrue(stream.uri.toString().endsWith("&whole"))
        assertTrue(stream.userAgent.startsWith("com.google.visionos.youtube/"))
        assertEquals(163_096L, stream.duration)
        assertEquals("yt:$ID:140", stream.cacheKey)
        assertEquals(131_072L, stream.partBytes)
        assertFalse(stream.picture)
        assertEquals(listOf("guest1", "guest2"), requested("/player").map { it.getRequestProperty("X-Goog-Visitor-Id") })
        assertEquals(listOf("guest1", "guest2"), requested("/player")
            .map { it.sent.getJSONObject("context").getJSONObject("client").getString("visitorData") })
        assertEquals(setOf("bytes=1100000-1165535"), requested("/videoplayback").map { it.getRequestProperty("Range") }.toSet())
    }

    @Test fun takesSoundOfVideoFileWhenNothingElseIsLeft() {
        val stream = youtube { request ->
            when {
                "/videoplayback" in request.address -> 416 to ""
                "IOS_PRODUCER" in request.sent.toString() -> 200 to player("", format(18, "video/mp4"))
                else -> 400 to ""
            }
        }.stream(ID)
        assertTrue(stream.picture)
        assertEquals("yt:$ID:18", stream.cacheKey)
    }

    @Test fun exhaustedConfigurationsAreNotMistakenForServerRefusal() {
        val client = youtube { request ->
            if ("/videoplayback" in request.address) throw YouTubeConfigurationUnavailable()
            else 200 to player(format(140, "audio/mp4"))
        }
        val error = assertThrows(YouTubeConfigurationUnavailable::class.java) { client.stream(ID) }
        assertEquals(YouTubeConfigurationUnavailable.MESSAGE, error.message)
        assertFalse(local.vkprototype.playback.trackFault(error))
        assertTrue(YouTubeConfigurationUnavailable.inChain(IOException("wrapped", error)))
        assertEquals(1, requested("/player").size)
    }

    @Test fun connectionProgressBelongsToOnePlayback() {
        val first = YouTubeConnectionProgress()
        val second = YouTubeConnectionProgress()
        first.checking(2, 6)
        assertTrue(first.attempt.value!!.contains("2 из 6"))
        assertNull(second.attempt.value)
        second.checking(1, 3)
        first.clear()
        assertNull(first.attempt.value)
        assertTrue(second.attempt.value!!.contains("1 из 3"))
        second.clear()
        assertNull(second.attempt.value)
    }

    @Test fun firstReasonStandsWhenNoAppGetsAudio() {
        val age = """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm your age"}}"""
        val client = youtube { (if ("VISIONOS" in it.sent.toString()) 200 else 403) to age }
        assertFalse(assertThrows(IOException::class.java) { client.stream(ID) } is ServiceRefusal)
        assertEquals(3, requested("/player").size)
        assertThrows(ServiceRefusal::class.java) { youtube { 403 to "" }.stream(ID) }
        requests.clear()
        assertThrows(SocketTimeoutException::class.java) { youtube { throw SocketTimeoutException() }.stream(ID) }
        assertEquals(1, requested("/player").size)
    }

    @Test fun accountSignsOnlyItsOwnRequests() {
        val client = youtube(COOKIES) { request ->
            when {
                "/player" in request.address -> 200 to player(format(140, "audio/mp4"))
                "/search" in request.address -> 200 to ordinaryFound()
                else -> 206 to ""
            }
        }
        client.stream(ID)
        client.search("aespa", null)
        assertEquals(5, requests.size)
        for (request in requests) {
            assertFalse("SAPISID" in request.getRequestProperty("Cookie").orEmpty())
            assertNull(request.getRequestProperty("Authorization"))
        }
        requests.clear()
        youtube(COOKIES) { 200 to "{}" }.like(ID, add = false)
        val like = requests.single()
        assertTrue(like.address.contains("/like/removelike?"))
        assertEquals(ID, like.sent.getJSONObject("target").getString("videoId"))
        assertEquals(COOKIES, like.getRequestProperty("Cookie"))
        assertTrue(like.getRequestProperty("Authorization").startsWith("SAPISIDHASH "))
    }

    @Test fun asksToSignInOnlyForTheAccount() {
        val guest = """{"responseContext":{"serviceTrackingParams":[{"service":"GFEEDBACK","params":[{"key":"logged_in","value":"0"}]}]}}"""
        val name = guest.replace("\"0\"", "\"1\"").dropLast(1) + ""","actions":[{"openPopupAction":{"popup":{"multiPageMenuRenderer":{"header":
            {"activeAccountHeaderRenderer":{"accountName":{"runs":[{"text":"Имя"}]}}}}}}}]}"""
        assertEquals("Имя", youtube(COOKIES) { 200 to name }.account())
        assertThrows(ServiceLoginRequired::class.java) { youtube(COOKIES) { 200 to guest }.account() }
        assertThrows(ServiceLoginRequired::class.java) { youtube(COOKIES) { 401 to "" }.playlist("LL", null) }
        requests.clear()
        assertThrows(ServiceLoginRequired::class.java) { youtube { 200 to "{}" }.playlists() }
        assertThrows(ServiceLoginRequired::class.java) { youtube { 200 to "{}" }.playlist("LL", null) }
        assertEquals(0, requests.size)
        // A guest request that fails must not sign the account out.
        assertFalse(assertThrows(IOException::class.java) { youtube(COOKIES) { 401 to "" }.search("aespa", null) } is ServiceLoginRequired)
    }

    @Test fun tellsClosedCountryFromEmptySearch() {
        fun search(page: String) = youtube { 200 to if ("/youtubei/" in it.address) "{}" else page }.search("aespa", null)
        assertEquals("YouTube недоступен в текущем регионе",
            assertThrows(ServiceRefusal::class.java) { search(CLOSED_PAGE) }.message)
        assertEquals(0, search("<title>YouTube Music</title>").rows.size)
    }

    @Test fun refusedGuestIsReplacedForTheNextSearch() {
        val client = youtube { if (requested("/search").size == 1) 403 to "" else 200 to ordinaryFound() }
        assertThrows(ServiceRefusal::class.java) { client.search("aespa", null) }
        assertEquals(1, client.search("aespa", null).rows.size)
        assertEquals(listOf("guest1", "guest2"), requested("/search").map { it.getRequestProperty("X-Goog-Visitor-Id") })
    }

    @Test fun refusedAppLeavesTheGuestOfTheListsAlone() {
        val client = youtube { if ("/search" in it.address) 200 to ordinaryFound() else 403 to "" }
        client.search("aespa", null)
        assertThrows(ServiceRefusal::class.java) { client.stream(ID) }
        client.search("aespa", "Eq0D%3D%3D")
        assertEquals(listOf("guest1", "guest1"), requested("/search").map { it.getRequestProperty("X-Goog-Visitor-Id") })
    }

    @Test fun ordinarySearchAndPagination() {
        val client = youtube { 200 to ordinaryFound() }
        val first = client.search("aespa", null)
        assertEquals(listOf("yt:7p2hYjsNIg8"), first.rows.map { it.key })
        assertEquals("Eq0D%3D%3D", first.next)
        assertEquals("www.youtube.com", requested("/search").single().url.host)
        assertEquals("WEB", requested("/search").single().sent.getJSONObject("context").getJSONObject("client").getString("clientName"))
        client.search("aespa", first.next)
        assertEquals("Eq0D%3D%3D", requested("/search").last().sent.getString("continuation"))
        assertThrows(IOException::class.java) { client.search("aespa", "x&key=y") }
    }

    @Test fun ordinaryPlaylistSkipsUnavailableAndLive() {
        val answer = JSONObject("""{"contents":[{"playlistVideoRenderer":{"videoId":"7p2hYjsNIg8","title":{"simpleText":"Song"},"lengthText":{"simpleText":"3:15"}}},
            {"playlistVideoRenderer":{"videoId":"u1uvv_yKhH8","isPlayable":false,"title":{"simpleText":"Removed"},"lengthText":{"simpleText":"3:15"}}},
            {"videoRenderer":{"videoId":"aQvGIIdgFDM","title":{"simpleText":"Live"}}}]}""")
        assertEquals(listOf("yt:7p2hYjsNIg8"), parseOrdinaryVideos(answer).rows.map { it.key })
    }

    @Test fun ordinaryGuestMixUsesVideoRadio() {
        val client = youtube { request ->
            200 to if ("/next" in request.address) queue(queued("u1uvv_yKhH8", "Fine")) else ordinaryFound()
        }
        val page = client.mix(null)
        assertEquals(listOf("yt:u1uvv_yKhH8"), page.rows.map { it.key })
        assertEquals("RD7p2hYjsNIg8", requested("/next").single().sent.getString("playlistId"))
        client.mix(page.next)
        assertEquals("CAES%3D", requested("/next").last().sent.getString("continuation"))
    }

    @Test fun ordinarySignedInMixUsesAccountOnlyForQueue() {
        val client = youtube(COOKIES) { request ->
            200 to if ("/next" in request.address) queue(queued("u1uvv_yKhH8", "Fine"), next = "") else ordinaryFound()
        }
        val page = client.mix(null)
        assertEquals(COOKIES, requested("/next").single().getRequestProperty("Cookie"))
        assertNull(requested("/search").single().getRequestProperty("Authorization"))
        client.mix(page.next)
        assertEquals("RDu1uvv_yKhH8", requested("/next").last().sent.getString("playlistId"))
    }

    @Test fun readsOrdinaryLibraryPageByPage() {
        fun tile(id: String) = """{"gridPlaylistRenderer":{"playlistId":"$id","title":{"simpleText":"$id"}}}"""
        val client = youtube(COOKIES) { request ->
            200 to if (request.sent.has("browseId")) """{"contents":[${tile("LL")},${tile("PLone")},{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"4qmF"}}}}],"responseContext":{"visitorData":"browser"}}"""
            else """{"contents":[${tile("PLtwo")}]}"""
        }
        assertEquals(listOf("PLone", "PLtwo"), client.playlists().map { it.id })
        assertEquals("FEplaylists", requested("/browse").first().sent.getString("browseId"))
        assertEquals(listOf(null, "browser"), requested("/browse").map { it.getRequestProperty("X-Goog-Visitor-Id") })
    }

    @Test fun ordinaryYouTubeDoesNotRequestMusicLyrics() {
        val client = youtube { error("No request expected") }
        assertNull(client.lyrics(ID))
        assertTrue(requests.isEmpty())
    }

    @Test fun transportHostIsolation() {
        assertTrue(YouTubeTransport.allowed(URI("https://www.youtube.com/youtubei/v1/search")))
        assertTrue(YouTubeTransport.isMedia(URI("https://rr1.googlevideo.com/videoplayback")))
        assertFalse(YouTubeTransport.allowed(URI("https://music.youtube.com/")))
        assertFalse(YouTubeTransport.allowed(URI("https://www.youtube.com.evil.example/")))
        assertFalse(YouTubeTransport.allowed(URI("https://vk.com/")))
        assertFalse(YouTubeTransport.allowed(URI("https://music.yandex.ru/")))
        assertFalse(YouTubeTransport.allowed(URI("http://www.youtube.com/")))
    }
    @Test fun loginProxyRoutesOnlyGoogleAndYouTubeDomains() {
        val rules = YouTubeTransport.loginProxyRules
        fun routed(host: String) = rules.any { rule ->
            if (rule.startsWith("*.")) host.endsWith(rule.drop(1)) else host == rule
        }
        for (host in listOf("accounts.google.com", "www.youtube.com", "music.youtube.com", "ssl.gstatic.com", "google.com", "www.recaptcha.net"))
            assertTrue(host, routed(host))
        for (host in listOf("vk.com", "vk.ru", "music.yandex.ru", "youtube.com.evil.example", "notgoogle.com"))
            assertFalse(host, routed(host))
        assertFalse(YouTubeTransport.allowed(URI("https://accounts.google.com/")))
    }

    @Test fun loginConnectAcceptsOnlyHttpsGoogleAndYouTube() {
        assertEquals("accounts.google.com", YouTubeLoginTunnel.connectHost("CONNECT accounts.google.com:443 HTTP/1.1"))
        assertEquals("www.youtube.com", YouTubeLoginTunnel.connectHost("CONNECT WWW.YouTube.COM:443 HTTP/1.0"))
        for (host in listOf("vk.com:443", "music.yandex.ru:443", "notgoogle.com:443", "youtube.com.evil.example:443",
            "accounts.google.com:80", "accounts.google.com:443/path", "user@accounts.google.com:443", "127.0.0.1:443"))
            assertNull(host, YouTubeLoginTunnel.connectHost("CONNECT $host HTTP/1.1"))
        assertNull(YouTubeLoginTunnel.connectHost("GET https://accounts.google.com/ HTTP/1.1"))
    }

    @Test fun vpnDisablesHydra() {
        assertFalse(YouTubeTransport.shouldUseByeDpi(true, true))
        assertTrue(YouTubeTransport.shouldUseByeDpi(false, true))
        assertFalse(YouTubeTransport.shouldUseByeDpi(false, false))
    }

    @Test fun onlyServerAnnouncedCdnIsUsed() {
        val original = URI("https://rr1---sn-one.googlevideo.com/videoplayback?mn=sn-one%2Csn-two&fvip=1&sig=a%2Bb%3D")
        val alternate = alternateYouTubeAudio(original)
        assertEquals("rr1---sn-two.googlevideo.com", alternate?.host)
        assertTrue(alternate?.rawQuery?.contains("sig=a%2Bb%3D") == true)
        assertNull(alternateYouTubeAudio(URI("https://r1.googlevideo.com/videoplayback?fvip=1&mn=sn-one%2Cevil.example")))
        assertNull(alternateYouTubeAudio(URI("https://evil.example/?fvip=1&mn=sn-one%2Csn-two")))
    }

    @Test fun missingOrInvalidDownloadedConfigurationsAreNotCountedAsDefaults() {
        assertEquals(0, ByeDpiConfigs.downloadedCount(null))
        assertEquals(0, ByeDpiConfigs.downloadedCount(""))
        assertEquals(0, ByeDpiConfigs.downloadedCount("-s1\n-s1\n-p1"))
        assertEquals(3, ByeDpiConfigs.downloadedCount("-s1\n-d1\n-r1"))
    }

    @Test fun downloadedByeDpiStrategiesAreDataOnly() {
        val safe = ByeDpiConfigs.parseLine("-s1 -d3+s --auto=torst --tlsrec 1+s")
        assertNotNull(safe)
        assertTrue(safe!!.args.contains("-s"))
        assertNotNull(ByeDpiConfigs.parseLine("-n {sni} -Qr -f-1 -a1"))
        assertNull(ByeDpiConfigs.parseLine("-i 0.0.0.0 -s1"))
        assertNull(ByeDpiConfigs.parseLine("-p8123 -s1"))
        assertNull(ByeDpiConfigs.parseLine("-D -s1"))
        assertNull(ByeDpiConfigs.parseLine("--fake-data /data/local/tmp/a"))
        assertNull(ByeDpiConfigs.parseLine("-l:file"))
        assertNull(ByeDpiConfigs.parseLine("-n unknown.example"))
        assertNull(ByeDpiConfigs.parseLine("-s999999"))
        assertNull(ByeDpiConfigs.parseLine("-s1 ; other"))
        assertEquals(1, ByeDpiConfigs.parse("-s1\n-s1\n-p1").size)
    }

    @Test fun byeDpiChecksActualRange() {
        assertEquals(65536, YouTubeTransport.mediaLength("bytes=0-65535","bytes 0-65535/1000000","audio/mp4"))
        assertNull(YouTubeTransport.mediaLength("bytes=0-65535","bytes 1-65536/1000000","audio/mp4"))
        assertNull(YouTubeTransport.mediaLength("bytes=0-65535","bytes 0-65535/1000000","text/html"))
        assertNull(YouTubeTransport.mediaLength("bytes=0-999999","bytes 0-999999/1000000","audio/mp4"))
    }

    @Test fun rememberedStrategyFirstThenRotation() {
        val list = ByeDpiConfigs.parse("-s1\n-s2\n-d3\n-r4")
        assertEquals(4,list.size)
        assertEquals(list[2], YouTubeTransport.strategyOrder(list,list[2].id,1).first())
        assertEquals(listOf(list[2], list[3],list[0],list[1]), YouTubeTransport.strategyOrder(list,null,2))
        assertEquals(list.size,YouTubeTransport.strategyOrder(list,list[1].id,2).distinct().size)
    }
}
