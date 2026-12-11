package local.vkprototype.vkweb

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

internal class VkListLoginRequired : IOException()

internal class VkApiError(val code: Int) : IOException("VK rejected the music request ($code)")

internal data class VkListPage(val rows: List<MusicRow>, val nextOffset: Int? = null)

internal class VkMusicListClient {
    @Volatile private var accessToken: String? = null

    fun load(key: MusicListKey, offset: Int, cookie: String?, userAgent: String): VkListPage {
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
                    VkListPage(rows, (offset + rows.size).takeIf { rows.isNotEmpty() })
                }
                MusicSource.COLLECTION -> {
                    val response = api("audio.get", "count" to "50", "offset" to offset.toString())
                    val items = response.getJSONArray("items")
                    val next = offset + items.length()
                    VkListPage(parseVkAudioRows(items, offset),
                        next.takeIf { items.length() > 0 && it < response.getInt("count") && it < 1_000 })
                }
                MusicSource.CHART -> {
                    val ids = api("audio.getIdsBySource", "source" to "playlist",
                        "entity_id" to CHART_PATH.substringAfterLast('/'), "ref" to "").getJSONArray("audios")
                    val keys = (0 until ids.length().coerceAtMost(100)).mapNotNull { index ->
                        ids.optJSONObject(index)?.optString("audio_id")?.takeIf(audioKey::matches)
                    }
                    if (keys.isEmpty()) return@withToken VkListPage(emptyList())
                    val response = post("$apiOrigin/method/audio.getById?$apiQuery",
                        mapOf("audios" to keys.joinToString(","), "access_token" to token), userAgent)
                    checkApiError(response)
                    val rows = parseVkAudioRows(response.getJSONArray("response"), 0).associateBy { it.key }
                    VkListPage(orderVkChartRows(keys, rows))
                }
                MusicSource.SEARCH -> {
                    val response = api("catalog.getAudioSearch", "query" to key.query,
                        "need_blocks" to "1", "screen_ref" to "search_music_service")
                    VkListPage(parseVkSearchRows(response))
                }
            }
        }
    }

    fun mixSettings(cookie: String?, userAgent: String): MixSettings = withToken(cookie, userAgent) { token ->
        val response = post("$apiOrigin/method/audio.getStreamMixSettings?$apiQuery",
            mapOf("mix_id" to "common", "access_token" to token), userAgent)
        checkApiError(response)
        parseMixSettings(response.opt("response"))
    }

    fun audio(row: MusicRow, cookie: String?, userAgent: String): JSONObject {
        if (!trackKey.matches(row.key)) throw IOException("Invalid VK track key")
        val key = row.accessKey?.takeIf(accessKey::matches)?.let { row.key + "_" + it } ?: row.key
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

    private fun <T> withToken(cookie: String?, userAgent: String, request: (String) -> T): T {
        fun attempt(): T {
            val current = accessToken ?: token(cookie, userAgent).also { accessToken = it }
            return request(current)
        }
        return try {
            attempt()
        } catch (_: VkListTokenExpired) {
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

    private fun post(url: String, params: Map<String, String>, userAgent: String, cookie: String? = null): JSONObject {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5_000
            connection.readTimeout = 7_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            connection.setRequestProperty("Origin", "https://m.vk.ru")
            connection.setRequestProperty("Referer", "https://m.vk.ru/")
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
        // One request covers about an hour of the mix, so the stream rarely asks VK for more.
        private const val mixBatch = 20
        private val trackKey = Regex("-?\\d+_\\d+")
        private val accessKey = Regex("[a-zA-Z0-9]{1,100}")
        private val audioKey = Regex("-?\\d+_\\d+(?:_[a-zA-Z0-9]+)?")
    }
}

private class VkListTokenExpired : IOException()

internal fun orderVkChartRows(keys: List<String>, rows: Map<String, MusicRow>): List<MusicRow> =
    keys.mapNotNull { rows[it.split('_', limit = 3).take(2).joinToString("_")] }
        .mapIndexed { index, row -> row.copy(index = index) }

internal fun parseVkAudioRows(items: JSONArray, offset: Int): List<MusicRow> = buildList {
    for (index in 0 until items.length().coerceAtMost(1_000)) {
        val audio = items.optJSONObject(index) ?: continue
        val owner = audio.optLong("owner_id")
        val id = audio.optLong("id")
        val title = audio.optString("title").trim()
        if (owner == 0L || id <= 0L || title.isBlank()) continue
        val duration = audio.optInt("duration").coerceAtLeast(0)
        val thumb = audio.optJSONObject("thumb") ?: audio.optJSONObject("album")?.optJSONObject("thumb")
        val cover = thumb?.optString("photo_300")?.takeIf { it.startsWith("https://") && it.length <= 2048 }
        add(MusicRow(owner.toString() + "_" + id, index + offset, title.take(300), audio.optString("artist").trim().take(300),
            String.format(Locale.ROOT, "%d:%02d", duration / 60, duration % 60), audio.opt("like") as? Boolean, cover,
            audio.optString("access_key").takeIf(String::isNotBlank), audio.optLong("track_id").takeIf { it > 0 }))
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
