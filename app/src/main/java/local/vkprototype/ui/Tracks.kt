package local.vkprototype.ui

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import local.vkprototype.data.OfflineTrack
import local.vkprototype.data.cachedTrackArtwork
import local.vkprototype.data.loadTrackArtwork
import local.vkprototype.modules.MusicService
import local.vkprototype.modules.Originals
import local.vkprototype.modules.serviceOf
import local.vkprototype.vkweb.MusicRow
import local.vkprototype.vkweb.MusicSource
import local.vkprototype.vkweb.OnlinePlayer
import java.io.File

/** Starts from the memory cache so covers do not blink when a row scrolls back into view. */
@Composable
internal fun rememberArtwork(url: String?, local: File?, maxSize: Int): Bitmap? = key(url, local, maxSize) {
    produceState(cachedTrackArtwork(url, local, maxSize)) {
        if (value == null) value = loadTrackArtwork(url, local, maxSize)
    }.value
}

@Composable
internal fun ArtworkImage(bitmap: Bitmap?, modifier: Modifier = Modifier, corner: Dp = 10.dp, icon: ImageVector = AppIcons.MusicNote) {
    Box(modifier.clip(RoundedCornerShape(corner)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
        Crossfade(bitmap, Modifier.fillMaxSize(), label = "artwork") { image ->
            if (image != null) {
                Image(remember(image) { image.asImageBitmap() }, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(icon, null, Modifier.fillMaxSize(0.42f), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
internal fun Artwork(url: String?, local: File?, modifier: Modifier = Modifier, corner: Dp = 10.dp, maxSize: Int = 192, icon: ImageVector = AppIcons.MusicNote) =
    ArtworkImage(rememberArtwork(url, local, maxSize), modifier, corner, icon)

/** Equalizer-like bars over the current cover; they freeze while playback is paused. */
@Composable
internal fun NowPlayingBars(playing: Boolean, color: Color, modifier: Modifier = Modifier) {
    val bars: List<State<Float>> = if (playing) {
        val transition = rememberInfiniteTransition(label = "bars")
        listOf(460, 620, 540).map { duration ->
            transition.animateFloat(0.25f, 1f, infiniteRepeatable(tween(duration, easing = FastOutSlowInEasing), RepeatMode.Reverse),
                label = "bar")
        }
    } else remember { listOf(0.4f, 0.75f, 0.55f).map { mutableFloatStateOf(it) } }
    Canvas(modifier) {
        val width = size.width / 5
        bars.forEachIndexed { index, bar ->
            val height = size.height * bar.value
            drawRoundRect(color, Offset(index * width * 2, size.height - height), Size(width, height), CornerRadius(width / 2))
        }
    }
}

/** The title of a track; right after it, the badge of an original that plays instead of the censored track. */
@Composable
internal fun TrackTitle(
    title: String, uncensored: Boolean, style: TextStyle = MaterialTheme.typography.bodyLarge, weight: FontWeight = FontWeight.SemiBold,
    maxLines: Int = 1,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        // A long title gives way to the badge.
        Text(title, Modifier.weight(1f, fill = false), maxLines = maxLines, overflow = TextOverflow.Ellipsis, style = style, fontWeight = weight)
        if (uncensored) {
            val color = MaterialTheme.colorScheme.primary
            Text("без цензуры", Modifier.padding(start = 6.dp).background(color.copy(alpha = 0.14f), RoundedCornerShape(5.dp))
                .padding(horizontal = 5.dp, vertical = 1.dp), color = color, fontSize = 10.sp, lineHeight = 14.sp,
                fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
        }
    }
}

@Composable
internal fun TrackRow(
    title: String,
    artist: String,
    cover: String?,
    localCover: File?,
    current: Boolean,
    playing: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    number: Int? = null,
    duration: String = "",
    saved: Boolean = false,
    saving: Boolean = false,
    enabled: Boolean = true,
    service: MusicService? = null,
    uncensored: Boolean = false,
    menu: @Composable ColumnScope.(close: () -> Unit) -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    // On the lights of the glass style the current row is a tint, not an opaque slab.
    val highlight = if (LocalGlass.current) colors.primary.copy(alpha = 0.16f) else colors.primaryContainer
    val rowColor by animateColorAsState(if (current) highlight else Color.Transparent, tween(250), label = "row")
    val overlay by animateFloatAsState(if (current) 1f else 0f, tween(250), label = "overlay")
    Row(
        modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(rowColor)
            .clickable(enabled = enabled, onClickLabel = if (current) "Открыть плеер" else "Воспроизвести",
                role = Role.Button, onClick = onClick)
            .semantics { if (current) stateDescription = if (playing) "Сейчас играет" else "На паузе" }
            .heightIn(min = 72.dp).padding(start = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (number != null) {
            Text("$number", Modifier.width(30.dp).padding(end = 6.dp), style = MaterialTheme.typography.labelLarge,
                color = if (current) colors.primary else colors.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        Box(Modifier.size(56.dp)) {
            Artwork(cover, localCover, Modifier.fillMaxSize())
            if (overlay > 0f) {
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = overlay }.clip(RoundedCornerShape(10.dp))
                    .background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                    NowPlayingBars(playing, Color.White, Modifier.size(20.dp))
                }
            }
            if (service != null) ServiceBadge(service, Modifier.align(Alignment.BottomEnd).offset(4.dp, 4.dp))
        }
        Column(Modifier.weight(1f).padding(start = 14.dp, end = 8.dp)) {
            TrackTitle(title, uncensored)
            if (artist.isNotBlank()) {
                Text(artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant)
            }
        }
        AnimatedContent(
            when { saving -> 2; saved -> 1; else -> 0 },
            transitionSpec = { (fadeIn() + scaleIn(initialScale = 0.6f)) togetherWith fadeOut() },
            label = "offline",
        ) { state ->
            when (state) {
                2 -> CircularProgressIndicator(Modifier.padding(horizontal = 4.dp).size(16.dp), strokeWidth = 2.dp)
                1 -> Icon(AppIcons.DownloadDone, "Сохранён на телефоне", Modifier.padding(horizontal = 2.dp).size(20.dp),
                    tint = colors.primary)
                else -> Spacer(Modifier.size(0.dp))
            }
        }
        if (duration.isNotBlank() && duration != "0:00") {
            Text(duration, Modifier.padding(start = 6.dp), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
        Box {
            IconButton(onClick = { menuOpen = true }, enabled = enabled) {
                Icon(AppIcons.MoreVert, "Действия с треком", tint = colors.onSurfaceVariant)
            }
            DropdownMenu(menuOpen, { menuOpen = false }) { menu(this) { menuOpen = false } }
        }
    }
}

@Composable
internal fun MusicList(
    source: MusicSource,
    rows: List<MusicRow>,
    player: OnlinePlayer?,
    currentKey: String?,
    originals: Originals?,
    actionPending: Boolean,
    savedKeys: Set<String>,
    savedIds: Set<Long>,
    savingKey: String?,
    hasMore: Boolean,
    loadingMore: Boolean,
    moreFailed: Boolean,
    loadMore: () -> Unit,
    onRowClick: (row: MusicRow, current: Boolean) -> Unit,
    top: (@Composable () -> Unit)?,
    menu: @Composable ColumnScope.(row: MusicRow, close: () -> Unit) -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = listPadding()) {
        if (top != null) item(key = "top") { top() }
        if (rows.isEmpty() && !hasMore) item(key = "empty") {
            Text("Треков здесь нет", Modifier.fillMaxWidth().padding(vertical = 24.dp), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        itemsIndexed(rows, key = { _, row -> "${row.index}-${row.key}" }) { index, row ->
            val current = row.key == currentKey
            TrackRow(
                row.title, row.artist, row.cover, null, current, current && player?.playing == true,
                onClick = { onRowClick(row, current) },
                modifier = Modifier.animateItem(),
                number = if (source == MusicSource.CHART) index + 1 else null,
                duration = row.duration,
                saved = row.key in savedKeys || row.trackId in savedIds,
                saving = savingKey == row.key,
                enabled = !actionPending,
                uncensored = remember(row, originals) { originals?.find(row) != null },
            ) { close -> menu(this, row, close) }
        }
        if (hasMore) {
            item(key = "more") {
                // The end of the list in sight asks for the next page, again once a load in its way is over. After an error
                // it waits for «Повторить», so VK gets no stream of retries.
                val load by rememberUpdatedState(loadMore)
                LaunchedEffect(rows.size, loadingMore, moreFailed, actionPending) {
                    while (!loadingMore && !moreFailed && !actionPending) {
                        load()
                        delay(1_000)
                    }
                }
                Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                    if (moreFailed) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Не удалось загрузить", style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(enabled = !actionPending, onClick = loadMore) { Text("Повторить") }
                        }
                    } else {
                        CircularProgressIndicator(
                            Modifier.padding(12.dp).size(24.dp).semantics { contentDescription = "Загружаем ещё" },
                            strokeWidth = 2.dp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun DownloadsList(
    tracks: List<OfflineTrack>,
    summary: String,
    currentKey: String?,
    playing: Boolean,
    badges: Boolean,
    onRowClick: (track: OfflineTrack, current: Boolean) -> Unit,
    artistItem: @Composable (row: MusicRow, close: () -> Unit) -> Unit,
    remove: (OfflineTrack) -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = listPadding()) {
        item(key = "summary") {
            Text(summary, Modifier.padding(horizontal = 8.dp, vertical = 8.dp), style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(tracks, key = { it.key }) { track ->
            val current = track.key == currentKey
            TrackRow(track.title, track.artist, null, track.cover, current, current && playing,
                onClick = { onRowClick(track, current) }, modifier = Modifier.animateItem(), saved = true,
                service = serviceOf(track.key).takeIf { badges }, uncensored = track.original) { close ->
                artistItem(track.row, close)
                DropdownMenuItem(
                    text = { Text("Удалить с телефона") },
                    leadingIcon = { Icon(AppIcons.Delete, null) },
                    onClick = {
                        close()
                        remove(track)
                    },
                )
            }
        }
    }
}

@Composable
internal fun listPadding() = barsPadding(start = 12.dp, top = 4.dp, end = 12.dp, bottom = 4.dp)

@Composable
internal fun SkeletonList(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "skeleton")
    val pulse by transition.animateFloat(0.45f, 1f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "pulse")
    val color = MaterialTheme.colorScheme.surfaceContainerHighest
    Column(
        modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 8.dp).graphicsLayer { alpha = pulse }
            .semantics { contentDescription = "Загрузка" },
    ) {
        repeat(8) { index ->
            Row(Modifier.height(72.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(56.dp).background(color, RoundedCornerShape(10.dp)))
                Column(Modifier.padding(start = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.fillMaxWidth(if (index % 2 == 0) 0.6f else 0.45f).height(14.dp).background(color, CircleShape))
                    Box(Modifier.fillMaxWidth(0.35f).height(12.dp).background(color, CircleShape))
                }
            }
        }
    }
}

@Composable
internal fun StateMessage(
    icon: ImageVector?,
    title: String,
    text: String? = null,
    progress: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {},
) {
    // Under the head of a page, on a small screen with large letters, the button is out of sight at first.
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(barsPadding()).padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (progress) {
            CircularProgressIndicator(Modifier.size(40.dp))
        } else if (icon != null) {
            Box(Modifier.size(72.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(34.dp), tint = MaterialTheme.colorScheme.primary)
            }
        }
        Text(title, Modifier.padding(top = 20.dp), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        if (text != null) {
            Text(text, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        }
        Row(Modifier.padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), content = actions)
    }
}
