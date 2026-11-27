package com.homekiosk.data

import com.homekiosk.data.SettingsStore.Companion.newDeviceId
import com.homekiosk.data.SettingsStore.Companion.normalized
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
}
