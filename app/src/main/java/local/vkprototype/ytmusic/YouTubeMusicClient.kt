package local.vkprototype.ytmusic

import local.vkprototype.modules.Lyrics
import local.vkprototype.modules.MusicService
import local.vkprototype.modules.Playlist
import local.vkprototype.modules.ServiceLoginRequired
import local.vkprototype.modules.ServiceRefusal
import local.vkprototype.modules.plainLyrics
import local.vkprototype.modules.serviceId
import local.vkprototype.playback.trackFault
import local.vkprototype.vkweb.MusicRow
import local.vkprototype.vkweb.VkStream
import local.vkprototype.vkweb.offlineUrl
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One page of a list; [next] asks for the one after it. */
internal class YouTubePage(val rows: List<MusicRow>, val next: String? = null)

/** An app as YouTube knows it: [client] is how it introduces itself, [number] and [format] go into the headers if it sends them. */
private class YouTubeApp(val host: String, val agent: String, val client: String, val number: Int? = null, val format: Int? = null)

/**
 * The apps that get plain audio links without an account, the best first; the last one gets the sound only with a picture.
 * YouTube shuts such apps out one by one. When nothing plays any more, take new values from yt-dlp (extractor/youtube/_base.py)
 * or NewPipeExtractor (ClientsConstants.java).
 */
private val players = listOf(
    YouTubeApp("music.youtube.com", "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_6) AppleWebKit/605.1.15 (KHTML, like Gecko) " +
        "Version/17.5 Safari/605.1.15",
        """{"clientName":"VISIONOS","clientVersion":"0.1","deviceMake":"Apple","deviceModel":"RealityDevice14,1",
            "osName":"VISION_OS","osVersion":"1.3","platform":"MOBILE","hl":"en"}""", number = 101, format = 1),
    YouTubeApp(API_HOST, "com.google.visionos.youtube/1.04(RealityDevice17,1; U; CPU visionOS 26_6_0 like Mac OS X; GB)",
        """{"clientName":"VISIONOS","clientVersion":"1.04","deviceMake":"Apple","deviceModel":"RealityDevice17,1",
            "osName":"visionOS","osVersion":"26.6.0.23O770","platform":"MOBILE","clientScreen":"WATCH","hl":"en-GB","gl":"GB",
            "utcOffsetMinutes":0}""", format = 2),
    YouTubeApp("www.youtube.com", "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
        """{"clientName":"IOS_PRODUCER","clientVersion":"0.147.945","deviceMake":"Apple","deviceModel":"iPhone16,2",
            "osName":"iPhone","osVersion":"18.3.2.22D82","hl":"en"}""", number = 92),
)

// Only the phone app gets the times of the lines.
private val lyricsApp = YouTubeApp("www.youtube.com",
    "com.google.ios.youtubemusic/7.27.0 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)",
    """{"clientName":"IOS_MUSIC","clientVersion":"7.27.0","deviceMake":"Apple","deviceModel":"iPhone16,2",
        "osName":"iPhone","osVersion":"18.1.0.22B83","platform":"MOBILE","hl":"ru"}""", number = 26, format = 1)

// The way over www.youtube.com sets all cookies of the sign-in before YouTube Music opens.
internal const val YOUTUBE_LOGIN_URL = "https://accounts.google.com/ServiceLogin?ltmpl=music&service=youtube&passive=true&continue=" +
    "https%3A%2F%2Fwww.youtube.com%2Fsignin%3Faction_handle_signin%3Dtrue%26next%3Dhttps%253A%252F%252Fmusic.youtube.com%252F"
internal val YOUTUBE_COVER_HOSTS = setOf("googleusercontent.com", "ggpht.com", "ytimg.com")
private val audioHosts = setOf("googlevideo.com")
private const val SITE = "https://music.youtube.com"
private const val API_HOST = "youtubei.googleapis.com"
private const val BROWSER =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36"
// The answer to the cookie question of the EU, which the site otherwise asks instead of answering.
private const val CONSENT = "SOCS=CAI"
private const val SONGS = "EgWKAQIIAWoMEA4QChADEAQQCRAF"
private const val AAC = 140
private const val VIDEO = 18
private const val VISITOR = "visitor_id"
/** Starts the id of the playlist that is the radio of a track. */
private const val RADIO = "RDAMVM"

