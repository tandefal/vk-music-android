package local.vkprototype.data

import kotlin.math.log10

internal const val MAX_EQUALIZER_GAIN = 12f
internal val EQUALIZER_BANDS = listOf(60, 230, 910, 3_600, 14_000)

internal val EQUALIZER_PRESETS = linkedMapOf(
    "Обычный" to listOf(0f, 0f, 0f, 0f, 0f),
    "Бас" to listOf(6f, 4f, 0f, 0f, 0f),
    "Вокал" to listOf(-2f, 0f, 3f, 3f, 1f),
    "Рок" to listOf(4f, 2f, -2f, 2f, 4f),
    "Поп" to listOf(-1f, 2f, 3f, 1f, -1f),
    "Электроника" to listOf(4f, 1f, 0f, 2f, 4f),
)

/** Gains in dB for [EQUALIZER_BANDS], applied by the native player through Android audiofx. */
internal data class EqualizerSettings(
    val enabled: Boolean = false,
    val gains: List<Float> = List(EQUALIZER_BANDS.size) { 0f },
) {
    val preset: String? get() = EQUALIZER_PRESETS.entries.firstOrNull { it.value == gains }?.key

    fun withGain(band: Int, gain: Float) =
        copy(gains = gains.toMutableList().also { it[band] = gain.coerceIn(-MAX_EQUALIZER_GAIN, MAX_EQUALIZER_GAIN) })

    /** Device equalizers have their own band centres, so gains are interpolated on a log-frequency scale. */
    fun gainAt(hz: Float): Float {
        val x = log10(hz.coerceAtLeast(1f))
        val points = EQUALIZER_BANDS.map { log10(it.toFloat()) }
        if (x <= points.first()) return gains.first()
        if (x >= points.last()) return gains.last()
        val band = points.indexOfLast { it <= x }
        val t = (x - points[band]) / (points[band + 1] - points[band])
        return gains[band] + (gains[band + 1] - gains[band]) * t
    }

    fun encode(): String = (listOf(if (enabled) "1" else "0") + gains.map(Float::toString)).joinToString(";")

    companion object {
        fun decode(text: String?): EqualizerSettings {
            val parts = text?.split(';').orEmpty()
            val gains = parts.drop(1).mapNotNull { part ->
                part.toFloatOrNull()?.takeIf(Float::isFinite)?.coerceIn(-MAX_EQUALIZER_GAIN, MAX_EQUALIZER_GAIN)
            }
            return if (parts.firstOrNull() in setOf("0", "1") && gains.size == EQUALIZER_BANDS.size) {
                EqualizerSettings(parts[0] == "1", gains)
            } else EqualizerSettings()
        }
    }
}
