package local.vkprototype.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import local.vkprototype.data.EQUALIZER_BANDS
import local.vkprototype.data.EQUALIZER_PRESETS
import local.vkprototype.data.EqualizerSettings
import local.vkprototype.data.MAX_EQUALIZER_GAIN
import kotlin.math.abs
import kotlin.math.roundToInt

/** [onChange] gets `persist = false` while a slider moves and `true` once a value is final. */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun EqualizerSheet(settings: EqualizerSettings, onChange: (EqualizerSettings, persist: Boolean) -> Unit, onDismiss: () -> Unit) {
    val latest by rememberUpdatedState(settings)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Row(
                Modifier.fillMaxWidth().toggleable(settings.enabled, role = Role.Switch) {
                    onChange(latest.copy(enabled = it), true)
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Эквалайзер", style = MaterialTheme.typography.titleLarge)
                    Text(if (settings.enabled) settings.preset ?: "Своя настройка" else "Выключен",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(settings.enabled, null)
            }
            EqualizerCurve(settings, Modifier.fillMaxWidth().padding(vertical = 20.dp).height(110.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EQUALIZER_PRESETS.forEach { (name, gains) ->
                    FilterChip(
                        selected = settings.enabled && settings.preset == name,
                        onClick = { onChange(EqualizerSettings(true, gains), true) },
                        label = { Text(name) },
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            EQUALIZER_BANDS.forEachIndexed { band, hz ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(frequencyLabel(hz), Modifier.width(64.dp), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Slider(
                        value = settings.gains[band],
                        onValueChange = { gain -> onChange(latest.withGain(band, (gain * 2).roundToInt() / 2f).copy(enabled = true), false) },
                        modifier = Modifier.weight(1f).semantics { contentDescription = "Полоса ${frequencyLabel(hz)}" },
                        valueRange = -MAX_EQUALIZER_GAIN..MAX_EQUALIZER_GAIN,
                        onValueChangeFinished = { onChange(latest, true) },
                    )
                    Text(gainLabel(settings.gains[band]), Modifier.width(64.dp), style = MaterialTheme.typography.labelMedium,
                        textAlign = TextAlign.End)
                }
            }
        }
    }
}

@Composable
private fun EqualizerCurve(settings: EqualizerSettings, modifier: Modifier) {
    val gains = settings.gains.mapIndexed { band, gain ->
        animateFloatAsState(if (settings.enabled) gain else 0f, spring(stiffness = Spring.StiffnessMediumLow), label = "band$band")
    }
    val color by animateColorAsState(
        if (settings.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, label = "curve")
    val grid = MaterialTheme.colorScheme.outlineVariant
    Canvas(modifier) {
        val middle = size.height / 2
        val reach = middle - 6.dp.toPx()
        val step = size.width / (gains.size - 1)
        val points = gains.mapIndexed { band, gain -> Offset(band * step, middle - gain.value / MAX_EQUALIZER_GAIN * reach) }
        val curve = Path().apply {
            moveTo(points[0].x, points[0].y)
            for (i in 1 until points.size) {
                val from = points[i - 1]
                val to = points[i]
                val x = (from.x + to.x) / 2
                cubicTo(x, from.y, x, to.y, to.x, to.y)
            }
        }
        val fill = Path().apply {
            addPath(curve)
            lineTo(size.width, size.height)
            lineTo(0f, size.height)
            close()
        }
        drawLine(grid, Offset(0f, middle), Offset(size.width, middle), strokeWidth = 1.dp.toPx())
        drawPath(fill, Brush.verticalGradient(listOf(color.copy(alpha = 0.28f), Color.Transparent)))
        drawPath(curve, color, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
        points.forEach { drawCircle(color, 4.dp.toPx(), it) }
    }
}

private fun frequencyLabel(hz: Int) = if (hz < 1_000) "$hz Гц" else "${number(hz / 1_000f)} кГц"

private fun gainLabel(gain: Float) = when {
    gain > 0f -> "+"
    gain < 0f -> "−"
    else -> ""
} + number(abs(gain)) + " дБ"

private fun number(value: Float) = if (value % 1f == 0f) value.toInt().toString() else value.toString().replace('.', ',')
