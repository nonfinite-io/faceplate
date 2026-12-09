package io.nonfinite.faceplate.screen

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import io.nonfinite.faceplate.ambient.AmbientController
import io.nonfinite.faceplate.data.KioskSettings
import io.nonfinite.faceplate.data.ScreenOffMode
import io.nonfinite.faceplate.kiosk.Kiosk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the window should do right now. */
data class ScreenState(
    val phase: ScreenPhase = ScreenPhase.AWAKE,
    /** Window brightness 0..1. */
    val brightness: Float = 1f,
    /** The display is on and showing something (false = off, or the dark "off" screen). */
    val screenOn: Boolean = true,
    /** Why the screen is awake (touch, movement, Home Assistant, ...). */
    val wakeReason: String = "start",
)

/**
 * Runs the screen: idle timers into the screensaver and off, wakes on touch / movement / the remote API, and the
 * brightness for each phase. [ScreenPolicy] holds the decision logic; this applies it to the tablet.
 */
class ScreenController(
    context: Context,
    scope: CoroutineScope,
    private val settings: StateFlow<KioskSettings>,
    private val kiosk: Kiosk,
    private val ambient: AmbientController,
) {
    private val power = context.getSystemService(PowerManager::class.java)
    private val policy = ScreenPolicy(now())
    private val _state = MutableStateFlow(ScreenState())
    val state: StateFlow<ScreenState> = _state.asStateFlow()
    private var displayOffByUs = false
    /** The kiosk activity is on screen. The idle timer runs from process start (the service starts at boot), but the
     *  display is only ever switched off under the kiosk itself, never under the launcher or Android's settings. */
    @Volatile var kioskVisible = false

    init {
        scope.launch {
            while (true) {
                tick()
                delay(TICK_MS)
            }
        }
    }

    private fun now() = SystemClock.elapsedRealtime()

    /** Something happened that should bring the screen up (a touch, movement, Home Assistant's screen switch). */
    @Synchronized
    fun wake(reason: String) {
        policy.wake(now())
        _state.value = _state.value.copy(wakeReason = reason)
        if (power?.isInteractive == false || displayOffByUs) turnDisplayOn()
        tick()
    }

    @Synchronized
    fun screenOff() {
        policy.forceOff()
        tick()
    }

    @Synchronized
    fun startScreensaver() {
        policy.forceScreensaver()
        tick()
    }

    @Synchronized
    fun stopScreensaver() {
        policy.stopScreensaver(now())
        tick()
    }

    /** The activity came back to the front (power button, Home Assistant's screen switch): the display is on now. */
    @Synchronized
    fun onResumed() {
        if (_state.value.phase == ScreenPhase.OFF) wake("resumed")
    }

    @Synchronized
    private fun tick() {
        val s = settings.value
        val t = now()
        val phase = policy.phase(t, s.screensaverAfterSec, s.screenOffAfterSec)
        val previous = _state.value.phase
        val brightness = when (phase) {
            ScreenPhase.AWAKE -> awakeBrightness(s, t)
            ScreenPhase.SCREENSAVER -> ScreenPolicy.windowBrightness(s.screensaverBrightness)
            ScreenPhase.OFF -> 0f
        }
        if (phase != previous) {
            ambient.suppressSelfChange(t)
            if (phase == ScreenPhase.OFF) turnDisplayOff(s.screenOffMode)
            Log.i(TAG, "screen $previous -> $phase (${_state.value.wakeReason})")
        }
        val interactive = power?.isInteractive != false
        _state.value = _state.value.copy(phase = phase, brightness = brightness, screenOn = interactive && phase != ScreenPhase.OFF)
    }

    private fun awakeBrightness(s: KioskSettings, nowMs: Long): Float {
        val max = ScreenPolicy.windowBrightness(s.screenBrightness)
        val lux = if (s.autoBrightness) ambient.lux(nowMs) else null
        return if (lux != null) AmbientController.brightnessFor(lux, MIN_AUTO_BRIGHTNESS.coerceAtMost(max), max) else max
    }

    private fun turnDisplayOff(mode: ScreenOffMode) {
        if (mode == ScreenOffMode.DISPLAY_OFF && kioskVisible && kiosk.lockNow()) displayOffByUs = true
        // DARK (or no device admin): the window goes black at brightness 0; the activity stays up and so does the camera.
    }

    private fun turnDisplayOn() {
        displayOffByUs = false
        val pm = power ?: return
        // There is no non-deprecated way for an app to turn the display on from the background (the remote API runs in a
        // service); FLAG_TURN_SCREEN_ON only applies to an activity that is being started.
        @Suppress("DEPRECATION")
        val lock = pm.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
            "faceplate:wake",
        )
        runCatching { lock.acquire(WAKE_HOLD_MS) }.onFailure { Log.w(TAG, "wake lock refused: ${it.message}") }
    }

    companion object {
        private const val TAG = "Screen"
        private const val TICK_MS = 1000L
        private const val WAKE_HOLD_MS = 3000L
        private const val MIN_AUTO_BRIGHTNESS = 0.05f
    }
}
