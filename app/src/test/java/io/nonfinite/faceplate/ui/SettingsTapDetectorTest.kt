package io.nonfinite.faceplate.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsTapDetectorTest {
    private val w = 1920
    private val h = 1200

    @Test
    fun `five quick taps in the corner open the settings`() {
        val d = SettingsTapDetector()
        repeat(4) { assertFalse(d.tap(10f, 10f, w, h, it * 100L)) }
        assertTrue(d.tap(10f, 10f, w, h, 400))
    }

    @Test
    fun `slow taps do not count`() {
        val d = SettingsTapDetector()
        repeat(4) { assertFalse(d.tap(10f, 10f, w, h, it * 1000L)) }
        assertFalse(d.tap(10f, 10f, w, h, 4000)) // the first tap has fallen out of the 2.5 s window
    }

    @Test
    fun `a tap outside the corner resets`() {
        val d = SettingsTapDetector()
        repeat(4) { d.tap(10f, 10f, w, h, it * 100L) }
        assertFalse(d.tap(500f, 500f, w, h, 400))
        assertFalse(d.tap(10f, 10f, w, h, 500))
    }

    @Test
    fun `the corner is a share of the shorter side`() {
        val d = SettingsTapDetector()
        repeat(4) { d.tap(170f, 170f, w, h, it * 100L) } // 15 % of 1200 = 180
        assertTrue(d.tap(170f, 170f, w, h, 400))
        assertFalse(d.tap(190f, 10f, w, h, 500))
    }

    @Test
    fun `the spot can be anywhere and is pushed back onto the screen at the edges`() {
        // The middle of the screen: 960, 600 with 90 px to each side.
        assertTrue(TapSpot.contains(960f, 600f, w, h, 0.5f, 0.5f))
        assertTrue(TapSpot.contains(1049f, 511f, w, h, 0.5f, 0.5f))
        assertFalse(TapSpot.contains(1051f, 600f, w, h, 0.5f, 0.5f))
        assertFalse(TapSpot.contains(10f, 10f, w, h, 0.5f, 0.5f))
        // The bottom-right corner: the square ends at the screen's edge.
        assertTrue(TapSpot.contains(1919f, 1199f, w, h, 1f, 1f))
        assertTrue(TapSpot.contains(1741f, 1021f, w, h, 1f, 1f))
        assertFalse(TapSpot.contains(1739f, 1199f, w, h, 1f, 1f))
        assertEquals(90f, TapSpot.center(0f, w, TapSpot.side(w, h)), 0.01f)
        // Before the first layout there is no size yet; nothing may throw.
        assertTrue(TapSpot.contains(0f, 0f, 0, 0, 0.3f, 0.7f))
    }

    @Test
    fun `the chosen number of taps on the chosen spot opens the settings`() {
        val d = SettingsTapDetector()
        assertFalse(d.tap(960f, 600f, w, h, 0, 0.5f, 0.5f, tapsNeeded = 2))
        assertTrue(d.tap(960f, 600f, w, h, 300, 0.5f, 0.5f, tapsNeeded = 2))
        // Two taps are a double tap: a second one much later is a new first one.
        assertFalse(d.tap(960f, 600f, w, h, 5000, 0.5f, 0.5f, tapsNeeded = 2))
        assertFalse(d.tap(960f, 600f, w, h, 5700, 0.5f, 0.5f, tapsNeeded = 2))
        assertTrue(d.tap(960f, 600f, w, h, 6000, 0.5f, 0.5f, tapsNeeded = 2))
        // Three taps needed: two are not enough, and the old corner no longer opens with five.
        val three = SettingsTapDetector()
        assertFalse(three.tap(960f, 600f, w, h, 0, 0.5f, 0.5f, tapsNeeded = 3))
        assertFalse(three.tap(960f, 600f, w, h, 200, 0.5f, 0.5f, tapsNeeded = 3))
        assertTrue(three.tap(960f, 600f, w, h, 400, 0.5f, 0.5f, tapsNeeded = 3))
        repeat(5) { assertFalse(three.tap(10f, 10f, w, h, 10_000 + it * 100L, 0.5f, 0.5f, tapsNeeded = 3)) }
    }

    @Test
    fun `ten quick taps in the top-left corner always open the settings`() {
        val d = SettingsTapDetector()
        repeat(9) { assertFalse(d.tap(10f, 10f, w, h, it * 200L, 0.9f, 0.9f, tapsNeeded = 2)) }
        assertTrue(d.tap(10f, 10f, w, h, 1800, 0.9f, 0.9f, tapsNeeded = 2))
        // Too slow, or interrupted by a tap elsewhere: nothing.
        repeat(10) { assertFalse(d.tap(10f, 10f, w, h, 10_000 + it * 700L, 0.9f, 0.9f, tapsNeeded = 2)) }
        repeat(9) { d.tap(10f, 10f, w, h, 30_000 + it * 100L, 0.9f, 0.9f, tapsNeeded = 2) }
        assertFalse(d.tap(900f, 900f, w, h, 30_950, 0.9f, 0.9f, tapsNeeded = 2))
        assertFalse(d.tap(10f, 10f, w, h, 31_000, 0.9f, 0.9f, tapsNeeded = 2))
    }
}
