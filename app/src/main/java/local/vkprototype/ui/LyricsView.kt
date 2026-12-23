package local.vkprototype.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import local.vkprototype.modules.Lyrics
import local.vkprototype.modules.MusicService
import local.vkprototype.modules.ServiceRefusal
import local.vkprototype.vkweb.VkApiError
import local.vkprototype.vkweb.listFailure
import kotlin.math.abs

/** The words of the track in place of its cover. [lyrics] is null while they load and holds null when there are none. */
@Composable
internal fun LyricsView(lyrics: Result<Lyrics?>?, service: MusicService, position: () -> Int, onSeek: (Long) -> Unit, onRetry: () -> Unit) {
    val words = lyrics?.getOrNull()
    when {
        lyrics == null -> StateMessage(null, "Загружаем текст…", progress = true)
        lyrics.isFailure -> StateMessage(AppIcons.CloudOff, "Не удалось загрузить текст", when (val error = lyrics.exceptionOrNull()) {
            is ServiceRefusal -> error.message
            is VkApiError -> listFailure(error).let { "${it.title}. ${it.hint}" }
            else -> service.unreachable
        }) {
            OutlinedButton(onClick = onRetry) { Text("Повторить") }
        }
        words == null -> StateMessage(AppIcons.Title, "Текста этой песни нет")
        words.synced -> SyncedLyrics(words, position, onSeek)
        else -> PlainLyrics(words)
    }
}

/** The lines fade out at both edges instead of being cut. */
private fun Modifier.fadedEdges(): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
        drawContent()
        val edge = 28.dp.toPx() / size.height
        drawRect(Brush.verticalGradient(0f to Color.Transparent, edge to Color.Black, 1f - edge to Color.Black, 1f to Color.Transparent),
            blendMode = BlendMode.DstIn)
    }

@Composable
private fun PlainLyrics(words: Lyrics) {
    LazyColumn(Modifier.fillMaxSize().fadedEdges(), contentPadding = PaddingValues(horizontal = 24.dp, vertical = 28.dp)) {
        items(words.lines) { line ->
            Text(line.text, Modifier.fillMaxWidth().padding(vertical = 2.dp), style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Normal, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

/** The line being sung stands in the middle, the next one is as sharp, the others melt away with the distance. A tap on a line plays from it. */
@Composable
private fun SyncedLyrics(words: Lyrics, position: () -> Int, onSeek: (Long) -> Unit) {
    val list = rememberLazyListState()
    val now by rememberUpdatedState(position)
    val current by produceState(-1, words) {
        while (true) {
            // Frames stop with the screen, and this loop with them.
            withFrameNanos {}
            value = words.lineAt(now().toLong())
            delay(100)
        }
    }
    // Reading ahead by hand stops the following and clears all lines; it takes over again a few seconds after the finger lifts.
    val dragged by list.interactionSource.collectIsDraggedAsState()
    var held by remember { mutableStateOf(false) }
    LaunchedEffect(dragged) {
        if (dragged) held = true
        else if (held) {
            delay(4_000)
            held = false
        }
    }
    LaunchedEffect(current, held) {
        if (held) return@LaunchedEffect
        // By the next frame the list has been laid out.
        withFrameNanos {}
        val line = current.coerceAtLeast(0)
        fun shown() = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == line }
        // The height of a line far away is known only there.
        if (shown() == null) list.scrollToItem(line)
        // The padding is half of the screen, so offsets count from the middle.
        shown()?.let { list.animateScrollBy(it.offset + it.size / 2f, tween(500)) }
    }
    val next = words.nextAfter(current)
    BoxWithConstraints {
        LazyColumn(Modifier.fillMaxSize().fadedEdges(), list, PaddingValues(horizontal = 16.dp, vertical = maxHeight / 2)) {
            itemsIndexed(words.lines) { index, line ->
                val away = if (held && index != current) 1 else abs(index - current).coerceAtMost(4)
                val opacity by animateFloatAsState(if (away == 0) 1f else (0.75f - 0.2f * away).coerceAtLeast(0f), tween(500), label = "opacity")
                val blur by animateFloatAsState(if (held || index in current..next) 0f else 1.5f * away, tween(500), label = "blur")
                Text(
                    // A line without words is a pause in the singing.
                    line.text.ifEmpty { "♪" },
                    Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
                        .then(line.startMs?.takeIf { away < 4 }?.let { start ->
                            Modifier.clickable(onClickLabel = "Перейти к строке") {
                                held = false
                                onSeek(start)
                            }
                        } ?: Modifier)
                        .padding(8.dp)
                        .graphicsLayer {
                            alpha = opacity
                            // Android 11 and older cannot blur, there the lines only fade.
                            renderEffect = if (blur > 0f) BlurEffect(blur.dp.toPx(), blur.dp.toPx(), TileMode.Decal) else null
                        },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}
