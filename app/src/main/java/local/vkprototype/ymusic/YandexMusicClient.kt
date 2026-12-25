package local.vkprototype.ymusic

import local.vkprototype.modules.Lyrics
import local.vkprototype.modules.MusicService
import local.vkprototype.modules.Originals
import local.vkprototype.modules.Playlist
import local.vkprototype.modules.ServiceLoginRequired
import local.vkprototype.modules.ServiceRefusal
import local.vkprototype.modules.lrcLyrics
import local.vkprototype.modules.plainLyrics
import local.vkprototype.vkweb.MusicRow
import local.vkprototype.vkweb.offlineUrl
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal class YandexPlusRequired : ServiceRefusal("Для полных треков нужна подписка Яндекс Плюс")

internal data class YandexAccount(val uid: Long, val login: String, val plus: Boolean)
internal class YandexWave(val session: String, val rows: List<MusicRow>)

// The Yandex Music app's own sign-in: Yandex ID returns the token in the fragment of a music.yandex.ru link.
internal const val YANDEX_LOGIN_URL =
    "https://oauth.yandex.ru/authorize?response_type=token&client_id=23cabbbdc6cd418abb4b39c32c41195d"
internal const val YANDEX_USER_AGENT = "Yandex-Music-API"
internal val YANDEX_HOSTS = setOf("yandex.net", "yandex.ru")
// The chart links covers on the first host, while search, My Wave and playlists use the second.
internal val YANDEX_COVER_HOSTS = setOf("avatars.yandex.net", "music-avatars.music.yandex.net")
private const val API = "https://api.music.yandex.net"
private val trackId = Regex("[A-Za-z0-9_-]{1,64}")
private val waveId = Regex("[A-Za-z0-9_.:-]{1,200}")
private val tokenPattern = Regex("[A-Za-z0-9_.-]{20,400}")
private val coverTemplate = Regex("([a-z.-]+)(/[A-Za-z0-9/._-]{1,500})/%%(\\?[0-9]{1,20})?")

/** Yandex links covers as templates with %% in place of the size; the app shows them at 400×400. */
internal fun yandexCover(template: String?): String? {
    val (host, path, version) = template?.let(coverTemplate::matchEntire)?.destructured ?: return null
    return if (host in YANDEX_COVER_HOSTS) "https://$host$path/400x400$version" else null
}

internal fun yandexToken(url: String): String? {
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    if (uri.scheme != "https" || uri.host?.matches(Regex("music\\.yandex\\.[a-z]{2,3}")) != true) return null
    return uri.rawFragment?.split('&')?.firstNotNullOfOrNull { part ->
        part.split('=', limit = 2).takeIf { it.size == 2 && it[0] == "access_token" }?.get(1)
    }?.takeIf(tokenPattern::matches)
}

/** The unofficial API the Yandex Music app uses. Calls block, so they run on an IO thread. */
internal class YandexMusicClient(private val token: String, private val originals: () -> Originals?) {
    fun account(): YandexAccount {
        val result = obj("GET", "/account/status")
        val account = result.optJSONObject("account") ?: throw IOException("Yandex account is missing")
        // Without a valid token Yandex still answers, but with an anonymous account.
        val uid = account.optLong("uid").takeIf { it > 0 } ?: throw ServiceLoginRequired(MusicService.YANDEX)
        return YandexAccount(uid, account.optString("login").take(100), result.optJSONObject("plus")?.optBoolean("hasPlus") == true)
    }

    fun likedIds(uid: Long): List<String> =
        ids(obj("GET", "/users/$uid/likes/tracks").optJSONObject("library")?.optJSONArray("tracks"))

    fun tracks(ids: List<String>): List<MusicRow> =
        if (ids.isEmpty()) emptyList()
        else rows(array("POST", "/tracks", form = "track-ids=${ids.joinToString(",")}&with-positions=false"))

    fun playlists(uid: Long): List<Playlist> =
        parseYandexPlaylists(array("GET", "/users/$uid/playlists/list"), array("GET", "/users/$uid/likes/playlists"))

    fun playlistIds(owner: Long, kind: Long): List<String> = ids(obj("GET", "/users/$owner/playlists/$kind").optJSONArray("tracks"))

    fun chart(): List<MusicRow> =
        rows(obj("GET", "/landing3/chart/russia").optJSONObject("chart")?.optJSONArray("tracks"), nested = true)

    fun search(text: String): List<MusicRow> = rows(
        obj("GET", "/search?text=${URLEncoder.encode(text, "UTF-8")}&type=track&page=0")
            .optJSONObject("tracks")?.optJSONArray("results"))

    fun like(uid: Long, id: String, add: Boolean) {
        call("POST", "/users/$uid/likes/tracks/${if (add) "add-multiple" else "remove"}", form = "track-ids=${checked(id)}")
    }

