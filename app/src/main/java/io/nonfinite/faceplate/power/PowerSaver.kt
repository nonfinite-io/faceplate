package io.nonfinite.faceplate.power

import io.nonfinite.faceplate.data.KioskSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Calendar

/**
 * Keeps [state] and [effective] current: follows the settings at once and looks at the battery and the clock a few
 * times a minute. Everything that costs power reads [effective]; see [PowerSaving].
 */
class PowerSaver(
    scope: CoroutineScope,
    private val settings: StateFlow<KioskSettings>,
    /** The battery level in percent (null when unknown) and whether the tablet is on its charger. */
    private val battery: () -> Pair<Int?, Boolean>,
    private val minuteOfDay: () -> Int = ::localMinuteOfDay,
) {
    private val _state = MutableStateFlow(compute(settings.value))
    val state: StateFlow<PowerState> = _state.asStateFlow()
    private val _effective = MutableStateFlow(_state.value.effective)
    /** The settings the app runs on: the stored ones, with the chosen parts turned down while power saving is active. */
    val effective: StateFlow<KioskSettings> = _effective.asStateFlow()

    init {
        scope.launch { settings.collect { refresh(it) } }
        scope.launch {
            while (true) {
                delay(CHECK_MS)
                refresh(settings.value)
            }
        }
    }

    private fun refresh(s: KioskSettings) {
        val next = compute(s)
        _state.value = next
        _effective.value = next.effective
    }

    private fun compute(s: KioskSettings): PowerState {
        val (level, plugged) = runCatching { battery() }.getOrDefault(null to true)
        val reason = PowerSaving.reason(s, level, plugged, minuteOfDay())
        return PowerState(reason, s, PowerSaving.effective(s, reason != null))
    }

    companion object {
        private const val CHECK_MS = 20_000L

        fun localMinuteOfDay(): Int = Calendar.getInstance().let { it[Calendar.HOUR_OF_DAY] * 60 + it[Calendar.MINUTE] }
    }
}
