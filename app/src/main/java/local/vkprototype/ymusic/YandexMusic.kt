package local.vkprototype.ymusic

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import local.vkprototype.data.settingsStore
import local.vkprototype.data.yandexTokenKey
import local.vkprototype.vkweb.MusicListKey
import local.vkprototype.vkweb.MusicRow
import local.vkprototype.vkweb.MusicSnapshot
import local.vkprototype.vkweb.MusicSource
import local.vkprototype.vkweb.VkCursor
import local.vkprototype.vkweb.VkListPage
import local.vkprototype.vkweb.VkStream
import local.vkprototype.vkweb.downloadFile
import local.vkprototype.vkweb.offlineUrl
import java.io.File
import java.io.IOException

private const val PAGE = 100

/**
 * The Yandex Music account and its lists, keyed like the VK ones: «Моя музыка» holds «Мне нравится» under an empty
 * query and a playlist under "owner:kind", and the mix key stands for My Wave.
 */
internal class YandexMusic(private val context: Context, private val scope: CoroutineScope) {
    private class Load(val key: MusicListKey)

    /** The stored token has been read, so [signedIn] is final. */
    var ready by mutableStateOf(false)
        private set
    var signedIn by mutableStateOf(false)
        private set
    var account by mutableStateOf<YandexAccount?>(null)
        private set
    var accountFailed by mutableStateOf(false)
        private set
    var playlists by mutableStateOf<List<YandexPlaylist>?>(null)
        private set
    var liked by mutableStateOf(emptySet<String>())
        private set
    var likePending by mutableStateOf<String?>(null)
        private set
    private var client: YandexMusicClient? = null
    private val lists = mutableStateMapOf<MusicListKey, MusicSnapshot>()
    private val failed = mutableStateMapOf<MusicListKey, Boolean>()
    private val expires = mutableMapOf<MusicListKey, Long>()
    private val ids = mutableMapOf<MusicListKey, List<String>>()
    private var load by mutableStateOf<Load?>(null)
    private var loadJob: Job? = null
    private var accountJob: Job? = null
    private var waveSession: String? = null
    private var waveQueue = emptyList<String>()

    private val startup = scope.launch {
        val token = try {
            context.settingsStore.data.first()[yandexTokenKey]
        } catch (_: IOException) {
            null
        }
        if (token != null && client == null) {
            client = YandexMusicClient(token)
            signedIn = true
        }
        ready = true
    }

    fun snapshot(key: MusicListKey): MusicSnapshot? = lists[key]

    /** The playlists for Android Auto, which has no screen to wait on them: read once per sign-in like [refresh] does. */
    suspend fun awaitPlaylists(): List<YandexPlaylist> {
        startup.join()
        refresh()
        accountJob?.join()
        return playlists ?: throw if (client == null) YandexLoginRequired() else IOException("Yandex playlists did not load")
    }

    fun isLoading(key: MusicListKey): Boolean = load?.key == key

    fun failed(key: MusicListKey): Boolean = failed[key] == true

    /** Reads the account, likes and playlists once per sign-in; [force] reads them again. */
    fun refresh(force: Boolean = false) {
        if (client == null || accountJob?.isActive == true || !force && account != null && playlists != null) return
        accountJob = scope.launch {
            try {
                val uid = currentAccount().uid
                val likes = api { it.likedIds(uid) }
                liked = likes.mapTo(mutableSetOf()) { YANDEX_KEY + it }
                playlists = api { it.playlists(uid) }
                accountFailed = false
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                accountFailed = true
            }
        }
    }

    fun selectList(key: MusicListKey, refresh: Boolean = false) {
        if (client == null || key.source == MusicSource.MIX || key.source == MusicSource.SEARCH && key.query.isBlank()) return
        if (key.source == MusicSource.COLLECTION && playlists == null) refresh()
        val fresh = lists[key] != null && (key.source == MusicSource.SEARCH || SystemClock.elapsedRealtime() < (expires[key] ?: 0))
        if (load?.key == key || !refresh && fresh) return
        start(key, null)
    }

    fun loadMore(key: MusicListKey) {
        val next = lists[key]?.nextPage ?: return
        if (load == null) start(key, next)
    }

    fun cancelLoad() {
        load = null
        loadJob?.cancel()
        loadJob = null
    }

    private fun start(key: MusicListKey, cursor: VkCursor?) {
        loadJob?.cancel()
        val current = Load(key)
        load = current
        failed.remove(key)
        if (key.source == MusicSource.SEARCH) lists.keys.filter { it.source == MusicSource.SEARCH && it != key }.forEach(lists::remove)
        loadJob = scope.launch {
            try {
                val page = loadQueuePage(key, cursor)
                val previous = lists[key]?.rows.takeIf { cursor != null }.orEmpty()
                lists[key] = MusicSnapshot(key.source, key.query, (previous + page.rows).distinctBy { it.key }, null, page.nextPage)
                if (cursor == null) expires[key] = SystemClock.elapsedRealtime() + 60_000
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (load === current) failed[key] = true
            } finally {
                if (load === current) load = null
            }
        }
    }

    /** One page of a list for the player queue; My Wave never ends, so its cursor only counts the tracks. */
    suspend fun loadQueuePage(key: MusicListKey, cursor: VkCursor?): VkListPage {
        val offset = cursor?.offset ?: 0
        return when (key.source) {
            MusicSource.MIX -> wavePage(offset)
            MusicSource.CHART -> VkListPage(api { it.chart() })
            MusicSource.SEARCH -> VkListPage(api { it.search(key.query) })
            // Playlists of Yandex Music are its collection with the playlist id.
            MusicSource.COLLECTION, MusicSource.PLAYLIST -> {
                val all = ids[key].takeIf { offset > 0 } ?: collectionIds(key)
                val rows = api { it.tracks(all.drop(offset).take(PAGE)) }
                VkListPage(rows.mapIndexed { index, row -> row.copy(index = offset + index) },
                    VkCursor(offset + PAGE).takeIf { it.offset < all.size })
            }
        }
    }

