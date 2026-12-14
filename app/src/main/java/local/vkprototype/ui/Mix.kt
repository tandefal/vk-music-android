package local.vkprototype.ui

import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import local.vkprototype.playback.BEAT_RATE
import local.vkprototype.playback.beatTrack
import local.vkprototype.vkweb.MixSelection
import local.vkprototype.vkweb.MixSettings
import local.vkprototype.vkweb.MusicRow
import local.vkprototype.vkweb.toggle
import java.io.File
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private class Glow(
    val color: Color, val x: Float, val y: Float, val radius: Float, val speed: Float, val phase: Float, val beat: Float,
)

// Lights in VK colors drift around the play button and swell on the beat. Positions and sizes are shares of the shorter side.
private val glows = listOf(
    Glow(Color(0xFFB548C6), -0.22f, -0.16f, 0.55f, 0.6f, 0f, 1f),
    Glow(Color(0xFF1FA67A), 0.22f, -0.04f, 0.5f, 0.46f, 1.7f, 0.6f),
    Glow(Color(0xFF3A80FA), 0.02f, 0.2f, 0.56f, 0.37f, 3.4f, 0.85f),
    Glow(Color(0xFF7B4DFF), -0.12f, 0.06f, 0.46f, 0.66f, 5.1f, 0.5f),
)

// My Wave moves the same way in the warm colors of Yandex Music.
private val waveGlows = listOf(
    Glow(Color(0xFFFFCC00), -0.22f, -0.16f, 0.55f, 0.6f, 0f, 1f),
    Glow(Color(0xFFFF7A00), 0.22f, -0.04f, 0.5f, 0.46f, 1.7f, 0.6f),
    Glow(Color(0xFFFF3D6E), 0.02f, 0.2f, 0.56f, 0.37f, 3.4f, 0.85f),
    Glow(Color(0xFFB548C6), -0.12f, 0.06f, 0.46f, 0.66f, 5.1f, 0.5f),
)

/**
 * The main screen: VK Mix or Yandex My Wave over moving lights, with the playing track under the play button and the
 * [service] choice below it. Only VK Mix has [onSettings].
 */
@Composable
internal fun MixScreen(
    title: String,
    label: String,
    yandex: Boolean,
    playing: Boolean,
    preparing: Boolean,
    animate: Boolean,
    track: MusicRow?,
    audio: File?,
    localCover: File?,
    position: () -> Int,
    streamPulse: () -> Float,
    collection: PlayerAction,
    onPlay: () -> Unit,
    onOpenPlayer: () -> Unit,
    onNext: () -> Unit,
    onSettings: (() -> Unit)?,
    service: (@Composable () -> Unit)? = null,
) {
    // The lights follow the bass of the playing track once its file is decoded, a few seconds after it starts.
    val beats by produceState<FloatArray?>(null, audio) {
        value = null
        value = audio?.let { beatTrack(it) }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        MixBackdrop(if (yandex) waveGlows else glows, playing, animate, beats, position, streamPulse, Modifier.matchParentSize())
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.displayLarge,
                fontWeight = FontWeight.Black, textAlign = TextAlign.Center)
            Text(label.ifEmpty { "Музыкальные рекомендации для вас" }, Modifier.padding(top = 8.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                style = MaterialTheme.typography.titleMedium)
            Box(Modifier.padding(top = 32.dp), contentAlignment = Alignment.Center) {
                PlayPauseButton(playing, onPlay, Modifier.size(96.dp), iconSize = 52.dp,
                    container = MaterialTheme.colorScheme.primary,
                    tint = if (preparing) Color.Transparent else MaterialTheme.colorScheme.onPrimary)
                if (preparing) {
                    CircularProgressIndicator(Modifier.size(44.dp), color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 3.dp)
                }
            }
            // Keeps the last track on the card while it folds away.
            var shown by remember { mutableStateOf(track) }
            LaunchedEffect(track) { if (track != null) shown = track }
            AnimatedVisibility(track != null, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                (track ?: shown)?.let { MixTrack(it, localCover, collection, onOpenPlayer, onNext) }
            }
            if (service != null) Box(Modifier.padding(top = 20.dp)) { service() }
            if (onSettings != null) {
                FilledTonalButton(onClick = onSettings, Modifier.padding(top = if (service != null) 12.dp else 20.dp)) {
                    Icon(AppIcons.Tune, null, Modifier.size(18.dp))
                    Text("Настроить", Modifier.padding(start = 8.dp))
                }
            }
        }
    }
}

