package local.vkprototype.vkweb

import local.vkprototype.modules.Lyrics
import local.vkprototype.modules.MusicService
import local.vkprototype.modules.ServiceLoginRequired
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

internal class VkListLoginRequired : ServiceLoginRequired(MusicService.VK)

internal class VkApiError(val code: Int) : IOException("VK rejected the music request ($code)")

/** Why a VK list did not load, in words for the user: the network, a refusal by VK or an answer the app cannot read. */
internal data class ListFailure(val title: String, val hint: String)

internal fun listFailure(error: Exception): ListFailure = when (error) {
    is VkApiError -> when (error.code) {
        6, 9, 29 -> ListFailure("VK ограничил число запросов", "Подождите минуту и повторите")
        14 -> ListFailure("VK просит пройти проверку", "Подождите несколько минут и повторите")
        else -> ListFailure("VK отклонил запрос", "Код ошибки VK: ${error.code}")
    }
    is JSONException -> ListFailure("VK прислал непонятный ответ", "Возможно, VK изменил формат. Повторите позже")
    else -> ListFailure("Нет связи с VK", "Проверьте подключение к интернету")
}

internal class VkCursor(val offset: Int, val block: String? = null, val from: String? = null)

internal data class VkListPage(val rows: List<MusicRow>, val nextPage: VkCursor? = null)

/** A playlist or album of the account; [key] is "owner_id_playlist_id" with "_access_key" when VK gives one. */
internal data class VkPlaylist(val key: String, val title: String, val count: Int, val cover: String?)

internal class VkMusicListClient {
    @Volatile private var libraryId: String? = null
    @Volatile private var accessToken: String? = null
    @Volatile private var userId: String? = null

    fun load(key: MusicListKey, cursor: VkCursor?, cookie: String?, userAgent: String): VkListPage {
        val offset = cursor?.offset ?: 0
        return withToken(cookie, userAgent) { token ->
            fun api(method: String, vararg params: Pair<String, String>): JSONObject =
                call(method, params.toMap(), token, userAgent)
            when (key.source) {
                MusicSource.MIX -> {
                    val params = mutableMapOf("mix_id" to "common", "count" to mixBatch.toString(),
                        // 0 starts the stream anew, 1 continues the one VK is already serving.
                        "append" to if (offset > 0) "1" else "0", "access_token" to token)
                    if (key.query.isNotEmpty()) params["options"] = key.query
                    val response = post("$apiOrigin/method/audio.getStreamMixAudios?$apiQuery", params, userAgent)
                    checkApiError(response)
                    val rows = parseVkAudioRows(response.getJSONArray("response"), offset)
                    VkListPage(rows, VkCursor(offset + rows.size).takeIf { rows.isNotEmpty() })
                }
                MusicSource.COLLECTION -> {
                    if (cursor?.block != null && cursor.from != null) {
                        val response = api("catalog.getBlockItems", "block_id" to cursor.block, "start_from" to cursor.from)
                        parseLibraryPage(response, response.getJSONObject("block"), cursor)
                    } else if (cursor != null) {
                        // An offset alone asks for long pages, for the car: the catalog of the screen starts with 15 tracks.
                        parseVkAudioPage(api("audio.get", "count" to audioPage.toString(), "offset" to offset.toString()), offset)
                    } else {
                        val sectionId = libraryId ?: librarySectionId(api("catalog.getAudio", "need_blocks" to "0"))
                        val response = api("catalog.getSection", "section_id" to sectionId)
                        libraryId = sectionId
                        val blocks = response.getJSONObject("section").getJSONArray("blocks")
                        val block = (0 until blocks.length()).firstNotNullOfOrNull { index ->
                            blocks.optJSONObject(index)?.takeIf { it.has("audios_ids") }
                        }
                        if (block == null && (response.optJSONArray("audios")?.length() ?: 0) == 0) VkListPage(emptyList())
                        else parseLibraryPage(response, block ?: throw JSONException("Missing library block"), null)
                    }
                }
                MusicSource.CHART -> {
                    val (owner, playlist, access) = CHART_PATH.substringAfterLast('/').split('_')
                    val response = api("audio.get", "owner_id" to owner, "playlist_id" to playlist,
                        "access_key" to access, "count" to "100")
                    VkListPage(parseVkAudioRows(response.getJSONArray("items"), 0))
                }
                MusicSource.SEARCH -> {
                    val response = api("catalog.getAudioSearch", "query" to key.query,
                        "need_blocks" to "1", "screen_ref" to "search_music_service")
                    VkListPage(parseVkSearchRows(response))
                }
                MusicSource.PLAYLIST -> {
                    if (!playlistKey.matches(key.query)) throw IOException("Invalid VK playlist key")
                    val parts = key.query.split('_')
                    parseVkAudioPage(api("audio.get", *listOfNotNull("owner_id" to parts[0], "playlist_id" to parts[1],
                        parts.getOrNull(2)?.let { "access_key" to it }, "count" to audioPage.toString(),
                        "offset" to offset.toString()).toTypedArray()), offset)
                }
            }
        }
    }

