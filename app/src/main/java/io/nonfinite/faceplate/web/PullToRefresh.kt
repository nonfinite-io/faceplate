package io.nonfinite.faceplate.web

import kotlin.math.abs

/**
 * Pull down on the page to reload it. Pure logic; the web view feeds it one finger's touches plus the moments the page
 * reports that a vertical drag found nothing left to scroll ([overscrolled], the signal a browser's own pull-to-refresh
 * uses: it only comes once the content under the finger, inner lists included, is at its edge and the page left the
 * drag alone).
 *
 * A pull counts when that happens within [armWindowPx] of where the finger went down, with the finger moving mostly
 * downwards: the content was already at its top when the drag began. A drag that first scrolls a list back to its top,
 * a pull up at the bottom of the page and a sideways swipe never count. Letting go [triggerPx] below the starting
 * point reloads; sliding back up first calls it off.
 */
class PullToRefresh(private val armWindowPx: Float, private val triggerPx: Float) {
    private enum class Phase { IDLE, TRACKING, PULLING, DEAD }

    private var phase = Phase.IDLE
    private var downX = 0f
    private var downY = 0f
    private var x = 0f
    private var y = 0f

    /** How far the pull has come, 0 (none) to 1 (letting go now reloads). */
    val progress: Float
        get() = if (phase == Phase.PULLING) ((y - downY) / triggerPx).coerceIn(0f, 1f) else 0f

    fun down(x: Float, y: Float) {
        phase = Phase.TRACKING
        downX = x
        downY = y
        this.x = x
        this.y = y
    }

    fun move(x: Float, y: Float) {
        this.x = x
        this.y = y
    }

    /** The page had nothing (more) to scroll vertically for the drag in progress. */
    fun overscrolled() {
        if (phase != Phase.TRACKING) return
        val dy = y - downY
        phase = if (dy > 0 && dy <= armWindowPx && abs(x - downX) < dy) Phase.PULLING else Phase.DEAD
    }

    /** The finger lifted; true when the page should reload. */
    fun up(): Boolean {
        val reload = progress >= 1f
        phase = Phase.IDLE
        return reload
    }

    /** A second finger, or the system took the gesture away. */
    fun cancel() {
        phase = if (phase == Phase.IDLE) Phase.IDLE else Phase.DEAD
    }
}
