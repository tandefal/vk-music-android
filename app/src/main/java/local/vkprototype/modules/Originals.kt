package local.vkprototype.modules

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import local.vkprototype.vkweb.MusicArtist
import local.vkprototype.vkweb.MusicCard
import local.vkprototype.vkweb.MusicListKey
import local.vkprototype.vkweb.MusicRow
import local.vkprototype.vkweb.MusicSource
import local.vkprototype.vkweb.VkStream
import local.vkprototype.vkweb.downloadFile
import local.vkprototype.vkweb.offlineUrl
import local.vkprototype.ymusic.parseYandexTrack
import local.vkprototype.ymusic.yandexArtists
import local.vkprototype.ymusic.yandexCover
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

/** The uncensored recording of a track, with its [words] when the base has them. */
internal class Original(val id: String, val audio: URI, val durationMs: Long?, val words: URI?)

/**
 * What a track of Yandex Music is really called and by whom: the service has changed the title, or the track is there under
 * the name of whoever has uploaded it again. Null and empty when the base has nothing to correct.
 */
internal class TrueNames(val title: String?, val artists: List<MusicArtist>)

/** An album of Yandex Music as it was: the ids of all its [tracks] in order. Without a [title] Yandex Music still tells the rest. */
internal class OriginalAlbum(
    val id: String, val title: String?, val date: String, val cover: String?, val artists: List<String>, val tracks: List<String>,
)

/** The base has numbers of its own for the tracks Yandex Music has removed; with one of them any request there fails. */
internal fun isRemoved(yandexId: String): Boolean = (yandexId.toLongOrNull() ?: 0) >= 600_000_000_000_000

/** A track of Yandex Music that only the base of originals has. */
internal val MusicRow.removed: Boolean get() = service == MusicService.YANDEX && isRemoved(serviceId)

/**
 * The base of F_ckCensor: originals of the tracks Russian services censor or take down. It knows a track by its Yandex Music
 * id; [byTitle] has the names of the artists with each original, [censoredMs] the lengths of the tracks at Yandex Music.
 * [names] are the true ones, [removed] the tracks that are not there any more, as rows of its lists, and [popular] orders the
 * tracks of an artist.
 */
internal class Originals(
    private val byId: Map<String, Original>, private val byTitle: Map<String, List<Pair<Set<String>, Original>>>,
    private val names: Map<String, TrueNames>, private val removed: Map<String, MusicRow>, private val albums: Map<String, OriginalAlbum>,
    private val popular: Map<String, List<String>>, private val censoredMs: Map<String, Long> = emptyMap(),
) {
    val size: Int get() = byId.size

    /** The ids whose length at Yandex Music is not known yet. */
    val unmeasured: List<String> get() = byId.keys.filter { !isRemoved(it) && it !in censoredMs }

    fun measured(censoredMs: Map<String, Long>) = Originals(byId, byTitle, names, removed, albums, popular, censoredMs)

    fun yandex(id: String): Original? = byId[id]

    fun names(id: String): TrueNames? = names[id]

    fun removed(id: String): MusicRow? = removed[id]

    fun album(id: String): OriginalAlbum? = albums[id]

    /**
     * The tracks of an artist whom Yandex Music has with the [listed] ones: before them stand those it has removed or shows under
     * other names, the popular first. One uploaded there again under the title of a removed track gives way to that track, which
     * is uncensored and needs no Plus.
     */
    fun tracksOf(artist: String, listed: List<String>): List<String> {
        val own = names.filter { (id, known) -> known.artists.any { it.id == artist } && (!isRemoved(id) || id in removed) }
        val titles = own.filterKeys(::isRemoved).values.mapNotNull { it.title }.map(::plainName).toSet()
        return ((popular[artist].orEmpty().filter(own::containsKey) + own.keys).distinct() - listed.toSet() + listed)
            .filter { id -> isRemoved(id) || names[id]?.title.let { it == null || plainName(it) !in titles } }
    }

    /** The albums of an artist the base tells about, the newest first: most of them Yandex Music has removed. */
    fun albumsOf(artist: String): List<OriginalAlbum> =
        albums.values.filter { it.title != null && artist in it.artists }.sortedByDescending { it.date }

    /** The removed tracks that fit [text]: by the title, maybe together with the artist, and by the artist alone. */
    fun search(text: String): Pair<List<MusicRow>, List<MusicRow>> = removed.values
        .filter { plainName(text).length > 1 && nameFits(text, it.title, it.artist) }
        .partition { nameFits(text, it.title) || !nameFits(text, it.artist) }

    /** The artists of removed tracks that fit [text]; the base has no photos, so the newest album lends its cover. */
    fun artists(text: String): List<MusicCard> = removed.values.flatMap { it.artists }.distinctBy { it.id }
        .filter { plainName(text).length > 1 && nameFits(text, it.name) }
        .map { MusicCard(MusicListKey(MusicSource.ARTIST, it.id), it.name, "Исполнитель", albumsOf(it.id).firstOrNull()?.cover) }

    /** The originals under the artist and the title of a VK track. */
    private fun named(row: MusicRow): List<Original> {
        val artists = artistNames(row.artist)
        return byTitle[plainName(row.title)].orEmpty().filter { (names, _) -> names.any(artists::contains) }.map { it.second }
    }

    /** False when [row] surely has no original, whatever its length. */
    fun mayHave(row: MusicRow): Boolean = if (row.service == MusicService.VK) named(row).isNotEmpty() else find(row) != null

    /**
     * The original of [row]. A VK track is found by its artist and title. A concert recording or another song may have the same
     * ones, so the [length] decides, which is asked for only then: a censored track is as long as its original or, when it was
     * cut, as the one at Yandex Music.
     */
    fun find(row: MusicRow, length: () -> Long? = row::durationMs): Original? = when (row.service) {
        MusicService.YANDEX -> yandex(row.serviceId)
        MusicService.YOUTUBE -> null
        MusicService.VK -> {
            val named = named(row)
            val ms = if (named.isEmpty()) null else length()
            fun fits(known: Long?) = known != null && ms != null && abs(known - ms) <= 3_000
            named.firstOrNull { fits(it.durationMs) } ?: named.firstOrNull { fits(censoredMs[it.id]) }
        }
    }
}