    /** The playlists and albums of the account, its own and the ones it added. */
    fun playlists(cookie: String?, userAgent: String): List<VkPlaylist> = withToken(cookie, userAgent) { token ->
        val owner = userId ?: run {
            val response = post("$apiOrigin/method/users.get?$apiQuery", mapOf("access_token" to token), userAgent)
            checkApiError(response)
            response.getJSONArray("response").getJSONObject(0).getLong("id").toString()
        }
        userId = owner
        parseVkPlaylists(call("audio.getPlaylists", mapOf("owner_id" to owner, "count" to "100"), token, userAgent)
            .getJSONArray("items"))
    }

    private fun librarySectionId(response: JSONObject): String {
        val sections = response.getJSONObject("catalog").getJSONArray("sections")
        return (0 until sections.length()).firstNotNullOfOrNull { index ->
            sections.optJSONObject(index)?.takeIf { librarySection.containsMatchIn(it.optString("url")) }?.getString("id")
        } ?: throw JSONException("Missing VK library")
    }

    fun mixSettings(cookie: String?, userAgent: String): MixSettings = withToken(cookie, userAgent) { token ->
        val response = post("$apiOrigin/method/audio.getStreamMixSettings?$apiQuery",
            mapOf("mix_id" to "common", "access_token" to token), userAgent)
        checkApiError(response)
        parseMixSettings(response.opt("response"))
    }

    fun audio(row: MusicRow, cookie: String?, userAgent: String): JSONObject {
        val key = audioId(row)
        return withToken(cookie, userAgent) { token ->
            val response = post("$apiOrigin/method/audio.getById?$apiQuery",
                mapOf("audios" to key, "access_token" to token), userAgent)
            checkApiError(response)
            val item = response.getJSONArray("response").optJSONObject(0)
            if (item == null || item.optLong("owner_id").toString() + "_" + item.optLong("id") != row.key) {
                throw IOException("VK track is unavailable")
            }
            item
        }
    }

    /** The key of a track with the access key VK asks of some tracks. */
    private fun audioId(row: MusicRow): String {
        if (!trackKey.matches(row.key)) throw IOException("Invalid VK track key")
        return row.accessKey?.takeIf(accessKey::matches)?.let { row.key + "_" + it } ?: row.key
    }

    /** The words of a track, or null when VK has none. */
    fun lyrics(row: MusicRow, cookie: String?, userAgent: String): Lyrics? {
        val params = mapOf("audio_id" to audioId(row))
        val response = try {
            try {
                withToken(cookie, userAgent) { token -> call("audio.getLyrics", params, token, userAgent) }
            } catch (error: VkApiError) {
                if (error.code == noLyrics || error.code in limits) throw error
                // Only the full website shows words, so VK may refuse them to the token of the mobile one.
                val token = post(tokenUrl, mapOf("app_id" to siteId, "version" to "1"), userAgent, cookie, site)
                    .optJSONObject("data")?.optString("access_token")?.takeIf(String::isNotBlank) ?: throw error
                post("$apiOrigin/method/audio.getLyrics?v=$apiVersion&client_id=$siteId", params + ("access_token" to token),
                    userAgent, origin = site).also(::checkApiError).getJSONObject("response")
            }
        } catch (error: VkApiError) {
            if (error.code == noLyrics) return null
            throw error
        }
        return parseVkLyrics(response)
    }

    /** Adds the track to My Music and returns the key of the copy VK keeps there. */
    fun add(row: MusicRow, cookie: String?, userAgent: String): String {
        if (!trackKey.matches(row.key)) throw IOException("Invalid VK track key")
        val (owner, id) = row.key.split('_')
        val access = row.accessKey?.takeIf(accessKey::matches)
        return withToken(cookie, userAgent) { token ->
            parseAddedVkAudio(call("audio.add",
                listOfNotNull("owner_id" to owner, "audio_id" to id, access?.let { "access_key" to it }).toMap(), token, userAgent))
        }
    }

