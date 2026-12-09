package io.nonfinite.faceplate.ambient

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class SoundDetectorTest {
    private val quiet = -55.0

    /** A detector that has listened to a quiet room for [seconds], at ten windows a second. Returns the time after. */
    private fun settled(d: SoundDetector, level: Double = quiet, seconds: Int = 5): Long {
        var t = 0L
        repeat(seconds * 10) {
            assertFalse(d.process(level, t))
            t += 100
        }
        return t
    }

    @Test
    fun `a steady room is never a sound`() {
        val d = SoundDetector(12)
        var t = settled(d)
        repeat(600) { i ->
            assertFalse(d.process(quiet + if (i % 2 == 0) 1.5 else -1.5, t)) // the hiss wobbles a little
            t += 100
        }
    }

    @Test
    fun `a sound that stands out by the threshold is heard, a smaller one is not`() {
        val d = SoundDetector(12)
        val t = settled(d)
        assertFalse(d.process(quiet + 8, t))
        assertTrue(d.process(quiet + 20, t + 100))
        assertTrue(d.overDb > 12)
    }

    @Test
    fun `the threshold applies live`() {
        val d = SoundDetector(30)
        val t = settled(d)
        assertFalse(d.process(quiet + 20, t))
        d.thresholdDb = 6
        assertTrue(d.process(quiet + 20, t + 2000))
    }

    @Test
    fun `nothing is heard while the microphone settles`() {
        val d = SoundDetector(6)
        assertFalse(d.process(-20.0, 0)) // the click of a microphone being opened
        assertFalse(d.process(-60.0, 100))
        assertFalse(d.process(-30.0, 200))
    }

    @Test
    fun `a lasting noise becomes the background`() {
        val d = SoundDetector(12)
        var t = settled(d)
        // The dishwasher starts, 20 dB louder, and keeps running.
        var heard = 0
        repeat(1200) {
            if (d.process(quiet + 20, t)) heard++
            t += 100
        }
        assertTrue(heard in 1..30) // heard when it starts, for a few seconds at most
        repeat(100) {
            assertFalse(d.process(quiet + 20, t))
            t += 100
        }
        // And a voice over the dishwasher still stands out.
        assertTrue(d.process(quiet + 40, t))
    }

    @Test
    fun `speech is heard at most once a second`() {
        val d = SoundDetector(12)
        var t = settled(d)
        var heard = 0
        repeat(30) { // three seconds of talking
            if (d.process(quiet + 25, t)) heard++
            t += 100
        }
        assertEquals(3, heard)
    }

    @Test
    fun `the tablet's own sound is ignored and does not move the background`() {
        val d = SoundDetector(12)
        var t = settled(d)
        d.suppress(t + 3000)
        repeat(30) {
            assertFalse(d.process(-10.0, t)) // the tablet speaking
            t += 100
        }
        assertFalse(d.process(quiet, t))
        assertTrue(d.process(quiet + 20, t + 100)) // the background is still the quiet room
    }

    @Test
    fun `a muted microphone does not make every hiss a sound`() {
        val d = SoundDetector(12)
        val t = settled(d, level = SoundDetector.MIN_DB)
        assertFalse(d.process(-65.0, t)) // 25 dB over digital silence, but only 5 over the lowest background assumed
    }

    @Test
    fun `a restart learns the room anew`() {
        val d = SoundDetector(12)
        val t = settled(d)
        d.reset()
        assertFalse(d.process(-20.0, t)) // a loud room from the first window: that is the background now
        assertEquals(0.0, d.overDb, 0.0)
    }

    @Test
    fun `loudness is measured in dB below full scale`() {
        assertEquals(SoundDetector.MIN_DB, SoundDetector.levelDb(ShortArray(800), 800), 0.0)
        assertEquals(SoundDetector.MIN_DB, SoundDetector.levelDb(ShortArray(800), 0), 0.0)
        val full = ShortArray(800) { if (it % 2 == 0) Short.MAX_VALUE else Short.MIN_VALUE }
        assertEquals(0.0, SoundDetector.levelDb(full, 800), 0.01)
        val half = ShortArray(800) { (if (it % 2 == 0) 16384 else -16384).toShort() }
        assertEquals(-6.02, SoundDetector.levelDb(half, 800), 0.01)
        // A full-scale sine is 3 dB below a full-scale square.
        val sine = ShortArray(800) { (32767 * sin(2 * PI * it / 80)).toInt().toShort() }
        assertEquals(-3.01, SoundDetector.levelDb(sine, 800), 0.01)
        // Only the first `count` samples are measured.
        val mixed = ShortArray(800) { (if (it < 400) 0 else 16384).toShort() }
        assertEquals(SoundDetector.MIN_DB, SoundDetector.levelDb(mixed, 400), 0.0)
    }
}
