package io.nonfinite.faceplate.ambient

import kotlin.math.abs
import kotlin.math.ln

/** Where the room brightness estimate comes from. */
enum class LightSource { SENSOR, CAMERA, NONE }

object CameraLux {
    /**
     * Rough room illuminance from the front camera's auto-exposure, for tablets without a light sensor.
     * Assumes an f/2 lens; meanY is the average luma (0-255) of the frame, 118 ≈ 18% grey.
     */
    fun estimate(meanY: Double, exposureNs: Long, iso: Int): Double? {
        if (exposureNs <= 0 || iso <= 0) return null
        val seconds = exposureNs / 1e9
        val aperture2 = 4.0
        return 2.5 * (aperture2 / seconds) * (100.0 / iso) * (meanY.coerceAtLeast(1.0) / 118.0)
    }
}

/**
 * Smooths lux readings and reports sudden lighting changes (lights switched on/off, curtains opened),
 * measured in photographic stops so it behaves the same in a dark and a bright room.
 */
class LightChangeDetector(
    /** Size of a jump that counts as a lighting change, in stops; can be changed at any time. */
    var thresholdStops: Double = 1.5,
    private val smoothingTauMs: Double = 8000.0,
) {
    private var smoothedLog: Double? = null
    private var lastMs = 0L
    private var suppressUntilMs = 0L

    var lux: Double? = null
        private set

    /** How far the last reading was from the settled level, in stops: what is compared with [thresholdStops]. */
    var changeStops = 0.0
        private set

    fun suppress(untilMs: Long) {
        suppressUntilMs = maxOf(suppressUntilMs, untilMs)
    }

    /** Returns true when the light level jumped by more than the threshold. */
    fun update(newLux: Double, nowMs: Long): Boolean {
        lux = newLux
        val log = ln(newLux + 1.0) / ln(2.0)
        val prev = smoothedLog
        if (prev == null) {
            smoothedLog = log
            lastMs = nowMs
            return false
        }
        val dt = (nowMs - lastMs).coerceAtLeast(0)
        lastMs = nowMs
        changeStops = abs(log - prev)
        val jumped = changeStops > thresholdStops
        val alpha = if (jumped) 1.0 else (dt / smoothingTauMs).coerceIn(0.0, 1.0)
        smoothedLog = prev + alpha * (log - prev)
        return jumped && nowMs >= suppressUntilMs
    }
}

/**
 * Removes flicker from light-sensor readings: the median of the readings of the last [windowMs]. LED lamps and
 * dimmers flicker faster than the eye sees, and a phone or tablet light sensor catches single dips and peaks; a
 * median over a couple of seconds drops those while a real change (a lamp switched off) carries through within
 * about half the window.
 */
class LuxFlickerFilter(private val windowMs: Long = 2_500, private val maxSamples: Int = 64) {
    private val times = ArrayDeque<Long>()
    private val values = ArrayDeque<Double>()

    fun add(lux: Double, nowMs: Long): Double {
        times.addLast(nowMs)
        values.addLast(lux)
        while (times.size > maxSamples || (times.size > 1 && nowMs - times.first() > windowMs)) {
            times.removeFirst()
            values.removeFirst()
        }
        val sorted = values.sorted()
        val n = sorted.size
        return if (n % 2 == 1) sorted[n / 2] else (sorted[n / 2 - 1] + sorted[n / 2]) / 2.0
    }
}

/**
 * The light level the screen brightness follows: it only moves when the (flicker-filtered) level differs from it by
 * more than [deadbandStops], and then glides there with a time constant of [tauMs] instead of jumping, so small
 * wobbles never change the brightness and a real change fades in over a few seconds.
 */
class SteadyLux(private val deadbandStops: Double = 0.4, private val tauMs: Double = 3_000.0) {
    private var outLog: Double? = null
    private var targetLog: Double? = null
    private var lastMs = 0L

    val lux: Double? get() = outLog?.let { Math.pow(2.0, it) - 1.0 }

    fun update(newLux: Double, nowMs: Long): Double {
        val log = ln(newLux.coerceAtLeast(0.0) + 1.0) / ln(2.0)
        val out = outLog
        if (out == null) {
            outLog = log
            targetLog = log
            lastMs = nowMs
            return newLux
        }
        val target = targetLog ?: out
        // A new target only when the level moved clearly away from the one being followed.
        if (abs(log - target) > deadbandStops) targetLog = log
        advance(nowMs)
        return lux ?: newLux
    }

    /** Moves toward the target as time passes, also without new readings (sensors report only changes). */
    fun advance(nowMs: Long) {
        val out = outLog ?: return
        val t = targetLog ?: return
        val dt = (nowMs - lastMs).coerceAtLeast(0)
        lastMs = nowMs
        val alpha = (dt / tauMs).coerceIn(0.0, 1.0)
        outLog = out + alpha * (t - out)
    }
}
