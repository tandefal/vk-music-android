package local.vkprototype.ui

import android.graphics.RuntimeShader
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.annotation.RequiresApi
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
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import local.vkprototype.modules.MusicService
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

/** The same lights in the colors of another service. */
private fun glows(vararg colors: Long) = glows.mapIndexed { i, it -> Glow(Color(colors[i]), it.x, it.y, it.radius, it.speed, it.phase, it.beat) }

private val waveGlows = glows(0xFFFFCC00, 0xFFFF7A00, 0xFFFF3D6E, 0xFFB548C6)
private val youtubeGlows = glows(0xFFFF0033, 0xFFFF6A3D, 0xFFD5006D, 0xFF7B2FF7)

/** Colors of the lines of light: the haze they wind through, its second color, and the lines on a dark and a light theme. */
private class Lines(val body: Color, val tip: Color, val onDark: Color, val onLight: Color)

private val vkLines = Lines(Color(0xFF7B4DFF), Color(0xFFB548C6), Color(0xFF7FD8FF), Color(0xFF5B2FE0))
private val waveLines = Lines(Color(0xFFFF7A00), Color(0xFFFF3D6E), Color(0xFFFFE08A), Color(0xFFE0440E))
private val youtubeLines = Lines(Color(0xFFFF0033), Color(0xFFD5006D), Color(0xFFFFB3A7), Color(0xFFC4002B))

/**
 * The main screen: the endless mix of a service over moving lights in its colors, with the playing track under the play
 * button and the [switch] of services below it. Only VK Mix has [onSettings]. [playing] is this mix; [music] is anything playing, which the
 * lights follow whatever list it comes from, with its [audio] and [streamPulse].
 */