private const val CLOSED = "YouTube Music не работает в стране вашего подключения. Выберите в VPN другую"
private const val REFUSED = "YouTube отказал этому подключению. Выберите в VPN другой сервер или повторите позже"
private const val OUTDATED = "YouTube больше не отдаёт звук этой версии приложения. Обновите приложение"

private val videoId = Regex("[A-Za-z0-9_-]{11}")
private val playlistId = Regex("[A-Za-z0-9_-]{2,120}")
// Page tokens and visitor ids come already escaped for an address.
private val tokenPattern = Regex("[A-Za-z0-9_%=-]{1,20000}")
private val cookiePattern = Regex("[ -~]{1,16384}")
private val clock = Regex("(?:\\d{1,2}:)?\\d{1,2}:\\d{2}")
private val coverSize = Regex("=w\\d+-h\\d+")
private val letters = ('a'..'z') + ('A'..'Z') + ('0'..'9') + '-' + '_'
/** What a refusal says when it is not about the video: YouTube distrusts the connection or the guest. */
private val distrust = Regex("\\bbot\\b|captcha|try again later|VPN/Proxy", RegexOption.IGNORE_CASE)

private class HttpError(val code: Int) : IOException("YouTube Music returned HTTP $code") {
    val refused get() = code == 403 || code == 429
}

/** The cookies that sign the requests, once the sign-in has come back to YouTube Music. */
internal fun youtubeCookie(url: String, cookies: String?): String? {
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    if (uri.scheme != "https" || uri.host != "music.youtube.com") return null
    return cookies?.takeIf { cookiePattern.matches(it) && signingCookie(it) != null }
}

private fun signingCookie(cookies: String): String? {
    val values = cookies.split(';').associate { it.substringBefore('=').trim() to it.substringAfter('=', "").trim() }
    return listOf("SAPISID", "__Secure-3PAPISID", "__Secure-1PAPISID").firstNotNullOfOrNull { values[it]?.takeIf(String::isNotEmpty) }
}

/** The website signs a request with the time, one of the cookies and its own address. */
internal fun youtubeSignature(cookies: String, seconds: Long): String {
    val value = signingCookie(cookies) ?: throw ServiceLoginRequired(MusicService.YOUTUBE)
    val hash = MessageDigest.getInstance("SHA-1").digest("$seconds $value $SITE".toByteArray())
        .joinToString("") { String.format(Locale.ROOT, "%02x", it) }
    return "SAPISIDHASH ${seconds}_$hash"
}

/**
 * The unofficial API of the YouTube Music website and of the YouTube apps; without a [cookie] it serves a guest.
 * Calls block, so they run on an IO thread. [connect] lets the tests answer instead of YouTube.
 */
