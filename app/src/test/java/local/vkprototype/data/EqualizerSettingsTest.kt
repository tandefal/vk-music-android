package local.vkprototype.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EqualizerSettingsTest {
    @Test fun encodesAndDecodes() {
        val settings = EqualizerSettings(true, listOf(6f, 4f, 0f, -2.5f, 12f))
        assertEquals(settings, EqualizerSettings.decode(settings.encode()))
    }

    @Test fun fallsBackToFlatOnBrokenText() {
        listOf(null, "", "1;2;3", "x;0;0;0;0;0", "1;0;0;0;0;NaN", "1;0;0;0;0;0;0").forEach {
            assertEquals(it.toString(), EqualizerSettings(), EqualizerSettings.decode(it))
        }
    }

    @Test fun clampsStoredAndEditedGains() {
        assertEquals(listOf(12f, -12f, 0f, 0f, 0f), EqualizerSettings.decode("1;40;-40;0;0;0").gains)
        assertEquals(-12f, EqualizerSettings().withGain(2, -30f).gains[2])
    }

    @Test fun interpolatesOnLogFrequencyScale() {
        val settings = EqualizerSettings(true, listOf(6f, 0f, -6f, 0f, 3f))
        assertEquals(6f, settings.gainAt(60f), 0.001f)
        assertEquals(-6f, settings.gainAt(910f), 0.001f)
        assertEquals(6f, settings.gainAt(20f), 0.001f)
        assertEquals(3f, settings.gainAt(20_000f), 0.001f)
        // Halfway between 230 Hz and 910 Hz on a log scale.
        assertEquals(-3f, settings.gainAt(kotlin.math.sqrt(230f * 910f)), 0.001f)
    }

    @Test fun recognisesPresets() {
        assertEquals("Бас", EqualizerSettings(true, EQUALIZER_PRESETS.getValue("Бас")).preset)
        assertNull(EqualizerSettings(true, listOf(1f, 0f, 0f, 0f, 0f)).preset)
    }
}
