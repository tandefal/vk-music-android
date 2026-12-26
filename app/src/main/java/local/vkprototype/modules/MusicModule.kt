package local.vkprototype.modules

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import local.vkprototype.data.settingsStore
import local.vkprototype.vkweb.MusicListKey
import local.vkprototype.vkweb.MusicRow
import local.vkprototype.vkweb.MusicSnapshot
import local.vkprototype.vkweb.MusicSource
import local.vkprototype.vkweb.VkCursor
import local.vkprototype.vkweb.VkListPage
import local.vkprototype.vkweb.VkStream
import java.io.IOException

/** A playlist of an account; [id] picks its list. */
internal data class Playlist(val id: String, val title: String, val count: Int?, val cover: String?)

/**
 * A service next to VK, which the settings switch on: its account, lists and likes. The lists are keyed like the VK ones:
 * «Моя музыка» holds «Мне нравится» under an empty query and a playlist under its id, and the mix key stands for the
 * endless mix. Each service adds its own requests through a client [C], which [connect] makes of the sign-in stored under
 * [credentialKey]; without one it makes the client of a guest, or null when the service has nothing for guests.
 */
internal abstract class MusicModule<C : Any>(
    private val context: Context, private val scope: CoroutineScope, val service: MusicService,
    private val credentialKey: Preferences.Key<String>, private val connect: (credential: String?) -> C?,
) {
    private class Load(val key: MusicListKey)

    private var client = connect(null)
    /** The stored sign-in has been read, so [signedIn] is final. */
    var ready by mutableStateOf(false)
        private set
    var signedIn by mutableStateOf(false)
        private set
    /** The account in words for the settings, once the service has named it. */
    var account by mutableStateOf<String?>(null)
        protected set
    var accountFailed by mutableStateOf(false)
        private set
    var playlists by mutableStateOf<List<Playlist>?>(null)
        private set
    var liked by mutableStateOf(emptySet<String>())
        protected set
    /** How many tracks «Мне нравится» holds, or null while the app knows only a part of them. */
    open val likedCount: Int? get() = liked.size
    var likePending by mutableStateOf<String?>(null)
        private set
    // shortcut: the lists of opened pages stay until the sign-out, some 80 KB each; drop the oldest when memory shows it.
    private val lists = mutableStateMapOf<MusicListKey, MusicSnapshot>()
    private val failed = mutableStateMapOf<MusicListKey, Exception>()
    private val expires = mutableMapOf<MusicListKey, Long>()
    private var load by mutableStateOf<Load?>(null)
    private var loadJob: Job? = null
    private var accountJob: Job? = null

    /** Reads the stored sign-in. */
    private val startup = scope.launch {
        val credential = try {
            context.settingsStore.data.first()[credentialKey]
        } catch (_: IOException) {
            null
        }
        if (credential != null && !signedIn) {
            client = connect(credential)
            signedIn = true
        }
        ready = true
    }

    /** Whether the list of [source] opens only with an account. */
    open fun needsSignIn(source: MusicSource): Boolean = true

    /** Asks the service whether it takes the sign-in of [client]; a refusal comes as an exception. */
    protected abstract fun check(client: C)

    /** Reads the account and its likes into [account] and [liked] and returns the playlists. */
    protected abstract suspend fun readAccount(): List<Playlist>

    /** One page of a list, also for the player queue; the cursor of the mix never ends. */
    abstract suspend fun loadQueuePage(key: MusicListKey, cursor: VkCursor?): VkListPage
    protected open suspend fun loadVisiblePage(key: MusicListKey, cursor: VkCursor?): VkListPage = loadQueuePage(key, cursor)

    protected abstract suspend fun setLike(row: MusicRow, add: Boolean)

    abstract suspend fun stream(row: MusicRow): VkStream

    /** The words of the track, or null when the service has none. */
    abstract suspend fun lyrics(row: MusicRow): Lyrics?

    /** Runs a blocking call off the main thread; a rejected sign-in signs the app out of the service. */
    protected suspend fun <T> api(block: (C) -> T): T {
        // Android Auto can ask for a list as soon as the service starts, before the stored sign-in is read.
        startup.join()
        val current = client ?: throw ServiceLoginRequired(service)
        val result = try {
            withContext(Dispatchers.IO) { block(current) }
        } catch (error: ServiceLoginRequired) {
            if (client === current && signedIn) signOut()
            throw error
        }
        if (client !== current) throw IOException("${service.title} session changed")
        return result
    }

    fun snapshot(key: MusicListKey): MusicSnapshot? = lists[key]

    /** The playlists for Android Auto, which has no screen to wait on them: read once per sign-in like [refresh] does. */
    suspend fun awaitPlaylists(): List<Playlist> {
        startup.join()
        if (!signedIn) {
            if (needsSignIn(MusicSource.CHART)) throw ServiceLoginRequired(service)
            return emptyList()
        }
        refresh()
        accountJob?.join()
        return playlists ?: throw if (signedIn) IOException("${service.title} playlists did not load") else ServiceLoginRequired(service)
    }

    fun isLoading(key: MusicListKey): Boolean = load?.key == key

    /** Why the list or its next page did not load. */
    fun failure(key: MusicListKey): Exception? = failed[key]

    /** Reads the account, likes and playlists once per sign-in; [force] reads them again. */
    fun refresh(force: Boolean = false) {
        if (!signedIn || accountJob?.isActive == true || !force && account != null && playlists != null) return
        accountJob = scope.launch {
            try {
                playlists = readAccount()
                accountFailed = false
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                accountFailed = true
            }
        }
    }

    /** With [back] the user has returned to the list from a page over it, so it stays as it was left, however old. */
    fun selectList(key: MusicListKey, refresh: Boolean = false, back: Boolean = false) {
        if (!signedIn && needsSignIn(key.source) || key.source == MusicSource.MIX ||
            key.source == MusicSource.SEARCH && key.query.isBlank()) return
        if (key.source == MusicSource.COLLECTION && playlists == null) refresh()
        val fresh = lists[key] != null && (back || key.source == MusicSource.SEARCH || SystemClock.elapsedRealtime() < (expires[key] ?: 0))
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
                val page = loadVisiblePage(key, cursor)
                val previous = lists[key].takeIf { cursor != null }
                lists[key] = MusicSnapshot(key.source, key.query, (previous?.rows.orEmpty() + page.rows).distinctBy { it.key }, null,
                    page.nextPage, page.head ?: previous?.head)
                if (cursor == null) expires[key] = SystemClock.elapsedRealtime() + 60_000
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (load === current) failed[key] = error
            } finally {
                if (load === current) load = null
            }
        }
    }

    fun toggleLike(row: MusicRow, onResult: (Boolean) -> Unit) {
        if (!signedIn || likePending != null) return onResult(false)
        val add = row.key !in liked
        likePending = row.key
        scope.launch {
            try {
                setLike(row, add)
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
        val list = lists[key]
        val shift = likeShift(row, add, list)
        if (list == null) return
        val rows = list.rows.filter { it.key != row.key }
        lists[key] = list.copy(rows = if (add) listOf(row.copy(index = -1)) + rows else rows,
            nextPage = list.nextPage?.let { VkCursor(it.offset + shift, it.block, it.from) })
    }

    /** The next page starts after the loaded tracks, so it moves with the ones added or removed before it. */
    protected open fun likeShift(row: MusicRow, add: Boolean, list: MusicSnapshot?): Int {
        val listed = list?.rows?.any { it.key == row.key } == true
        return if (add && !listed) 1 else if (!add && listed) -1 else 0
    }

    fun signIn(credential: String, onResult: (Boolean) -> Unit) {
        scope.launch {
            try {
                val candidate = connect(credential) ?: throw ServiceLoginRequired(service)
                withContext(Dispatchers.IO) { check(candidate) }
                context.settingsStore.edit { it[credentialKey] = credential }
                reset()
                client = candidate
                signedIn = true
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
                context.settingsStore.edit { it.remove(credentialKey) }
            } catch (_: IOException) {
                // The sign-in stays on the device only; the next start uses it again.
            }
        }
    }

    fun clearCache() {
        clearLists()
        refresh(force = true)
    }

    protected open fun clearLists() {
        cancelLoad()
        lists.clear()
        failed.clear()
        expires.clear()
        playlists = null
    }

    protected open fun reset() {
        clearLists()
        accountJob?.cancel()
        client = connect(null)
        signedIn = false
        account = null
        accountFailed = false
        liked = emptySet()
    }
}