@Composable
internal fun MixScreen(
    service: MusicService,
    label: String,
    playing: Boolean,
    music: Boolean,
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
    switch: (@Composable () -> Unit)? = null,
) {
    // The lights follow the bass of the playing track once its file is decoded, a few seconds after it starts.
    val beats by produceState<FloatArray?>(null, audio) {
        value = null
        value = audio?.let { beatTrack(it) }
    }
    Box(Modifier.fillMaxSize()) {
        val (lights, lines) = when (service) {
            MusicService.VK -> glows to vkLines
            MusicService.YANDEX -> waveGlows to waveLines
            MusicService.YOUTUBE -> youtubeGlows to youtubeLines
        }
        MixBackdrop(lights, lines, music, animate, beats, position, streamPulse, Modifier.matchParentSize())
        // The title and the play button keep their place whatever comes and goes around them: a track card, the mini player,
        // the other service. So their height follows the window, not this screen: about 210dp of the window go to the system
        // bars, the header and the tabs, and the middle of the button, 200dp below the top of the title, stands at 45% of the
        // rest. The title keeps one line and the label two for the same reason.
        val window = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
        val top = ((window - 210.dp) * 0.45f - 200.dp).coerceAtLeast(16.dp)
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(barsPadding(start = 24.dp, top = top, end = 24.dp, bottom = 16.dp)),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(service.mix, Modifier.semantics { heading() }, style = MaterialTheme.typography.displayLarge,
                fontWeight = FontWeight.Black, textAlign = TextAlign.Center, maxLines = 1,
                autoSize = TextAutoSize.StepBased(24.sp, MaterialTheme.typography.displayLarge.fontSize))
            Text(label.ifEmpty { "Музыкальные рекомендации для вас" }, Modifier.padding(top = 8.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                style = MaterialTheme.typography.titleMedium, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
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
            if (switch != null) Box(Modifier.padding(top = 20.dp)) { switch() }
            if (onSettings != null) {
                Glass(Modifier.padding(top = if (switch != null) 12.dp else 20.dp)) {
                    TextButton(onClick = onSettings, contentPadding = PaddingValues(horizontal = 20.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)) {
                        Icon(AppIcons.Tune, null, Modifier.size(18.dp))
                        Text("Настроить", Modifier.padding(start = 8.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun MixTrack(track: MusicRow, localCover: File?, collection: PlayerAction, onOpen: () -> Unit, onNext: () -> Unit) {
    Glass(Modifier.padding(top = 28.dp).widthIn(max = 440.dp).fillMaxWidth()) {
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

/** Whether Android animations are on: without them the lights of the mix and the hills of the seek bar stand still. */
@Composable
internal fun rememberMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }
}

@Composable
private fun MixBackdrop(
    lights: List<Glow>,
    lines: Lines,
    playing: Boolean,
    animate: Boolean,
    beats: FloatArray?,
    position: () -> Int,
    streamPulse: () -> Float,
    modifier: Modifier,
) {
    val motion = rememberMotion()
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
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val alpha = if (dark) 0.75f else 0.5f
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
    if (Build.VERSION.SDK_INT >= 33) MixLines(lines, dark, { time }, { pulse }, modifier)
}

/**
 * Lines of light that wind through the lights and flare on the beat. They are a shader, so they come with Android 13. The
 * shader fills a layer of a half or a third of the screen's resolution, stretched over it: the lines are soft enough not to
 * show it, and the shader runs on a quarter or a ninth of the pixels.
 */
@RequiresApi(33)
@Composable
private fun MixLines(lines: Lines, dark: Boolean, time: () -> Float, pulse: () -> Float, modifier: Modifier) {
    val shader = remember {
        runCatching { RuntimeShader(LINES_SHADER) }.onFailure { Log.w("MixLines", "The lines shader did not compile", it) }.getOrNull()
    } ?: return
    val brush = remember(shader) { ShaderBrush(shader) }
    // Phones that declare a media performance class get the finer layer, the rest the cheaper one.
    val scale = if (Build.VERSION.MEDIA_PERFORMANCE_CLASS > 0) 2 else 3
    Spacer(
        modifier
            .layout { measurable, constraints ->
                val placeable = measurable.measure(Constraints.fixed(constraints.maxWidth / scale, constraints.maxHeight / scale))
                layout(constraints.maxWidth, constraints.maxHeight) {
                    // An offscreen layer is drawn at its own size and then scaled, so the shader sees the smaller size.
                    placeable.placeWithLayer(0, 0) {
                        scaleX = scale.toFloat()
                        scaleY = scale.toFloat()
                        transformOrigin = TransformOrigin(0f, 0f)
                        compositingStrategy = CompositingStrategy.Offscreen
                    }
                }
            }
            .drawBehind {
                val edge = if (dark) lines.onDark else lines.onLight
                shader.setFloatUniform("size", size.width, size.height)
                // Every motion of the shader repeats after 120 s of the clock, so the wrap is seamless and the numbers stay small.
                shader.setFloatUniform("time", time() % 120f)
                shader.setFloatUniform("pulse", pulse())
                shader.setFloatUniform("body", lines.body.red, lines.body.green, lines.body.blue)
                shader.setFloatUniform("tip", lines.tip.red, lines.tip.green, lines.tip.blue)
                shader.setFloatUniform("edge", edge.red, edge.green, edge.blue)
                shader.setFloatUniform("strength", if (dark) 1f else 0.7f)
                drawRect(brush)
            },
    )
}

/**
 * Noise folded into itself (domain warping) gives a field that flows like smoke. Its bands become the haze and thin lines
 * along its level curves become the lines of light, in a soft band across the play button.
 */
private const val LINES_SHADER = """
uniform float2 size;
uniform float time;
uniform float pulse;
uniform float3 body;
uniform float3 edge;
uniform float3 tip;
uniform float strength;

float hash(float n) {
    return fract(sin(n) * 43758.5453);
}

// The corners are numbered with whole numbers, which float holds exactly however the GPU orders the sums, so a corner
// gets the same value from each of its four cells. A hash of fractions blew the GPU's rounding up into seams between
// the cells, and the warp turned them into shards.
float noise(float2 p) {
    float2 i = floor(p);
    float2 f = fract(p);
    float2 u = f * f * (3.0 - 2.0 * f);
    float n = i.x + 157.0 * i.y;
    return mix(mix(hash(n), hash(n + 1.0), u.x), mix(hash(n + 157.0), hash(n + 158.0), u.x), u.y);
}

float fbm(float2 p) {
    float2 x = p;
    float v = 0.0;
    float a = 0.5;
    for (int i = 0; i < 4; i++) {
        v += a * noise(x);
        x = float2(1.6 * x.x + 1.2 * x.y, -1.2 * x.x + 1.6 * x.y);
        a *= 0.5;
    }
    return v;
}

half4 main(float2 coord) {
    float unit = min(size.x, size.y);
    float2 p = (coord - float2(0.5 * size.x, 0.4 * size.y)) / unit;
    // One turn every 120 s of the clock; the motions below turn a whole number of times per turn.
    float a = time * 0.05235988;
    float2 drift1 = 2.5 * float2(cos(a), sin(a));
    float2 drift2 = 2.0 * float2(cos(2.0 * a + 1.0), sin(3.0 * a));
    float2 s = p * float2(1.2, 2.2);
    float2 q = float2(fbm(s + drift1), fbm(s + float2(5.2, 1.3) - drift1));
    float2 r = float2(fbm(s + 3.5 * q + float2(1.7, 9.2) + drift2), fbm(s + 3.5 * q + float2(8.3, 2.8) - drift2));
    float f = fbm(s + 3.0 * r);
    float axis = 0.18 * sin(p.x * 2.5 + 2.0 * a) + 0.5 * (q.x - 0.5);
    float d = (p.y - axis) / 0.32;
    float band = exp(-d * d);
    float haze = smoothstep(0.35, 0.85, f) * band;
    float w = sin((p.y + 1.1 * (q.y - 0.5) + 1.6 * (r.x - 0.5)) * 24.0 + 3.0 * a);
    float strands = pow(1.0 - abs(w), 14.0) * smoothstep(0.3, 0.7, f) * band;
    float3 smoke = mix(body, tip, smoothstep(0.3, 0.7, r.y));
    float alpha = clamp((0.6 * haze + strands) * strength * (1.0 + 0.8 * pulse), 0.0, 1.0);
    float3 rgb = mix(smoke, edge, clamp(strands * 2.0, 0.0, 1.0));
    float y = coord.y / size.y;
    alpha *= smoothstep(0.0, 0.2, y) * (1.0 - smoothstep(0.8, 1.0, y));
    return half4(half3(rgb * alpha), half(alpha));
}
"""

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
