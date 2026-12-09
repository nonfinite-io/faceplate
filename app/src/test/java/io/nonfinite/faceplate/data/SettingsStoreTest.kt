package io.nonfinite.faceplate.data

import io.nonfinite.faceplate.data.SettingsStore.Companion.newDeviceId
import io.nonfinite.faceplate.data.SettingsStore.Companion.normalized
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class SettingsStoreTest {
    @Test
    fun `settings survive a reload and get a device id`() {
        val context = RuntimeEnvironment.getApplication()
        val store = SettingsStore(context)
        val id = store.settings.value.deviceId
        assertTrue(id.matches(Regex("[0-9a-f]{8}")))
        assertEquals(false, store.settings.value.soundDetection) // the microphone stays off until someone switches it on
        store.update { it.copy(startUrl = " http://ha:8123/ ", screenOffAfterSec = 300, kioskMode = true, screenOffMode = ScreenOffMode.DISPLAY_OFF, soundDetection = true, soundThreshold = 20) }
        val again = SettingsStore(context).settings.value
        assertEquals("http://ha:8123/", again.startUrl)
        assertEquals(300, again.screenOffAfterSec)
        assertEquals(true, again.kioskMode)
        assertEquals(ScreenOffMode.DISPLAY_OFF, again.screenOffMode)
        assertEquals(true, again.soundDetection)
        assertEquals(20, again.soundThreshold)
        assertEquals(id, again.deviceId)
    }

    @Test
    fun `sensor settings survive a restart, and nothing listens until asked`() {
        val context = RuntimeEnvironment.getApplication()
        val store = SettingsStore(context)
        assertEquals(false, store.settings.value.motionSensor)
        assertEquals(false, store.settings.value.soundSensor)
        assertEquals(false, store.settings.value.microphoneWanted)
        assertEquals(true, store.settings.value.cameraSnapshots)
        store.update { it.copy(motionSensor = true, soundSensor = true, cameraSnapshots = false, motionDetection = false) }
        val again = SettingsStore(context).settings.value
        assertEquals(true, again.motionSensor)
        assertEquals(true, again.soundSensor)
        assertEquals(false, again.cameraSnapshots)
        assertEquals(true, again.cameraWanted) // sensing keeps the camera on without wake on movement
        assertEquals(true, again.microphoneWanted)
    }

    @Test
    fun `the camera stream is off until switched on and needs its login`() {
        val context = RuntimeEnvironment.getApplication()
        val store = SettingsStore(context)
        val fresh = store.settings.value
        assertEquals(false, fresh.streamEnabled)
        assertEquals(false, fresh.streamReady)
        assertEquals(false, fresh.microphoneNeeded)
        assertEquals(8554, fresh.streamPort)
        assertEquals("live", fresh.streamPath)
        assertEquals(true, fresh.streamOnvif) // part of the stream: nothing answers while the stream is off
        store.update { it.copy(streamEnabled = true) }
        assertEquals(false, store.settings.value.streamReady) // no user name and password yet: nothing is served
        assertEquals(true, store.settings.value.microphoneNeeded) // its sound wants the microphone permission
        store.update { it.copy(streamUser = "blue iris", streamPassword = " p:w ", streamResolution = StreamResolution.SD, streamLens = StreamLens.BACK, streamAudio = false) }
        val again = SettingsStore(context).settings.value
        assertEquals(true, again.streamReady)
        assertEquals(true, again.streamEvents) // with ONVIF on, recorders can ask for movement and sound
        assertEquals("blueiris", again.streamUser) // no spaces, colons or quotes in the name
        assertEquals(" p:w ", again.streamPassword) // the password is kept exactly as typed
        assertEquals(StreamResolution.SD, again.streamResolution)
        assertEquals(StreamLens.BACK, again.streamLens)
        assertEquals(false, again.microphoneNeeded)
    }

    @Test
    fun `a tablet on the first pictures port moves to the one Blue Iris looks at, once`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
        prefs.edit().clear().putInt("streamHttpPort", 8080).apply()
        val store = SettingsStore(context)
        assertEquals(8999, store.settings.value.streamHttpPort)
        store.update { it.copy(streamHttpPort = 8080) } // chosen on purpose now: it stays
        assertEquals(8080, SettingsStore(context).settings.value.streamHttpPort)
        prefs.edit().clear().putInt("streamHttpPort", 9090).apply()
        assertEquals(9090, SettingsStore(context).settings.value.streamHttpPort) // an own port was never touched
        prefs.edit().clear().apply()
        assertEquals(8999, SettingsStore(context).settings.value.streamHttpPort)
    }

    @Test
    fun `camera stream values are kept usable`() {
        val s = KioskSettings(streamPort = 80, streamPath = " /cams/kitchen 1/ ", streamFps = 500, streamBitrateKbps = 1, streamHttpPort = 99).normalized()
        assertEquals(8554, s.streamPort) // ports under 1024 belong to the system
        assertEquals("cams/kitchen1", s.streamPath)
        assertEquals(30, s.streamFps)
        assertEquals(250, s.streamBitrateKbps)
        assertEquals(8999, s.streamHttpPort)
        assertEquals("live", KioskSettings(streamPath = " / ").normalized().streamPath)
        assertEquals(0, KioskSettings(streamHttpPort = 0).normalized().streamHttpPort) // pictures over HTTP switched off
        // The pictures need a port of their own.
        assertEquals(8999, KioskSettings(streamPort = 9000, streamHttpPort = 9000).normalized().streamHttpPort)
        assertEquals(9000, KioskSettings(streamPort = 8999, streamHttpPort = 8999).normalized().streamHttpPort)
    }

    @Test
    fun `values are clamped to their ranges`() {
        val s = KioskSettings(screenBrightness = 900, screensaverBrightness = -5, screenOffAfterSec = 1_000_000, mqttPort = 0, settingsPin = "12ab34", deviceId = " Office Tab! ").normalized()
        assertEquals(100, s.screenBrightness)
        assertEquals(0, s.screensaverBrightness)
        assertEquals(86_400, s.screenOffAfterSec)
        assertEquals(1883, s.mqttPort)
        assertEquals("1234", s.settingsPin)
        assertEquals("officetab", s.deviceId)
        assertEquals(40, KioskSettings(soundThreshold = 500).normalized().soundThreshold)
        assertEquals(3, KioskSettings(soundThreshold = 0).normalized().soundThreshold)
        assertEquals(4f, KioskSettings(lightChangeThreshold = 50f).normalized().lightChangeThreshold)
        assertEquals(0.5f, KioskSettings(lightChangeThreshold = 0f).normalized().lightChangeThreshold)
        assertEquals(1.5f, KioskSettings(lightChangeThreshold = Float.NaN).normalized().lightChangeThreshold)
    }

    @Test
    fun `a device id keeps to what Home Assistant topics allow, and never goes blank`() {
        val context = RuntimeEnvironment.getApplication()
        val store = SettingsStore(context)
        val before = store.settings.value.deviceId
        store.update { it.copy(deviceId = "Küche Tablet #2") }
        assertEquals("kchetablet2", store.settings.value.deviceId) // no spaces, no ü, no #
        store.update { it.copy(deviceId = "!!!") }
        assertEquals("kchetablet2", store.settings.value.deviceId) // blank after normalizing: the previous id stays
        store.update { it.copy(deviceId = before) }
        assertEquals(before, store.settings.value.deviceId)
    }

    @Test
    fun `device ids are short hex`() {
        assertTrue(newDeviceId().matches(Regex("[0-9a-f]{8}")))
    }

    @Test
    fun `the Home Assistant address and the broker host fall back to the start page`() {
        val s = KioskSettings(startUrl = "http://192.168.1.10:8123/lovelace-wall/0")
        assertEquals("http://192.168.1.10:8123", s.haBaseUrl)
        assertEquals("192.168.1.10", s.mqttHostOrDefault)
        val explicit = s.copy(haUrl = "https://ha.example.com/", mqttHost = "broker.lan")
        assertEquals("https://ha.example.com", explicit.haBaseUrl)
        assertEquals("broker.lan", explicit.mqttHostOrDefault)
        assertEquals("", KioskSettings(startUrl = "not a url").haBaseUrl)
        assertEquals("", KioskSettings.originOf(""))
    }

    @Test
    fun `a restore puts settings back, keeps the secrets and refuses what doesn't fit`() {
        val context = RuntimeEnvironment.getApplication()
        val store = SettingsStore(context)
        store.update { it.copy(startUrl = "http://ha:8123/a", screenBrightness = 40, kioskMode = true, tabletTtsRate = 1.5f, haToken = "token", mqttPassword = "pw", settingsPin = "1234", deviceId = "kitchen") }
        val saved = HashMap(store.stored()).filterValues { it != null }.mapValues { it.value as Any }
        store.update { it.copy(startUrl = "http://ha:8123/b", screenBrightness = 90, kioskMode = false, tabletTtsRate = 1f, haToken = "newer", mqttPassword = "newer", settingsPin = "9", deviceId = "other") }

        val secret = { key: String -> key == "haToken" || key == "mqttPassword" || key == "settingsPin" }
        val applied = store.restore(saved + mapOf("mqttPort" to "1883", "screenOffAfterSec" to 999_999, "unknownSetting" to "x"), secret)
        assertEquals(saved.size - 3 - 1, applied) // not the three secrets, not the port given as text

        for (s in listOf(store.settings.value, SettingsStore(context).settings.value)) {
            assertEquals("http://ha:8123/a", s.startUrl)
            assertEquals(40, s.screenBrightness)
            assertEquals(true, s.kioskMode)
            assertEquals(1.5f, s.tabletTtsRate)
            assertEquals("kitchen", s.deviceId)
            assertEquals("newer", s.haToken)
            assertEquals("newer", s.mqttPassword)
            assertEquals("9", s.settingsPin)
            assertEquals(1883, s.mqttPort)
            assertEquals(86_400, s.screenOffAfterSec) // clamped as usual
        }
        assertEquals(false, store.stored().containsKey("unknownSetting"))
    }

    @Test
    fun `the settings tap spot and tap count survive a restart and stay in range`() {
        val context = RuntimeEnvironment.getApplication()
        val store = SettingsStore(context)
        assertEquals(0f, store.settings.value.settingsTapX) // the top-left corner, five taps, as it always was
        assertEquals(0f, store.settings.value.settingsTapY)
        assertEquals(5, store.settings.value.settingsTaps)
        store.update { it.copy(settingsTapX = 0.8f, settingsTapY = 0.25f, settingsTaps = 2) }
        val again = SettingsStore(context).settings.value
        assertEquals(0.8f, again.settingsTapX)
        assertEquals(0.25f, again.settingsTapY)
        assertEquals(2, again.settingsTaps)
        val odd = KioskSettings(settingsTapX = Float.NaN, settingsTapY = 7f, settingsTaps = 1).normalized()
        assertEquals(0f, odd.settingsTapX)
        assertEquals(1f, odd.settingsTapY)
        assertEquals(KioskSettings.SETTINGS_TAPS_MIN, odd.settingsTaps)
        assertEquals(KioskSettings.SETTINGS_TAPS_MAX, KioskSettings(settingsTaps = 50).normalized().settingsTaps)
    }

    @Test
    fun `power saving is off until asked for, survives a restart and stays in range`() {
        val context = RuntimeEnvironment.getApplication()
        val store = SettingsStore(context)
        val fresh = store.settings.value
        assertEquals(false, fresh.powerSaving)
        assertEquals(false, fresh.powerSaveSchedule)
        assertEquals(false, fresh.powerSaveOnBattery)
        assertEquals(false, fresh.powerSaveLowBattery)
        assertEquals(23 * 60, fresh.powerSaveStartMin)
        assertEquals(6 * 60, fresh.powerSaveEndMin)
        store.update { it.copy(powerSaving = true, powerSaveSchedule = true, powerSaveStartMin = 5000, powerSaveEndMin = 7 * 60, powerSaveBatteryLevel = 1, powerSaveBrightness = 150, powerSaveScreenOffSec = 0, powerSaveStream = false) }
        val again = SettingsStore(context).settings.value
        assertEquals(true, again.powerSaving)
        assertEquals(true, again.powerSaveSchedule)
        assertEquals(24 * 60 - 1, again.powerSaveStartMin)
        assertEquals(7 * 60, again.powerSaveEndMin)
        assertEquals(5, again.powerSaveBatteryLevel)
        assertEquals(100, again.powerSaveBrightness)
        assertEquals(5, again.powerSaveScreenOffSec)
        assertEquals(false, again.powerSaveStream)
    }
}
