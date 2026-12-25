package local.vkprototype.modules

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import local.vkprototype.vkweb.MusicRow
import local.vkprototype.vkweb.VkStream
import local.vkprototype.vkweb.downloadFile
import local.vkprototype.vkweb.offlineUrl
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import kotlin.math.abs

/** The uncensored recording of a track, with its [title] when the service has changed it and its [words] when the base has them. */
internal class Original(val id: String, val audio: URI, val durationMs: Long?, val words: URI?, val title: String?)

/**
 * The base of F_ckCensor: originals of the tracks Russian services censor or take down. It knows a track by its Yandex Music
 * id; [byTitle] has the names of the artists with each original.
 */
internal class Originals(
    private val byId: Map<String, Original>, private val byTitle: Map<String, List<Pair<Set<String>, Original>>>,
) {
    val size: Int get() = byId.size

    fun yandex(id: String): Original? = byId[id]

    /**
     * The original of a VK track, found by its artist and title. A concert recording or another song may have the same ones, so
     * the length decides: a censored track is as long as its original or, when it was cut, as Yandex Music has it, which
     * [censoredMs] tells by the id.
     */
    fun vk(row: MusicRow, censoredMs: (id: String) -> Long?): Original? {
        val artists = artistNames(row.artist)
        val named = byTitle[plainName(row.title)].orEmpty().filter { (names, _) -> names.any(artists::contains) }.map { it.second }
        fun fits(length: Long?) = length != null && row.durationMs != null && abs(length - row.durationMs) <= 3_000
        return named.firstOrNull { fits(it.durationMs) } ?: named.firstOrNull { fits(censoredMs(it.id)) }
    }
}

/** [list] is list_v2.json of the base and [table] its README, the only place where it names most of the tracks. */
internal fun parseOriginals(list: String, table: String): Originals {
    val byId = HashMap<String, Original>()
    val byTitle = HashMap<String, MutableList<Pair<Set<String>, Original>>>()
    fun name(id: String, title: String, artists: List<String>) {
        val original = byId[id] ?: return
        byTitle.getOrPut(plainName(title)) { mutableListOf() } += artists.flatMap(::artistNames).toSet() to original
    }
    for (source in JSONObject(list).getJSONArray("sources").objects()) {
        val details = source.optJSONObject("tracks") ?: JSONObject()
        for (storage in source.optJSONArray("tracksStorages").objects()) {
            val ids = storage.optJSONArray("trackIds") ?: continue
            for (index in 0 until ids.length()) {
                // A bare id or an object, where «v» changes together with the file.
                val item = ids.optJSONObject(index)
                val id = (item?.opt("id") ?: ids.get(index)).toString()
                val version = item?.opt("v")?.let { "?v=$it" }.orEmpty()
                val audio = baseLink(storage.optString("urlTemplate").replace("%%", id) + version) ?: continue
                val detail = details.optJSONObject(id)
                byId[id] = Original(id, audio, item?.optLong("durationMs")?.takeIf { it > 0 },
                    detail?.optJSONObject("__fckCensor")?.optString("lyrics")?.let(::baseLink),
                    detail?.optString("title")?.takeIf(String::isNotEmpty))
            }
        }
        // Tracks Yandex Music no longer has at all are named here.
        for (id in details.keys()) {
            val detail = details.optJSONObject(id) ?: continue
            name(id, detail.optString("title"), detail.optJSONArray("artists").objects().map { it.optString("name") })
        }
    }
    for (line in table.lineSequence()) {
        val (title, id, artists) = tableRow.find(line.replace(entity, "&"))?.destructured ?: continue
        name(id, title, tableArtist.findAll(artists).map { it.groupValues[1] }.toList())
    }
    return Originals(byId, byTitle)
}

private val originalHosts = setOf("s3.spb.sprinthost.ru", "raw.githubusercontent.com")
private val tableRow = Regex("""\| \[(.*)]\(https://music\.yandex\.ru/track/(\d+)\) \| (.*) \|$""")
private val tableArtist = Regex("""\[(.*?)]\(https://music\.yandex\.ru/artist/\d+\)""")
private val entity = Regex("&[a-z]+;")
private val credits = Regex("""(?<=[\s(\[;])(?:feat|ft|prod)\b[^)\];]*""", RegexOption.IGNORE_CASE)
private val artistBreak = Regex("""[,;/&]|\s(?:feat|ft)\b|\s[xх×и]\s""", RegexOption.IGNORE_CASE)

private fun JSONArray?.objects(): List<JSONObject> = (0 until (this?.length() ?: 0)).mapNotNull { this?.optJSONObject(it) }

/** The base writes its links without https. */
private fun baseLink(text: String): URI? = offlineUrl(if ("://" in text) text else "https://$text", originalHosts)

/** Letters and digits alone: the services write one name with different marks and put «feat.» and «prod.» in different places. */
private fun plainName(name: String): String =
    name.replace(credits, "").lowercase(Locale.ROOT).replace('ё', 'е').filter(Char::isLetterOrDigit)