internal class YouTubeMusicClient(
    private val cookie: String? = null,
    private val connect: (URI) -> HttpURLConnection = { it.toURL().openConnection() as HttpURLConnection },
) {
    // YouTube knows a browser by its visitor id. All pages of a list must go to the same one, or its tracks repeat; so the
    // apps, whose guest is replaced at every refusal, have a guest of their own.
    @Volatile private var visitor: String? = null
    @Volatile private var appVisitor: String? = null
    @Volatile private var accountVisitor: String? = null

    fun account(): String {
        val answer = call("account/account_menu", JSONObject(), signedIn())
        return text(find<JSONObject>(answer, "accountName").firstOrNull()).take(100)
            .ifEmpty { throw IOException("YouTube account is missing") }
    }

    fun playlists(): List<Playlist> {
        val all = LinkedHashMap<String, Playlist>()
        var body = JSONObject().put("browseId", "FEmusic_liked_playlists")
        while (true) {
            val answer = call("browse", body, signedIn())
            val known = all.size
            parseYouTubePlaylists(answer).associateByTo(all) { it.id }
            val grid = (find<JSONObject>(answer, "gridRenderer") + find<JSONObject>(answer, "gridContinuation")).firstOrNull()
            val next = nextPage(grid, grid?.optJSONArray("items").objects())
            // YouTube lists the likes and the podcast episodes kept for later as playlists, too.
            if (next == null || all.size == known) return all.values.filter { it.id != "LM" && it.id != "SE" }
            body = JSONObject().put("continuation", next)
        }
    }

    /** The account stays out of it: signed in, YouTube Music may leave the original recordings out. */
    fun search(query: String, next: String?): YouTubePage {
        val answer = if (next == null) call("search", JSONObject().put("query", query).put("params", SONGS)) else {
            if (!tokenPattern.matches(next)) throw IOException("Invalid YouTube Music page")
            call("search", JSONObject(), more = "&ctoken=$next&continuation=$next")
        }
        return parseYouTubeList(answer, "musicShelf").also { if (next == null && it.rows.isEmpty()) checkCountry() }
    }

    fun playlist(id: String, next: String?): YouTubePage {
        if (!playlistId.matches(id)) throw IOException("Invalid YouTube playlist id")
        return playlist(id, next, if (id == "LM") signedIn() else cookie)
    }

    private fun playlist(id: String, next: String?, account: String?): YouTubePage {
        val body = if (next == null) JSONObject().put("browseId", "VL$id") else JSONObject().put("continuation", next)
        return parseYouTubeList(call("browse", body, account), "musicPlaylistShelf")
    }

    /** The hundred top videos of Russia, or of the world where YouTube has no Russian chart. */
    fun chart(): YouTubePage {
        val list = sequenceOf("RU", "ZZ").firstNotNullOfOrNull { country ->
            val form = JSONObject().put("selectedValues", JSONArray().put(country))
            val lists = parseYouTubePlaylists(call("browse", JSONObject().put("browseId", "FEmusic_charts").put("formData", form)))
            lists.firstOrNull { "100" in it.title } ?: lists.firstOrNull()
        }
        val rows = list?.let { playlist(it.id, null, account = null).rows }.orEmpty()
        if (rows.isEmpty()) {
            checkCountry()
            throw IOException("YouTube Music has no chart")
        }
        return YouTubePage(rows)
    }

    /** An endless queue: the mix YouTube makes for the account, or for a guest the radio of a random track of the chart. */
    fun mix(next: String?): YouTubePage {
        if (next?.startsWith(RADIO) == true) return radio(next.removePrefix(RADIO))
        if (next != null) return queue(JSONObject().put("continuation", next))
        if (cookie != null) try {
            val mixes = parseYouTubePlaylists(call("browse", JSONObject().put("browseId", "FEmusic_mixed_for_you"), cookie))
            val own = mixes.firstOrNull { mix -> listOf("supermix", "супермикс").any { mix.title.contains(it, ignoreCase = true) } }
                ?: mixes.firstOrNull()
            val page = own?.let { queue(JSONObject().put("playlistId", it.id)) }
            if (page != null && page.rows.isNotEmpty()) return page
        } catch (_: HttpError) {
            // An account without mixes of its own gets the radio, too.
        }
        return radio(chart().rows.random().serviceId)
    }

    private fun radio(id: String): YouTubePage =
        queue(JSONObject().put("videoId", checked(id)).put("playlistId", RADIO + id).put("params", "wAEB"))

    private fun queue(body: JSONObject): YouTubePage {
        body.put("enablePersistentPlaylistPanel", true).put("isAudioOnly", true).put("tunerSettingValue", "AUTOMIX_SETTING_NORMAL")
        val page = parseYouTubeQueue(call("next", body, cookie))
        // Where YouTube ends a mix, the radio of its last track goes on.
        return YouTubePage(page.rows, page.next ?: page.rows.lastOrNull()?.let { RADIO + it.serviceId })
    }

    fun like(id: String, add: Boolean) {
        call(if (add) "like/like" else "like/removelike", JSONObject().put("target", JSONObject().put("videoId", checked(id))), signedIn())
    }

    /** The words of a track, with the times of the lines when YouTube has them. */
    fun lyrics(id: String): Lyrics? {
        // They are a tab of the player, which cannot be opened when there are none.
        val page = find<JSONObject>(call("next", JSONObject().put("videoId", checked(id))), "tabRenderer")
            .filterNot { it.optBoolean("unselectable") }.flatMap { find<String>(it.opt("endpoint"), "browseId") }
            .firstOrNull { it.startsWith("MPLY") } ?: return null
        val timed = try {
            parseYouTubeLyrics(ask(lyricsApp, "browse", JSONObject().put("browseId", page)))
        } catch (_: HttpError) {
            null
        }
        return timed ?: parseYouTubeLyrics(call("browse", JSONObject().put("browseId", page)))
    }

    /** A link to the audio. The account stays out of it: the apps that get plain links have no sign-in. */
    fun stream(id: String): VkStream {
        checked(id)
        var failure: IOException? = null
        for (app in players) {
            try {
                return stream(app, id)
            } catch (error: IOException) {
                val refused = error is ServiceRefusal
                // A lost connection would fail the next app as well.
                if (!refused && !trackFault(error)) throw error
                // The distrust sticks to the guest, so the next app comes as a new one.
                if (refused) appVisitor = null
                failure = failure ?: error
            }
        }
        throw checkNotNull(failure)
    }

    private fun stream(app: YouTubeApp, id: String): VkStream {
        val body = JSONObject().put("videoId", id).put("cpn", random(16)).put("contentCheckOk", true).put("racyCheckOk", true)
        val answer = try {
            ask(app, "player", body, if (app.host == API_HOST) "&t=${random(12)}&id=$id" else "")
        } catch (error: HttpError) {
            throw if (error.refused) ServiceRefusal(REFUSED) else if (error.code < 500) ServiceRefusal(OUTDATED) else error
        }
        val format = pickYouTubeAudio(answer, id)
        val link = URI(format.optString("url"))
        // A distrusted guest gets only about the first megabyte, then HTTP 403. A byte from behind it tells before the track starts.
        val end = (format.optString("contentLength").toLongOrNull() ?: Long.MAX_VALUE) - 1
        val probe = end.coerceIn(0, 1_100_000)
        val code = request(link, mapOf("User-Agent" to app.agent, "Accept-Encoding" to "identity", "Range" to "bytes=$probe-$probe")) {
            it.responseCode
        }
        // 416 means the file ends before that byte.
        if (code >= 400 && code != 416) throw ServiceRefusal(REFUSED)
        val itag = format.optInt("itag")
        return VkStream(link, format.optString("approxDurationMs").toLongOrNull() ?: 0, app.agent, audioHosts,
            partBytes = 10L shl 20, picture = itag == VIDEO, cacheKey = "${MusicService.YOUTUBE.prefix}$id:$itag")
    }

    private fun signedIn(): String = cookie ?: throw ServiceLoginRequired(MusicService.YOUTUBE)

    /** Where YouTube Music is closed, its lists come empty; only its page says why. */
    private fun checkCountry() {
        val page = request(URI("$SITE/"), mapOf("User-Agent" to BROWSER, "Accept-Language" to "en", "Cookie" to CONSENT)) {
            if (it.responseCode == 200) it.read(16_384) else ""
        }
        if ("not available in your area" in page) throw ServiceRefusal(CLOSED)
    }

    private fun newVisitor(): String = visitorOf(call(VISITOR, JSONObject())) ?: throw IOException("YouTube names no visitor")

    private fun visitorOf(answer: JSONObject): String? =
        answer.optJSONObject("responseContext")?.optString("visitorData")?.takeIf(tokenPattern::matches)

    /** A request of the website, as a guest or with the cookies of an [account]. */
    private fun call(path: String, body: JSONObject, account: String? = null, more: String = ""): JSONObject {
        val headers = mutableMapOf("User-Agent" to BROWSER, "Origin" to SITE, "Referer" to "$SITE/", "Cookie" to (account ?: CONSENT))
        if (account != null) {
            headers["Authorization"] = youtubeSignature(account, System.currentTimeMillis() / 1_000)
            headers["X-Goog-AuthUser"] = "0"
            headers["X-Origin"] = SITE
        }
        val known = if (account != null) accountVisitor else if (path == VISITOR) null else visitor ?: newVisitor().also { visitor = it }
        if (known != null) headers["X-Goog-Visitor-Id"] = known
        // The website is rebuilt almost daily and named after the day.
        val version = "1.${LocalDate.now(ZoneOffset.UTC).format(DateTimeFormatter.BASIC_ISO_DATE)}.01.00"
        val client = JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", version).put("hl", "ru")
        val answer = try {
            post("$SITE/youtubei/v1/$path?prettyPrint=false$more", headers, client, body)
        } catch (error: HttpError) {
            if (account != null && error.code == 401) throw ServiceLoginRequired(MusicService.YOUTUBE)
            if (!error.refused) throw error
            // A new guest may be let in at the next try.
            visitor = null
            throw ServiceRefusal(REFUSED)
        }
        // Expired cookies may also get the answer of a guest.
        val signedOut = find<JSONArray>(answer.opt("responseContext"), "params").flatMap { it.objects() }
            .any { it.optString("key") == "logged_in" && it.optString("value") == "0" }
        if (account != null && signedOut) throw ServiceLoginRequired(MusicService.YOUTUBE)
        if (account != null && accountVisitor == null) accountVisitor = visitorOf(answer)
        return answer
    }

    /** A request of one of the apps, always as a guest. */
    private fun ask(app: YouTubeApp, path: String, body: JSONObject, more: String = ""): JSONObject {
        val guest = appVisitor ?: newVisitor().also { appVisitor = it }
        val client = JSONObject(app.client).put("visitorData", guest)
        val headers = mutableMapOf("User-Agent" to app.agent, "X-Goog-Visitor-Id" to guest)
        if (app.format != null) headers["X-Goog-Api-Format-Version"] = "${app.format}"
        if (app.number != null) {
            val origin = "https://${app.host}"
            headers += mapOf("X-YouTube-Client-Name" to "${app.number}", "X-YouTube-Client-Version" to client.optString("clientVersion"),
                "Origin" to origin, "X-Origin" to origin, "Referer" to "$origin/")
        }
        return post("https://${app.host}/youtubei/v1/$path?prettyPrint=false$more", headers, client, body)
    }

    private fun post(url: String, headers: Map<String, String>, client: JSONObject, body: JSONObject): JSONObject {
        body.put("context", JSONObject().put("client", client))
        val answer = request(URI(url), headers + ("Content-Type" to "application/json"), body.toString().toByteArray()) {
            if (it.responseCode != 200) throw HttpError(it.responseCode)
            it.read(8_000_000)
        }
        return try {
            JSONObject(answer)
        } catch (error: JSONException) {
            throw IOException("Unreadable YouTube Music response", error)
        }
    }

    private fun <T> request(uri: URI, headers: Map<String, String>, body: ByteArray? = null, read: (HttpURLConnection) -> T): T {
        val connection = connect(uri)
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            if (body != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.outputStream.use { it.write(body) }
            }
            return read(connection)
        } finally {
            connection.disconnect()
        }
    }

    private fun checked(id: String) = id.takeIf(videoId::matches) ?: throw IOException("Invalid YouTube video id")

    private fun random(length: Int) = String(CharArray(length) { letters.random() })
}

