package local.vkprototype.ui

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import local.vkprototype.modules.MusicService
import local.vkprototype.vkweb.OnlinePlayer
import local.vkprototype.vkweb.VkPlayerCommand
import java.io.File
import java.util.Locale
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

internal data class PlayerAction(
    val icon: ImageVector,
    val label: String,
    val active: Boolean = false,
    val enabled: Boolean = true,
    val busy: Boolean = false,
    val onClick: () -> Unit,
)

@Composable
internal fun MiniPlayer(
    player: OnlinePlayer,
    localCover: File?,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Float) -> Unit,
    progress: () -> Float?,
    sounding: () -> Boolean,
    pulse: () -> Float,
    modifier: Modifier = Modifier,
    service: MusicService? = null,
    container: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
) {
    val openDistance = with(LocalDensity.current) { 32.dp.toPx() }
    var drag by remember { mutableFloatStateOf(0f) }
    Surface(
        modifier.fillMaxWidth().draggable(rememberDraggableState { drag += it }, Orientation.Vertical,
            onDragStopped = {
                if (drag < -openDistance) onOpen()
                drag = 0f
            }),
        color = container,
    ) {
        Column(
            Modifier.fillMaxWidth()
                .clickable(onClickLabel = "Открыть плеер", onClick = onOpen)
                .padding(start = 12.dp, end = 4.dp, top = 8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box {
                    Artwork(player.cover, localCover, Modifier.size(44.dp), 8.dp)
                    if (service != null) ServiceBadge(service, Modifier.align(Alignment.BottomEnd).offset(4.dp, 4.dp))
                }
                AnimatedContent(
                    player.title to player.artist,
                    Modifier.weight(1f).padding(horizontal = 12.dp),
                    transitionSpec = { (slideInVertically { it / 2 } + fadeIn()) togetherWith fadeOut() },
                    label = "mini-title",
                ) { (title, artist) ->
                    Column {
                        TrackTitle(title, player.original)
                        if (artist.isNotBlank()) {
                            Text(artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                PlayPauseButton(player.playing, onToggle, Modifier.size(48.dp), iconSize = 30.dp)
                IconButton(onClick = onNext) { Icon(AppIcons.SkipNext, "Следующий трек", Modifier.size(28.dp)) }
            }
            // Seeks like the bar of the full player; a node of its own for screen readers, apart from the tap that opens the player.
            // It stands while the track loads too, so the bar does not grow taller once the track is ready.
            WaveSlider(
                player.position ?: 0f, progress, onSeek, player.playing, sounding, pulse,
                Modifier.fillMaxWidth().padding(end = 8.dp).height(32.dp).semantics(mergeDescendants = true) {},
                enabled = player.canSeek, buffered = player.buffered, compact = true,
            )
        }
    }
}

/**
 * The seek bar of both players, after the one in Samsung's media notification. Hills of light stand on the played part,
 * drift toward the thumb and swell with the bass while sound comes out, and lie down in a pause or while the stream
 * loads. Dragging turns the thumb into a bubble of glass.
 *
 * [value] is the player's last snapshot. While the track plays, the thumb follows [progress] every frame instead, so it
 * glides rather than stepping with the snapshots. [sounding] says whether sound comes out now, [pulse] is the bass, and
 * [onScrub] gets the dragged point, then null once the finger lifts and [onSeek] gets it.
 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun WaveSlider(
    value: Float,
    progress: () -> Float?,
    onSeek: (Float) -> Unit,
    playing: Boolean,
    sounding: () -> Boolean,
    pulse: () -> Float,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    buffered: Float? = null,
    compact: Boolean = false,
    onScrub: (Float?) -> Unit = {},
) {
    val accent = MaterialTheme.colorScheme.primary
    val rest = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f)
    val shades = remember(accent) { hillShades(accent) }
    val thumb = if (compact) 14.dp else 18.dp
    val line = if (compact) 3.dp else 4.dp
    // At the strongest beat the hills reach a fifth higher still: in the full player into the gap above the bar.
    val rise = if (compact) 12.dp else 26.dp
    val interaction = remember { MutableInteractionSource() }
    val dragged by interaction.collectIsDraggedAsState()
    val pressed by interaction.collectIsPressedAsState()
    val glass by animateFloatAsState(if (dragged || pressed) 1f else 0f, tween(180), label = "glass")
    val motion = rememberMotion()
    val path = remember { Path() }
    // Its own state, moved every frame without recomposing anything; a drag moves it too.
    val slider = remember { SliderState(value) }
    val seek by rememberUpdatedState(onSeek)
    val scrub by rememberUpdatedState(onScrub)
    slider.onValueChangeFinished = {
        seek(slider.value)
        scrub(null)
    }
    LaunchedEffect(slider) { snapshotFlow { if (slider.isDragging) slider.value else null }.collect { it?.let(scrub) } }
    // Paused, or with animations off, the thumb takes the player's snapshots.
    LaunchedEffect(value, playing, motion) { if ((!playing || !motion) && !slider.isDragging) slider.value = value }
    var time by remember { mutableFloatStateOf(0f) }
    var lift by remember { mutableFloatStateOf(0f) }
    val live by rememberUpdatedState(playing)
    val snapshot by rememberUpdatedState(value)
    val now by rememberUpdatedState(progress)
    val sound by rememberUpdatedState(sounding)
    val bass by rememberUpdatedState(pulse)
    LaunchedEffect(motion) {
        if (!motion) return@LaunchedEffect
        var on = 0f
        var peak = 0f
        var swell = 0f
        while (true) {
            // A pause asks for no frames once the hills are down.
            if (!live) snapshotFlow { live }.first { it }
            var last = 0L
            while (live || on > 0f) withFrameNanos { frame ->
                val step = if (last == 0L) 0f else min(0.05f, (frame - last) / 1_000_000_000f)
                last = frame
                if (live && !slider.isDragging) slider.value = now() ?: snapshot
                val heard = sound()
                // The hills rise within a second once sound comes and lie down within a third of a second without it.
                on = if (heard) min(1f, on + step) else max(0f, on - step * 3f)
                // The swell jumps with each bass hit and drops fast, so the hills bounce with the beat.
                peak = max(if (heard) bass() else 0f, peak - step * 4f)
                swell += (peak - swell) * min(1f, step * 14f)
                lift = on * (0.35f + 0.85f * swell)
                if (on > 0f) time += step
            }
        }
    }
    Slider(
        state = slider,
        modifier = modifier,
        enabled = enabled,
        interactionSource = interaction,
        thumb = {
            Canvas(Modifier.size(thumb)) {
                val r = size.minDimension / 2
                drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = 0.45f), Color.Transparent), center, r * 1.8f), r * 1.8f)
                drawCircle(accent, r)
                drawCircle(Color.White, r * 0.64f, style = Stroke(r * 0.2f))
                if (glass > 0f) {
                    val bubble = r * (1f + 0.75f * glass)
                    drawCircle(Color.White.copy(alpha = 0.6f * glass), bubble)
                    drawCircle(Color(0xFFC8DCFF).copy(alpha = glass), bubble, style = Stroke(1.dp.toPx()))
                }
            }
        },
        track = { state ->
            Canvas(Modifier.fillMaxWidth().height(thumb)) {
                val y = size.height / 2
                val end = size.width * state.coercedValueAsFraction
                val stroke = line.toPx()
                // The rest of the track starts a little past the thumb; what is loaded already shows darker.
                val from = end + thumb.toPx() / 2 + 3.dp.toPx()
                if (from < size.width) {
                    drawLine(rest, Offset(from, y), Offset(size.width, y), stroke * 0.8f, StrokeCap.Round)
                    val loaded = size.width * (buffered ?: 0f)
                    if (loaded > from) drawLine(rest, Offset(from, y), Offset(loaded, y), stroke * 0.8f, StrokeCap.Round)
                }
                // The hills stand on the line, not behind it, so low ones still show.
                drawHills(end, y - stroke / 2, rise.toPx(), time, if (motion) lift else if (playing) 0.8f else 0f, shades, path)
                drawLine(accent, Offset(0f, y), Offset(end, y), stroke, StrokeCap.Round)
            }
        },
    )
}

// Per hill, back to front: its height, its width as a share of the played part, and how fast it rises and falls by itself.
// Matched by eye to frames of the Samsung notification: wide dunes that overlap in bands of colour.
private val HILL_HEIGHT = floatArrayOf(1f, 0.9f, 1f, 0.85f, 0.75f, 0.6f)
private val HILL_WIDTH = floatArrayOf(0.2f, 0.17f, 0.19f, 0.15f, 0.13f, 0.2f)
private val HILL_SPEED = floatArrayOf(3f, 4.2f, 2.2f, 3.5f, 2.7f, 4.8f)
private const val HILL_STEPS = 32

/** A dark and a light veil, the accent lightened, salmon, a warmer turn of it (orange gives gold, violet pink) and peach. */
private fun hillShades(accent: Color): List<Color> {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(accent.toArgb(), hsv)
    val warm = Color(android.graphics.Color.HSVToColor(floatArrayOf((hsv[0] + 27f) % 360f, hsv[1] * 0.8f, max(hsv[2], 0.98f))))
    return listOf(Color.Black.copy(alpha = 0.28f), Color.White.copy(alpha = 0.3f), lerp(accent, Color.White, 0.2f).copy(alpha = 0.9f),
        lerp(accent, Color.White, 0.45f).copy(alpha = 0.85f), warm.copy(alpha = 0.9f), lerp(accent, Color.White, 0.7f).copy(alpha = 0.8f))
}

private fun DrawScope.drawHills(end: Float, base: Float, rise: Float, time: Float, lift: Float, shades: List<Color>, path: Path) {
    if (lift <= 0f || end <= 0f) return
    // Short of 80 dp played the hills are lower, and every hill thins out over the last 24 dp at both ends of the line.
    val top = rise * lift * min(1f, end / 80.dp.toPx())
    val taper = min(24.dp.toPx(), end * 0.2f)
    shades.forEachIndexed { i, shade ->
        // Each hill drifts toward the thumb, crossing the played part in five seconds, and comes and goes at the ends.
        val at = ((i + 0.5f) / shades.size + time / 5f) % 1f
        val height = top * HILL_HEIGHT[i] * ease(at / 0.15f) * ease((1f - at) / 0.15f) *
            (0.6f + 0.4f * sin(time * HILL_SPEED[i] + i * 1.7f))
        if (height < 0.5f) return@forEachIndexed
        val center = end * at
        val sigma = (end * HILL_WIDTH[i]).coerceIn(6.dp.toPx(), 48.dp.toPx())
        val from = max(0f, center - 3f * sigma)
        val to = min(end, center + 3f * sigma)
        path.reset()
        path.moveTo(from, base)
        for (step in 0..HILL_STEPS) {
            val x = from + (to - from) * step / HILL_STEPS
            val d = (x - center) / sigma
            path.lineTo(x, base - height * exp(-d * d) * ease(x / taper) * ease((end - x) / taper))
        }
        path.lineTo(to, base)
        path.close()
        drawPath(path, shade)
    }
}

private fun ease(x: Float) = x.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }

@Composable
internal fun PlayPauseButton(
    playing: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconSize: Dp = 30.dp,
    container: Color = Color.Transparent,
    tint: Color = LocalContentColor.current,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.88f else 1f,
        spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium), label = "press")
    Box(
        modifier.graphicsLayer {
            scaleX = scale
            scaleY = scale
        }.clip(CircleShape).background(container)
            .clickable(interaction, ripple(), role = Role.Button, onClick = onClick)
            .semantics { contentDescription = if (playing) "Пауза" else "Воспроизвести" },
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            playing,
            transitionSpec = { (scaleIn(initialScale = 0.6f) + fadeIn()) togetherWith (scaleOut(targetScale = 0.6f) + fadeOut()) },
            label = "play-pause",
        ) { isPlaying ->
            Icon(if (isPlaying) AppIcons.Pause else AppIcons.PlayArrow, null, Modifier.size(iconSize), tint = tint)
        }
    }
}