    /** My Wave: a new session without [session], otherwise its next batch after the tracks in [queue]. */
    fun wave(session: String?, queue: List<String>): YandexWave {
        val result = if (session == null) obj("POST", "/rotor/session/new", json = JSONObject()
            .put("seeds", JSONArray().put("user:onyourwave")).put("includeTracksInResponse", true))
        else obj("POST", "/rotor/session/${session.takeIf(waveId::matches) ?: throw IOException("Invalid wave session")}/tracks",
            json = JSONObject().put("queue", JSONArray(queue)))
        val id = result.optString("radioSessionId").takeIf(waveId::matches) ?: throw IOException("Yandex wave session is missing")
        return YandexWave(id, rows(result.optJSONArray("sequence"), nested = true))
    }

    /** The words of a track, with the times of the lines when Yandex has them; some older ones are only in the supplement. */
    fun lyrics(id: String): Lyrics? = lyricsFile(id, "LRC")?.let(::lrcLyrics) ?: lyricsFile(id, "TEXT")?.let(::plainLyrics)
        ?: obj("GET", "/tracks/$id/supplement").optJSONObject("lyrics")?.optString("fullLyrics")?.let(::plainLyrics)

    private fun lyricsFile(id: String, format: String): String? {
        val time = System.currentTimeMillis() / 1_000
        val sign = URLEncoder.encode(yandexLyricsSign(checked(id), time), "UTF-8")
        val file = try {
            obj("GET", "/tracks/$id/lyrics?format=$format&timeStamp=$time&sign=$sign").optString("downloadUrl")
        } catch (_: FileNotFoundException) {
            return null
        }
        val link = offlineUrl(file, YANDEX_HOSTS) ?: throw IOException("Yandex lyrics link is not allowed")
        return String(fetch(link, "GET", null, false, 500_000), Charsets.UTF_8)
    }

    fun audioUrl(id: String): URI {
        val info = pickYandexDownload(array("GET", "/tracks/${checked(id)}/download-info"))
        return yandexMp3Url(String(fetch(info, "GET", null, info.host == "api.music.yandex.net", 64_000), Charsets.UTF_8))
    }

    private fun rows(items: JSONArray?, nested: Boolean = false) = parseYandexTracks(items, nested, originals())

    private fun obj(method: String, path: String, form: String? = null, json: JSONObject? = null): JSONObject =
        call(method, path, form, json) as? JSONObject ?: throw IOException("Unexpected Yandex Music response")

    private fun array(method: String, path: String, form: String? = null): JSONArray =
        call(method, path, form) as? JSONArray ?: throw IOException("Unexpected Yandex Music response")

    private fun call(method: String, path: String, form: String? = null, json: JSONObject? = null): Any {
        val body = form?.let { it to "application/x-www-form-urlencoded" } ?: json?.let { it.toString() to "application/json" }
        val bytes = fetch(URI(API + path), method, body, true, 8_000_000)
        return try {
            JSONObject(String(bytes, Charsets.UTF_8)).get("result")
        } catch (error: JSONException) {
            throw IOException("Unreadable Yandex Music response", error)
        }
    }

    private fun fetch(uri: URI, method: String, body: Pair<String, String>?, auth: Boolean, limit: Int): ByteArray {
        val connection = uri.toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.requestMethod = method
            if (auth) {
                connection.setRequestProperty("Authorization", "OAuth $token")
                connection.setRequestProperty("X-Yandex-Music-Client", "YandexMusicAndroid/24023621")
            }
            connection.setRequestProperty("Accept-Language", "ru")
            connection.setRequestProperty("User-Agent", YANDEX_USER_AGENT)
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "${body.second}; charset=utf-8")
                connection.outputStream.use { it.write(body.first.toByteArray()) }
            }
            val code = connection.responseCode
            if (code == 401) throw ServiceLoginRequired(MusicService.YANDEX)
            if (code == 404) throw FileNotFoundException("Yandex Music has nothing at this address")
            if (code != 200) throw IOException("Yandex Music returned HTTP $code")
            return connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(16_384)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > limit) throw IOException("Yandex Music response is too large")
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun checked(id: String) = id.takeIf(trackId::matches) ?: throw IOException("Invalid Yandex track id")
}

private fun ids(items: JSONArray?): List<String> = (0 until (items?.length() ?: 0)).mapNotNull { index ->
    items?.optJSONObject(index)?.opt("id")?.toString()?.takeIf(trackId::matches)
}.distinct()

/** Chart and wave items wrap the track in their own object, hence [nested]. */
internal fun parseYandexTracks(items: JSONArray?, nested: Boolean = false, originals: Originals? = null): List<MusicRow> =
    (0 until (items?.length() ?: 0).coerceAtMost(1_000)).mapNotNull { index ->
        val item = items?.optJSONObject(index)
        parseYandexTrack(if (nested) item?.optJSONObject("track") else item, index, originals)
    }.distinctBy { it.key }

