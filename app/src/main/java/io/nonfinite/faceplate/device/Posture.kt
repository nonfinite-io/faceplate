package io.nonfinite.faceplate.device

import kotlin.math.acos
import kotlin.math.sqrt

/** What the accelerometer says about how the tablet sits, and whether someone moved it. Pure logic. */
object Posture {
    /**
     * The angle between the screen and a table top, from the gravity the accelerometer feels: 0 = lying flat with the
     * screen up, 90 = upright (on a wall or a stand), 180 = face down. Null in free fall (no gravity to go by).
     */
    fun tiltDegrees(x: Double, y: Double, z: Double): Double? {
        val g = sqrt(x * x + y * y + z * z)
        if (g < 1.0) return null
        return Math.toDegrees(acos((z / g).coerceIn(-1.0, 1.0)))
    }
}

/**
 * Notices the tablet being picked up, knocked or taken off its mount: the acceleration suddenly differs from the
 * gravity it has been feeling. A slow change (the stand sagging) is followed, not reported.
 */
class BumpDetector(private val thresholdMs2: Double = 1.5, private val retriggerMs: Long = 2_000) {
    private var gx = 0.0
    private var gy = 0.0
    private var gz = 0.0
    private var primed = false
    private var lastBumpMs = Long.MIN_VALUE / 2

    /** The smoothed gravity vector: steadier than single readings, for the tilt. */
    val gravity: Triple<Double, Double, Double>? get() = if (primed) Triple(gx, gy, gz) else null

    /** Takes one accelerometer reading (m/s²); true when it is a bump to report. */
    fun process(x: Double, y: Double, z: Double, nowMs: Long): Boolean {
        if (!primed) {
            gx = x; gy = y; gz = z
            primed = true
            return false
        }
        val dx = x - gx
        val dy = y - gy
        val dz = z - gz
        gx += SMOOTHING * dx
        gy += SMOOTHING * dy
        gz += SMOOTHING * dz
        if (sqrt(dx * dx + dy * dy + dz * dz) < thresholdMs2) return false
        if (nowMs - lastBumpMs < retriggerMs) return false
        lastBumpMs = nowMs
        return true
    }

    private companion object {
        const val SMOOTHING = 0.2
    }
}
