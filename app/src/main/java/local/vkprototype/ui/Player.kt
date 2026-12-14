package local.vkprototype.ui

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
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
import kotlinx.coroutines.launch
import local.vkprototype.vkweb.OnlinePlayer
import local.vkprototype.vkweb.VkPlayerCommand
import java.io.File
import java.util.Locale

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
    modifier: Modifier = Modifier,
    fromYandex: Boolean? = null,
) {
    // Snapshots arrive every 800 ms; animating between them keeps the line moving instead of jumping.
    val progress = remember { Animatable(player.position ?: 0f) }
    LaunchedEffect(player.title, player.artist, player.position) {
        val target = player.position ?: 0f
        if (target < progress.value || target - progress.value > 0.08f) progress.snapTo(target)
        else progress.animateTo(target, tween(800, easing = LinearEasing))
    }
    val known = player.position != null
    val accent = MaterialTheme.colorScheme.primary
    val trackColor = MaterialTheme.colorScheme.outlineVariant
    val openDistance = with(LocalDensity.current) { 32.dp.toPx() }
    var drag by remember { mutableFloatStateOf(0f) }
    Surface(
        modifier.fillMaxWidth().draggable(rememberDraggableState { drag += it }, Orientation.Vertical,
            onDragStopped = {
                if (drag < -openDistance) onOpen()
                drag = 0f
            }),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            Modifier.fillMaxWidth()
                .drawBehind {
                    if (known) {
                        val height = 2.dp.toPx()
                        val top = size.height - height
                        drawRect(trackColor, Offset(0f, top), Size(size.width, height))
                        drawRect(accent, Offset(0f, top), Size(size.width * progress.value, height))
                    }
                }
                .clickable(onClickLabel = "Открыть плеер", onClick = onOpen)
                .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                Artwork(player.cover, localCover, Modifier.size(44.dp), 8.dp)
                if (fromYandex != null) ServiceBadge(fromYandex, Modifier.align(Alignment.BottomEnd).offset(4.dp, 4.dp))
            }
            AnimatedContent(
                player.title to player.artist,
                Modifier.weight(1f).padding(horizontal = 12.dp),
                transitionSpec = { (slideInVertically { it / 2 } + fadeIn()) togetherWith fadeOut() },
                label = "mini-title",
            ) { (title, artist) ->
                Column {
                    Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold)
                    if (artist.isNotBlank()) {
                        Text(artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            PlayPauseButton(player.playing, onToggle, Modifier.size(48.dp), iconSize = 30.dp)
            IconButton(onClick = onNext) { Icon(AppIcons.SkipNext, "Следующий трек", Modifier.size(28.dp)) }
        }
    }
}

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
    fromYandex: Boolean? = null,
    from: String? = null,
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
                    if (from != null || fromYandex != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (fromYandex != null) ServiceBadge(fromYandex, Modifier.padding(end = 6.dp))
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
            Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 28.dp, vertical = 12.dp), contentAlignment = Alignment.Center) {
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
                    Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                    if (artist.isNotBlank()) {
                        Text(artist, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Normal, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            SeekBar(player, { onCommand(VkPlayerCommand.SEEK, (it * 100).toInt()) },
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
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                actions.forEach { ActionButton(it) }
            }
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun SeekBar(player: OnlinePlayer, onSeek: (Float) -> Unit, modifier: Modifier) {
    var seek by remember(player.title, player.artist) { mutableStateOf<Float?>(null) }
    val interaction = remember { MutableInteractionSource() }
    val dragged by interaction.collectIsDraggedAsState()
    val pressed by interaction.collectIsPressedAsState()
    val thumbSize by animateDpAsState(if (dragged || pressed) 20.dp else 14.dp, label = "thumb")
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val active = if (dark) Color.White else MaterialTheme.colorScheme.primary
    val inactive = active.copy(alpha = 0.22f)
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
        Slider(
            value = chosen ?: player.position ?: 0f,
            onValueChange = { seek = it },
            enabled = player.canSeek,
            onValueChangeFinished = {
                seek?.let(onSeek)
                seek = null
            },
            interactionSource = interaction,
            thumb = { Box(Modifier.size(thumbSize).shadow(2.dp, CircleShape).background(active, CircleShape)) },
            track = { state ->
                Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(inactive)) {
                    player.buffered?.let { Box(Modifier.fillMaxWidth(it).fillMaxHeight().background(inactive)) }
                    Box(Modifier.fillMaxWidth(state.value).fillMaxHeight().background(active))
                }
            },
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
private fun ActionButton(action: PlayerAction) {
    val content = LocalContentColor.current
    val color by animateColorAsState(when {
        action.active -> MaterialTheme.colorScheme.primary
        action.enabled -> content
        else -> content.copy(alpha = 0.38f)
    }, label = "action")
    Column(
        Modifier.widthIn(min = 76.dp).clip(MaterialTheme.shapes.medium)
            .clickable(enabled = action.enabled && !action.busy, role = Role.Button, onClick = action.onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
            if (action.busy) CircularProgressIndicator(Modifier.size(22.dp), color = color, strokeWidth = 2.dp)
            else Icon(action.icon, null, tint = color)
        }
        Text(action.label, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1)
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
