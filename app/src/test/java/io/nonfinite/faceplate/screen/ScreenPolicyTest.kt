package io.nonfinite.faceplate.screen

import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenPolicyTest {
    private val ss = 60   // screensaver after 60 s
    private val off = 600 // screen off after 10 min

    @Test
    fun `awake until the screensaver timer, then off`() {
        val p = ScreenPolicy(0)
        assertEquals(ScreenPhase.AWAKE, p.phase(59_000, ss, off))
        assertEquals(ScreenPhase.SCREENSAVER, p.phase(60_000, ss, off))
        assertEquals(ScreenPhase.SCREENSAVER, p.phase(599_000, ss, off))
        assertEquals(ScreenPhase.OFF, p.phase(600_000, ss, off))
    }

    @Test
    fun `timers at 0 never fire`() {
        val p = ScreenPolicy(0)
        assertEquals(ScreenPhase.AWAKE, p.phase(100_000_000, 0, 0))
        assertEquals(ScreenPhase.OFF, p.phase(600_000, 0, off)) // off without a screensaver step
        assertEquals(ScreenPhase.SCREENSAVER, p.phase(600_000, ss, 0)) // screensaver forever
    }

    @Test
    fun `a wake resets the clock and a forced state`() {
        val p = ScreenPolicy(0)
        p.forceOff()
        assertEquals(ScreenPhase.OFF, p.phase(1_000, ss, off))
        p.wake(1_000)
        assertEquals(ScreenPhase.AWAKE, p.phase(2_000, ss, off))
        assertEquals(ScreenPhase.SCREENSAVER, p.phase(61_000, ss, off))
    }

    @Test
    fun `forced screensaver still goes off on the timer`() {
        val p = ScreenPolicy(0)
        p.forceScreensaver()
        assertEquals(ScreenPhase.SCREENSAVER, p.phase(1_000, ss, off))
        assertEquals(ScreenPhase.OFF, p.phase(600_000, ss, off))
    }

    @Test
    fun `stopScreensaver only ends a forced screensaver`() {
        val p = ScreenPolicy(0)
        p.forceScreensaver()
        p.stopScreensaver(5_000)
        assertEquals(ScreenPhase.AWAKE, p.phase(6_000, ss, off))
        // By timer: stopScreensaver is not a wake.
        assertEquals(ScreenPhase.SCREENSAVER, p.phase(66_000, ss, off))
        p.stopScreensaver(66_000)
        assertEquals(ScreenPhase.SCREENSAVER, p.phase(66_000, ss, off))
    }

    @Test
    fun `forced off wins over everything until a wake`() {
        val p = ScreenPolicy(0)
        p.forceOff()
        assertEquals(ScreenPhase.OFF, p.phase(0, 0, 0))
        p.forceScreensaver()
        assertEquals(ScreenPhase.SCREENSAVER, p.phase(0, 0, 0))
    }

    @Test
    fun `window brightness maps 0-100 percent onto 0-1`() {
        assertEquals(0f, ScreenPolicy.windowBrightness(0))
        assertEquals(1f, ScreenPolicy.windowBrightness(100))
        assertEquals(1f, ScreenPolicy.windowBrightness(999))
        assertEquals(0.5f, ScreenPolicy.windowBrightness(50), 0.01f)
    }
}
