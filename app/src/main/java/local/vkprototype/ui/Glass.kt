package local.vkprototype.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeInputScale
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import kotlin.math.roundToInt

/** How the app looks: plain Material panes, or liquid glass, where the bars float as frosted panes over soft lights. */
internal enum class AppStyle(val title: String) { STANDARD("Стандартный"), GLASS("Жидкое стекло") }

/** Whether the app has the liquid glass style. */
internal val LocalGlass = staticCompositionLocalOf { false }

/** Room the floating bars of the glass style take at the bottom, so lists scroll their last rows out from under them. */
internal val LocalBottomInset = staticCompositionLocalOf { noInset }

internal val noInset: State<Dp> = object : State<Dp> {
    override val value = 0.dp
}

/**
 * Padding with the room of the floating bars added at the bottom. The room is read while measuring, so the bars, which
 * resize on every frame while the mini player slides in or out, move the layout without recomposing it each time.
 */
@Composable
internal fun barsPadding(start: Dp = 0.dp, top: Dp = 0.dp, end: Dp = 0.dp, bottom: Dp = 0.dp): PaddingValues {
    val inset = LocalBottomInset.current
    return remember(inset, start, top, end, bottom) {
        object : PaddingValues {
            override fun calculateLeftPadding(layoutDirection: LayoutDirection) = if (layoutDirection == LayoutDirection.Ltr) start else end
            override fun calculateTopPadding() = top
            override fun calculateRightPadding(layoutDirection: LayoutDirection) = if (layoutDirection == LayoutDirection.Ltr) end else start
            override fun calculateBottomPadding() = bottom + inset.value
        }
    }
}

/**
 * A pane of glass, lighter at the top, with a bright rim along its edge. With [haze] what lies behind it shows through blurred;
 * only the bars get it, since a blur is redrawn whenever anything behind it moves.
 */
@Composable
@OptIn(ExperimentalHazeApi::class)
internal fun Glass(
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    haze: HazeState? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    val tint = Brush.verticalGradient(
        if (dark) listOf(Color.White.copy(alpha = 0.14f), Color.White.copy(alpha = 0.05f))
        else listOf(Color.White.copy(alpha = 0.8f), Color.White.copy(alpha = 0.5f)),
    )
    val rim = Brush.verticalGradient(
        if (dark) listOf(Color.White.copy(alpha = 0.32f), Color.White.copy(alpha = 0.06f))
        else listOf(Color.White, Color.Black.copy(alpha = 0.08f)),
    )
    Box(
        modifier.clip(shape)
            .then(
                // A third of the resolution blurs nine times fewer pixels and looks the same under a blur this wide.
                if (haze != null) Modifier.hazeEffect(haze, HazeStyle(colors.surface, HazeTint(tint), 24.dp, 0f)) {
                    inputScale = HazeInputScale.Auto
                }
                else Modifier.background(tint),
            )
            .border(1.dp, rim, shape),
        content = content,
    )
}

/** Tabs on a glass pane; a lighter bubble of glass slides under the chosen one. From three tabs on the icons stand above the names. */
@Composable
internal fun GlassTabs(
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    icon: (@Composable (Int) -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    val shift by animateFloatAsState(selected.toFloat(), spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessMediumLow),
        label = "tabs")
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    Glass(modifier.height(48.dp)) {
        Box(
            Modifier.fillMaxHeight().fillMaxWidth(1f / options.size)
                .graphicsLayer { translationX = direction * shift * size.width }
                .padding(4.dp)
                .background(if (dark) Color.White.copy(alpha = 0.16f) else Color.White, CircleShape)
                .border(1.dp, if (dark) Color.White.copy(alpha = 0.24f) else Color.Black.copy(alpha = 0.06f), CircleShape),
        )
        Row(Modifier.fillMaxSize().selectableGroup()) {
            options.forEachIndexed { index, title ->
                val stacked = icon != null && options.size > 2
                val tab = Modifier.weight(1f).fillMaxHeight().clip(CircleShape)
                    .selectable(index == selected, role = Role.Tab) { onSelect(index) }
                    .padding(horizontal = if (stacked) 2.dp else 8.dp)
                val name = @Composable {
                    Text(title, maxLines = 1, style = MaterialTheme.typography.run { if (stacked) labelSmall else labelLarge },
                        fontWeight = if (index == selected) FontWeight.SemiBold else null,
                        color = if (index == selected) colors.onSurface else colors.onSurfaceVariant)
                }
                if (stacked) {
                    Column(tab, Arrangement.Center, Alignment.CenterHorizontally) {
                        icon?.invoke(index)
                        name()
                    }
                } else {
                    Row(tab, Arrangement.Center, Alignment.CenterVertically) {
                        if (icon != null) {
                            icon(index)
                            Spacer(Modifier.width(8.dp))
                        }
                        name()
                    }
                }
            }
        }
    }
}

/** The backdrop of the glass style: soft lights in the accent color and its neighbors. */
@Composable
internal fun GlassBackdrop(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val strength = if (colors.surface.luminance() < 0.5f) 0.34f else 0.22f
    val lights = remember(colors.primary) { listOf(colors.primary, colors.primary.turned(40f), colors.primary.turned(-50f)) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var window by remember { mutableStateOf(Size.Zero) }
    // A copy keeps to its bounds: lights spilling past them would lay a second coat on the copies around it.
    Spacer(modifier.clipToBounds().onGloballyPositioned {
        origin = it.positionInRoot()
        window = it.findRootCoordinates().size.toSize()
    }.drawWithCache {
        // The lights are so soft that a picture of the window an eighth of its size, painted once and stretched, looks the
        // same: one pass a frame instead of four gradients over the whole screen.
        val picture = if (window.minDimension < 8f) null else {
            val small = Size((window.width / 8).roundToInt().toFloat(), (window.height / 8).roundToInt().toFloat())
            ImageBitmap(small.width.toInt(), small.height.toInt(), hasAlpha = false).also {
                CanvasDrawScope().draw(this, layoutDirection, Canvas(it), small) {
                    drawRect(colors.surface)
                    listOf(Offset(0.1f, 0.08f), Offset(0.95f, 0.5f), Offset(0.15f, 0.95f)).forEachIndexed { index, spot ->
                        val center = Offset(small.width * spot.x, small.height * spot.y)
                        val radius = small.minDimension * 0.9f
                        drawCircle(Brush.radialGradient(listOf(lights[index].copy(alpha = strength), Color.Transparent), center,
                            radius), radius, center)
                    }
                }
            }
        }
        onDrawBehind {
            if (picture == null) drawRect(colors.surface)
            // Each copy draws the lights at their place in the window, so a copy under a pane lines up with the one around it.
            else translate(-origin.x, -origin.y) {
                drawImage(picture, dstSize = IntSize(window.width.roundToInt(), window.height.roundToInt()))
            }
        }
    })
}

private fun Color.turned(degrees: Float): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.colorToHSV(toArgb(), hsv)
    hsv[0] = (hsv[0] + degrees + 360f) % 360f
    return Color(android.graphics.Color.HSVToColor(hsv))
}
