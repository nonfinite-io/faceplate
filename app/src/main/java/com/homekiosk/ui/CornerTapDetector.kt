package com.homekiosk.ui

/**
 * The hidden way into the settings from a locked kiosk: [tapsNeeded] quick taps in the top-left corner (a square of
 * [cornerFraction] of the shorter screen side). Pure logic; the activity feeds it ACTION_DOWN events.
 */
class CornerTapDetector(
    private val tapsNeeded: Int = 5,
    private val windowMs: Long = 2500,
    private val cornerFraction: Float = 0.15f,
) {
    private val taps = ArrayDeque<Long>()

    /** Returns true when this tap completes the gesture. */
    fun tap(x: Float, y: Float, width: Int, height: Int, nowMs: Long): Boolean {
        val corner = minOf(width, height) * cornerFraction
        if (x > corner || y > corner) {
            taps.clear()
            return false
        }
        taps.addLast(nowMs)
        while (taps.isNotEmpty() && nowMs - taps.first() > windowMs) taps.removeFirst()
        if (taps.size >= tapsNeeded) {
            taps.clear()
            return true
        }
        return false
    }
}
