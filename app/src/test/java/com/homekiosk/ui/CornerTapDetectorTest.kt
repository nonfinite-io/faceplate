package com.homekiosk.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CornerTapDetectorTest {
    private val w = 1920
    private val h = 1200

    @Test
    fun `five quick taps in the corner open the settings`() {
        val d = CornerTapDetector()
        repeat(4) { assertFalse(d.tap(10f, 10f, w, h, it * 100L)) }
        assertTrue(d.tap(10f, 10f, w, h, 400))
    }

    @Test
    fun `slow taps do not count`() {
        val d = CornerTapDetector()
        repeat(4) { assertFalse(d.tap(10f, 10f, w, h, it * 1000L)) }
        assertFalse(d.tap(10f, 10f, w, h, 4000)) // the first tap has fallen out of the 2.5 s window
    }

    @Test
    fun `a tap outside the corner resets`() {
        val d = CornerTapDetector()
        repeat(4) { d.tap(10f, 10f, w, h, it * 100L) }
        assertFalse(d.tap(500f, 500f, w, h, 400))
        assertFalse(d.tap(10f, 10f, w, h, 500))
    }

    @Test
    fun `the corner is a share of the shorter side`() {
        val d = CornerTapDetector()
        repeat(4) { d.tap(170f, 170f, w, h, it * 100L) } // 15 % of 1200 = 180
        assertTrue(d.tap(170f, 170f, w, h, 400))
        assertFalse(d.tap(190f, 10f, w, h, 500))
    }
}
