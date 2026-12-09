package io.nonfinite.faceplate.screen

/** What the screen is doing. */
enum class ScreenPhase { AWAKE, SCREENSAVER, OFF }

/**
 * Decides between awake, screensaver and off from the idle time and the remote commands.
 * Pure logic so it can be unit-tested; [ScreenController] feeds it and applies the result.
 *
 * A wake (touch, movement, `screenOn`) resets the idle clock and cancels a forced state. `startScreensaver` forces
 * the screensaver but the screen-off timer still applies on top of it; `screenOff` forces off until the next wake.
 */
class ScreenPolicy(nowMs: Long) {
    private var lastWakeMs = nowMs
    private var forced: ScreenPhase? = null

    fun wake(nowMs: Long) {
        lastWakeMs = nowMs
        forced = null
    }

    fun forceScreensaver() {
        forced = ScreenPhase.SCREENSAVER
    }

    fun forceOff() {
        forced = ScreenPhase.OFF
    }

    /** Ends a forced screensaver without counting as activity (`stopScreensaver`). */
    fun stopScreensaver(nowMs: Long) {
        if (forced == ScreenPhase.SCREENSAVER) wake(nowMs)
    }

    fun idleMs(nowMs: Long): Long = nowMs - lastWakeMs

    fun phase(nowMs: Long, screensaverAfterSec: Int, screenOffAfterSec: Int): ScreenPhase {
        if (forced == ScreenPhase.OFF) return ScreenPhase.OFF
        val idle = idleMs(nowMs)
        val byTimer = when {
            screenOffAfterSec > 0 && idle >= screenOffAfterSec * 1000L -> ScreenPhase.OFF
            screensaverAfterSec > 0 && idle >= screensaverAfterSec * 1000L -> ScreenPhase.SCREENSAVER
            else -> ScreenPhase.AWAKE
        }
        return if (forced == ScreenPhase.SCREENSAVER && byTimer == ScreenPhase.AWAKE) ScreenPhase.SCREENSAVER else byTimer
    }

    companion object {
        /** Window brightness (0..1) for a 0-100 % setting; 0 is the darkest the backlight goes, never "off". */
        fun windowBrightness(percent: Int): Float = percent.coerceIn(0, 100) / 100f
    }
}
