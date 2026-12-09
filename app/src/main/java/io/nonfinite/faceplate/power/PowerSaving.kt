package io.nonfinite.faceplate.power

import io.nonfinite.faceplate.data.KioskSettings

/** Why power saving is active, most deliberate first: the first one that applies is the one that is shown. */
enum class PowerSavingReason(val key: String, val label: String) {
    SWITCH("switch", "its switch is on"),
    SCHEDULE("schedule", "the schedule"),
    LOW_BATTERY("low_battery", "the battery is low"),
    ON_BATTERY("on_battery", "the tablet is on battery"),
}

/**
 * Where power saving stands: why it is active (null = it isn't), the settings as they are stored, and the ones the app
 * runs on meanwhile.
 */
data class PowerState(val reason: PowerSavingReason?, val stored: KioskSettings, val effective: KioskSettings) {
    val active: Boolean get() = reason != null

    /** The camera stream is switched on, and it is power saving that keeps it from running. */
    val streamPaused: Boolean get() = stored.streamEnabled && !effective.streamEnabled
}

/**
 * The decisions of power saving: when it is active and what it turns down. Pure logic, unit-tested; [PowerSaver]
 * feeds it the battery and the clock.
 *
 * Power saving never changes a stored setting. While it is active the parts of the app that cost power (the screen,
 * the camera stream, the detectors, the reporting) read [effective] instead, so everything is as it was the moment
 * it ends, and the settings page and Home Assistant keep showing what was set.
 */
object PowerSaving {
    /** The Power saving reason sensor's state while it isn't active. */
    const val REASON_OFF = "off"
    val REASONS: List<String> = listOf(REASON_OFF) + PowerSavingReason.entries.map { it.key }

    /** How often the readings go to Home Assistant. */
    const val REPORT_MS = 10_000L
    const val REPORT_SAVING_MS = 60_000L

    /** [batteryPct] is null while the tablet doesn't report a level. */
    fun reason(s: KioskSettings, batteryPct: Int?, plugged: Boolean, minuteOfDay: Int): PowerSavingReason? = when {
        s.powerSaving -> PowerSavingReason.SWITCH
        s.powerSaveSchedule && inSchedule(s.powerSaveStartMin, s.powerSaveEndMin, minuteOfDay) -> PowerSavingReason.SCHEDULE
        s.powerSaveLowBattery && batteryPct != null && batteryPct <= s.powerSaveBatteryLevel -> PowerSavingReason.LOW_BATTERY
        s.powerSaveOnBattery && !plugged -> PowerSavingReason.ON_BATTERY
        else -> null
    }

    /**
     * [now] is within the daily window from [start] up to (not including) [end], all in minutes after midnight. A
     * window that ends before it starts runs over midnight; one that starts and ends at the same minute is empty.
     */
    fun inSchedule(start: Int, end: Int, now: Int): Boolean = when {
        start == end -> false
        start < end -> now in start until end
        else -> now >= start || now < end
    }

    /** The settings the app runs on: [s] itself, or with the chosen parts turned down while power saving is [active]. */
    fun effective(s: KioskSettings, active: Boolean): KioskSettings {
        if (!active) return s
        var e = s
        if (s.powerSaveScreen) {
            e = e.copy(
                screenBrightness = minOf(s.screenBrightness, s.powerSaveBrightness),
                screensaverBrightness = minOf(s.screensaverBrightness, s.powerSaveBrightness),
                // The shorter of the two; "never" (0) gives way to the power saving timer.
                screenOffAfterSec = if (s.screenOffAfterSec == 0) s.powerSaveScreenOffSec else minOf(s.screenOffAfterSec, s.powerSaveScreenOffSec),
            )
        }
        if (s.powerSaveStream) e = e.copy(streamEnabled = false)
        if (s.powerSaveMotion) e = e.copy(motionDetection = false, motionSensor = false)
        if (s.powerSaveSound) e = e.copy(soundDetection = false, soundSensor = false)
        if (s.powerSaveReporting) e = e.copy(cameraSnapshots = false)
        return e
    }

    fun reportIntervalMs(s: KioskSettings, active: Boolean): Long = if (active && s.powerSaveReporting) REPORT_SAVING_MS else REPORT_MS

    /** 1380 -> "23:00". */
    fun formatTime(minuteOfDay: Int): String {
        val m = minuteOfDay.coerceIn(0, KioskSettings.MINUTE_OF_DAY_MAX)
        return "%02d:%02d".format(m / 60, m % 60)
    }

    /** "23:00", "6:30" or "06:30:00" (Home Assistant's time format) -> minutes after midnight; null when it isn't a time. */
    fun parseTime(text: String): Int? {
        val parts = text.trim().split(':')
        if (parts.size !in 2..3 || parts.any { it.isEmpty() || it.length > 2 || !it.all(Char::isDigit) }) return null
        val h = parts[0].toInt()
        val m = parts[1].toInt()
        if (h > 23 || m > 59 || (parts.size == 3 && parts[2].toInt() > 59)) return null
        return h * 60 + m
    }
}