/** Each artist of the line and the whole line, as some names have a comma or an ampersand of their own. */
private fun artistNames(line: String): Set<String> =
    (line.split(artistBreak) + line).map(::plainName).filter(String::isNotEmpty).toSet()

/** The base in [folder] of the phone: read when switched on, then renewed once a day while the app runs. */
internal class OriginalsBase(private val folder: File, private val scope: CoroutineScope) {
    /** Null while switched off and until the first download. */
    var tracks by mutableStateOf<Originals?>(null)
        private set
    private var reading: Job? = null
    private var updates: Job? = null
    private val list = File(folder, "list_v2.json")
    private val table = File(folder, "README.md")

    fun switch(on: Boolean) {
        if (on == (updates != null)) return
        reading?.cancel()
        updates?.cancel()
        updates = null
        tracks = null
        if (!on) return
        val read = scope.launch { tracks = withContext(Dispatchers.IO) { parse(list, table) } }
        reading = read
        updates = scope.launch {
            read.join()
            while (true) {
                update()?.let { tracks = it }
                delay(RETRY_MS)
            }
        }
    }

    private fun parse(list: File, table: File): Originals? = try {
        parseOriginals(list.readText(), table.readText())
    } catch (_: IOException) {
        null
    } catch (_: JSONException) {
        null
    }

    /** The new base, or null while the one on the phone is less than a day old and when no mirror gives a readable one. */
    private suspend fun update(): Originals? = withContext(Dispatchers.IO) {
        if (tracks != null && System.currentTimeMillis() - list.lastModified() in 0 until DAY_MS) return@withContext null
        folder.mkdirs()
        val files = listOf(list, table).associateWith { File(folder, it.name + ".tmp") }
        MIRRORS.firstNotNullOfOrNull { mirror ->
            try {
                for ((file, fresh) in files) downloadFile(URI(mirror + file.name), fresh, listOf("application/json", "text/plain"), 8_000_000, AGENT)
                parse(files.getValue(list), files.getValue(table))?.also {
                    for ((file, fresh) in files) Files.move(fresh.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            } catch (_: IOException) {
                null
            }
        }
    }

    private suspend fun find(row: MusicRow): Original? {
        reading?.join()
        val base = tracks ?: return null
        return when (row.service) {
            MusicService.YANDEX -> base.yandex(row.serviceId)
            MusicService.VK -> withContext(Dispatchers.IO) { base.vk(row, ::censoredMs) }
            MusicService.YOUTUBE -> null
        }
    }

    /** The length of a track at Yandex Music, which tells it without an account. */
    private fun censoredMs(id: String): Long? = try {
        val answer = connect(URI("https://api.music.yandex.net/tracks/$id")).inputStream.bufferedReader().use { it.readText() }
        JSONObject(answer).getJSONArray("result").getJSONObject(0).getLong("durationMs")
    } catch (_: IOException) {
        null
    } catch (_: JSONException) {
        null
    }

    /** The original of [row], or null when there is none or its server is silent: then the service's own audio plays. */
    suspend fun stream(row: MusicRow): VkStream? {
        val audio = find(row)?.audio ?: return null
        if (!withContext(Dispatchers.IO) { answers(audio) }) return null
        return VkStream(audio, 0, AGENT, originalHosts, cacheKey = audio.toString(), original = true)
    }

    /** Asked before the player, which would wait for a silent server for half a minute. */
    private fun answers(uri: URI): Boolean = try {
        connect(uri).apply { requestMethod = "HEAD" }.responseCode == 200
    } catch (_: IOException) {
        false
    }

    /** Waits little, as the track is about to play. */
    private fun connect(uri: URI) = (uri.toURL().openConnection() as HttpURLConnection).apply {
        instanceFollowRedirects = false
        connectTimeout = 4_000
        readTimeout = 4_000
        setRequestProperty("User-Agent", AGENT)
    }

    /** The uncensored words of [row], or null when the base has none or does not give them. */
    suspend fun words(row: MusicRow): Lyrics? {
        val link = find(row)?.words ?: return null
        return withContext(Dispatchers.IO) {
            try {
                val file = File.createTempFile("words", null, folder)
                try {
                    downloadFile(link, file, listOf("text/plain"), 500_000, AGENT)
                    storedLyrics(file.readText())
                } finally {
                    file.delete()
                }
            } catch (_: IOException) {
                null
            }
        }
    }

    private companion object {
        const val AGENT = "Android"
        const val DAY_MS = 24 * 60 * 60_000L
        const val RETRY_MS = 15 * 60_000L
        /** The first opens in Russia without a VPN; the base is made on the second. */
        val MIRRORS = listOf("https://s3.spb.sprinthost.ru/s3-1030490/",
            "https://raw.githubusercontent.com/fcensor-data/FkCensorData/refs/heads/main/")
    }
}
