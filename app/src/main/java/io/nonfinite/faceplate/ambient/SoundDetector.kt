package io.nonfinite.faceplate.ambient

import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Decides from the room's loudness alone whether there was a sound worth waking for. It is fed one level per short
 * window (dB relative to full scale) and compares it with the background it learns: a fridge or a dishwasher becomes
 * the background after a while, a voice, a clap or a door stands out from it by [thresholdDb] or more.
 *
 * The background falls quickly to a quieter level and rises slowly to a louder one, so it sits in the pauses between
 * sounds rather than on the sounds themselves. Pure logic; [SoundWatcher] supplies the levels.
 */
class SoundDetector(
    /** How many dB above the background a window has to be. Can be changed at any time. */
    var thresholdDb: Int = DEFAULT_THRESHOLD_DB,
) {
    private var floorDb = Double.NaN
    private var lastMs = 0L
    private var settleUntilMs = 0L
    private var suppressUntilMs = 0L
    private var lastHeardMs = Long.MIN_VALUE / 2

    /** How far the last window was above the background, in dB (negative when quieter). */
    var overDb = 0.0
        private set

    /** Forgets the learned background (the microphone was restarted). */
    fun reset() {
        floorDb = Double.NaN
        overDb = 0.0
    }

    /** Ignores everything until [untilMs]: the tablet itself is making the noise. The background is kept as it is. */
    fun suppress(untilMs: Long) {
        suppressUntilMs = maxOf(suppressUntilMs, untilMs)
    }

    /** Takes the level of one window; true when it is a sound to report (at most once per [RETRIGGER_MS]). */
    fun process(levelDb: Double, nowMs: Long): Boolean {
        val level = if (levelDb.isNaN()) MIN_DB else levelDb.coerceIn(MIN_DB, 0.0)
        if (floorDb.isNaN()) {
            floorDb = level.coerceAtLeast(MIN_FLOOR_DB)
            lastMs = nowMs
            settleUntilMs = nowMs + SETTLE_MS
            overDb = 0.0
            return false
        }
        val dtMs = (nowMs - lastMs).coerceIn(0L, 1000L)
        lastMs = nowMs
        if (nowMs < suppressUntilMs) {
            overDb = 0.0
            return false
        }
        val settling = nowMs < settleUntilMs
        overDb = level - floorDb
        val rate = when {
            // A microphone that has just been opened clicks and ramps up: follow it, don't judge it.
            settling || level < floorDb -> FAST_RATE
            else -> 1.0 - exp(-dtMs / RISE_TIME_MS)
        }
        floorDb = (floorDb + (level - floorDb) * rate).coerceAtLeast(MIN_FLOOR_DB)
        if (settling || overDb < thresholdDb) return false
        if (nowMs - lastHeardMs < RETRIGGER_MS) return false
        lastHeardMs = nowMs
        return true
    }

    companion object {
        const val DEFAULT_THRESHOLD_DB = 12
        /** Digital silence; nothing is reported as quieter than this. */
        const val MIN_DB = -90.0
        /** The background is never taken to be quieter than this, or a muted microphone would make any hiss a sound. */
        const val MIN_FLOOR_DB = -70.0
        private const val SETTLE_MS = 1500L
        private const val RETRIGGER_MS = 1000L
        private const val FAST_RATE = 0.3
        /** Time constant with which a lasting noise becomes the background. */
        private const val RISE_TIME_MS = 20_000.0

        /** The loudness (RMS) of the first [count] 16-bit samples in dB relative to full scale: 0 = as loud as it gets. */
        fun levelDb(samples: ShortArray, count: Int): Double {
            val n = count.coerceAtMost(samples.size)
            if (n <= 0) return MIN_DB
            var sum = 0.0
            for (i in 0 until n) {
                val v = samples[i].toDouble()
                sum += v * v
            }
            val rms = sqrt(sum / n)
            if (rms < 1.0) return MIN_DB
            return (20.0 * log10(rms / 32768.0)).coerceIn(MIN_DB, 0.0)
        }
    }
}
