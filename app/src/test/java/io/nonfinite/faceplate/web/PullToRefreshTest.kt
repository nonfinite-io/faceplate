package io.nonfinite.faceplate.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PullToRefreshTest {
    private fun pull() = PullToRefresh(armWindowPx = 100f, triggerPx = 200f)

    @Test
    fun `pulling down from the top of the page reloads on release`() {
        val p = pull()
        p.down(500f, 300f)
        p.move(500f, 320f)
        p.overscrolled()
        p.move(500f, 400f)
        assertEquals(0.5f, p.progress, 0.001f)
        p.move(500f, 520f)
        assertEquals(1f, p.progress, 0.001f)
        assertTrue(p.up())
        assertEquals(0f, p.progress, 0.001f)
    }

    @Test
    fun `a short pull does nothing`() {
        val p = pull()
        p.down(500f, 300f)
        p.move(500f, 320f)
        p.overscrolled()
        p.move(500f, 450f)
        assertFalse(p.up())
    }

    @Test
    fun `sliding back up calls it off`() {
        val p = pull()
        p.down(500f, 300f)
        p.move(500f, 320f)
        p.overscrolled()
        p.move(500f, 600f)
        p.move(500f, 350f)
        assertFalse(p.up())
    }

    @Test
    fun `a drag the page scrolls with never reloads`() {
        val p = pull()
        p.down(500f, 300f)
        p.move(500f, 900f) // the page scrolled all the way; no overscroll reported
        assertEquals(0f, p.progress, 0.001f)
        assertFalse(p.up())
    }

    @Test
    fun `scrolling a list back to its top and on does not reload`() {
        val p = pull()
        p.down(500f, 300f)
        p.move(500f, 450f) // the list scrolled 150 px before reaching its top
        p.overscrolled()
        p.move(500f, 900f)
        assertEquals(0f, p.progress, 0.001f)
        assertFalse(p.up())
    }

    @Test
    fun `pulling up at the bottom of the page does not reload`() {
        val p = pull()
        p.down(500f, 600f)
        p.move(500f, 560f)
        p.overscrolled()
        p.move(500f, 900f) // and back down past the start
        assertFalse(p.up())
    }

    @Test
    fun `a sideways swipe does not reload`() {
        val p = pull()
        p.down(500f, 300f)
        p.move(600f, 320f)
        p.overscrolled()
        p.move(600f, 600f)
        assertFalse(p.up())
    }

    @Test
    fun `a second finger ends the pull`() {
        val p = pull()
        p.down(500f, 300f)
        p.move(500f, 320f)
        p.overscrolled()
        p.cancel()
        p.move(500f, 600f)
        assertEquals(0f, p.progress, 0.001f)
        assertFalse(p.up())
    }

    @Test
    fun `overscroll with no finger down is ignored`() {
        val p = pull()
        p.overscrolled() // a fling running into the top
        p.down(500f, 300f)
        p.move(500f, 320f)
        p.overscrolled()
        p.move(500f, 520f)
        assertTrue(p.up())
    }
}
