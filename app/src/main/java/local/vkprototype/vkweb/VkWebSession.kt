package local.vkprototype.vkweb

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import local.vkprototype.R
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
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
    private val onRendererGone: () -> Unit,
) : FrameLayout(context) {
    private data class CollectionPlayback(val row: MusicRow, val onReady: (Boolean) -> Unit, var loadedRows: Int = 0)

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
    private var collectionPlayback: CollectionPlayback? = null
    private var collectionRequested = false
    private var collectionNeedsReload = false
    private var collectionPreview: MusicSnapshot? = null
    private var searchMembershipLimit = 25
    private var searchProbeResumeAt = 0L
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
    private var playbackRequested = false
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
            setPlaybackRequested(view, false)
            if (bridgeAvailable) {
                WebViewCompat.addWebMessageListener(view, "vkAndroidMusic", mobileOrigins) { sender, message, origin, main, _ ->
                    val url = sender.url ?: return@addWebMessageListener
                    val collectionData = url == collectionDataUrl
                    if (!main || origin.toString() !in mobileOrigins || browser !== sender ||
                        (!collectionData && !isMobileMusic(Uri.parse(url)))) return@addWebMessageListener
                    val body = message.data ?: return@addWebMessageListener
                    if (body.length > 800_000) return@addWebMessageListener
                    try {
                        val payload = JSONObject(body)
                        if (payload.optInt("version") == 1 && payload.optInt("generation", -1) == documentGeneration) {
                            if (payload.optBoolean("preview")) {
                                if (!collectionData && collectionNeedsReload && payload.optBoolean("loaded")) {
                                    collectionPreview = parseMusicSnapshot(payload)
                                        .takeIf { it.source == MusicSource.COLLECTION }
                                }
                                return@addWebMessageListener
                            }
                            if (payload.optBoolean("collectionData") != collectionData) return@addWebMessageListener
                            val more = collectionData && payload.optBoolean("more")
                            if (collectionData && !payload.optBoolean("loaded")) {
                                if (!more) {
                                    collectionPreview = null
                                    open(collectionUrl)
                                }
                                return@addWebMessageListener
                            }
                            val snapshot = parseMusicSnapshot(payload)
                            val pending = collectionPlayback
                            if (trackActionPending && pending == null) return@addWebMessageListener
                            if (pending != null) {
                                if (snapshot.source != MusicSource.COLLECTION || snapshot.rows.isEmpty()) return@addWebMessageListener
                                if (snapshot.rows.none { it.key == pending.row.key }) {
                                    if (snapshot.rows.size > pending.loadedRows) {
                                        pending.loadedRows = snapshot.rows.size
                                        scrollToLastRow(MusicSource.COLLECTION)
                                    }
                                    return@addWebMessageListener
                                }
                            }
                            if (more) {
                                val previous = music ?: return@addWebMessageListener
                                val offset = (previous.rows.lastOrNull()?.index ?: -1) + 1
                                music = previous.copy(rows = (previous.rows + snapshot.rows.map {
                                    it.copy(index = it.index + offset)
                                }).take(1_000))
                            } else {
                                music = snapshot
                                if (collectionData) collectionPreview = null
                            }
                            if (pending != null) finishCollectionPage(true)
                            if (!playbackRequested && music?.player?.playing == true) {
                                sendPlayerCommand(VkPlayerCommand.PAUSE) {}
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
                // Chromium selects its media policy when the document is created.
                mediaPlaybackRequiresUserGesture = !canMute
            }
            view.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    if (request.isForMainFrame) {
                        return if (request.method == "GET" && request.url.toString() == collectionDataUrl) {
                            WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream("<!doctype html>".toByteArray()))
                        } else null
                    }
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
                    setPlaybackRequested(view, false)
                    if (collectionPlayback == null && (url != collectionDataUrl || collectionPreview == null)) music = null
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
                    if (url == collectionDataUrl && bridgeAvailable) {
                        view.evaluateJavascript(fetchCollectionScript(documentGeneration), null)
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
                        finishCollectionPage(false)
                        status = context.getString(R.string.load_failed)
                        failSessionAction()
                    }
                }

                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                    if (request.isForMainFrame) {
                        finishCollectionPage(false)
                        status = context.getString(R.string.http_failed, response.statusCode)
                        failSessionAction()
                    }
                }

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    close()
                    onRendererGone()
                    status = context.getString(R.string.renderer_failed)
                    return true
                }
            }
            addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
    }

    fun openLogin() {
        if (!loginInProgress && open(homeUrl)) {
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

    fun openMusic(): Boolean = open("https://vk.ru/audio")
    fun openChart(): Boolean = open("https://vk.ru/music/playlist/-147845620_2735_c3c868612654f6a991")

    fun openSignOut(): Boolean {
        if (loginInProgress || loginRequired || !open(homeUrl)) return false
        signingOut = true
        signOutDeadline = SystemClock.uptimeMillis() + 20_000
        handler.post(signOutStep)
        return true
    }

    fun openCollection(reload: Boolean = false) {
        if (!reload && music?.source == MusicSource.COLLECTION) return
        if (reload || collectionNeedsReload || !musicRoute || music?.source == MusicSource.CHART) {
            val preview = collectionPreview.takeUnless { reload }
            val url = if (bridgeAvailable) collectionDataUrl else collectionUrl
            if (open(url)) {
                collectionNeedsReload = false
                if (reload) collectionPreview = null
                music = preview
            }
        } else {
            collectionRequested = true
            refreshMusic()
        }
    }

    fun search(query: String) {
        searchMembershipLimit = 25
        val url = Uri.parse("https://m.vk.ru/audio").buildUpon()
            .appendQueryParameter("section", "general").appendQueryParameter("q", query.take(160)).build()
        open(url.toString())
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
        if (collectionRequested && music?.source == MusicSource.COLLECTION) collectionRequested = false
        if (collectionRequested) {
            evaluateMusic("""
                if (params.get('section') === 'my' && !query) return true;
                const link = select('a.SliderTabs__tab').find(el => clean(el) === 'Моя музыка');
                return click(link);
            """) {}
        }
        if (!musicRoute) return
        val snapshot = music
        if (!trackActionPending && snapshot?.source == MusicSource.SEARCH &&
            SystemClock.uptimeMillis() >= searchProbeResumeAt) {
            view.evaluateJavascript(searchMembershipScript(snapshot.query, searchMembershipLimit), null)
        }
        view.evaluateJavascript(musicSnapshotScript(documentGeneration), null)
    }

    fun inspectSearchRows(count: Int) {
        searchMembershipLimit = count.coerceAtMost(1_000)
    }

    fun changeCollection(source: MusicSource, query: String, row: MusicRow, onResult: (Boolean) -> Unit) {
        val view = browser ?: return onResult(false)
        if (trackActionPending || collectionPlayback != null || signingOut) return onResult(false)
        trackActionPending = true
        fun finish(success: Boolean) {
            trackActionPending = false
            if (success && source != MusicSource.COLLECTION) {
                collectionNeedsReload = true
                collectionPreview = null
                view.evaluateJavascript(fetchCollectionScript(documentGeneration, preview = true), null)
            }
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
        if (source == MusicSource.COLLECTION && view.url == collectionDataUrl) {
            withCollectionPage(row) { ready ->
                val target = music?.rows?.singleOrNull {
                    it.key == row.key && it.title == row.title && it.artist == row.artist
                }
                if (ready && target != null) run(target) else finish(false)
            }
        } else run(row)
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
            collectionNeedsReload = false
            collectionPreview = null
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

    suspend fun downloadTrack(source: MusicSource, row: MusicRow, audio: File, cover: File): Long {
        val view = browser ?: throw IOException("VK WebView is closed")
        val generation = documentGeneration
        if (source == MusicSource.SEARCH || music?.source != source || music?.rows?.none { it.key == row.key } != false ||
            loginInProgress || loginRequired || signingOut || view.evaluateOffline(offlineSourceScript(row)) != "true"
        ) throw IOException("Track is unavailable in the current VK list")
        val result = withTimeoutOrNull(8_000) {
            var ready: JSONObject? = null
            while (ready == null && view === browser && generation == documentGeneration) {
                val value = view.evaluateOffline("""
                    (() => {
                        const result = window.vkAndroidOfflineSource;
                        if (!result || result.state === 'pending') return null;
                        delete window.vkAndroidOfflineSource;
                        return result;
                    })()
                """.trimIndent())
                if (value != null && value != "null") ready = JSONObject(value)
                else delay(150)
            }
            ready
        }
        if (result?.optString("state") != "ready") throw IOException("Full audio source is unavailable")
        return downloadVkOfflineFiles(result, audio, cover, view.settings.userAgentString)
    }

    fun pauseForOffline() {
        val view = browser ?: return
        setPlaybackRequested(view, false)
        if (music?.player?.playing == true) sendPlayerCommand(VkPlayerCommand.PAUSE, onResult = {})
    }

    fun playRow(expected: MusicSource, query: String, row: MusicRow, allowCollapse: Boolean = true, probeRetries: Int = 12,
                onResult: (Boolean) -> Unit) {
        if (trackActionPending) return onResult(false)
        val view = browser ?: return onResult(false)
        if (expected == MusicSource.COLLECTION && (view.url == collectionDataUrl || collectionPlayback != null)) {
            withCollectionPage(row) { ready ->
                val playable = if (ready) music?.rows?.firstOrNull {
                    it.key == row.key && it.title == row.title && it.artist == row.artist
                } else null
                if (playable != null) playRow(expected, query, playable, allowCollapse, onResult = onResult)
                else onResult(false)
            }
            return
        }
        if (expected == MusicSource.SEARCH) searchProbeResumeAt = SystemClock.uptimeMillis() + 1_000
        evaluateMusic("""
            if (source !== "${expected.name}" || query !== ${JSONObject.quote(query)}) return false;
            if (source === 'SEARCH' && window.vkAndroidSearchProbe) return 'probing';
            const el = nodes[${row.index}];
            if (!el || identify(el, ${row.index}) !== ${JSONObject.quote(row.key)} ||
                titleOf(el) !== ${JSONObject.quote(row.title)} || artistOf(el) !== ${JSONObject.quote(row.artist)}) return false;
            const handle = expanded('handle');
            if ($allowCollapse && handle && click(handle)) return 'collapsed';
            const button = source === 'SEARCH' ? el.querySelector('.vkuiImage__host') : el.querySelector('button.ai_play');
            if (!button || button.disabled) return false;
            button.scrollIntoView({block:'center', behavior:'instant'});
            const r = button.getBoundingClientRect();
            const x = r.x + r.width / 2, y = r.y + r.height / 2;
            const vp = window.visualViewport;
            const hit = document.elementFromPoint(x,y);
            return vp && (source === 'SEARCH' ? el.contains(hit) : button.contains(hit)) ?
                [(x-vp.offsetLeft)/vp.width, (y-vp.offsetTop)/vp.height] : false;
        """) { result ->
            if (result == "\"probing\"" && probeRetries > 0) {
                val generation = documentGeneration
                view.postDelayed({
                    if (generation == documentGeneration && browser === view) {
                        playRow(expected, query, row, allowCollapse, probeRetries - 1, onResult)
                    } else onResult(false)
                }, 150)
            } else if (result == "\"collapsed\"") {
                val generation = documentGeneration
                view.postDelayed({
                    if (generation == documentGeneration && browser === view) {
                        playRow(expected, query, row, allowCollapse = false, onResult = onResult)
                    } else onResult(false)
                }, 400)
            } else {
                onResult(tapPlayerControl(view, result, startsPlayback = true))
            }
        }
    }

    fun loadMore(source: MusicSource) {
        val view = browser ?: return
        if (source == MusicSource.COLLECTION && view.url == collectionDataUrl) {
            if ((music?.rows?.size ?: 0) < 1_000) view.evaluateJavascript(fetchCollectionScript(documentGeneration, more = true), null)
            return
        }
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

    private fun withCollectionPage(row: MusicRow, action: (Boolean) -> Unit) {
        val view = browser ?: return action(false)
        if (collectionPlayback == null) open(collectionUrl, keepCollection = true)
        val request = CollectionPlayback(row, action)
        collectionPlayback = request
        view.postDelayed({ if (collectionPlayback === request) finishCollectionPage(false) }, 15_000)
    }

    private fun finishCollectionPage(ready: Boolean) {
        val request = collectionPlayback ?: return
        collectionPlayback = null
        request.onReady(ready)
    }

    fun showPlayer(expand: Boolean, onResult: (Boolean) -> Unit) {
        evaluateMusic(if (expand) "return !!expanded('handle') || click(collapsed('info'));"
        else "return !expanded('handle') || click(expanded('handle'));") { onResult(it == "true") }
    }

    fun changeMode(repeat: Boolean, onResult: (Boolean) -> Unit) {
        evaluateMusic("return click(expanded('${if (repeat) "repeat" else "shuffle"}'));") { onResult(it == "true") }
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

    fun readControls(onResult: (VkPlayerControls?) -> Unit) {
        val view = browser
        val url = view?.url
        if (view == null || url == null || !isMobileMusic(Uri.parse(url))) {
            onResult(null)
            return
        }

        val generation = documentGeneration
        view.evaluateJavascript(readPlayerControls) { result ->
            val controls = if (browser === view && documentGeneration == generation && view.url == url &&
                result?.startsWith("[") == true
            ) {
                try {
                    val flags = JSONArray(result)
                    VkPlayerControls(flags.getBoolean(0), flags.getBoolean(1), flags.getBoolean(2), flags.getBoolean(3))
                } catch (_: JSONException) {
                    null
                }
            } else null
            onResult(controls)
        }
    }

    fun sendPlayerCommand(command: VkPlayerCommand, percent: Int = 0, onResult: (Boolean) -> Unit) {
        val view = browser
        val url = view?.url
        if (view == null || url == null || !isMobileMusic(Uri.parse(url)) || percent !in 0..100) {
            onResult(false)
            return
        }

        val generation = documentGeneration
        if (command == VkPlayerCommand.PLAY || command == VkPlayerCommand.TOGGLE_PLAYBACK ||
            command == VkPlayerCommand.NEXT || command == VkPlayerCommand.PREVIOUS
        ) {
            setPlaybackRequested(view, true)
        }
        fun isCurrent() = browser === view && documentGeneration == generation && view.url == url
        fun evaluate(canExpand: Boolean) {
            if (!isCurrent()) return
            view.evaluateJavascript(command.script(percent, canExpand)) { result ->
                if (!isCurrent()) return@evaluateJavascript
                when (result) {
                    "\"sent\"" -> onResult(true)
                    "\"layoutChanged\"" -> view.postDelayed({ evaluate(false) }, 350)
                    else -> onResult(tapPlayerControl(view, result, startsPlayback = command == VkPlayerCommand.PLAY_FIRST))
                }
            }
        }
        evaluate(true)
    }

    private fun setPlaybackRequested(view: WebView, requested: Boolean) {
        playbackRequested = requested
        if (canMute) {
            WebViewCompat.setAudioMuted(view, !requested)
        }
    }

    private fun tapPlayerControl(view: WebView, result: String?, startsPlayback: Boolean): Boolean {
        if (result?.startsWith("[") != true || !view.isShown || !view.hasWindowFocus()) return false
        val point = try {
            JSONArray(result)
        } catch (_: JSONException) {
            return false
        }
        val x = point.optDouble(0)
        val y = point.optDouble(1)
        if (point.length() != 2 || x !in 0.0..<1.0 || y !in 0.0..<1.0) return false
        if (startsPlayback) setPlaybackRequested(view, true)
        val start = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(start, start, MotionEvent.ACTION_DOWN, (x * view.width).toFloat(), (y * view.height).toFloat(), 0)
        val up = MotionEvent.obtain(start, start, MotionEvent.ACTION_UP, down.x, down.y, 0)
        return try {
            view.dispatchTouchEvent(down) && view.dispatchTouchEvent(up)
        } finally {
            down.recycle()
            up.recycle()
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
        finishCollectionPage(false)
        browser = null
        canGoBack = false
        removeView(view)
        view.destroy()
    }

    private fun open(url: String, keepCollection: Boolean = false): Boolean {
        if (signingOut) return false
        val view = browser ?: return false
        finishCollectionPage(false)
        status = null
        documentGeneration++
        if (!keepCollection) music = null
        musicRoute = false
        collectionRequested = false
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
        uri.path?.matches(musicPath) == true

    private companion object {
        const val loginTimeoutMs = 20_000L
        const val homeUrl = "https://vk.ru/"
        const val collectionUrl = "https://m.vk.ru/audio?section=my"
        const val collectionDataUrl = "https://m.vk.ru/.well-known/vkprototype-collection"
        val vkHosts = setOf("vk.ru", "vk.com", "m.vk.ru", "m.vk.com", "id.vk.ru", "id.vk.com", "login.vk.ru")
        val mobileOrigins = setOf("https://m.vk.ru", "https://m.vk.com")
        val musicPath = Regex("/audio(?:s-?\\d+)?/?")
    }
}