    /** Takes the copy under [key] out of My Music. */
    fun delete(key: String, access: String?, cookie: String?, userAgent: String) {
        if (!trackKey.matches(key)) throw IOException("Invalid VK track key")
        val (owner, id) = key.split('_')
        withToken(cookie, userAgent) { token ->
            val response = post("$apiOrigin/method/audio.delete?$apiQuery", listOfNotNull("owner_id" to owner, "audio_id" to id,
                access?.takeIf(accessKey::matches)?.let { "access_key" to it }, "access_token" to token).toMap(), userAgent)
            checkApiError(response)
            if (!vkAudioDeleted(response.opt("response"), key)) throw IOException("VK did not delete the track")
        }
    }

    /** Puts the copy under [key], just taken out of My Music, back at its place, as the plus of the VK website does. */
    fun restore(key: String, cookie: String?, userAgent: String) {
        if (!trackKey.matches(key)) throw IOException("Invalid VK track key")
        val (owner, id) = key.split('_')
        withToken(cookie, userAgent) { token ->
            if (!vkAudioRestored(call("audio.restore", mapOf("owner_id" to owner, "audio_id" to id), token, userAgent), key)) {
                throw IOException("VK did not restore the track")
            }
        }
    }

    /** VK's shared track ids of the tracks under [keys], a hundred per request. */
    fun trackIds(keys: List<String>, cookie: String?, userAgent: String): Map<String, Long> = withToken(cookie, userAgent) { token ->
        buildMap {
            for (chunk in keys.filter(trackKey::matches).distinct().chunked(100)) {
                val response = post("$apiOrigin/method/audio.getById?$apiQuery",
                    mapOf("audios" to chunk.joinToString(","), "access_token" to token), userAgent)
                checkApiError(response)
                putAll(parseVkTrackIds(response.getJSONArray("response")))
            }
        }
    }

    private fun <T> withToken(cookie: String?, userAgent: String, request: (String) -> T): T {
        fun attempt(): T {
            val current = accessToken ?: token(cookie, userAgent).also { accessToken = it }
            return request(current)
        }
        return try {
            attempt()
        } catch (_: VkListTokenExpired) {
            libraryId = null
            accessToken = null
            try {
                attempt()
            } catch (_: VkListTokenExpired) {
                throw VkListLoginRequired()
            }
        }
    }

    private fun token(cookie: String?, userAgent: String): String {
        if (cookie.isNullOrBlank()) throw VkListLoginRequired()
        val response = post(tokenUrl, mapOf("app_id" to clientId, "version" to apiVersion), userAgent, cookie)
        return response.optJSONObject("data")?.optString("access_token")?.takeIf(String::isNotBlank)
            ?: throw VkListLoginRequired()
    }

    private fun call(method: String, params: Map<String, String>, token: String, userAgent: String): JSONObject {
        val result = post("$apiOrigin/method/$method?$apiQuery",
            params + ("access_token" to token), userAgent)
        checkApiError(result)
        return result.getJSONObject("response")
    }

    private fun checkApiError(result: JSONObject) {
        val error = result.optJSONObject("error") ?: return
        val code = error.optInt("error_code")
        if (code == 5) throw VkListTokenExpired()
        throw VkApiError(code)
    }

