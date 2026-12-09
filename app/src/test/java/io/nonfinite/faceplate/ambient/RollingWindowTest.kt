package io.nonfinite.faceplate.ambient

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RollingWindowTest {
    @Test
    fun `empty window has no reading`() {
        val w = RollingWindow(10_000)
        assertNull(w.max(0))
        assertNull(w.meanDb(0))
    }

    @Test
    fun `max is the largest reading still inside the window`() {
        val w = RollingWindow(10_000)
        w.add(0.5, 0)
        w.add(0.1, 5_000)
        assertEquals(0.5, w.max(9_000)!!, 0.0)
        assertEquals(0.1, w.max(12_000)!!, 0.0) // the 0.5 is older than ten seconds now
        assertNull(w.max(20_000))
    }

    @Test
    fun `decibels average over their power, so a loud moment counts`() {
        val w = RollingWindow(10_000)
        repeat(9) { w.add(-60.0, it * 100L) }
        w.add(-20.0, 900)
        // Nine quiet windows and one loud one: about -30 dB, far above the arithmetic mean of -56.
        assertEquals(-30.0, w.meanDb(1_000)!!, 0.1)
        val steady = RollingWindow(10_000)
        repeat(5) { steady.add(-42.0, it * 100L) }
        assertEquals(-42.0, steady.meanDb(500)!!, 1e-9)
    }

    @Test
    fun `clear and the sample limit`() {
        val w = RollingWindow(10_000, maxSamples = 3)
        for (i in 1..5) w.add(i.toDouble(), i.toLong())
        assertEquals(5.0, w.max(5)!!, 0.0)
        w.add(0.0, 6) // only the newest three are kept: 4, 5 and 0
        assertEquals(5.0, w.max(6)!!, 0.0)
        w.clear()
        assertNull(w.max(6))
    }
}