@Composable
private fun MixTrack(track: MusicRow, localCover: File?, collection: PlayerAction, onOpen: () -> Unit, onNext: () -> Unit) {
    Surface(
        Modifier.padding(top = 28.dp).widthIn(max = 440.dp).fillMaxWidth(),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.72f),
    ) {
        Row(
            Modifier.clickable(onClickLabel = "Открыть плеер", onClick = onOpen)
                .padding(start = 8.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Artwork(track.cover, localCover, Modifier.size(44.dp), corner = 22.dp)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold)
                if (track.artist.isNotBlank()) {
                    Text(track.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            IconButton(onClick = collection.onClick, enabled = collection.enabled && !collection.busy) {
                if (collection.busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                else Icon(collection.icon, collection.label,
                    tint = if (collection.active) MaterialTheme.colorScheme.primary else LocalContentColor.current)
            }
            IconButton(onClick = onNext) { Icon(AppIcons.SkipNext, "Следующий трек") }
        }
    }
}

@Composable
private fun MixBackdrop(lights: List<Glow>, playing: Boolean, animate: Boolean, beats: FloatArray?, position: () -> Int, streamPulse: () -> Float, modifier: Modifier) {
    val context = LocalContext.current
    // The lights stand still when Android animations are switched off.
    val motion = remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }
    val speed by animateFloatAsState(if (playing) 1f else 0.25f, tween(1_200), label = "mix-speed")
    val hits by rememberUpdatedState(beats.takeIf { playing })
    val now by rememberUpdatedState(position)
    val live by rememberUpdatedState(streamPulse)
    var time by remember { mutableFloatStateOf(0f) }
    var pulse by remember { mutableFloatStateOf(0f) }
    if (motion && animate) {
        LaunchedEffect(Unit) {
            var last = 0L
            while (true) withFrameNanos { frame ->
                val step = if (last == 0L) 0f else (frame - last) / 1_000_000_000f
                last = frame
                // A hit flares at once and fades within a quarter of a second, and the lights rush along with it.
                pulse = max(hits?.getOrNull(now() * BEAT_RATE / 1_000) ?: (if (speed > 0f) live() else 0f), pulse - step * 4f)
                time += step * speed * (1f + 2f * pulse)
            }
        }
    }
    val alpha = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) 0.75f else 0.5f
    Canvas(modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
        val unit = size.minDimension
        val center = Offset(size.width / 2, size.height * 0.4f)
        for (glow in lights) {
            val angle = time * glow.speed + glow.phase
            val point = center + Offset(glow.x + 0.2f * cos(angle), glow.y + 0.16f * sin(angle * 1.3f)) * unit
            val swell = pulse * glow.beat
            val radius = unit * glow.radius * (1f + 0.06f * sin(time * 1.7f + glow.phase) + 0.35f * swell)
            val shade = min(1f, alpha * (0.8f + 0.4f * swell))
            drawCircle(Brush.radialGradient(
                0f to glow.color.copy(alpha = shade), 0.5f to glow.color.copy(alpha = shade * 0.45f), 1f to Color.Transparent,
                center = point, radius = radius,
            ), radius, point)
        }
        // Fades the lights out toward the header and the player, so they never end on a hard edge.
        drawRect(Brush.verticalGradient(0f to Color.Transparent, 0.2f to Color.Black, 0.8f to Color.Black, 1f to Color.Transparent),
            blendMode = BlendMode.DstIn)
    }
}

/** VK's own options for the mix. A new choice takes effect with «Применить». */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun MixSettingsSheet(
    settings: MixSettings?,
    failed: Boolean,
    initial: MixSelection,
    onRetry: () -> Unit,
    onApply: (MixSelection) -> Unit,
    onDismiss: () -> Unit,
) {
    var selection by remember(initial) { mutableStateOf(initial) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Text(settings?.title?.ifEmpty { null } ?: "Настроить VK Микс", Modifier.padding(horizontal = 24.dp),
                style = MaterialTheme.typography.titleLarge)
            when {
                settings == null && failed -> Column(Modifier.fillMaxWidth().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Не удалось получить настройки VK", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton(onClick = onRetry, Modifier.padding(top = 12.dp)) { Text("Повторить") }
                }
                settings == null -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                settings.categories.isEmpty() -> Text("VK пока не предлагает настроек микса", Modifier.padding(24.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> {
                    settings.categories.forEach { category ->
                        Text(category.title.uppercase(), Modifier.padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 8.dp),
                            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 24.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            category.options.forEach { option ->
                                FilterChip(
                                    selected = selection[category.id]?.contains(option.id) == true,
                                    onClick = { selection = settings.toggle(selection, category.id, option.id) },
                                    label = { Text(option.title) },
                                )
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 28.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                        TextButton(onClick = { selection = emptyMap() }, enabled = selection.isNotEmpty()) { Text("Сбросить") }
                        Button(onClick = { onApply(selection) }) { Text("Применить") }
                    }
                }
            }
        }
    }
}
