package io.nonfinite.faceplate.ambient

import kotlin.math.log10
import kotlin.math.pow

/**
 * The readings of the last [windowMs], for sensors Home Assistant samples far less often than the tablet measures:
 * the loudest or the average of a few seconds says more than whichever instant happened to be published.
 * Not thread-safe; the owner synchronizes.
 */
class RollingWindow(private val windowMs: Long, private val maxSamples: Int = 256) {
    private val times = ArrayDeque<Long>()
    private val values = ArrayDeque<Double>()

    fun add(value: Double, nowMs: Long) {
        times.addLast(nowMs)
        values.addLast(value)
        trim(nowMs)
    }

    fun clear() {
        times.clear()
        values.clear()
    }

    /** The largest reading in the window, or null when it is empty. */
    fun max(nowMs: Long): Double? {
        trim(nowMs)
        return values.maxOrNull()
    }

    /** The average of decibel readings, taken over their power (how a sound level meter averages); null when empty. */
    fun meanDb(nowMs: Long): Double? {
        trim(nowMs)
        if (values.isEmpty()) return null
        return 10.0 * log10(values.sumOf { 10.0.pow(it / 10.0) } / values.size)
    }

    private fun trim(nowMs: Long) {
        while (times.isNotEmpty() && (times.size > maxSamples || nowMs - times.first() > windowMs)) {
            times.removeFirst()
            values.removeFirst()
        }
    }
}