    private fun post(url: String, params: Map<String, String>, userAgent: String, cookie: String? = null,
                     origin: String = "https://m.vk.ru"): JSONObject {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5_000
            connection.readTimeout = 25_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            connection.setRequestProperty("Origin", origin)
            connection.setRequestProperty("Referer", "$origin/")
            connection.setRequestProperty("User-Agent", userAgent)
            if (cookie != null) connection.setRequestProperty("Cookie", cookie)
            val form = params.entries.joinToString("&") { (key, value) ->
                "$key=" + URLEncoder.encode(value, "UTF-8")
            }.toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(form.size)
            connection.outputStream.use { it.write(form) }
            if (connection.responseCode != HttpURLConnection.HTTP_OK) throw IOException("VK music request failed")
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val body = StringBuilder()
                val buffer = CharArray(8_192)
                while (true) {
                    val count = reader.read(buffer)
                    if (count < 0) break
                    if (body.length + count > 2_000_000) throw IOException("VK music response is too large")
                    body.append(buffer, 0, count)
                }
                JSONObject(body.toString())
            }
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        const val tokenUrl = "https://login.vk.ru/?act=web_token"
        private const val apiOrigin = "https://web.api.vk.ru"
        private const val clientId = "7879029"
        private const val apiVersion = "5.291"
        private const val apiQuery = "v=$apiVersion&client_id=$clientId&vk_platform=mvk"
        private const val site = "https://vk.ru"
        private const val siteId = "6287487"
        private const val noLyrics = 104
        /** Too many requests and the captcha: about the account, so another token does not help. */
        private val limits = setOf(6, 9, 14, 29)
        // One request covers about an hour of the mix, so the stream rarely asks VK for more.
        private const val mixBatch = 20
        private const val audioPage = 200
        private val trackKey = Regex("-?\\d+_\\d+")
        private val accessKey = Regex("[a-zA-Z0-9]{1,100}")
        private val librarySection = Regex("[?&]section=my(?:&|$)")
    }
}

private class VkListTokenExpired : IOException()

private val playlistKey = Regex("-?\\d+_\\d+(?:_[a-zA-Z0-9]{1,100})?")

/**
 * Playlists of `audio.getPlaylists`. One the account added from someone else opens through its `original`, which holds
 * the tracks; the cover is the playlist's own picture or the first one VK puts together from its tracks.
 */
internal fun parseVkPlaylists(items: JSONArray): List<VkPlaylist> = buildList {
    for (index in 0 until items.length().coerceAtMost(100)) {
        val item = items.optJSONObject(index) ?: continue
        val original = item.optJSONObject("original")
        val owner = (original ?: item).optLong("owner_id")
        val id = original?.optLong("playlist_id") ?: item.optLong("id")
        val key = listOf(owner.toString(), id.toString(), (original ?: item).optString("access_key"))
            .filter(String::isNotEmpty).joinToString("_")
        val title = item.optString("title").trim()
        if (owner == 0L || id <= 0L || title.isBlank() || !playlistKey.matches(key)) continue
        val photo = item.optJSONObject("photo") ?: item.optJSONArray("thumbs")?.optJSONObject(0)
        val cover = photo?.optString("photo_300")?.takeIf { it.startsWith("https://") && it.length <= 2048 }
        add(VkPlaylist(key, title.take(300), item.optInt("count").coerceAtLeast(0), cover))
    }
}

internal fun parseLibraryPage(response: JSONObject, block: JSONObject, cursor: VkCursor?): VkListPage {
    val offset = cursor?.offset ?: 0
    val ids = block.getJSONArray("audios_ids")
    val rows = parseVkAudioRows(response.optJSONArray("audios") ?: JSONArray(), 0).associateBy { it.key }
    val ordered = orderVkLibraryRows(List(ids.length()) { ids.getString(it) }, rows, offset)
    val from = (block.opt("next_from") as? String)?.takeIf { it.isNotBlank() && it != cursor?.from }
    val continuation = if (from != null && ids.length() > 0)
        VkCursor(offset + ids.length(), cursor?.block ?: block.getString("id"), from) else null
    return VkListPage(ordered, continuation)
}

/** A page of `audio.get` from [offset]; the next one starts after every track VK counted, also those left out here. */
internal fun parseVkAudioPage(response: JSONObject, offset: Int): VkListPage {
    val items = response.getJSONArray("items")
    val next = offset + items.length()
    return VkListPage(parseVkAudioRows(items, offset), VkCursor(next).takeIf { items.length() > 0 && next < response.optInt("count") })
}

/** An `audio.getLyrics` answer: lines with their times in milliseconds or, for some tracks, only the text. */
internal fun parseVkLyrics(response: JSONObject): Lyrics? {
    val lyrics = response.optJSONObject("lyrics") ?: return null
    val timed = lyrics.optJSONArray("timestamps")
    val text = lyrics.optJSONArray("text")
    val lines = if (timed != null) (0 until timed.length()).mapNotNull(timed::optJSONObject).map { line ->
        // A pause in the singing has times but no line.
        Lyrics.Line(if (line.isNull("line")) "" else line.optString("line").trim(), line.optLong("begin"))
    } else (0 until (text?.length() ?: 0)).map { Lyrics.Line(text?.optString(it).orEmpty().trim()) }
    return if (lines.any { it.text.isNotEmpty() }) Lyrics(lines) else null
}

