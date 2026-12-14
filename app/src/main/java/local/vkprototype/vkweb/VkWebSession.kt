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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import local.vkprototype.R
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayInputStream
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
    /** [more] marks a next page asked by «Показать ещё», which keeps the loaded rows on screen. */
    private class ListLoad(val key: MusicListKey, val more: Boolean)
    private class TrackPage(
        val key: MusicListKey,
        val row: MusicRow,
        val onReady: (MusicRow?) -> Unit,
        var loadedRows: Int = 0,
    )

    var status by mutableStateOf<String?>(null)
        private set
    var canGoBack by mutableStateOf(false)
        private set
    var music by mutableStateOf<MusicSnapshot?>(null)
        private set
    var trackActionPending by mutableStateOf(false)
        private set
    var musicRoute by mutableStateOf(false)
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
    private val adBlock = VkAdBlock(context.applicationContext)
    @Volatile private var filterDocument: String? = null
    private val listCache = MusicListCache()
    private val listScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var listClient = VkMusicListClient()
    private var listJob: Job? = null
    private var collectionCursor by mutableStateOf<VkCursor?>(null)
    private var mixSettings: MixSettings? = null
    private var requestedList: MusicListKey? = null
    private var pendingList: MusicListKey? = null
    private var listLoad by mutableStateOf<ListLoad?>(null)
    private var failedMore by mutableStateOf<MusicListKey?>(null)
    private var trackPage: TrackPage? = null
    private var loadingMoreAt = 0L
    private var loadingMoreCount = -1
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
            if (bridgeAvailable) {
                WebViewCompat.addWebMessageListener(view, "vkAndroidMusic", mobileOrigins) { sender, message, origin, main, _ ->
                    val url = sender.url ?: return@addWebMessageListener
                    if (!main || origin.toString() !in mobileOrigins || browser !== sender ||
                        !isMobileMusic(Uri.parse(url))) return@addWebMessageListener
                    val body = message.data ?: return@addWebMessageListener
                    if (body.length > 800_000) return@addWebMessageListener
                    try {
                        val payload = JSONObject(body)
                        if (payload.optInt("version") == 1 && payload.optInt("generation", -1) == documentGeneration) {
                            val current = parseMusicSnapshot(payload)
                            val pending = trackPage
                            if (trackActionPending && pending == null) return@addWebMessageListener
                            music = current
                            val ready = pending?.takeIf { current.listKey == it.key }?.let { resolveRow(current, it.row) }
                            if (pending != null && current.listKey == pending.key) {
                                if (ready != null) finishTrackPage(ready)
                                else if (current.rows.size > pending.loadedRows) {
                                    pending.loadedRows = current.rows.size
                                    requestMore(pending.key.source)
                                }
                            }
                        }
                    } catch (_: JSONException) {
                        // Ignore a malformed snapshot and keep the last valid data for this document.
                    }
                }
            }
            view.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                mediaPlaybackRequiresUserGesture = true
            }
            view.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    if (request.isForMainFrame) return null
                    val page = filterDocument ?: return null
                    if (request.url.scheme != "https" || !adBlock.blocks(request, page)) return null
                    return WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(),
                        ByteArrayInputStream(byteArrayOf()))
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (!request.isForMainFrame || isVkOrigin(request.url)) return false
                    status = context.getString(R.string.navigation_blocked)
                    failSessionAction()
                    return true
                }

                override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                    documentGeneration++
                    if (!isLoginSurface(Uri.parse(url))) hideLoginPage()
                    filterDocument = url.takeIf { isMobileMusic(Uri.parse(it)) }
                    music = null
                    loadingMoreAt = 0L
                    loadingMoreCount = -1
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
                    if (isMobileMusic(uri)) {
                        musicRoute = true
                        refreshMusic()
                    }
                }

                override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                    canGoBack = view.canGoBack()
                    if (!isLoginSurface(Uri.parse(url))) hideLoginPage()
                    musicRoute = isMobileMusic(Uri.parse(url))
                    filterDocument = url.takeIf { musicRoute }
                    if (musicRoute) refreshMusic()
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame) {
                        if (trackPage == null) status = context.getString(R.string.load_failed)
                        finishTrackPage(null)
                        failSessionAction()
                    }
                }

                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                    if (request.isForMainFrame) {
                        if (trackPage == null) status = context.getString(R.string.http_failed, response.statusCode)
                        finishTrackPage(null)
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

    fun selectList(source: MusicSource, query: String, refresh: Boolean = false) {
        val key = MusicListKey.of(source, query)
        // The mix shows no list: its tracks load only when it is played.
        requestedList = key.takeUnless { it.source == MusicSource.MIX || it.source == MusicSource.SEARCH && it.query.isBlank() }
        pendingList = null
        // Reselecting the active search tab keeps its results until the user leaves.
        val kept = !refresh && key.source == MusicSource.SEARCH && listCache.snapshot(key) != null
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
                val previous = listCache.snapshot(key).takeIf { cursor != null }?.rows.orEmpty()
                val rows = (previous + page.rows).distinctBy { it.key }
                listCache.put(key, MusicSnapshot(key.source, key.query, rows, null, page.nextPage),
                    SystemClock.elapsedRealtime(), refreshed = cursor == null, keep = requestedList)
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
        listCache.failed(load.key, SystemClock.elapsedRealtime(), listFailure(error))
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
    }

    private fun listUrl(key: MusicListKey): String = when (key.source) {
        MusicSource.MIX -> "https://m.vk.ru/audio"
        MusicSource.COLLECTION -> collectionUrl
        MusicSource.CHART -> "https://m.vk.ru$CHART_PATH"
        MusicSource.SEARCH -> Uri.parse("https://m.vk.ru/audio").buildUpon()
            .appendQueryParameter("section", "general").appendQueryParameter("q", key.query).build().toString()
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
        if (!bridgeAvailable) return
        if (!musicRoute) return
        if (trackPage != null) view.evaluateJavascript(musicSnapshotScript(documentGeneration), null)
    }

    fun changeCollection(source: MusicSource, query: String, row: MusicRow, onResult: (Boolean) -> Unit) {
        // VK has no page listing mix tracks, so a mix track is added from the search results for it.
        if (source == MusicSource.MIX) {
            val search = MusicListKey.of(MusicSource.SEARCH, "${row.artist} ${row.title}")
            return changeCollection(search.source, search.query, row, onResult)
        }
        val view = browser ?: return onResult(false)
        if (trackActionPending || trackPage != null || signingOut) return onResult(false)
        val key = MusicListKey.of(source, query)
        trackActionPending = true
        fun finish(success: Boolean) {
            trackActionPending = false
            if (success) listCache.changed(key, row, SystemClock.elapsedRealtime())
            // VK can apply a change it did not confirm in time, so My Music reloads after every attempt.
            val collection = MusicListKey.of(MusicSource.COLLECTION)
            val interrupted = listLoad?.key
            if (interrupted != null && interrupted != collection && interrupted == requestedList) {
                pendingList = interrupted
            }
            cancelListLoad()
            collectionCursor = null
            startListLoad(collection)
            refreshMusic()
            onResult(success)
        }
        fun run(target: MusicRow) {
            val url = view.url
            val generation = documentGeneration
            if (browser !== view || url == null || !isMobileMusic(Uri.parse(url))) return finish(false)
            fun current() = browser === view && documentGeneration == generation && view.url == url
            val deadline = SystemClock.uptimeMillis() + 15_000
            fun poll() {
                if (!current() || SystemClock.uptimeMillis() >= deadline) return finish(false)
                view.evaluateJavascript("window.vkAndroidCollectionAction") { result ->
                    when {
                        !current() -> finish(false)
                        result == "\"pending\"" -> handler.postDelayed({ poll() }, 200)
                        else -> finish(result == "\"success\"")
                    }
                }
            }
            view.evaluateJavascript(collectionActionScript(source, query, target)) {
                if (current() && it == "true") poll() else finish(false)
            }
        }
        withTrackPage(key, row) { target ->
            if (target != null) run(target) else finish(false)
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
        val (uri, duration) = resolveSource(track, agent)
        return VkStream(uri, duration, agent, audioHosts)
    }

    suspend fun loadQueuePage(key: MusicListKey, cursor: VkCursor?): VkListPage =
        native { client, cookie, userAgent -> client.load(key, cursor, cookie, userAgent) }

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
        if (loginInProgress || loginRequired || signingOut) throw IOException("VK session is unavailable")
        val client = listClient
        val cookie = CookieManager.getInstance().getCookie(VkMusicListClient.tokenUrl)
        val userAgent = view.settings.userAgentString
        val result = withContext(Dispatchers.IO) { request(client, cookie, userAgent) }
        if (client !== listClient || signingOut) throw IOException("VK session changed")
        return result
    }

    fun hasMore(source: MusicSource): Boolean =
        source == MusicSource.COLLECTION && collectionCursor != null

    /** Only a tap on «Показать ещё» or its «Повторить» asks for the page, so it skips the pause after an error. */
    fun loadMore(source: MusicSource, query: String) {
        val key = MusicListKey.of(source, query)
        if (source != MusicSource.COLLECTION || requestedList != key || listLoad != null || listCache.snapshot(key) == null) return
        collectionCursor?.let { startListLoad(key, it) }
    }

    private fun requestMore(source: MusicSource) {
        val count = music?.rows?.size ?: return
        val now = SystemClock.elapsedRealtime()
        if (count == loadingMoreCount && now < loadingMoreAt) return
        loadingMoreCount = count
        loadingMoreAt = now + 5_000
        scrollToLastRow(source)
    }

    private fun scrollToLastRow(source: MusicSource) {
        evaluateMusic("""
            if (source !== "${source.name}") return false;
            const last = nodes.at(-1);
            last?.scrollIntoView({block:'end'});
            return !!last;
        """) {}
    }

    private fun resolveRow(snapshot: MusicSnapshot, row: MusicRow): MusicRow? =
        snapshot.rows.firstOrNull {
            it.key == row.key && (!row.key.startsWith("result-") || it.title == row.title && it.artist == row.artist)
        } ?: snapshot.rows.singleOrNull {
            it.key.startsWith("result-") && it.title == row.title && it.artist == row.artist
        }

    private fun withTrackPage(key: MusicListKey, row: MusicRow, onReady: (MusicRow?) -> Unit) {
        if (browser == null) return onReady(null)
        if (trackPage != null || loginInProgress || loginRequired || signingOut) return onReady(null)
        val current = music?.takeIf { it.listKey == key }
        current?.let { resolveRow(it, row) }?.let { return onReady(it) }

        if (current == null && !open(listUrl(key))) return onReady(null)
        val request = TrackPage(key, row, onReady)
        trackPage = request
        refreshMusic()
        handler.postDelayed({ if (trackPage === request) finishTrackPage(null) }, 15_000)
    }

    private fun finishTrackPage(row: MusicRow?) {
        val request = trackPage ?: return
        trackPage = null
        request.onReady(row)
    }

    private fun evaluateMusic(body: String, onResult: (String?) -> Unit) {
        val view = browser
        val url = view?.url
        if (view == null || url == null || !isMobileMusic(Uri.parse(url))) return onResult(null)
        val generation = documentGeneration
        view.evaluateJavascript(musicScript(body)) { result ->
            onResult(result.takeIf { browser === view && generation == documentGeneration && view.url == url })
        }
    }

    fun goBack() {
        browser?.let { if (it.canGoBack()) it.goBack() }
    }

    fun close() {
        val view = browser ?: return
        handler.removeCallbacks(signOutStep)
        signingOut = false
        cancelLogin()
        finishTrackPage(null)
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
        finishTrackPage(null)
        status = null
        documentGeneration++
        music = null
        musicRoute = false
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

    private fun isMobileMusic(uri: Uri): Boolean = isMobileOrigin(uri) &&
        (uri.path == CHART_PATH || uri.path?.matches(musicPath) == true)

    private companion object {
        const val loginTimeoutMs = 20_000L
        const val homeUrl = "https://vk.ru/"
        const val collectionUrl = "https://m.vk.ru/audio?section=my_audios"
        val vkHosts = setOf("vk.ru", "vk.com", "m.vk.ru", "m.vk.com", "id.vk.ru", "id.vk.com", "login.vk.ru")
        val mobileOrigins = setOf("https://m.vk.ru", "https://m.vk.com")
        val musicPath = Regex("/audio(?:s-?\\d+)?/?")
    }
}