/** The answer up to [limit] bytes; JSON cut there no longer parses. */
private fun HttpURLConnection.read(limit: Int): String = inputStream.use { input ->
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(16_384)
    while (output.size() < limit) {
        val count = input.read(buffer, 0, minOf(buffer.size, limit - output.size()))
        if (count < 0) break
        output.write(buffer, 0, count)
    }
    String(output.toByteArray(), Charsets.UTF_8)
}

/** All values called [name] in [node], however deep: YouTube moves its lists between layouts but keeps their names. */
private inline fun <reified T> find(node: Any?, name: String): List<T> =
    mutableListOf<Any?>().also { collect(node, name, it) }.filterIsInstance<T>()

private fun collect(node: Any?, name: String, found: MutableList<Any?>) {
    when (node) {
        is JSONObject -> for (key in node.keys()) {
            val value = node.opt(key)
            if (key == name) found += value
            collect(value, name, found)
        }
        is JSONArray -> for (index in 0 until node.length()) collect(node.opt(index), name, found)
    }
}

private fun JSONArray?.objects(): List<JSONObject> = (0 until (this?.length() ?: 0)).mapNotNull { this?.optJSONObject(it) }

private fun text(node: JSONObject?): String = node?.optJSONArray("runs").objects().joinToString("") { it.optString("text") }
    .ifEmpty { node?.optString("simpleText").orEmpty() }.trim()

