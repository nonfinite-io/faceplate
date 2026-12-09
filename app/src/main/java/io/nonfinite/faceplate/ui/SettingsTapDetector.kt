package io.nonfinite.faceplate.ui

import kotlin.math.abs

/**
 * Where on the screen the hidden taps that open the settings are counted: a square with sides of [SIZE_FRACTION] of
 * the shorter screen side, centred on a point the user picks. The point is kept as a share of the width and height
 * (0 to 1), so it survives a rotation; the square is pushed back onto the screen when the point is near an edge, so
 * the default (0, 0) is the square in the top-left corner.
 */
object TapSpot {
    const val SIZE_FRACTION = 0.15f

    /** The side of the square in pixels. */
    fun side(width: Int, height: Int): Float = minOf(width, height) * SIZE_FRACTION

    /** The centre along one axis in pixels: [fraction] of [length], kept half a [side] away from both edges. */
    fun center(fraction: Float, length: Int, side: Float): Float {
        val half = side / 2
        return if (length <= side) length / 2f else (fraction * length).coerceIn(half, length - half)
    }

    fun contains(x: Float, y: Float, width: Int, height: Int, spotX: Float, spotY: Float): Boolean {
        val side = side(width, height)
        return abs(x - center(spotX, width, side)) <= side / 2 && abs(y - center(spotY, height, side)) <= side / 2
    }
}

/**
 * The hidden way into the settings from a locked kiosk: a few quick taps on the [TapSpot]. Both the spot and the
 * number of taps are settings, so there is a way back in that no setting can take away: [rescueTaps] quick taps in the
 * top-left corner always open the settings. Pure logic; the activity feeds it ACTION_DOWN events.
 */
class SettingsTapDetector(
    /** Time allowed per gap between two taps: five taps get 2.5 s, two taps 0.6 s (a double tap). */
    private val msPerTap: Long = 625,
    private val rescueTaps: Int = RESCUE_TAPS,
    private val rescueWindowMs: Long = 5000,
) {
    private val taps = ArrayDeque<Long>()
    private val rescue = ArrayDeque<Long>()

    /** Returns true when this tap completes the gesture. */
    fun tap(x: Float, y: Float, width: Int, height: Int, nowMs: Long, spotX: Float = 0f, spotY: Float = 0f, tapsNeeded: Int = 5): Boolean {
        val needed = tapsNeeded.coerceAtLeast(2)
        val opened = count(taps, TapSpot.contains(x, y, width, height, spotX, spotY), nowMs, needed, msPerTap * (needed - 1))
        val rescued = count(rescue, TapSpot.contains(x, y, width, height, 0f, 0f), nowMs, rescueTaps, rescueWindowMs)
        if (opened || rescued) {
            taps.clear()
            rescue.clear()
            return true
        }
        return false
    }

    /** A tap elsewhere starts the count again; [needed] taps within [windowMs] complete it. */
    private fun count(times: ArrayDeque<Long>, inside: Boolean, nowMs: Long, needed: Int, windowMs: Long): Boolean {
        if (!inside) {
            times.clear()
            return false
        }
        times.addLast(nowMs)
        while (times.isNotEmpty() && nowMs - times.first() > windowMs) times.removeFirst()
        return times.size >= needed
    }

    companion object {
        const val RESCUE_TAPS = 10
    }
}
