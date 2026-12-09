package io.nonfinite.faceplate.ambient

import io.nonfinite.faceplate.data.Sensitivity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PresenceDetectorTest {
    private fun grid(value: Float) = FloatArray(32 * 24) { value }

    @Test
    fun `a global brightness change is not presence`() {
        val d = PresenceDetector(PresenceThresholds.of(Sensitivity.HIGH))
        d.process(grid(100f), 0)
        assertFalse(d.process(grid(180f), 250)) // the lights came on: every cell moved the same way
    }

    @Test
    fun `a local change confirmed over frames is presence`() {
        val d = PresenceDetector(PresenceThresholds.of(Sensitivity.MEDIUM))
        d.process(grid(100f), 0)
        val person = grid(100f).also { for (i in 0 until 60) it[i] = 200f } // ~8 % of the cells
        assertFalse(d.process(person, 250)) // first frame: not yet confirmed
        val moved = grid(100f).also { for (i in 60 until 120) it[i] = 200f }
        assertTrue(d.process(moved, 500))
    }

    @Test
    fun `suppressed frames never trigger`() {
        val d = PresenceDetector(PresenceThresholds.of(Sensitivity.HIGH))
        d.process(grid(100f), 0)
        d.suppress(10_000)
        val person = grid(100f).also { for (i in 0 until 200) it[i] = 220f }
        assertFalse(d.process(person, 250))
        assertFalse(d.process(grid(100f).also { for (i in 200 until 400) it[i] = 220f }, 500))
    }

    @Test
    fun `brightness curve is monotonic and clamped`() {
        val dark = AmbientController.brightnessFor(0.0, 0.05f, 1f)
        val dim = AmbientController.brightnessFor(20.0, 0.05f, 1f)
        val bright = AmbientController.brightnessFor(5000.0, 0.05f, 1f)
        assertTrue(dark < dim && dim < bright)
        assertTrue(dark >= 0.05f && bright <= 1f)
    }
}
