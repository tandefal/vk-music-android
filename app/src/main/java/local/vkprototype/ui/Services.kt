package local.vkprototype.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import local.vkprototype.modules.MusicService
import local.vkprototype.modules.Playlist
import local.vkprototype.ymusic.YANDEX_LOGIN_URL
import local.vkprototype.ymusic.yandexToken
import local.vkprototype.ytmusic.YOUTUBE_LOGIN_URL
import local.vkprototype.ytmusic.youtubeCookie
import local.vkprototype.ytmusic.YouTubeConnectionProgress
import local.vkprototype.ytmusic.YouTubeTransport
import local.vkprototype.ytmusic.YouTubeLoginTunnel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/** The color of the service's mark and of what is drawn on it. */
private val MusicService.color: Color get() = when (this) {
    MusicService.VK -> Color(0xFF0077FF)
    MusicService.YANDEX -> Color(0xFFFFCC00)
    MusicService.YOUTUBE -> Color(0xFFFF0033)
}

/** Marks where a track comes from: the blue square of VK, the yellow and red circles of the other services. */
@Composable
internal fun ServiceBadge(service: MusicService, modifier: Modifier = Modifier) {
    Box(
        modifier.size(18.dp)
            .background(service.color, if (service == MusicService.VK) RoundedCornerShape(5.dp) else CircleShape)
            .clearAndSetSemantics { contentDescription = service.title },
        contentAlignment = Alignment.Center,
    ) {
        when (service) {
            MusicService.VK, MusicService.YANDEX -> {
                val vk = service == MusicService.VK
                // The letters belong to the mark, so they keep their size whatever the font scale.
                val size = with(LocalDensity.current) { 8.dp.toSp() }
                Text(if (vk) "VK" else "Я", color = if (vk) Color.White else Color.Black, fontSize = size, lineHeight = size,
                    fontWeight = FontWeight.Black, maxLines = 1)
            }
            MusicService.YOUTUBE -> Icon(AppIcons.PlayArrow, null, Modifier.size(16.dp), tint = Color.White)
        }
    }
}

@Composable
internal fun ServiceSwitch(services: List<MusicService>, selected: MusicService, onChange: (MusicService) -> Unit, modifier: Modifier = Modifier) {
    GlassTabs(services.map { it.tab }, services.indexOf(selected), { onChange(services[it]) }, modifier) { ServiceBadge(services[it]) }
}

/**
 * The whole collection of the service and its playlists as square cover cards: «Моя музыка» in VK, «Мне нравится» with
 * [likes] tracks, once known, in the others. [selected] is the playlist id or empty for the collection. VK also has
 * [onFriends], which opens a page of its own.
 */
@Composable
internal fun PlaylistCards(
    service: MusicService, playlists: List<Playlist>?, likes: Int?, selected: String, onFriends: (() -> Unit)? = null, onSelect: (String) -> Unit,
) {
    LazyRow(
        Modifier.fillMaxWidth().selectableGroup(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "") {
            // The collection has no picture of its own: its card is a note or a heart on the colors of the service's mix.
            val vk = service == MusicService.VK
            PlaylistCard(if (vk) "Моя музыка" else "Мне нравится", if (vk) "Все треки" else likes?.let(::tracksCount).orEmpty(),
                selected == "", { onSelect("") }) { corner ->
                CardPicture(if (vk) AppIcons.MusicNote else AppIcons.Favorite, corner, when (service) {
                    MusicService.VK -> listOf(Color(0xFF0077FF), Color(0xFF7B4DFF), Color(0xFFB548C6))
                    MusicService.YANDEX -> listOf(Color(0xFFFF7A00), Color(0xFFFF3D6E), Color(0xFFB548C6))
                    MusicService.YOUTUBE -> listOf(Color(0xFFFF0033), Color(0xFFD5006D), Color(0xFF7B2FF7))
                })
            }
        }
        if (onFriends != null) item(key = "friends") {
            PlaylistCard("Друзья", "Их музыка", null, onFriends) { corner ->
                CardPicture(AppIcons.Group, corner, listOf(Color(0xFF1FA67A), Color(0xFF0098C7), Color(0xFF0077FF)))
            }
        }
        items(playlists.orEmpty(), key = { it.id }) { playlist ->
            PlaylistCard(playlist.title, playlist.count?.let(::tracksCount).orEmpty(), selected == playlist.id, { onSelect(playlist.id) }) { corner ->
                Artwork(playlist.cover, null, Modifier.fillMaxSize(), corner, maxSize = 256)
            }
        }
    }
}

@Composable
private fun CardPicture(icon: ImageVector, corner: Dp, colors: List<Color>) {
    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(corner)).background(Brush.linearGradient(colors)), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(36.dp), tint = Color.White)
    }
}

/** A square picture with its name. With [selected] it is one of the lists to choose from, without it a button. */
@Composable
internal fun PlaylistCard(title: String, subtitle: String, selected: Boolean?, onClick: () -> Unit, picture: @Composable (corner: Dp) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Column(Modifier.width(96.dp).clip(shape).then(
        if (selected == null) Modifier.clickable(role = Role.Button, onClick = onClick)
        else Modifier.selectable(selected, role = Role.Tab, onClick = onClick)).padding(bottom = 6.dp)) {
        // The chosen card gets a ring around its picture.
        Box(Modifier.size(96.dp).then(if (selected == true) Modifier.border(3.dp, colors.primary, shape).padding(5.dp) else Modifier)) {
            picture(if (selected == true) 8.dp else 12.dp)
        }
        Text(title, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (selected == true) colors.primary else colors.onSurface)
        Text(subtitle, style = MaterialTheme.typography.labelSmall, maxLines = 1, color = colors.onSurfaceVariant)
    }
}

