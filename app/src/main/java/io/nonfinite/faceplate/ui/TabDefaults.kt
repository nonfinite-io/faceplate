package io.nonfinite.faceplate.ui

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.nonfinite.faceplate.data.KioskSettings
import kotlinx.coroutines.delay

/**
 * What "Load defaults for this section" does on each settings tab. A tab's defaults never touch a secret (the access
 * token, a password, the PIN) or what the tablet needs to reach Home Assistant (the start page, the address, the MQTT
 * link, the device's name and id): losing those from one button would cut the tablet off.
 */
internal object TabDefaults {
    /**
     * What the button's line says stays as it is (and what else to expect); null for a tab with no button. A tab that
     * has only connection settings explains itself with [unavailable] instead.
     */
    fun kept(tab: SettingsTab): String? = when (tab) {
        SettingsTab.SCREEN -> "Brightness, the screensaver and the screen-off timer go back to how the app came."
        SettingsTab.WAKE -> "The wake switches, their thresholds and the sensors for Home Assistant go back to how the app came. Permissions stay."
        SettingsTab.CAMERA_STREAM -> "The stream goes off and its picture, sound and ports go back to how the app came. The user name and password stay."
        SettingsTab.POWER -> "Power saving goes off, and its schedule, battery triggers and what it turns down go back to how the app came."
        SettingsTab.SPEECH -> "The engine, voice, language, speed and pitch go back to how the app came: a Home Assistant engine has to be chosen again."
        SettingsTab.KIOSK -> "Kiosk mode goes off, and the settings open with ${KioskSettings.SETTINGS_TAPS_DEFAULT} taps in the top-left corner again. The PIN and the permissions stay."
        SettingsTab.BACKUP_UPDATES -> "The automatic backup goes back on and updates come from the faceplate integration in Home Assistant again. Backups in Home Assistant stay."
        SettingsTab.DASHBOARD, SettingsTab.HOME_ASSISTANT, SettingsTab.ABOUT -> null
    }

    /** Why a tab with settings has no button; null when it has one, or nothing to reset at all. */
    fun unavailable(tab: SettingsTab): String? = when (tab) {
        SettingsTab.DASHBOARD -> "No defaults to load here: the start page is how the tablet finds Home Assistant, so it is never reset."
        SettingsTab.HOME_ASSISTANT -> "No defaults to load here: the address, the token, the MQTT link and the device's name and id are the tablet's " +
            "connection to Home Assistant, so they are never reset."
        else -> null
    }

    /**
     * [s] with the settings of [tab] at their defaults and everything else untouched. The automatic backup switch is
     * kept outside [KioskSettings], so the settings page puts that one back itself.
     */
    fun apply(tab: SettingsTab, s: KioskSettings): KioskSettings {
        val d = KioskSettings()
        return when (tab) {
            SettingsTab.SCREEN -> s.copy(
                screenBrightness = d.screenBrightness,
                autoBrightness = d.autoBrightness,
                screensaverAfterSec = d.screensaverAfterSec,
                screensaverBrightness = d.screensaverBrightness,
                screensaverClock = d.screensaverClock,
                screenOffAfterSec = d.screenOffAfterSec,
                screenOffMode = d.screenOffMode,
            )
            SettingsTab.WAKE -> s.copy(
                motionDetection = d.motionDetection,
                motionSensitivity = d.motionSensitivity,
                wakeOnLightChange = d.wakeOnLightChange,
                lightChangeThreshold = d.lightChangeThreshold,
                soundDetection = d.soundDetection,
                soundThreshold = d.soundThreshold,
                motionSensor = d.motionSensor,
                soundSensor = d.soundSensor,
                cameraSnapshots = d.cameraSnapshots,
            )
            // Not streamUser and streamPassword: the login is typed into the recorder as well.
            SettingsTab.CAMERA_STREAM -> s.copy(
                streamEnabled = d.streamEnabled,
                streamPort = d.streamPort,
                streamPath = d.streamPath,
                streamResolution = d.streamResolution,
                streamFps = d.streamFps,
                streamBitrateKbps = d.streamBitrateKbps,
                streamLens = d.streamLens,
                streamAudio = d.streamAudio,
                streamHttpPort = d.streamHttpPort,
                streamOnvif = d.streamOnvif,
            )
            SettingsTab.POWER -> s.copy(
                powerSaving = d.powerSaving,
                powerSaveSchedule = d.powerSaveSchedule,
                powerSaveStartMin = d.powerSaveStartMin,
                powerSaveEndMin = d.powerSaveEndMin,
                powerSaveOnBattery = d.powerSaveOnBattery,
                powerSaveLowBattery = d.powerSaveLowBattery,
                powerSaveBatteryLevel = d.powerSaveBatteryLevel,
                powerSaveScreen = d.powerSaveScreen,
                powerSaveBrightness = d.powerSaveBrightness,
                powerSaveScreenOffSec = d.powerSaveScreenOffSec,
                powerSaveStream = d.powerSaveStream,
                powerSaveMotion = d.powerSaveMotion,
                powerSaveSound = d.powerSaveSound,
                powerSaveReporting = d.powerSaveReporting,
            )
            SettingsTab.SPEECH -> s.copy(
                speechSource = d.speechSource,
                tabletTtsEngine = d.tabletTtsEngine,
                tabletTtsVoice = d.tabletTtsVoice,
                tabletTtsRate = d.tabletTtsRate,
                tabletTtsPitch = d.tabletTtsPitch,
                ttsLanguage = d.ttsLanguage,
                ttsEngine = d.ttsEngine,
                ttsVoice = d.ttsVoice,
            )
            // Not settingsPin: a reset must not open the settings to everyone.
            SettingsTab.KIOSK -> s.copy(
                kioskMode = d.kioskMode,
                settingsTapX = d.settingsTapX,
                settingsTapY = d.settingsTapY,
                settingsTaps = d.settingsTaps,
            )
            SettingsTab.BACKUP_UPDATES -> s.copy(updateUrl = d.updateUrl)
            SettingsTab.DASHBOARD, SettingsTab.HOME_ASSISTANT, SettingsTab.ABOUT -> s
        }
    }
}

/** How long the button stays armed after the first tap. */
private const val CONFIRM_MS = 6000L

/**
 * The foot of a settings tab: "Load defaults for this section", done on the second tap like Restore on the Backup & updates tab.
 * [onLoad] does the reset.
 */
@Composable
internal fun DefaultsSection(tab: SettingsTab, onLoad: () -> Unit) {
    val kept = TabDefaults.kept(tab)
    val unavailable = TabDefaults.unavailable(tab)
    if (kept == null && unavailable == null) return
    if (kept == null) {
        Section("Defaults") { Hint(unavailable.orEmpty()) }
        return
    }
    Section("Defaults") {
        var confirming by remember { mutableStateOf(false) }
        var done by remember { mutableStateOf(false) }
        // A first tap that isn't followed up is forgotten, so a stray tap much later can't reset anything.
        LaunchedEffect(confirming) {
            if (confirming) {
                delay(CONFIRM_MS)
                confirming = false
            }
        }
        StatusRow("Load defaults for this section", if (done) "Defaults loaded. $kept" else kept) {
            Button(
                onClick = {
                    if (confirming) {
                        confirming = false
                        done = true
                        onLoad()
                    } else {
                        confirming = true
                        done = false
                    }
                },
            ) { Text(if (confirming) "Tap again to load defaults" else "Load defaults") }
        }
    }
}
