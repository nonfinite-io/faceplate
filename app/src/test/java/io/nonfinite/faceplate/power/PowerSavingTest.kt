package io.nonfinite.faceplate.power

import io.nonfinite.faceplate.data.KioskSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerSavingTest {
    private val noon = 12 * 60
    private val base = KioskSettings(
        screenBrightness = 80, screensaverBrightness = 40, screenOffAfterSec = 600,
        motionDetection = true, motionSensor = true, soundDetection = true, soundSensor = true,
        streamEnabled = true, streamUser = "viewer", streamPassword = "secret",
    )

    @Test
    fun `nothing starts it until something is switched on`() {
        assertNull(PowerSaving.reason(KioskSettings(), batteryPct = 1, plugged = false, minuteOfDay = 0))
        assertEquals(PowerSavingReason.SWITCH, PowerSaving.reason(KioskSettings(powerSaving = true), 100, true, noon))
    }

    @Test
    fun `the schedule runs over midnight and stops at its end`() {
        val s = KioskSettings(powerSaveSchedule = true) // 23:00 to 6:00
        assertNull(PowerSaving.reason(s, 100, true, 22 * 60 + 59))
        assertEquals(PowerSavingReason.SCHEDULE, PowerSaving.reason(s, 100, true, 23 * 60))
        assertEquals(PowerSavingReason.SCHEDULE, PowerSaving.reason(s, 100, true, 0))
        assertEquals(PowerSavingReason.SCHEDULE, PowerSaving.reason(s, 100, true, 5 * 60 + 59))
        assertNull(PowerSaving.reason(s, 100, true, 6 * 60))
        // The same day.
        assertTrue(PowerSaving.inSchedule(9 * 60, 17 * 60, noon))
        assertFalse(PowerSaving.inSchedule(9 * 60, 17 * 60, 17 * 60))
        assertFalse(PowerSaving.inSchedule(9 * 60, 17 * 60, 8 * 60))
        // Starting and ending at the same minute never runs.
        assertFalse(PowerSaving.inSchedule(noon, noon, noon))
    }

    @Test
    fun `the battery triggers follow the charger and the level`() {
        val onBattery = KioskSettings(powerSaveOnBattery = true)
        assertNull(PowerSaving.reason(onBattery, 50, plugged = true, minuteOfDay = noon))
        assertEquals(PowerSavingReason.ON_BATTERY, PowerSaving.reason(onBattery, 50, plugged = false, minuteOfDay = noon))
        val low = KioskSettings(powerSaveLowBattery = true, powerSaveBatteryLevel = 30)
        assertNull(PowerSaving.reason(low, 31, false, noon))
        assertEquals(PowerSavingReason.LOW_BATTERY, PowerSaving.reason(low, 30, false, noon))
        assertEquals(PowerSavingReason.LOW_BATTERY, PowerSaving.reason(low, 10, true, noon))
        // A tablet that doesn't report a level is not "low".
        assertNull(PowerSaving.reason(low, null, false, noon))
    }

    @Test
    fun `the most deliberate reason is the one shown`() {
        val all = KioskSettings(powerSaving = true, powerSaveSchedule = true, powerSaveOnBattery = true, powerSaveLowBattery = true)
        assertEquals(PowerSavingReason.SWITCH, PowerSaving.reason(all, 5, false, 0))
        assertEquals(PowerSavingReason.SCHEDULE, PowerSaving.reason(all.copy(powerSaving = false), 5, false, 0))
        assertEquals(PowerSavingReason.LOW_BATTERY, PowerSaving.reason(all.copy(powerSaving = false), 5, false, noon))
        assertEquals(PowerSavingReason.ON_BATTERY, PowerSaving.reason(all.copy(powerSaving = false), 90, false, noon))
    }

    @Test
    fun `while it is off the settings are used as they are`() {
        assertSame(base, PowerSaving.effective(base, active = false))
        assertEquals(PowerSaving.REPORT_MS, PowerSaving.reportIntervalMs(base, active = false))
    }

    @Test
    fun `while it is on every chosen part is turned down`() {
        val e = PowerSaving.effective(base, active = true)
        assertEquals(20, e.screenBrightness)
        assertEquals(20, e.screensaverBrightness)
        assertEquals(30, e.screenOffAfterSec)
        assertFalse(e.streamEnabled)
        assertFalse(e.streamReady)
        assertFalse(e.cameraWanted)
        assertFalse(e.microphoneWanted)
        assertFalse(e.cameraSnapshots)
        assertEquals(PowerSaving.REPORT_SAVING_MS, PowerSaving.reportIntervalMs(base, active = true))
        // The login and everything else stay.
        assertEquals("viewer", e.streamUser)
        assertEquals(base.screenOffMode, e.screenOffMode)
    }

    @Test
    fun `each part can be left alone`() {
        val none = base.copy(powerSaveScreen = false, powerSaveStream = false, powerSaveMotion = false, powerSaveSound = false, powerSaveReporting = false)
        assertEquals(none, PowerSaving.effective(none, active = true))
        assertEquals(PowerSaving.REPORT_MS, PowerSaving.reportIntervalMs(none, active = true))
        val streamOnly = none.copy(powerSaveStream = true)
        assertEquals(none.copy(powerSaveStream = true, streamEnabled = false), PowerSaving.effective(streamOnly, active = true))
        val motionOnly = PowerSaving.effective(none.copy(powerSaveMotion = true), active = true)
        assertFalse(motionOnly.cameraWanted)
        assertTrue(motionOnly.microphoneWanted)
        assertTrue(motionOnly.streamReady)
    }

    @Test
    fun `the screen never gets brighter or stays on longer than it is set`() {
        val dim = base.copy(screenBrightness = 10, screensaverBrightness = 0, screenOffAfterSec = 10)
        val e = PowerSaving.effective(dim, active = true)
        assertEquals(10, e.screenBrightness)
        assertEquals(0, e.screensaverBrightness)
        assertEquals(10, e.screenOffAfterSec)
        // A screen that never goes off does while saving.
        assertEquals(30, PowerSaving.effective(base.copy(screenOffAfterSec = 0), active = true).screenOffAfterSec)
    }

    @Test
    fun `power state knows a paused stream from one that is off`() {
        assertTrue(PowerState(PowerSavingReason.SWITCH, base, PowerSaving.effective(base, true)).streamPaused)
        assertFalse(PowerState(null, base, base).streamPaused)
        val off = base.copy(streamEnabled = false)
        assertFalse(PowerState(PowerSavingReason.SWITCH, off, PowerSaving.effective(off, true)).streamPaused)
    }

    @Test
    fun `times are read and written as hours and minutes`() {
        assertEquals("23:00", PowerSaving.formatTime(23 * 60))
        assertEquals("06:05", PowerSaving.formatTime(6 * 60 + 5))
        assertEquals(23 * 60, PowerSaving.parseTime("23:00"))
        assertEquals(6 * 60 + 30, PowerSaving.parseTime(" 6:30 "))
        assertEquals(6 * 60 + 30, PowerSaving.parseTime("06:30:00"))
        for (bad in listOf("", "23", "24:00", "12:60", "ab:cd", "1:2:3:4", "-1:00", "12:", "123:00", "12:00:99")) assertNull(bad, PowerSaving.parseTime(bad))
    }

    @Test
    fun `the reason keys Home Assistant gets start with off`() {
        assertEquals(listOf("off", "switch", "schedule", "low_battery", "on_battery"), PowerSaving.REASONS)
    }
}