/** The first page of a service's own sign-in, and what finds the sign-in it leaves in an address or in the cookies. */
private class SignInPages(val start: String, val credential: (url: String, cookies: CookieManager) -> String?)

private fun signInPages(service: MusicService): SignInPages? = when (service) {
    MusicService.VK -> null
    MusicService.YANDEX -> SignInPages(YANDEX_LOGIN_URL) { url, _ -> yandexToken(url) }
    MusicService.YOUTUBE -> SignInPages(YOUTUBE_LOGIN_URL) { url, cookies -> youtubeCookie(url, cookies.getCookie("https://www.youtube.com")) }
}

/** The cookies of the sign-in pages, or null in an old WebView, which keeps them together with VK's. */
@SuppressLint("RequiresFeature")
private fun ownCookies(view: WebView): CookieManager? =
    if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) WebViewCompat.getProfile(view).cookieManager else null

// ProxyController is process-wide. Only one sign-in may own it, including asynchronous cleanup.
private val youtubeLoginLock = Mutex()

/** The sign-in pages of a module; [onCredential] gets what its client signs the requests with. */
@SuppressLint("SetJavaScriptEnabled", "RequiresFeature")
@Composable
internal fun ModuleLogin(service: MusicService, onCredential: (String) -> Unit, onCancel: () -> Unit) {
    val pages = signInPages(service) ?: return
    val deliver by rememberUpdatedState(onCredential)
    val context = LocalContext.current.applicationContext
    val isYouTube = service == MusicService.YOUTUBE
    val progress = remember(service) { YouTubeConnectionProgress() }
    var ready by remember(service) { mutableStateOf(!isYouTube) }
    var error by remember(service) { mutableStateOf<String?>(null) }
    var retry by remember(service) { mutableIntStateOf(0) }
    var direct by remember(service) { mutableStateOf(false) }
    LaunchedEffect(service, retry, direct) {
        if (!isYouTube) return@LaunchedEffect
        ready = false
        error = null
        youtubeLoginLock.withLock {
            if (direct) {
                ready = true
                return@withLock
            }
            var local: YouTubeLoginTunnel? = null
            var installed = false
            try {
                withContext(Dispatchers.IO) { local = YouTubeTransport.loginProxy(context, progress) }
                local?.let { proxy ->
                    if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE) ||
                        !WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE_REVERSE_BYPASS)) {
                        error = "Обновите Android System WebView или включите VPN для входа в YouTube"
                        return@withLock
                    }
                    val config = ProxyConfig.Builder()
                        .addProxyRule("http://127.0.0.1:" + proxy.endpoint.port, ProxyConfig.MATCH_HTTPS)
                        .setReverseBypassEnabled(true)
                        .apply { YouTubeTransport.loginProxyRules.forEach { addBypassRule(it) } }
                        .build()
                    installed = true
                    // Do not load the first page until Chromium has applied the proxy.
                    withContext(NonCancellable) {
                        suspendCoroutine<Unit> { done ->
                            ProxyController.getInstance().setProxyOverride(config, ContextCompat.getMainExecutor(context)) { done.resume(Unit) }
                        }
                    }
                }
                ready = true
                awaitCancellation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Не удалось подключиться для входа в YouTube. Попробуйте ещё раз или обновите конфигурации YouTube"
            } finally {
                withContext(NonCancellable) {
                    try {
                        if (installed) suspendCoroutine<Unit> { done ->
                            ProxyController.getInstance().clearProxyOverride(ContextCompat.getMainExecutor(context)) { done.resume(Unit) }
                        }
                    } finally {
                        withContext(Dispatchers.IO) { local?.close() }
                    }
                }
            }
        }
    }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(service.title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = onCancel) { Text("К музыке") }
            }
            if (!ready) {
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (error == null) CircularProgressIndicator()
                        Text(error ?: progress.attempt.value ?: "Подключаем YouTube для входа…")
                        if (error != null) {
                            Button(onClick = { error = null; direct = false; retry++ }) { Text("Повторить") }
                            TextButton(onClick = { error = null; direct = true; retry++ }) { Text("Войти напрямую") }
                        }
                    }
                }
            } else AndroidView(
                factory = { context ->
                    WebView(context).apply {
                        // Without it the page takes the window for one of no height, and a form pinned to its edges folds into nothing.
                        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        // A profile of its own: the sign-in stays apart from VK's cookies, and the next one can take another account.
                        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) WebViewCompat.setProfile(this, "modules")
                        val own = ownCookies(this)
                        val cookies = own ?: CookieManager.getInstance()
                        // The captcha of a sign-in page stands in a frame of another site.
                        cookies.setAcceptThirdPartyCookies(this, true)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        webViewClient = object : WebViewClient() {
                            private var delivered = false

                            fun capture(view: WebView, url: String): Boolean {
                                val found = pages.credential(url, cookies) ?: return false
                                view.stopLoading()
                                if (!delivered) {
                                    delivered = true
                                    deliver(found)
                                }
                                return true
                            }

                            // Links to apps and plain http stay closed: the sign-in pages all run over https.
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                                capture(view, request.url.toString()) || request.url.scheme != "https"

                            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                                capture(view, url)
                            }

                            // The cookies can come after the page has started, and the page can change its address without loading.
                            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                                capture(view, url)
                            }

                            override fun onPageFinished(view: WebView, url: String) {
                                capture(view, url)
                            }
                        }
                        if (own != null) own.removeAllCookies { loadUrl(pages.start) } else loadUrl(pages.start)
                    }
                },
                modifier = Modifier.fillMaxSize(),
                onRelease = {
                    it.stopLoading()
                    // The app keeps what it signs requests with; the rest of the account leaves the phone.
                    ownCookies(it)?.removeAllCookies(null)
                    it.destroy()
                },
            )
        }
    }
}
