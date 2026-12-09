package io.nonfinite.faceplate.ambient

import io.nonfinite.faceplate.data.Sensitivity
import kotlin.math.abs

/**
 * How much has to change before [PresenceDetector] reports someone: a cell counts as changed when its brightness
 * moved by more than [cellThreshold] (0-255 luma), and presence needs at least [triggerFraction] of the cells changed
 * in [confirmFrames] frames in a row.
 */
data class PresenceThresholds(val cellThreshold: Float, val triggerFraction: Float, val confirmFrames: Int) {
    companion object {
        fun of(sensitivity: Sensitivity): PresenceThresholds = when (sensitivity) {
            // Needs a large, sustained change: a person close to the tablet, not a pet or a shadow across the room.
            Sensitivity.LOW -> PresenceThresholds(cellThreshold = 20f, triggerFraction = 0.08f, confirmFrames = 3)
            Sensitivity.MEDIUM -> PresenceThresholds(cellThreshold = 14f, triggerFraction = 0.04f, confirmFrames = 2)
            // Small movements further away; may also react to a pet or a passing shadow.
            Sensitivity.HIGH -> PresenceThresholds(cellThreshold = 10f, triggerFraction = 0.02f, confirmFrames = 1)
        }
    }
}

/**
 * Detects someone moving in front of the tablet from a coarse luminance grid of the front camera.
 * Global brightness shifts (auto exposure, lights switched, the tablet's own screen waking) are compensated
 * by subtracting the median change, and detection can be suppressed briefly after the screen changes.
 */
class PresenceDetector(
    /** Can be changed at any time (the next frame uses it); the learned background is kept. */
    var thresholds: PresenceThresholds = PresenceThresholds.of(Sensitivity.MEDIUM),
) {
    private var background: FloatArray? = null
    private var suppressUntilMs = 0L
    private var hits = 0

    /** Fraction of cells that changed in the last frame. */
    var level = 0f
        private set

    fun suppress(untilMs: Long) {
        suppressUntilMs = maxOf(suppressUntilMs, untilMs)
    }

    /** Returns true when presence is detected in this frame. */
    fun process(grid: FloatArray, nowMs: Long): Boolean {
        val bg = background
        if (bg == null || bg.size != grid.size) {
            background = grid.copyOf()
            return false
        }
        val diffs = FloatArray(grid.size) { grid[it] - bg[it] }
        val median = diffs.sortedArray()[diffs.size / 2]
        val t = thresholds
        var changed = 0
        for (d in diffs) if (abs(d - median) > t.cellThreshold) changed++
        level = changed.toFloat() / grid.size
        for (i in bg.indices) bg[i] = 0.6f * bg[i] + 0.4f * grid[i]

        if (nowMs < suppressUntilMs) {
            hits = 0
            return false
        }
        hits = if (level >= t.triggerFraction) hits + 1 else 0
        return hits >= t.confirmFrames
    }
}