/** [list] is list_v2.json of the base and [table] its README, the only place where it names most of the tracks. */
internal fun parseOriginals(list: String, table: String): Originals {
    val byId = HashMap<String, Original>()
    val byTitle = HashMap<String, MutableList<Pair<Set<String>, Original>>>()
    // In the order of the base, which goes by the numbers as text.
    val names = sortedMapOf<String, TrueNames>()
    val removed = sortedMapOf<String, MusicRow>()
    val albums = HashMap<String, OriginalAlbum>()
    val popular = HashMap<String, List<String>>()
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
                    detail?.optJSONObject("__fckCensor")?.optString("lyrics")?.let(::baseLink))
            }
        }
        val covers = HashMap<String, String?>()
        for ((id, album) in source.optJSONObject("albums").entries()) {
            val volumes = album.optJSONArray("volumes")
            val tracks = (0 until (volumes?.length() ?: 0)).flatMap { volumes?.optJSONArray(it).objects() }.map { it.opt("id").toString() }
            val cover = album.optString("coverUri").let { baseLink(it)?.toString() ?: yandexCover(it) }
            albums[id] = OriginalAlbum(id, album.optString("title").takeIf(String::isNotEmpty), album.optString("releaseDate"), cover,
                album.optJSONArray("artists").objects().map { it.opt("id").toString() }, tracks)
            tracks.associateWithTo(covers) { cover }
        }
        // Tracks Yandex Music has renamed, lists under other artists or no longer has at all are named here.
        for ((id, detail) in details.entries()) {
            names[id] = TrueNames(detail.optString("title").takeIf(String::isNotEmpty), yandexArtists(detail))
            name(id, detail.optString("title"), detail.optJSONArray("artists").objects().map { it.optString("name") })
            val original = byId[id]?.takeIf { isRemoved(id) } ?: continue
            // What the base says of a track has the same names as the answers of Yandex Music.
            parseYandexTrack(detail.put("id", id).put("durationMs", original.durationMs), 0)?.let { removed[id] = it.copy(cover = covers[id]) }
        }
        for ((id, artist) in source.optJSONObject("artists").entries()) {
            val order = artist.optJSONObject("__fckCensor")?.optJSONArray("popular") ?: continue
            popular[id] = List(order.length(), order::optString)
        }
    }
    for (line in table.lineSequence()) {
        val (title, id, artists) = tableRow.find(line.replace(entity, "&"))?.destructured ?: continue
        name(id, title, tableArtist.findAll(artists).map { it.groupValues[1] }.toList())
    }
    return Originals(byId, byTitle, names, removed, albums, popular)
}

internal val ORIGINAL_HOSTS = setOf("s3.spb.sprinthost.ru", "raw.githubusercontent.com")
private val tableRow = Regex("""\| \[(.*)]\(https://music\.yandex\.ru/track/(\d+)\) \| (.*) \|$""")
private val tableArtist = Regex("""\[(.*?)]\(https://music\.yandex\.ru/artist/\d+\)""")
private val entity = Regex("&[a-z]+;")
private val credits = Regex("""(?<=[\s(\[;])(?:feat|ft|prod)\b[^)\];]*""", RegexOption.IGNORE_CASE)
private val artistBreak = Regex("""[,;/&]|\s(?:feat|ft)\b|\s[xх×и]\s""", RegexOption.IGNORE_CASE)

internal fun JSONArray?.objects(): List<JSONObject> = (0 until (this?.length() ?: 0)).mapNotNull { this?.optJSONObject(it) }