/** The names in «artists • album • time», where they take turns with commas; the kind of the track may come before them. */
private fun artists(line: JSONObject?): String {
    val parts = mutableListOf(mutableListOf<JSONObject>())
    for (run in line?.optJSONArray("runs").objects()) {
        if (run.optString("text").trim() == "•") parts += mutableListOf<JSONObject>() else parts.last() += run
    }
    val names = parts.firstOrNull { part -> part.any { "MUSIC_PAGE_TYPE_ARTIST" in find<String>(it, "pageType") } } ?: parts.first()
    return names.filterIndexed { index, _ -> index % 2 == 0 }.joinToString(", ") { it.optString("text").trim() }
}

/** The largest picture of [node]. Covers of songs come in any size asked for, frames of videos only in the one they are signed for. */
private fun cover(node: JSONObject?): String? =
    find<JSONArray>(node, "thumbnails").firstOrNull().objects().lastOrNull()?.optString("url")
        ?.let { offlineUrl(it.replace(coverSize, "=w400-h400"), YOUTUBE_COVER_HOSTS) }?.toString()

private fun track(id: String?, index: Int, title: String, artist: String, length: String, picture: JSONObject?): MusicRow? {
    if (id == null || !videoId.matches(id) || title.isEmpty()) return null
    val duration = length.takeIf(clock::matches)?.split(':')?.fold(0L) { total, part -> total * 60 + part.toLong() }
        ?.times(1_000)?.takeIf { it > 0 }
    return MusicRow(MusicService.YOUTUBE.prefix + id, index, title.take(300), artist.take(300),
        duration?.let { String.format(Locale.ROOT, "%d:%02d", it / 60_000, it / 1_000 % 60) }.orEmpty(),
        cover = cover(picture), durationMs = duration)
}

