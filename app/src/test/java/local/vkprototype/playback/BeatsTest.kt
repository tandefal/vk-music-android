package local.vkprototype.playback

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class BeatsTest {
    private fun bassOf(hz: Double): Float {
        val meter = BassMeter(44_100, 2)
        // One second of a stereo tone at half volume.
        val samples = ShortArray(44_100 * 2) { (sin(2 * PI * hz * (it / 2) / 44_100) * 16_384).toInt().toShort() }
        meter.add(samples, samples.size)
        return meter.levels().also { assertEquals(BEAT_RATE, it.size) }.last()
    }

    @Test fun hearsTheBassButNotTheVoice() {
        val bass = bassOf(60.0)
        assertTrue(bass > 0.2f)
        assertTrue(bassOf(1_000.0) < bass / 20)
    }

    @Test fun pulsesOnHitsAndRestsBetweenThem() {
        // A kick every half second over a steady bass line.
        val pulses = beats(FloatArray(BEAT_RATE * 4) { if (it % 25 == 0) 0.6f else 0.2f })
        assertEquals(1f, pulses[50], 0.001f)
        assertEquals(0.3f, pulses[60], 0.001f)
        assertTrue(beats(FloatArray(BEAT_RATE)).all { it == 0f })
    }
}
