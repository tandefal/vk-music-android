package local.vkprototype.vkweb

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import local.vkprototype.R
import local.vkprototype.modules.Lyrics
import org.json.JSONException
import java.io.IOException

internal data class VkPlayerControls(
    val canPlay: Boolean,
    val canPause: Boolean,
    val canGoPrevious: Boolean,
    val canGoNext: Boolean,
)

@SuppressLint("SetJavaScriptEnabled")
internal class VkWebSession(
    context: Context,
) : FrameLayout(context) {
    /** [more] marks the next page of a list scrolled to its end, which keeps the loaded rows on screen. */
    private class ListLoad(val key: MusicListKey, val more: Boolean)

    var status by mutableStateOf<String?>(null)
        private set
    var canGoBack by mutableStateOf(false)
        private set
    var trackActionPending by mutableStateOf(false)
        private set
    var loginInProgress by mutableStateOf(false)
        private set
    var loginPageVisible by mutableStateOf(false)
        private set
    var loginRequired by mutableStateOf(false)
        private set
    var signingOut by mutableStateOf(false)
        private set
    val bridgeAvailable = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
    private val canMute = WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)
    private val listCache = MusicListCache()
    private val listScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var listClient = VkMusicListClient()
    private var listJob: Job? = null
    private var collectionCursor by mutableStateOf<VkCursor?>(null)
    private var mixSettings: MixSettings? = null
    private var requestedList: MusicListKey? = null
    /** The lists the one on screen was opened over; they stay loaded for Back. */
    private var listsUnder = emptyList<MusicListKey>()
    private var pendingList: MusicListKey? = null
    private var listLoad by mutableStateOf<ListLoad?>(null)
    private var failedMore by mutableStateOf<MusicListKey?>(null)
    /** The playlists of the account once loaded. */
    var playlists by mutableStateOf<List<VkPlaylist>?>(null)
        private set
    private var playlistsLoading = false
    // The copy VK made in My Music of each track added in this session, by the key of the track.
    private val addedCopies = mutableMapOf<String, String>()
    // The copies taken out of My Music in this session, which VK can still put back.
    private val removedCopies = mutableListOf<MusicRow>()
    private val handler = Handler(Looper.getMainLooper())
    private var loginDeadline = 0L
    private var signOutDeadline = 0L
    private val signOutStep = object : Runnable {
        override fun run() {
            val view = browser ?: return
            if (!signingOut) return
            if (SystemClock.uptimeMillis() >= signOutDeadline) {
                finishSignOut(success = false)
                return
            }
            checkMobileSession(view)
            advanceSignOut(view)
            handler.postDelayed(this, 500)
        }
    }
    private var documentGeneration = 0
    private var browser by mutableStateOf<WebView?>(try {
        WebView(context)
    } catch (_: RuntimeException) {
        status = context.getString(R.string.webview_unavailable)
        null
    })
    val available: Boolean get() = browser != null

    init {
        browser?.let { view ->
            if (canMute) WebViewCompat.setAudioMuted(view, true)
            view.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                mediaPlaybackRequiresUserGesture = true
            }
            view.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (!request.isForMainFrame || isVkOrigin(request.url)) return false
                    status = context.getString(R.string.navigation_blocked)
                    failSessionAction()
                    return true
                }

                override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                    documentGeneration++
                    if (!isLoginSurface(Uri.parse(url))) hideLoginPage()
                    status = null
                }

                override fun onPageCommitVisible(view: WebView, url: String) {
                    if (view.url == url && loginInProgress) {
                        if (isLoginSurface(Uri.parse(url))) loginPageVisible = true
                        else hideLoginPage()
                    }
                }

                override fun onPageFinished(view: WebView, url: String) {
                    if (view.url != url) return
                    val uri = Uri.parse(url)
                    if (status == null && isLoginEntry(uri)) {
                        if (signingOut) finishSignOut(success = true)
                        else if (!loginInProgress) loginRequired = true
                    }
                    if (loginInProgress) {
                        if (status == null && isLoginSurface(uri)) loginPageVisible = true
                        checkMobileSession(view)
                    }
                }

                override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                    canGoBack = view.canGoBack()
                    if (!isLoginSurface(Uri.parse(url))) hideLoginPage()
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame) {
                        status = context.getString(R.string.load_failed)
                        failSessionAction()
                    }
                }

                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                    if (request.isForMainFrame) {
                        status = context.getString(R.string.http_failed, response.statusCode)
                        failSessionAction()
                    }
                }

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    close()
                    status = context.getString(R.string.renderer_failed)
                    return true
                }
            }
            addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
    }

    fun openLogin() {
        if (!loginInProgress && open(homeUrl)) {
            resetLists()
            loginInProgress = true
            loginDeadline = SystemClock.uptimeMillis() + loginTimeoutMs
        }
    }

    fun cancelLogin() {
        loginPageVisible = false
        loginInProgress = false
    }

    private fun hideLoginPage() {
        if (!loginPageVisible) return
        loginPageVisible = false
        loginDeadline = SystemClock.uptimeMillis() + loginTimeoutMs
    }

    fun openSignOut(): Boolean {
        if (loginInProgress || loginRequired || !open(homeUrl)) return false
        cancelListLoad()
        requestedList = null
        signingOut = true
        signOutDeadline = SystemClock.uptimeMillis() + 20_000
        handler.post(signOutStep)
        return true
    }

    fun listSnapshot(source: MusicSource, query: String): MusicSnapshot? =
        listCache.snapshot(MusicListKey.of(source, query))

    fun collectionMembership(row: MusicRow): Boolean? = listCache.membership(row, SystemClock.elapsedRealtime())

    fun recentlyRemoved(row: MusicRow): Boolean = listCache.recentChange(row, SystemClock.elapsedRealtime()) == false

    fun collectionRow(row: MusicRow): MusicRow? = listCache.collectionRow(row)

    fun isLoadingList(source: MusicSource, query: String): Boolean =
        MusicListKey.of(source, query).let { listLoad?.key == it || pendingList == it }

    fun isLoadingMore(source: MusicSource, query: String): Boolean =
        listLoad?.let { it.more && it.key == MusicListKey.of(source, query) } == true

    fun loadMoreFailed(source: MusicSource, query: String): Boolean = failedMore == MusicListKey.of(source, query)

    fun listFailure(source: MusicSource, query: String): ListFailure? = listCache.failure(MusicListKey.of(source, query))

    /** With [back] the user has returned to the list from a page over it, so it stays as it was left, however old. */
    fun selectList(source: MusicSource, query: String, refresh: Boolean = false, back: Boolean = false, under: List<MusicListKey> = emptyList()) {
        val key = MusicListKey.of(source, query)
        listsUnder = under
        // The mix shows no list: its tracks load only when it is played.
        requestedList = key.takeUnless { it.source == MusicSource.MIX || it.source == MusicSource.SEARCH && it.query.isBlank() }
        pendingList = null
        // Reselecting the active search tab keeps its results until the user leaves.
        val kept = !refresh && (back || key.source == MusicSource.SEARCH) && listCache.snapshot(key) != null
        if (refresh && requestedList == key) listCache.retryNow(key)
        if (requestedList != key || kept || !listCache.canRequest(key, SystemClock.elapsedRealtime())) return
        if (listLoad == null) startListLoad(key)
        else if (listLoad?.key != key) pendingList = key
    }

    private fun startListLoad(key: MusicListKey, cursor: VkCursor? = null) {
        val view = browser ?: return
        if (loginInProgress || loginRequired || signingOut) return
        if (key.source == MusicSource.SEARCH) listCache.clearSearchResults()
        val load = ListLoad(key, more = cursor != null)
        listLoad = load
        if (failedMore == key) failedMore = null
        val client = listClient
        val cookie = CookieManager.getInstance().getCookie(VkMusicListClient.tokenUrl)
        val userAgent = view.settings.userAgentString
        listJob = listScope.launch {
            try {
                val page = withContext(Dispatchers.IO) { client.load(key, cursor, cookie, userAgent) }
                if (listLoad !== load) return@launch
                val previous = listCache.snapshot(key).takeIf { cursor != null }
                val rows = (previous?.rows.orEmpty() + page.rows).distinctBy { it.key }
                listCache.put(key, MusicSnapshot(key.source, key.query, rows, null, page.nextPage, page.head ?: previous?.head),
                    SystemClock.elapsedRealtime(), refreshed = cursor == null, keep = listsUnder + requestedList)
                if (key.source == MusicSource.COLLECTION) collectionCursor = page.nextPage
            } catch (_: VkListLoginRequired) {
                if (listLoad === load) {
                    listCache.clear()
                    collectionCursor = null
                    loginRequired = true
                }
            } catch (error: IOException) {
                if (listLoad === load) failListLoad(load, error)
            } catch (error: JSONException) {
                if (listLoad === load) failListLoad(load, error)
            } finally {
                if (listLoad === load) {
                    listLoad = null
                    listJob = null
                    val next = pendingList
                    pendingList = null
                    if (next != null && next == requestedList && listCache.canRequest(next, SystemClock.elapsedRealtime())) {
                        startListLoad(next)
                    }
                }
            }
        }
    }

    private fun failListLoad(load: ListLoad, error: Exception) {
        listCache.failed(load.key, SystemClock.elapsedRealtime(), listFailure(error, load.key.source))
        if (load.more) failedMore = load.key
    }

    private fun cancelListLoad() {
        listLoad = null
        listJob?.cancel()
        listJob = null
    }

    fun cancelSearch() {
        listCache.clearSearchResults()
        if (requestedList?.source != MusicSource.SEARCH) return
        requestedList = null
        pendingList = null
        // The blocking request still finishes on its IO thread, but its result is dropped.
        if (listLoad?.key?.source == MusicSource.SEARCH) cancelListLoad()
    }

    fun clearListCache() {
        cancelListLoad()
        pendingList = null
        failedMore = null
        listCache.clear()
        collectionCursor = null
        mixSettings = null
        playlists = null
        requestedList?.let { startListLoad(it) }
    }

    private fun resetLists() {
        cancelListLoad()
        listClient = VkMusicListClient()
        listCache.clear()
        requestedList = null
        pendingList = null
        failedMore = null
        collectionCursor = null
        mixSettings = null
        playlists = null
    }

    /** Loads the playlists once; a load cut short by a sign-out or a new session is dropped. */
    fun loadPlaylists(onFailure: () -> Unit) {
        if (playlists != null || playlistsLoading) return
        playlistsLoading = true
        listScope.launch {
            try {
                playlists = native { client, cookie, userAgent -> client.playlists(cookie, userAgent) }
            } catch (_: IOException) {
                onFailure()
            } catch (_: JSONException) {
                onFailure()
            } finally {
                playlistsLoading = false
            }
        }
    }

    fun refreshMusic() {
        val view = browser ?: return
        if (signingOut) return
        if (loginInProgress) {
            if (!loginPageVisible && SystemClock.uptimeMillis() >= loginDeadline) {
                view.stopLoading()
                status = context.getString(R.string.login_timed_out)
                failSessionAction()
            } else {
                checkMobileSession(view)
            }
            return
        }
    }

    /**
     * Adds [row] from the list [source] to My Music, or takes it out when [source] is My Music. It is a VK API call,
     * so it also works from Android Auto, while the page with VK is not on screen.
     */
    /** Adds the track to My Music from the list [source] or takes it out; adding a track of My Music itself puts its copy back. */
    fun changeCollection(source: MusicSource, query: String, row: MusicRow, add: Boolean = source != MusicSource.COLLECTION,
                         onResult: (Boolean) -> Unit) {
        if (trackActionPending || signingOut) return onResult(false)
        val key = MusicListKey.of(source, query)
        trackActionPending = true
        listScope.launch {
            val success = try {
                when {
                    !add -> {
                        // VK keeps the track in My Music as a copy under its own key: one added here, one in the loaded My Music,
                        // or one on the first page of My Music, which also holds the tracks added last.
                        val copy = addedCopies[row.key]?.let { row.copy(key = it, accessKey = null) } ?: listCache.collectionRow(row)
                            ?: native { client, cookie, userAgent -> client.load(MusicListKey.of(MusicSource.COLLECTION), null, cookie, userAgent) }
                                .rows.firstOrNull { it.sameRecording(row) } ?: row
                        native { client, cookie, userAgent -> client.delete(copy.key, copy.accessKey, cookie, userAgent) }
                        addedCopies.remove(row.key)
                        removedCopies.removeAll { it.sameRecording(row) }
                        removedCopies += copy
                    }
                    source == MusicSource.COLLECTION -> {
                        val copy = removedCopies.lastOrNull { it.sameRecording(row) } ?: row
                        native { client, cookie, userAgent -> client.restore(copy.key, cookie, userAgent) }
                        removedCopies.remove(copy)
                    }
                    else -> addedCopies[row.key] = native { client, cookie, userAgent -> client.add(row, cookie, userAgent) }
                }
                true
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                false
            }
            trackActionPending = false
            if (success) listCache.changed(key, row, SystemClock.elapsedRealtime(), add)
            // VK can apply a change it did not confirm in time, so My Music reloads after every attempt.
            val collection = MusicListKey.of(MusicSource.COLLECTION)
            val interrupted = listLoad?.key
            if (interrupted != null && interrupted != collection && interrupted == requestedList) {
                pendingList = interrupted
            }
            cancelListLoad()
            collectionCursor = null
            startListLoad(collection)
            onResult(success)
        }
    }

    private fun checkMobileSession(view: WebView) {
        val generation = documentGeneration
        val url = view.url ?: return
        if (!isMobileOrigin(Uri.parse(url))) return
        view.evaluateJavascript("""
            (() => {
                if (!['https://m.vk.ru', 'https://m.vk.com'].includes(location.origin)) return;
                const signedIn = [...document.querySelectorAll('a.vkuiTabbarItem__host')].some(el =>
                    el.origin === location.origin && el.pathname === '/menu' &&
                    /^Ещё(?:\s|\d|$)/.test(el.textContent.trim()) && el.getClientRects().length > 0);
                if (signedIn) return 'signedIn';
                if (location.pathname !== '/') return;
                const input = document.querySelector('form[name="EnterPhoneOrMailForm"] input[name="login"]:not([type=hidden])');
                if (input?.getClientRects().length) return 'login';
            })()
        """.trimIndent()) { state ->
            if (browser !== view || documentGeneration != generation || view.url != url) return@evaluateJavascript
            when (state) {
                "\"signedIn\"" -> if (loginInProgress) {
                    CookieManager.getInstance().flush()
                    loginRequired = false
                    cancelLogin()
                }
                "\"login\"" -> when {
                    signingOut -> finishSignOut(success = true)
                    loginInProgress -> loginPageVisible = true
                }
            }
        }
    }

    private fun advanceSignOut(view: WebView) {
        val url = view.url ?: return
        if (!isMobileOrigin(Uri.parse(url))) return
        view.evaluateJavascript("""
            (() => {
                if (!['https://m.vk.ru', 'https://m.vk.com'].includes(location.origin)) return;
                const shown = el => el.getClientRects().length > 0;
                const click = el => {
                    if (!el || el.disabled || el.dataset.vkAndroidSignOut) return;
                    el.dataset.vkAndroidSignOut = 'true';
                    el.click();
                };
                const link = (path, label) => [...document.querySelectorAll('a')].find(el =>
                    el.origin === location.origin && el.pathname === path &&
                    label.test(el.textContent.trim()) && shown(el));
                if (['/', '/feed'].includes(location.pathname)) {
                    click(link('/menu', /^Ещё(?:\s|\d|$)/));
                } else if (location.pathname === '/menu') {
                    click(link('/settings', /^Настройки$/));
                } else if (location.pathname === '/settings') {
                    const dialog = document.querySelector('[role=dialog] [class*="LogoutSaveUserModal__content"]');
                    const buttons = dialog?.querySelectorAll('button') ??
                        document.querySelectorAll('[role=button].vkuiSimpleCell__host');
                    click([...buttons].find(el => el.textContent.trim() === 'Выйти' && shown(el)));
                }
            })()
        """.trimIndent(), null)
    }

    private fun finishSignOut(success: Boolean) {
        handler.removeCallbacks(signOutStep)
        signingOut = false
        if (success) {
            resetLists()
            CookieManager.getInstance().flush()
            loginRequired = true
        } else {
            status = context.getString(R.string.sign_out_failed)
        }
    }

    private fun failSessionAction() {
        if (signingOut) finishSignOut(success = false)
        if (loginInProgress) {
            loginRequired = true
            cancelLogin()
        }
    }

    fun showWebContent(show: Boolean) {
        importantForAccessibility = if (show) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    suspend fun diagnose(): String {
        return try {
            val chart = loadQueuePage(MusicListKey(MusicSource.CHART), null)
            val key = MusicListKey(MusicSource.COLLECTION)
            val first = loadQueuePage(key, null)
            val more = first.nextPage?.let { loadQueuePage(key, it) }
            val row = first.rows.firstOrNull() ?: chart.rows.firstOrNull() ?: return "Нет треков"
            val source = stream(row)
            val http = androidx.media3.datasource.DefaultHttpDataSource.Factory().setUserAgent(source.userAgent)
            val engine = androidx.media3.exoplayer.ExoPlayer.Builder(context.applicationContext)
                .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(http)).build()
            try {
                engine.volume = 0f
                engine.setMediaItem(androidx.media3.common.MediaItem.fromUri(source.uri.toString()))
                engine.prepare()
                engine.play()
                val ok = kotlinx.coroutines.withTimeoutOrNull(25_000) {
                    while (engine.currentPosition < 500 && engine.playerError == null) kotlinx.coroutines.delay(100)
                    engine.seekTo(source.duration / 2)
                    while (engine.currentPosition <= source.duration / 2 && engine.playerError == null) kotlinx.coroutines.delay(100)
                    engine.playerError == null
                }
                val total = first.rows.size + (more?.rows?.size ?: 0)
                "Чарт ${chart.rows.size}, библиотека $total, поток " + if (ok == true) "работает" else "ошибка"
            } finally {
                engine.release()
            }
        } catch (e: IOException) {
            "Ошибка запроса VK"
        } catch (e: JSONException) {
            "Ошибка формата VK"
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            "Ошибка воспроизведения"
        }
    }

    suspend fun stream(row: MusicRow): VkStream {
        val (track, agent) = native { client, cookie, userAgent -> client.audio(row, cookie, userAgent) to userAgent }
        return resolveSource(track, agent)
    }

    suspend fun loadQueuePage(key: MusicListKey, cursor: VkCursor?): VkListPage =
        native { client, cookie, userAgent -> client.load(key, cursor, cookie, userAgent) }

    suspend fun lyrics(row: MusicRow): Lyrics? = native { client, cookie, userAgent -> client.lyrics(row, cookie, userAgent) }

    /** The mix settings rarely change, so VK is asked once per session. */
    suspend fun loadMixSettings(): MixSettings {
        mixSettings?.let { return it }
        return native { client, cookie, userAgent -> client.mixSettings(cookie, userAgent) }.also { mixSettings = it }
    }

    /** VK's shared track ids for track [keys]; tracks VK does not return are left out. */
    suspend fun trackIds(keys: List<String>): Map<String, Long> =
        native { client, cookie, userAgent -> client.trackIds(keys, cookie, userAgent) }

    /** Runs a blocking request of the native client off the main thread; a sign-out or a new session drops its answer. */
    private suspend fun <T> native(request: (client: VkMusicListClient, cookie: String?, userAgent: String) -> T): T {
        val view = browser ?: throw IOException("VK session is closed")
        if (loginRequired) throw VkListLoginRequired()
        if (loginInProgress || signingOut) throw IOException("VK session is unavailable")
        val client = listClient
        val cookie = CookieManager.getInstance().getCookie(VkMusicListClient.tokenUrl)
        val userAgent = view.settings.userAgentString
        val result = withContext(Dispatchers.IO) { request(client, cookie, userAgent) }
        if (client !== listClient || signingOut) throw IOException("VK session changed")
        return result
    }

    fun hasMore(source: MusicSource, query: String): Boolean = nextPage(MusicListKey.of(source, query)) != null

    private fun nextPage(key: MusicListKey): VkCursor? =
        if (key.source == MusicSource.COLLECTION) collectionCursor else listCache.snapshot(key)?.nextPage

    /**
     * Only the end of the list on screen or «Повторить» after a failed page asks for the page, so it skips the pause after an
     * error: a failed page waits for «Повторить» instead of loading again by itself.
     */
    fun loadMore(source: MusicSource, query: String) {
        val key = MusicListKey.of(source, query)
        if (requestedList != key || listLoad != null || listCache.snapshot(key) == null) return
        nextPage(key)?.let { startListLoad(key, it) }
    }

    fun goBack() {
        browser?.let { if (it.canGoBack()) it.goBack() }
    }

    fun close() {
        val view = browser ?: return
        handler.removeCallbacks(signOutStep)
        signingOut = false
        cancelLogin()
        resetLists()
        listScope.cancel()
        browser = null
        canGoBack = false
        removeView(view)
        view.destroy()
    }

    private fun open(url: String): Boolean {
        if (signingOut) return false
        val view = browser ?: return false
        status = null
        documentGeneration++
        view.loadUrl(url)
        return true
    }

    private fun isVkOrigin(uri: Uri): Boolean =
        uri.scheme == "https" && uri.userInfo == null && (uri.port == -1 || uri.port == 443) &&
            uri.host in vkHosts

    private fun isMobileOrigin(uri: Uri): Boolean = isVkOrigin(uri) &&
        (uri.host == "m.vk.ru" || uri.host == "m.vk.com")

    private fun isLoginEntry(uri: Uri): Boolean {
        if (!isVkOrigin(uri)) return false
        val path = uri.path?.trimEnd('/')
        return when (uri.host) {
            "login.vk.ru" -> true
            "id.vk.ru", "id.vk.com" -> path == "/auth"
            "m.vk.ru", "m.vk.com" -> path == "/login"
            else -> false
        }
    }

    private fun isLoginSurface(uri: Uri): Boolean = isLoginEntry(uri) ||
        isVkOrigin(uri) && (uri.host == "id.vk.ru" || uri.host == "id.vk.com")

    private companion object {
        const val loginTimeoutMs = 20_000L
        const val homeUrl = "https://vk.ru/"
        val vkHosts = setOf("vk.ru", "vk.com", "m.vk.ru", "m.vk.com", "id.vk.ru", "id.vk.com", "login.vk.ru")
    }
}