internal fun parseYouTubeTrack(json: JSONObject?, index: Int): MusicRow? {
    // Withdrawn tracks stay in playlists greyed out.
    if (json == null || json.optString("musicItemRendererDisplayPolicy").endsWith("GREY_OUT")) return null
    fun column(list: String, renderer: String, at: Int) =
        json.optJSONArray(list).objects().getOrNull(at)?.optJSONObject(renderer)?.optJSONObject("text")
    val about = column("flexColumns", "musicResponsiveListItemFlexColumnRenderer", 1)
    // Playlists have a column for the time, the search ends the line of the artists with it.
    val time = column("fixedColumns", "musicResponsiveListItemFixedColumnRenderer", 0)
    return track(json.optJSONObject("playlistItemData")?.optString("videoId"), index,
        text(column("flexColumns", "musicResponsiveListItemFlexColumnRenderer", 0)), artists(about),
        if (time != null) text(time) else text(about).substringAfterLast('•').trim(), json.optJSONObject("thumbnail"))
}

/** The page of the list that is a [shelf] of its kind; other shelves of the answer hold suggestions. */
internal fun parseYouTubeList(answer: JSONObject, shelf: String): YouTubePage {
    val list = (find<JSONObject>(answer, "${shelf}Renderer") + find<JSONObject>(answer, "${shelf}Continuation")).firstOrNull()
    val items = (list?.optJSONArray("contents") ?: find<JSONArray>(answer, "continuationItems").firstOrNull()).objects()
    val rows = items.mapIndexedNotNull { index, item -> parseYouTubeTrack(item.optJSONObject("musicResponsiveListItemRenderer"), index) }
    return YouTubePage(rows.distinctBy { it.key }, nextPage(list, items))
}

internal fun parseYouTubeQueue(answer: JSONObject): YouTubePage {
    val panel = (find<JSONObject>(answer, "playlistPanelRenderer") + find<JSONObject>(answer, "playlistPanelContinuation")).firstOrNull()
    val items = panel?.optJSONArray("contents").objects()
    val rows = items.mapIndexedNotNull { index, item ->
        // A song may come wrapped together with its video, which would be the same track twice.
        (item.optJSONObject("playlistPanelVideoWrapperRenderer")?.optJSONObject("primaryRenderer") ?: item)
            .optJSONObject("playlistPanelVideoRenderer")?.takeIf { !it.has("unplayableText") }?.let {
                track(it.optString("videoId"), index, text(it.optJSONObject("title")), artists(it.optJSONObject("longBylineText")),
                    text(it.optJSONObject("lengthText")), it.optJSONObject("thumbnail"))
            }
    }
    return YouTubePage(rows.distinctBy { it.key }, nextPage(panel, items))
}