private fun JSONObject?.entries(): List<Pair<String, JSONObject>> =
    this?.keys()?.asSequence()?.mapNotNull { key -> optJSONObject(key)?.let { key to it } }?.toList().orEmpty()

/** The base writes its links without https. */
private fun baseLink(text: String): URI? = offlineUrl(if ("://" in text) text else "https://$text", ORIGINAL_HOSTS)

/** Letters and digits alone: the services write one name with different marks and put «feat.» and «prod.» in different places. */
private fun plainName(name: String): String =
    name.replace(credits, "").lowercase(Locale.ROOT).replace('ё', 'е').filter(Char::isLetterOrDigit)

private val notInWords = Regex("[^\\p{L}\\p{Nd}]+")
private fun plainWords(name: String): List<String> =
    name.replace(credits, "").split(notInWords).map(::plainName).filter(String::isNotEmpty)

/** Whether every word of [text] begins a word of one of the [names], which may run on: «gonefludd» fits «GONE.Fludd». */
internal fun nameFits(text: String, vararg names: String): Boolean {
    val words = names.map(::plainWords)
    return plainWords(text).all { typed ->
        words.any { name -> name.indices.any { name.drop(it).joinToString("").startsWith(typed) } }
    }
}

/** Each artist of the line and the whole line, as some names have a comma or an ampersand of their own. */
private fun artistNames(line: String): Set<String> =
    (line.split(artistBreak) + line).map(::plainName).filter(String::isNotEmpty).toSet()

/**
 * The base in [folder] of the phone: read when switched on, then renewed once a day while the app runs. With a base at hand,
 * [use] runs at the start and every quarter of an hour.
 */
internal class OriginalsBase(private val folder: File, private val scope: CoroutineScope, private val use: suspend () -> Unit) {
    /** Null while switched off and until the first download. */
    var tracks by mutableStateOf<Originals?>(null)
        private set
    private var reading: Job? = null
    private var updates: Job? = null
    private val list = File(folder, "list_v2.json")
    private val table = File(folder, "README.md")
    private val lengths = File(folder, "lengths.json")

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
                tracks?.let { base ->
                    measure(base)?.let { tracks = it }
                    use()
                }
                delay(RETRY_MS)
            }
        }
    }

    private fun parse(list: File, table: File): Originals? = try {
        parseOriginals(list.readText(), table.readText()).measured(knownLengths())
    } catch (_: IOException) {
        null
    } catch (_: JSONException) {
        null
    }

    private fun knownLengths(): Map<String, Long> = try {
        JSONObject(lengths.readText()).let { json -> json.keys().asSequence().associateWith { json.getLong(it) } }
    } catch (_: IOException) {
        emptyMap()
    } catch (_: JSONException) {
        emptyMap()
    }

    /**
     * [base] with the lengths Yandex Music tells without an account, or null when it has them all. A track keeps its length, so
     * each is asked for once: about 500 KB for the whole base, then only the new tracks.
     */
    private suspend fun measure(base: Originals): Originals? = withContext(Dispatchers.IO) {
        val asked = base.unmeasured.ifEmpty { return@withContext null }
        val known = knownLengths().toMutableMap()
        try {
            for (ids in asked.chunked(250)) {
                ensureActive()
                val connection = connect(URI("https://api.music.yandex.net/tracks"))
                connection.doOutput = true
                connection.outputStream.use { it.write("track-ids=${ids.joinToString(",")}&with-positions=false".toByteArray()) }
                val answer = JSONObject(connection.inputStream.bufferedReader().use { it.readText() }).getJSONArray("result").objects()
                val found = answer.associate { it.optString("id") to it.optLong("durationMs") }
                // A track without a length, as a withdrawn one, is not asked for again.
                ids.associateWithTo(known) { found[it] ?: 0 }
            }
        } catch (_: IOException) {
            // The rest is asked for in a quarter of an hour.
        } catch (_: JSONException) {
        }
        lengths.writeText(JSONObject(known).toString())
        base.measured(known)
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

    /** False when [row] surely has no original; while the base is being read, it may. */
    fun mayHave(row: MusicRow): Boolean = reading?.isActive == true || tracks?.mayHave(row) == true

    /** The original of [row], see [Originals.find]; [length] may read a file. */
    suspend fun find(row: MusicRow, length: () -> Long? = row::durationMs): Original? {
        reading?.join()
        val base = tracks ?: return null
        return withContext(Dispatchers.IO) { base.find(row, length) }
    }

    /** The link of [original], or null while its server is silent: then the service's own audio plays. */
    suspend fun stream(original: Original): VkStream? = withContext(Dispatchers.IO) {
        VkStream(original.audio, 0, AGENT, ORIGINAL_HOSTS, cacheKey = original.audio.toString(), original = true).takeIf { answers(it.uri) }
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

    /** The uncensored words of [original], or null when the base has none or does not give them. */
    suspend fun words(original: Original): Lyrics? {
        val link = original.words ?: return null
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