/** Track keys ("owner_id") of an `audio.getById` answer with the shared `track_id` VK gives the recording. */
internal fun parseVkTrackIds(items: JSONArray): Map<String, Long> = buildMap {
    for (index in 0 until items.length()) {
        val audio = items.optJSONObject(index) ?: continue
        val trackId = audio.optLong("track_id").takeIf { it > 0 } ?: continue
        val owner = audio.optLong("owner_id")
        val id = audio.optLong("id")
        if (owner != 0L && id > 0L) put(owner.toString() + "_" + id, trackId)
    }
}

/** The key of the copy `audio.add` put in My Music; since API 5.289 VK answers with the new owner and id of each track. */
internal fun parseAddedVkAudio(response: JSONObject): String {
    val items = response.getJSONArray("items")
    val added = items.getJSONObject(0)
    val owner = added.getLong("new_owner_id")
    val id = added.getLong("new_audio_id")
    if (items.length() != 1 || response.optInt("errors_count") != 0 || owner == 0L || id <= 0L) {
        throw IOException("VK did not add the track")
    }
    return owner.toString() + "_" + id
}

/** `audio.delete` answers 1, or since API 5.289 lists the keys it took out. */
/** VK answers a restore with the audio it brought back. */
internal fun vkAudioRestored(response: JSONObject, key: String): Boolean = "${response.optLong("owner_id")}_${response.optLong("id")}" == key

internal fun vkAudioDeleted(response: Any?, key: String): Boolean = response == 1 ||
    (response as? JSONObject)?.optJSONArray("audio_ids")?.let { ids -> (0 until ids.length()).any { ids.optString(it) == key } } == true

internal fun orderVkLibraryRows(keys: List<String>, rows: Map<String, MusicRow>, offset: Int = 0): List<MusicRow> =
    keys.mapNotNull { rows[it.split('_', limit = 3).take(2).joinToString("_")] }
        .mapIndexed { index, row -> row.copy(index = index + offset) }

internal fun parseVkAudioRows(items: JSONArray, offset: Int): List<MusicRow> = buildList {
    for (index in 0 until items.length().coerceAtMost(1_000)) {
        val audio = items.optJSONObject(index) ?: continue
        val owner = audio.optLong("owner_id")
        val id = audio.optLong("id")
        val title = audio.optString("title").trim()
        if (owner == 0L || id <= 0L || title.isBlank()) continue
        // VK keeps «Remix» or «Remastered 2014» apart from the name.
        val version = if (audio.isNull("subtitle")) "" else audio.optString("subtitle").trim()
        val duration = audio.optInt("duration").coerceAtLeast(0)
        val thumb = audio.optJSONObject("thumb") ?: audio.optJSONObject("album")?.optJSONObject("thumb")
        val cover = thumb?.optString("photo_300")?.takeIf { it.startsWith("https://") && it.length <= 2048 }
        add(MusicRow(owner.toString() + "_" + id, index + offset,
            (if (version.isEmpty()) title else "$title ($version)").take(300), audio.optString("artist").trim().take(300),
            String.format(Locale.ROOT, "%d:%02d", duration / 60, duration % 60), audio.opt("like") as? Boolean, cover,
            audio.optString("access_key").takeIf(String::isNotBlank), audio.optLong("track_id").takeIf { it > 0 },
            (duration * 1_000L).takeIf { it > 0 }))
    }
}

internal fun parseVkSearchRows(response: JSONObject): List<MusicRow> {
    val catalog = response.getJSONObject("catalog")
    val sections = catalog.getJSONArray("sections")
    val sectionId = catalog.getString("default_section")
    val section = (0 until sections.length()).firstNotNullOfOrNull { index ->
        sections.optJSONObject(index)?.takeIf { it.optString("id") == sectionId }
    }
    val blocks = section?.optJSONArray("blocks") ?: return emptyList()
    val rows = parseVkAudioRows(response.optJSONArray("audios") ?: JSONArray(), 0).associateBy { it.key }
    val tracks = linkedSetOf<String>()
    for (index in 0 until blocks.length()) {
        val ids = blocks.optJSONObject(index)?.optJSONArray("audios_ids") ?: continue
        for (i in 0 until ids.length()) tracks.add(ids.optString(i))
    }
    return tracks.mapNotNull(rows::get).mapIndexed { index, row -> row.copy(index = index) }
}
