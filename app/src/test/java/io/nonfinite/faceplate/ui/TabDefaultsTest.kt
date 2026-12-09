package io.nonfinite.faceplate.ui

import io.nonfinite.faceplate.data.KioskSettings
import io.nonfinite.faceplate.data.ScreenOffMode
import io.nonfinite.faceplate.data.Sensitivity
import io.nonfinite.faceplate.data.SpeechSource
import io.nonfinite.faceplate.data.StreamLens
import io.nonfinite.faceplate.data.StreamResolution
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TabDefaultsTest {
    private val defaults = KioskSettings()

    /** Every setting away from its default. */
    private val changed = KioskSettings(
        startUrl = "http://192.168.1.10:8123/kitchen",
        screenBrightness = 40,
        autoBrightness = true,
        screensaverAfterSec = 120,
        screensaverBrightness = 10,
        screensaverClock = false,
        screenOffAfterSec = 60,
        screenOffMode = ScreenOffMode.DISPLAY_OFF,
        motionDetection = false,
        motionSensitivity = Sensitivity.HIGH,
        wakeOnLightChange = true,
        lightChangeThreshold = 3f,
        soundDetection = true,
        soundThreshold = 20,
        motionSensor = true,
        soundSensor = true,
        cameraSnapshots = false,
        speechSource = SpeechSource.TABLET,
        tabletTtsEngine = "com.example.tts",
        tabletTtsVoice = "en-us-x-tpf-local",
        tabletTtsRate = 1.5f,
        tabletTtsPitch = 0.8f,
        ttsLanguage = "en-US",
        haUrl = "http://192.168.1.10:8123",
        haToken = "token",
        ttsEngine = "tts.google",
        ttsVoice = "en-US-Neural2-F",
        mqttEnabled = false,
        mqttHost = "192.168.1.11",
        mqttPort = 1884,
        mqttUser = "kiosk",
        mqttPassword = "secret",
        deviceId = "abcd1234",
        deviceName = "Kitchen tablet",
        kioskMode = true,
        settingsPin = "1234",
        settingsTapX = 0.5f,
        settingsTapY = 0.5f,
        settingsTaps = 2,
        updateUrl = "http://192.168.1.10/latest.json",
        setupDone = true,
        streamEnabled = true,
        streamPort = 9000,
        streamPath = "kitchen",
        streamUser = "viewer",
        streamPassword = "streamsecret",
        streamResolution = StreamResolution.FULL_HD,
        streamFps = 30,
        streamBitrateKbps = 4000,
        streamLens = StreamLens.BACK,
        streamAudio = false,
        streamHttpPort = 9001,
        streamOnvif = false,
        powerSaving = true,
        powerSaveSchedule = true,
        powerSaveStartMin = 22 * 60,
        powerSaveEndMin = 7 * 60,
        powerSaveOnBattery = true,
        powerSaveLowBattery = true,
        powerSaveBatteryLevel = 50,
        powerSaveScreen = false,
        powerSaveBrightness = 5,
        powerSaveScreenOffSec = 120,
        powerSaveStream = false,
        powerSaveMotion = false,
        powerSaveSound = false,
        powerSaveReporting = false,
    )

    @Test
    fun `no tab resets a secret or the connection to Home Assistant`() {
        SettingsTab.entries.forEach { tab ->
            val s = TabDefaults.apply(tab, changed)
            assertEquals(changed.startUrl, s.startUrl)
            assertEquals(changed.haUrl, s.haUrl)
            assertEquals(changed.haToken, s.haToken)
            assertEquals(changed.mqttEnabled, s.mqttEnabled)
            assertEquals(changed.mqttHost, s.mqttHost)
            assertEquals(changed.mqttPort, s.mqttPort)
            assertEquals(changed.mqttUser, s.mqttUser)
            assertEquals(changed.mqttPassword, s.mqttPassword)
            assertEquals(changed.deviceId, s.deviceId)
            assertEquals(changed.deviceName, s.deviceName)
            assertEquals(changed.settingsPin, s.settingsPin)
            assertEquals(changed.streamUser, s.streamUser)
            assertEquals(changed.streamPassword, s.streamPassword)
            assertEquals(changed.setupDone, s.setupDone)
        }
    }

    @Test
    fun `a tab only resets its own settings`() {
        // Loading the defaults of every tab but one leaves that tab's settings alone, and the reverse.
        val tabs = SettingsTab.entries.filter { TabDefaults.apply(it, changed) != changed }
        assertEquals(
            listOf(SettingsTab.SCREEN, SettingsTab.WAKE, SettingsTab.CAMERA_STREAM, SettingsTab.POWER, SettingsTab.SPEECH, SettingsTab.KIOSK, SettingsTab.BACKUP_UPDATES),
            tabs,
        )
        tabs.forEach { tab ->
            val others = tabs.filter { it != tab }.fold(changed) { s, t -> TabDefaults.apply(t, s) }
            assertEquals(TabDefaults.apply(tab, defaults.copy()), defaults)
            assertNotEquals(others, tabs.fold(changed) { s, t -> TabDefaults.apply(t, s) })
            assertEquals(TabDefaults.apply(tab, others), tabs.fold(changed) { s, t -> TabDefaults.apply(t, s) })
        }
    }

    @Test
    fun `all tabs together reset everything that is not kept on purpose`() {
        val all = SettingsTab.entries.fold(changed) { s, t -> TabDefaults.apply(t, s) }
        val expected = defaults.copy(
            startUrl = changed.startUrl,
            haUrl = changed.haUrl,
            haToken = changed.haToken,
            mqttEnabled = changed.mqttEnabled,
            mqttHost = changed.mqttHost,
            mqttPort = changed.mqttPort,
            mqttUser = changed.mqttUser,
            mqttPassword = changed.mqttPassword,
            deviceId = changed.deviceId,
            deviceName = changed.deviceName,
            settingsPin = changed.settingsPin,
            streamUser = changed.streamUser,
            streamPassword = changed.streamPassword,
            setupDone = changed.setupDone,
        )
        assertEquals(expected, all)
    }

    @Test
    fun `the screen tab goes back to how the app came`() {
        val s = TabDefaults.apply(SettingsTab.SCREEN, changed)
        assertEquals(100, s.screenBrightness)
        assertFalse(s.autoBrightness)
        assertEquals(600, s.screenOffAfterSec)
        assertEquals(ScreenOffMode.DARK, s.screenOffMode)
        assertEquals(changed.soundThreshold, s.soundThreshold)
    }

    @Test
    fun `every tab has a button, an explanation or nothing to reset`() {
        SettingsTab.entries.forEach { tab ->
            val resets = TabDefaults.apply(tab, changed) != changed
            assertEquals(tab.name, resets, TabDefaults.kept(tab) != null)
            if (resets) assertNull(tab.name, TabDefaults.unavailable(tab))
        }
        assertTrue(TabDefaults.unavailable(SettingsTab.DASHBOARD) != null)
        assertTrue(TabDefaults.unavailable(SettingsTab.HOME_ASSISTANT) != null)
        assertNull(TabDefaults.unavailable(SettingsTab.ABOUT))
    }
}
