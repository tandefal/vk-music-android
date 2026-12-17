package local.vkprototype.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import local.vkprototype.ymusic.YANDEX_LOGIN_URL
import local.vkprototype.ymusic.yandexToken

/** Marks where a track comes from: the blue VK square or the yellow Yandex circle. */
@Composable
internal fun ServiceBadge(yandex: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier.size(18.dp)
            .background(if (yandex) Color(0xFFFFCC00) else Color(0xFF0077FF), if (yandex) CircleShape else RoundedCornerShape(5.dp))
            .clearAndSetSemantics { contentDescription = if (yandex) "Яндекс Музыка" else "VK" },
        contentAlignment = Alignment.Center,
    ) {
        // The letters belong to the mark, so they keep their size whatever the font scale.
        val size = with(LocalDensity.current) { 8.dp.toSp() }
        Text(if (yandex) "Я" else "VK", color = if (yandex) Color.Black else Color.White, fontSize = size, lineHeight = size,
            fontWeight = FontWeight.Black, maxLines = 1)
    }
}

@Composable
internal fun ServiceSwitch(yandex: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    GlassTabs(listOf("VK", "Яндекс"), if (yandex) 1 else 0, { onChange(it == 1) }, modifier) { ServiceBadge(it == 1) }
}

/** A playlist on a cover card: [id] picks its list. */
internal class PlaylistItem(val id: String, val title: String, val count: Int, val cover: String?)

/**
 * The whole collection of the service and its playlists as square cover cards: «Мне нравится» with [likes] tracks in
 * Yandex Music, «Моя музыка» in VK. [selected] is the playlist id or empty for the collection.
 */
@Composable
internal fun PlaylistCards(yandex: Boolean, playlists: List<PlaylistItem>?, likes: Int, selected: String, onSelect: (String) -> Unit) {
    LazyRow(
        Modifier.fillMaxWidth().selectableGroup(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "") {
            // The collection has no picture of its own: its card is a heart on the warm colors of My Wave, or a note in VK colors.
            PlaylistCard(if (yandex) "Мне нравится" else "Моя музыка",
                if (!yandex) "Все треки" else if (playlists == null) "" else tracksCount(likes), selected == "", { onSelect("") }) { corner ->
                Box(Modifier.fillMaxSize().clip(RoundedCornerShape(corner))
                    .background(Brush.linearGradient(
                        if (yandex) listOf(Color(0xFFFF7A00), Color(0xFFFF3D6E), Color(0xFFB548C6))
                        else listOf(Color(0xFF0077FF), Color(0xFF7B4DFF), Color(0xFFB548C6)))),
                    contentAlignment = Alignment.Center) {
                    Icon(if (yandex) AppIcons.Favorite else AppIcons.MusicNote, null, Modifier.size(36.dp), tint = Color.White)
                }
            }
        }
        items(playlists.orEmpty(), key = { it.id }) { playlist ->
            PlaylistCard(playlist.title, tracksCount(playlist.count), selected == playlist.id, { onSelect(playlist.id) }) { corner ->
                Artwork(playlist.cover, null, Modifier.fillMaxSize(), corner, maxSize = 256)
            }
        }
    }
}

@Composable
private fun PlaylistCard(title: String, subtitle: String, selected: Boolean, onClick: () -> Unit, picture: @Composable (corner: Dp) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Column(Modifier.width(96.dp).clip(shape).selectable(selected, role = Role.Tab, onClick = onClick).padding(bottom = 6.dp)) {
        // The chosen card gets a ring around its picture.
        Box(Modifier.size(96.dp).then(if (selected) Modifier.border(3.dp, colors.primary, shape).padding(5.dp) else Modifier)) {
            picture(if (selected) 8.dp else 12.dp)
        }
        Text(title, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (selected) colors.primary else colors.onSurface)
        Text(subtitle, style = MaterialTheme.typography.labelSmall, maxLines = 1, color = colors.onSurfaceVariant)
    }
}

/** Yandex ID sign-in of the Yandex Music app; the page hands its token back in the fragment of a music.yandex.ru link. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun YandexLogin(onToken: (String) -> Unit, onCancel: () -> Unit) {
    val deliver by rememberUpdatedState(onToken)
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Яндекс Музыка", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = onCancel) { Text("К музыке") }
            }
            AndroidView(
                factory = { context ->
                    WebView(context).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        webViewClient = object : WebViewClient() {
                            private var delivered = false

                            fun capture(view: WebView, url: String): Boolean {
                                val token = yandexToken(url) ?: return false
                                view.stopLoading()
                                if (!delivered) {
                                    delivered = true
                                    deliver(token)
                                }
                                return true
                            }

                            // Links to apps and plain http stay closed: the sign-in pages all run over https.
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                                capture(view, request.url.toString()) || request.url.scheme != "https"

                            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                                if (!capture(view, url)) super.onPageStarted(view, url, favicon)
                            }
                        }
                        loadUrl(YANDEX_LOGIN_URL)
                    }
                },
                modifier = Modifier.fillMaxSize(),
                onRelease = {
                    it.stopLoading()
                    it.destroy()
                },
            )
        }
    }
}