internal fun parseYandexTrack(json: JSONObject?, index: Int, originals: Originals? = null): MusicRow? {
    val id = json?.opt("id")?.toString()?.takeIf(trackId::matches) ?: return null
    val original = originals?.yandex(id)
    // Tracks that are closed in the region or withdrawn cannot be played, unless there is an original.
    if (original == null && !json.optBoolean("available", true)) return null
    val title = original?.title ?: json.optString("title").trim().takeIf(String::isNotEmpty) ?: return null
    val version = json.optString("version").trim()
    val artists = json.optJSONArray("artists")
    val artist = (0 until (artists?.length() ?: 0)).mapNotNull {
        artists?.optJSONObject(it)?.optString("name")?.trim()?.takeIf(String::isNotEmpty)
    }.joinToString(", ")
    val duration = json.optLong("durationMs").takeIf { it > 0 }
    val cover = yandexCover(json.optString("coverUri"))
    return MusicRow(MusicService.YANDEX.prefix + id, index, (if (version.isEmpty()) title else "$title ($version)").take(300), artist.take(300),
        duration?.let { String.format(Locale.ROOT, "%d:%02d", it / 60_000, it / 1_000 % 60) }.orEmpty(),
        cover = cover, durationMs = duration)
}

internal fun parseYandexPlaylists(own: JSONArray, liked: JSONArray): List<Playlist> = buildList {
    fun put(json: JSONObject?) {
        if (json == null) return
        val owner = json.optLong("uid").takeIf { it > 0 } ?: json.optJSONObject("owner")?.optLong("uid")?.takeIf { it > 0 } ?: return
        val kind = json.optLong("kind", -1).takeIf { it >= 0 } ?: return
        val title = json.optString("title").trim().takeIf(String::isNotEmpty) ?: return
        // A playlist without its own picture shows a mosaic of its track covers; the first one stands for it.
        val cover = json.optJSONObject("cover")?.let { yandexCover(it.optString("uri")) ?: yandexCover(it.optJSONArray("itemsUri")?.optString(0)) }
            ?: yandexCover(json.optString("ogImage"))
        val playlist = Playlist("$owner:$kind", title.take(200), json.optInt("trackCount"), cover)
        if (none { it.id == playlist.id }) add(playlist)
    }
    for (index in 0 until own.length()) put(own.optJSONObject(index))
    for (index in 0 until liked.length()) put(liked.optJSONObject(index)?.optJSONObject("playlist"))
}

/** The best full MP3; previews alone mean the account has no Plus. */
internal fun pickYandexDownload(options: JSONArray): URI {
    var best: JSONObject? = null
    var previews = false
    for (index in 0 until options.length()) {
        val option = options.optJSONObject(index)?.takeIf { it.optString("codec") == "mp3" } ?: continue
        if (option.optBoolean("preview")) previews = true
        else if (best == null || option.optInt("bitrateInKbps") > best.optInt("bitrateInKbps")) best = option
    }
    return best?.optString("downloadInfoUrl")?.let { offlineUrl(it, YANDEX_HOSTS) }
        ?: throw if (best == null && previews) YandexPlusRequired() else IOException("Yandex audio source is unavailable")
}

/** Requests for lyrics carry the track and the time signed with the key of the Yandex Music app. */
internal fun yandexLyricsSign(id: String, seconds: Long): String {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec("p93jhgh689SBReK6ghtw62".toByteArray(), "HmacSHA256"))
    return Base64.getEncoder().encodeToString(mac.doFinal("$id$seconds".toByteArray()))
}

/** The signed file link built from the download info, as the Yandex Music apps do. */
internal fun yandexMp3Url(xml: String): URI {
    fun tag(name: String, pattern: String) =
        Regex("<$name>([^<]*)</$name>").find(xml)?.groupValues?.get(1)?.trim()?.takeIf { Regex(pattern).matches(it) }
    val host = tag("host", "[a-z0-9.-]+\\.yandex\\.net")
    val path = tag("path", "/[A-Za-z0-9/._=-]+")
    val ts = tag("ts", "[A-Za-z0-9]+")
    val s = tag("s", "[A-Za-z0-9_=-]+")
    if (host == null || path == null || ts == null || s == null) throw IOException("Invalid Yandex download info")
    val sign = MessageDigest.getInstance("MD5").digest(("XGRlBW9FXlekgbPrRHuSiA" + path.substring(1) + s).toByteArray())
        .joinToString("") { String.format(Locale.ROOT, "%02x", it) }
    return URI("https://$host/get-mp3/$sign/$ts$path")
}