@Composable
internal fun FullPlayer(
    player: OnlinePlayer?,
    localCover: File?,
    actions: List<PlayerAction>,
    onClose: () -> Unit,
    onCommand: (VkPlayerCommand, Int) -> Unit,
    onToggleMode: (repeat: Boolean) -> Unit,
    progress: () -> Float?,
    sounding: () -> Boolean,
    pulse: () -> Float,
    service: MusicService? = null,
    from: String? = null,
    onArtist: (() -> Unit)? = null,
    artistMenu: (@Composable (close: () -> Unit) -> Unit)? = null,
    lyrics: (@Composable () -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    val bitmap = rememberArtwork(player?.cover, localCover, 512)
    val coverColor = remember(bitmap, dark) { bitmap?.let { coverTint(it, dark) } }
    val tint by animateColorAsState(coverColor ?: colors.primaryContainer, tween(700), label = "tint")
    val surface = colors.surface
    val offset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val closeDistance = with(LocalDensity.current) { 140.dp.toPx() }
    // A plain Surface also stops touches from reaching the list underneath.
    Surface(
        Modifier.fillMaxSize().graphicsLayer { translationY = offset.value }
            .draggable(rememberDraggableState { delta ->
                scope.launch { offset.snapTo((offset.value + delta).coerceAtLeast(0f)) }
            }, Orientation.Vertical, onDragStopped = { velocity ->
                if (offset.value > closeDistance || velocity > 2_500f) onClose()
                else offset.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow))
            }),
        color = Color.Transparent,
    ) {
        Column(
            Modifier.fillMaxSize()
                .drawBehind { drawRect(Brush.verticalGradient(0f to tint, 0.72f to surface)) }
                .windowInsetsPadding(WindowInsets.safeDrawing),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(AppIcons.KeyboardArrowDown, "Свернуть плеер", Modifier.size(32.dp)) }
                // Under the heading: the service and the list the track plays from, a playlist, the mix, a search or «Загрузки».
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Сейчас играет", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                    if (from != null || service != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (service != null) ServiceBadge(service, Modifier.padding(end = 6.dp))
                            if (from != null) Text(from, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                Spacer(Modifier.size(48.dp))
            }
            if (player == null) {
                Box(Modifier.weight(1f)) { StateMessage(AppIcons.MusicOff, "Сейчас ничего не играет") }
                return@Column
            }
            val coverScale by animateFloatAsState(if (player.playing) 1f else 0.88f,
                spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessLow), label = "cover")
            // The words take the place of the cover.
            Crossfade(lyrics != null, Modifier.weight(1f).fillMaxWidth(), label = "lyrics") { words ->
                if (words) lyrics?.invoke()
                else Box(Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 12.dp), contentAlignment = Alignment.Center) {
                    ArtworkImage(
                        bitmap,
                        Modifier.widthIn(max = 420.dp).aspectRatio(1f)
                            .graphicsLayer {
                                scaleX = coverScale
                                scaleY = coverScale
                            }
                            .shadow(28.dp, MaterialTheme.shapes.large, ambientColor = tint, spotColor = tint),
                        corner = 24.dp,
                    )
                }
            }
            AnimatedContent(
                player.title to player.artist,
                Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                transitionSpec = {
                    (slideInHorizontally { it / 3 } + fadeIn(tween(300))) togetherWith
                        (slideOutHorizontally { -it / 3 } + fadeOut(tween(200)))
                },
                label = "title",
            ) { (title, artist) ->
                Column(Modifier.fillMaxWidth()) {
                    TrackTitle(title, player.original, style = MaterialTheme.typography.headlineSmall, weight = FontWeight.Bold, maxLines = 2)
                    // The one artist of the track opens at once, of several the menu asks which.
                    if (artist.isNotBlank()) Box {
                        var menuOpen by remember { mutableStateOf(false) }
                        Row(
                            if (artistMenu == null) Modifier else Modifier.clip(MaterialTheme.shapes.small)
                                .clickable(onClickLabel = "Открыть исполнителя", role = Role.Button) { if (onArtist != null) onArtist() else menuOpen = true },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(artist, Modifier.weight(1f, fill = false).padding(vertical = 8.dp), style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Normal, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (artistMenu != null) Icon(AppIcons.ChevronRight, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
                        }
                        DropdownMenu(menuOpen, { menuOpen = false }) { artistMenu?.invoke { menuOpen = false } }
                    }
                }
            }
            SeekBar(player, progress, sounding, pulse, { onCommand(VkPlayerCommand.SEEK, (it * 1000).roundToInt()) },
                Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(top = 16.dp))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ModeButton(AppIcons.Shuffle, "Перемешивать", player.shuffle) { onToggleMode(false) }
                IconButton(onClick = { onCommand(VkPlayerCommand.PREVIOUS, 0) }, modifier = Modifier.size(56.dp)) {
                    Icon(AppIcons.SkipPrevious, "Предыдущий трек", Modifier.size(36.dp))
                }
                PlayPauseButton(
                    player.playing,
                    { onCommand(if (player.playing) VkPlayerCommand.PAUSE else VkPlayerCommand.PLAY, 0) },
                    Modifier.size(76.dp),
                    iconSize = 40.dp,
                    container = if (dark) Color.White else colors.primary,
                    tint = if (dark) Color(0xFF111216) else colors.onPrimary,
                )
                IconButton(onClick = { onCommand(VkPlayerCommand.NEXT, 0) }, modifier = Modifier.size(56.dp)) {
                    Icon(AppIcons.SkipNext, "Следующий трек", Modifier.size(36.dp))
                }
                ModeButton(AppIcons.RepeatOne, "Повтор трека", player.repeat) { onToggleMode(true) }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 4.dp, bottom = 16.dp),
            ) {
                actions.forEach { ActionButton(it, Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun SeekBar(
    player: OnlinePlayer,
    progress: () -> Float?,
    sounding: () -> Boolean,
    pulse: () -> Float,
    onSeek: (Float) -> Unit,
    modifier: Modifier,
) {
    // The times under the bar follow the finger while the thumb is dragged.
    var seek by remember(player.title, player.artist) { mutableStateOf<Float?>(null) }
    val duration = player.durationMs
    val chosen = seek
    val elapsed = when {
        chosen != null && duration != null -> clock((chosen * duration).toLong())
        player.elapsed.isNotBlank() -> player.elapsed
        player.positionMs != null -> clock(player.positionMs)
        else -> ""
    }
    val remaining = when {
        chosen != null && duration != null -> "−" + clock(duration - (chosen * duration).toLong())
        player.remaining.isNotBlank() -> player.remaining
        duration != null && player.positionMs != null -> "−" + clock(duration - player.positionMs)
        else -> ""
    }
    Column(modifier) {
        WaveSlider(
            player.position ?: 0f, progress, onSeek, player.playing, sounding, pulse,
            enabled = player.canSeek, buffered = player.buffered, onScrub = { seek = it },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(elapsed, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(remaining, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ModeButton(icon: ImageVector, label: String, active: Boolean?, onClick: () -> Unit) {
    val content = LocalContentColor.current
    val color by animateColorAsState(when (active) {
        true -> MaterialTheme.colorScheme.primary
        false -> content
        null -> content.copy(alpha = 0.38f)
    }, label = "mode")
    IconToggleButton(checked = active == true, onCheckedChange = { onClick() }, enabled = active != null,
        modifier = Modifier.size(48.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, label, tint = color)
            Box(Modifier.padding(top = 3.dp).size(4.dp).graphicsLayer { alpha = if (active == true) 1f else 0f }
                .background(color, CircleShape))
        }
    }
}

@Composable
private fun ActionButton(action: PlayerAction, modifier: Modifier) {
    val content = LocalContentColor.current
    val color by animateColorAsState(when {
        action.active -> MaterialTheme.colorScheme.primary
        action.enabled -> content
        else -> content.copy(alpha = 0.38f)
    }, label = "action")
    Column(
        modifier.clip(MaterialTheme.shapes.medium)
            .clickable(enabled = action.enabled && !action.busy, role = Role.Button, onClick = action.onClick)
            .padding(horizontal = 2.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
            if (action.busy) CircularProgressIndicator(Modifier.size(22.dp), color = color, strokeWidth = 2.dp)
            else Icon(action.icon, null, tint = color)
        }
        // Four buttons share the width, so on a narrow phone or with large letters a name takes a second line.
        Text(action.label, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelMedium, color = color, maxLines = 2,
            textAlign = TextAlign.Center)
    }
}

private fun clock(ms: Long): String = String.format(Locale.ROOT, "%d:%02d", ms / 60_000, ms / 1_000 % 60)

/** A saturated average of the cover, toned for the theme, so the player background matches the artwork. */
private fun coverTint(bitmap: Bitmap, dark: Boolean): Color {
    val small = Bitmap.createScaledBitmap(bitmap, 16, 16, true)
    val pixels = IntArray(16 * 16)
    small.getPixels(pixels, 0, 16, 0, 0, 16, 16)
    if (small !== bitmap) small.recycle()
    val hsv = FloatArray(3)
    var red = 0f
    var green = 0f
    var blue = 0f
    var total = 0f
    for (pixel in pixels) {
        android.graphics.Color.colorToHSV(pixel, hsv)
        val weight = 0.05f + hsv[1] * hsv[2]
        red += android.graphics.Color.red(pixel) * weight
        green += android.graphics.Color.green(pixel) * weight
        blue += android.graphics.Color.blue(pixel) * weight
        total += weight
    }
    android.graphics.Color.colorToHSV(
        android.graphics.Color.rgb((red / total).toInt(), (green / total).toInt(), (blue / total).toInt()), hsv)
    // Grey covers stay grey instead of picking up an arbitrary hue.
    if (hsv[1] >= 0.08f) hsv[1] = hsv[1].coerceIn(0.3f, if (dark) 0.75f else 0.45f)
    hsv[2] = if (dark) 0.42f else 0.9f
    return Color(android.graphics.Color.HSVToColor(hsv))
}
