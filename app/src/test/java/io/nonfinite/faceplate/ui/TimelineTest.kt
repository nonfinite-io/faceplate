package io.nonfinite.faceplate.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineTest {
    @Test
    fun `keeps samples oldest first`() {
        val t = Timeline(4)
        assertEquals(0, t.size)
        t.add(1f); t.add(2f)
        assertEquals(2, t.size)
        assertEquals(1f, t[0])
        assertEquals(2f, t[1])
    }

    @Test
    fun `drops the oldest when full`() {
        val t = Timeline(3)
        for (v in 1..5) t.add(v.toFloat())
        assertEquals(3, t.size)
        assertEquals(listOf(3f, 4f, 5f), (0 until t.size).map { t[it] })
    }

    @Test
    fun `a sample while the sensor is off is a gap`() {
        val t = Timeline(3)
        t.add(1f); t.add(null)
        assertTrue(t[1].isNaN())
    }

    @Test(expected = IllegalArgumentException::class)
    fun `reading past the end fails`() {
        val t = Timeline(3)
        t.add(1f)
        assertEquals(0f, t[1])
    }

    @Test
    fun `a sample is the peak since the last one`() {
        assertEquals(5f, Timeline.sample(now = 1f, peakSinceLast = 5f))
        assertEquals(3f, Timeline.sample(now = 3f, peakSinceLast = 2f))
        assertEquals(3f, Timeline.sample(now = 3f, peakSinceLast = Float.NaN))
        assertNull(Timeline.sample(now = null, peakSinceLast = 5f))
    }
}