    private suspend fun wavePage(offset: Int): VkListPage {
        val wave = try {
            api { it.wave(waveSession.takeIf { offset > 0 }, waveQueue) }
        } catch (error: YandexLoginRequired) {
            throw error
        } catch (error: IOException) {
            // A wave session that Yandex has dropped is replaced with a new one.
            if (offset == 0) throw error
            api { it.wave(null, emptyList()) }
        }
        waveSession = wave.session
        waveQueue = ((if (offset > 0) waveQueue else emptyList()) + wave.rows.map { it.yandexId }).takeLast(20)
        return VkListPage(wave.rows.mapIndexed { index, row -> row.copy(index = offset + index) },
            VkCursor(offset + wave.rows.size.coerceAtLeast(1)))
    }

    private suspend fun collectionIds(key: MusicListKey): List<String> {
        val playlist = key.query.split(':').mapNotNull(String::toLongOrNull).takeIf { it.size == 2 }
        val all = if (playlist != null) api { it.playlistIds(playlist[0], playlist[1]) }
        else currentAccount().uid.let { uid -> api { it.likedIds(uid) } }
        ids[key] = all
        if (playlist == null) liked = all.mapTo(mutableSetOf()) { YANDEX_KEY + it }
        return all
    }

    fun toggleLike(row: MusicRow, onResult: (Boolean) -> Unit) {
        if (client == null || likePending != null) return onResult(false)
        val add = row.key !in liked
        likePending = row.key
        scope.launch {
            try {
                val uid = currentAccount().uid
                api { it.like(uid, row.yandexId, add) }
                liked = if (add) liked + row.key else liked - row.key
                updateLikes(row, add)
                onResult(true)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                onResult(false)
            } finally {
                likePending = null
            }
        }
    }

    private fun updateLikes(row: MusicRow, add: Boolean) {
        val key = MusicListKey(MusicSource.COLLECTION)
        val all = ids[key] ?: return
        val at = all.indexOf(row.yandexId)
        ids[key] = if (add) listOf(row.yandexId) + (all - row.yandexId) else all - row.yandexId
        val list = lists[key] ?: return
        // The next page starts after the loaded ids, so it moves with the ones added or removed before it.
        val shift = when {
            add && at < 0 -> 1
            !add && at >= 0 && at < (list.nextPage?.offset ?: Int.MAX_VALUE) -> -1
            else -> 0
        }
        val rows = list.rows.filter { it.key != row.key }
        lists[key] = list.copy(rows = if (add) listOf(row.copy(index = -1)) + rows else rows,
            nextPage = list.nextPage?.let { VkCursor(it.offset + shift) })
    }

    fun signIn(token: String, onResult: (Boolean) -> Unit) {
        scope.launch {
            try {
                val candidate = YandexMusicClient(token)
                val checked = withContext(Dispatchers.IO) { candidate.account() }
                context.settingsStore.edit { it[yandexTokenKey] = token }
                reset()
                client = candidate
                signedIn = true
                account = checked
                refresh()
                onResult(true)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                onResult(false)
            }
        }
    }

    fun signOut() {
        reset()
        scope.launch {
            try {
                context.settingsStore.edit { it.remove(yandexTokenKey) }
            } catch (_: IOException) {
                // The token stays on the device only; the next start signs in with it again.
            }
        }
    }

    fun clearCache() {
        clearLists()
        refresh(force = true)
    }

    private fun clearLists() {
        cancelLoad()
        lists.clear()
        failed.clear()
        expires.clear()
        ids.clear()
        playlists = null
    }

    private fun reset() {
        clearLists()
        accountJob?.cancel()
        client = null
        signedIn = false
        account = null
        accountFailed = false
        liked = emptySet()
        waveSession = null
        waveQueue = emptyList()
    }

    /** Yandex serves its own files, so unlike VK the stream has no expected duration (0) to check. */
    suspend fun stream(row: MusicRow): VkStream = VkStream(api { it.audioUrl(row.yandexId) }, 0, YANDEX_USER_AGENT, YANDEX_HOSTS)

    /** A track is kept without its cover when the picture cannot be downloaded. */
    suspend fun downloadCover(row: MusicRow, cover: File) {
        val picture = row.cover?.let { offlineUrl(it, YANDEX_COVER_HOSTS) } ?: return
        try {
            downloadFile(picture, cover, listOf("image/"), 2_000_000, YANDEX_USER_AGENT)
        } catch (_: IOException) {
            cover.delete()
        }
    }

    private suspend fun currentAccount(): YandexAccount = account ?: api { it.account() }.also { account = it }

    /** Runs a blocking call off the main thread; a rejected token signs the app out of Yandex. */
    private suspend fun <T> api(block: (YandexMusicClient) -> T): T {
        // Android Auto can ask for a list as soon as the service starts, before the stored token is read.
        startup.join()
        val current = client ?: throw YandexLoginRequired()
        val result = try {
            withContext(Dispatchers.IO) { block(current) }
        } catch (error: YandexLoginRequired) {
            if (client === current) signOut()
            throw error
        }
        if (client !== current) throw IOException("Yandex session changed")
        return result
    }
}