/** The token of the next page: older lists keep it beside their rows, newer ones in a row of its own at the end. */
private fun nextPage(list: JSONObject?, items: List<JSONObject>): String? {
    // An empty page may come with a token as well, and so would every page after it.
    val last = items.lastOrNull() ?: return null
    val commands = find<JSONObject>(last.opt("continuationItemRenderer"), "continuationCommand")
    val command = commands.firstOrNull { it.optString("request") == "CONTINUATION_REQUEST_TYPE_BROWSE" } ?: commands.firstOrNull()
    return (command?.optString("token") ?: find<String>(list?.opt("continuations"), "continuation").firstOrNull())
        ?.takeIf(tokenPattern::matches)
}

/** The tiles that open a playlist: of the library, of the mixes or of the charts. */
internal fun parseYouTubePlaylists(answer: JSONObject): List<Playlist> =
    find<JSONObject>(answer, "musicTwoRowItemRenderer").mapNotNull { tile ->
        val id = find<String>(tile.opt("title"), "browseId").firstOrNull { it.startsWith("VL") }?.removePrefix("VL")
            ?.takeIf(playlistId::matches)
        val title = text(tile.optJSONObject("title"))
        // «owner • 62 songs»; other tiles say something else there.
        val count = tile.optJSONObject("subtitle")?.optJSONArray("runs").objects().getOrNull(2)?.optString("text")
            ?.filter(Char::isDigit)?.toIntOrNull()
        if (id == null || title.isEmpty()) null
        else Playlist(id, title.take(200), count, cover(tile.optJSONObject("thumbnailRenderer")))
    }

internal fun parseYouTubeLyrics(answer: JSONObject): Lyrics? {
    var time = 0L
    val timed = find<JSONArray>(answer, "timedLyricsData").firstOrNull().objects().map { line ->
        // A zero may be left out, and a line without a time would be lost in the file of a download.
        time = line.optJSONObject("cueRange")?.optString("startTimeMilliseconds")?.toLongOrNull() ?: time
        Lyrics.Line(line.optString("lyricLine").trim(), time)
    }
    return if (timed.any { it.text.isNotEmpty() }) Lyrics(timed)
    else plainLyrics(text(find<JSONObject>(answer, "musicDescriptionShelfRenderer").firstOrNull()?.optJSONObject("description")))
}

/** The original before its dubs, the full dynamics before the levelled copy, then AAC, which every player knows, then the best sound. */
private val bestAudio = compareBy<JSONObject>({ it.optJSONObject("audioTrack")?.optBoolean("audioIsDefault") == false },
    { it.optBoolean("isDrc") }, { it.optInt("itag") != AAC }, { -it.optInt("bitrate") })

/** The format of a `player` answer to play. A refusal that is only about this video is a plain [IOException]. */
internal fun pickYouTubeAudio(answer: JSONObject, id: String): JSONObject {
    val status = answer.optJSONObject("playabilityStatus") ?: JSONObject()
    if (status.optString("status") != "OK") throw if (distrust.containsMatchIn(status.toString())) ServiceRefusal(REFUSED)
        else IOException("YouTube does not play the video: ${status.optString("status")} ${status.optString("reason")}".take(300))
    val video = answer.optJSONObject("videoDetails")
    // Instead of refusing a guest it distrusts, YouTube may answer with another video.
    if (video?.optString("videoId") != id) throw ServiceRefusal(REFUSED)
    // A link with `n` is slowed down until a script of the website changes it.
    fun plain(format: JSONObject) =
        offlineUrl(format.optString("url"), audioHosts)?.rawQuery?.split('&')?.none { it.startsWith("n=") } == true
    val data = answer.optJSONObject("streamingData")
    return data?.optJSONArray("adaptiveFormats").objects().filter { it.optString("mimeType").startsWith("audio/") && plain(it) }
        .minWithOrNull(bestAudio)
        ?: data?.optJSONArray("formats").objects().firstOrNull { it.optInt("itag") == VIDEO && plain(it) }
        ?: throw if (video.optBoolean("isLive")) IOException("Live streams do not play") else ServiceRefusal(OUTDATED)
}
