package io.nonfinite.faceplate.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.URI
import java.security.SecureRandom

/** A three-step sensitivity for the front-camera wake. */
enum class Sensitivity(val label: String) {
    LOW("Low"),
    MEDIUM("Medium"),
    HIGH("High"),
}

/** Which text-to-speech renders what Home Assistant asks the tablet to say. */
enum class SpeechSource(val label: String) {
    /**
     * A Home Assistant TTS engine renders the audio and the tablet fetches and plays it over the LAN: the tablet never
     * needs internet, Home Assistant does the Google part. Falls back to the tablet engine without a token or engine.
     */
    HOME_ASSISTANT("Home Assistant engine (tablet stays offline)"),
    /** The tablet's own engine (Google Text-to-speech when installed, else the system one). */
    TABLET("Tablet engine"),
}

/** What "screen off" does. */
enum class ScreenOffMode(val label: String, val description: String) {
    /** Only possible with device admin; the camera stops with the display, so only a touch or Home Assistant wakes it. */
    DISPLAY_OFF("Display off", "Turns the display off (needs device admin). Wake with the power button or from Home Assistant."),
    /** The screen goes black at minimum backlight; the front camera keeps watching, so walking up wakes it. */
    DARK("Dark screen", "Black screen at the lowest backlight. Walking up to the tablet wakes it."),
}

/** How big the picture of the camera stream is; the camera's nearest size at or below it is used. */
enum class StreamResolution(val label: String, val width: Int, val height: Int) {
    SD("640 × 480", 640, 480),
    HD("1280 × 720", 1280, 720),
    FULL_HD("1920 × 1080", 1920, 1080),
}

/** Which camera the stream shows. */
enum class StreamLens(val label: String) {
    FRONT("Front"),
    BACK("Back"),
}

/** Everything the user can set. One flat object; the settings screen and Home Assistant both edit it. */
data class KioskSettings(
    /** The page the kiosk shows: usually a Home Assistant dashboard. Empty = the welcome page. */
    val startUrl: String = "",
    // Screen
    /** Window brightness 0-100 %. */
    val screenBrightness: Int = 100,
    /** Follow the room light between 5 % and [screenBrightness] (needs a light sensor or the camera). */
    val autoBrightness: Boolean = false,
    /** Idle seconds before the screensaver (a dim/black screen with a clock); 0 = never. */
    val screensaverAfterSec: Int = 0,
    /** Screensaver brightness 0-100 %; 0 = as dark as the backlight goes. */
    val screensaverBrightness: Int = 0,
    val screensaverClock: Boolean = true,
    /** Idle seconds before the screen goes off; 0 = never. */
    val screenOffAfterSec: Int = 600,
    val screenOffMode: ScreenOffMode = ScreenOffMode.DARK,
    // Wake
    /** Wake the screen when the front camera sees movement. */
    val motionDetection: Boolean = true,
    val motionSensitivity: Sensitivity = Sensitivity.MEDIUM,
    /** Wake the screen when the room lights change (lights switched on, curtains opened). */
    val wakeOnLightChange: Boolean = false,
    /**
     * How big a jump in room light counts as "the lights changed", in photographic stops (1 stop = twice or half the
     * light): lower = more sensitive.
     */
    val lightChangeThreshold: Float = LIGHT_THRESHOLD_DEFAULT,
    /**
     * Wake the screen when the microphone hears a sound that stands out from the room's background. Only the loudness
     * is measured on the tablet; nothing is recorded or sent. Off until switched on (it needs the microphone permission).
     */
    val soundDetection: Boolean = false,
    /** How many dB above the room's background a sound has to be to wake the screen: lower = more sensitive. */
    val soundThreshold: Int = SOUND_THRESHOLD_DEFAULT,
    // Sensors for Home Assistant
    /** Keep the front camera watching for Home Assistant's Motion sensor, also while movement doesn't wake the screen. */
    val motionSensor: Boolean = false,
    /**
     * Keep the microphone measuring for Home Assistant's Sound and Sound level sensors, also while sound doesn't wake
     * the screen. Only loudness numbers are sent, never audio.
     */
    val soundSensor: Boolean = false,
    /** Send a small front-camera picture to Home Assistant's Camera entity every 15 s while the camera is watching. */
    val cameraSnapshots: Boolean = true,
    // Speech
    val speechSource: SpeechSource = SpeechSource.HOME_ASSISTANT,
    /** The tablet engine's package; empty = Google's when installed, else the system default. */
    val tabletTtsEngine: String = "",
    /** A voice of the tablet engine (`Voice.name`, e.g. en-us-x-tpf-local); empty = the engine's default. */
    val tabletTtsVoice: String = "",
    /** Speech rate, 0.5 (slow) to 2 (fast). */
    val tabletTtsRate: Float = 1f,
    /** Pitch, 0.5 (low) to 2 (high). */
    val tabletTtsPitch: Float = 1f,
    /** Language for either engine, e.g. en-US; empty = the engine's default. */
    val ttsLanguage: String = "",
    // Home Assistant (REST + WebSocket API, for its text to speech)
    /** Home Assistant's base URL, e.g. http://192.168.1.10:8123. Empty = taken from the start page. */
    val haUrl: String = "",
    /** A long-lived access token (Home Assistant profile > Security). */
    val haToken: String = "",
    /** The Home Assistant TTS engine that speaks (a `tts.*` entity id). */
    val ttsEngine: String = "",
    /** Voice name for Home Assistant engines that have several (Google Cloud: en-US-Neural2-F); empty = default. */
    val ttsVoice: String = "",
    // MQTT (Home Assistant discovers the tablet's entities over the broker)
    val mqttEnabled: Boolean = true,
    /** Broker host; empty = the Home Assistant host (the Mosquitto add-on). */
    val mqttHost: String = "",
    val mqttPort: Int = 1883,
    val mqttUser: String = "",
    val mqttPassword: String = "",
    /** Identifies this tablet in topics and entity ids. Generated once; editable. */
    val deviceId: String = "",
    /** The device name in Home Assistant; empty = the tablet's model name. */
    val deviceName: String = "",
    // Kiosk: act as the home screen, start at boot, block leaving the app (the full lock needs device owner).
    val kioskMode: Boolean = false,
    /** Required to open the settings from the kiosk (the hidden taps). Empty = no PIN. */
    val settingsPin: String = "",
    /**
     * Where the hidden taps that open the settings are counted: the centre of the spot as a share of the screen's
     * width and height, 0 to 1. The default is the top-left corner.
     */
    val settingsTapX: Float = 0f,
    val settingsTapY: Float = 0f,
    /** How many quick taps on the spot open the settings. */
    val settingsTaps: Int = SETTINGS_TAPS_DEFAULT,
    /** Where the updater reads `latest.json`; empty = `/api/faceplate/latest.json` on Home Assistant. */
    val updateUrl: String = "",
    /** The welcome page was dismissed by saving a start URL. */
    val setupDone: Boolean = false,
    // Camera stream: the tablet as a network camera (RTSP) for a video recorder on the home network.
    /** Off until switched on; it also needs [streamUser] and [streamPassword] before anything is served. */
    val streamEnabled: Boolean = false,
    val streamPort: Int = STREAM_PORT_DEFAULT,
    /** The last part of the stream's address: rtsp://tablet:8554/live. */
    val streamPath: String = STREAM_PATH_DEFAULT,
    val streamUser: String = "",
    val streamPassword: String = "",
    val streamResolution: StreamResolution = StreamResolution.HD,
    /** Pictures per second. */
    val streamFps: Int = STREAM_FPS_DEFAULT,
    val streamBitrateKbps: Int = STREAM_BITRATE_DEFAULT,
    val streamLens: StreamLens = StreamLens.FRONT,
    /** The microphone's sound travels with the picture. */
    val streamAudio: Boolean = true,
    /** Where still pictures and MJPEG are served (http://tablet:8999/snapshot.jpg); 0 = not at all. */
    val streamHttpPort: Int = STREAM_HTTP_PORT_DEFAULT,
    /** Recorders can find the camera and read its stream address the ONVIF way (needs [streamHttpPort]). */
    val streamOnvif: Boolean = true,
    // Power saving: while it is active (the switch below, the schedule, or the battery) the parts chosen here are
    // turned down. The settings themselves stay as they are; see `PowerSaving.effective`.
    /** The switch: power saving is on until it is switched off again. */
    val powerSaving: Boolean = false,
    /** Power saving every day from [powerSaveStartMin] to [powerSaveEndMin] (minutes after midnight, the tablet's clock). */
    val powerSaveSchedule: Boolean = false,
    val powerSaveStartMin: Int = POWER_SAVE_START_DEFAULT,
    val powerSaveEndMin: Int = POWER_SAVE_END_DEFAULT,
    /** Power saving while the tablet isn't on its charger. */
    val powerSaveOnBattery: Boolean = false,
    /** Power saving while the battery is at or below [powerSaveBatteryLevel] %. */
    val powerSaveLowBattery: Boolean = false,
    val powerSaveBatteryLevel: Int = POWER_SAVE_BATTERY_DEFAULT,
    /** While saving: the brightness is capped at [powerSaveBrightness] % and the screen goes off after [powerSaveScreenOffSec]. */
    val powerSaveScreen: Boolean = true,
    val powerSaveBrightness: Int = POWER_SAVE_BRIGHTNESS_DEFAULT,
    val powerSaveScreenOffSec: Int = POWER_SAVE_SCREEN_OFF_DEFAULT,
    /** While saving: the camera stream is paused. */
    val powerSaveStream: Boolean = true,
    /** While saving: the front camera stops watching for movement (no wake on movement, no motion sensing). */
    val powerSaveMotion: Boolean = true,
    /** While saving: the microphone stops measuring (no wake on sound, no sound sensing). */
    val powerSaveSound: Boolean = true,
    /** While saving: readings go to Home Assistant once a minute and the camera pictures stop. */
    val powerSaveReporting: Boolean = true,
) {
    /**
     * The camera stream is switched on and has its login, so it runs: it then owns the camera (and, with
     * [streamAudio], the microphone) and feeds the motion and sound detectors itself.
     */
    val streamReady: Boolean get() = streamEnabled && streamUser.isNotEmpty() && streamPassword.isNotEmpty()

    /** Recorders can ask the stream for movement and sound the ONVIF way, so the detectors run for them too. */
    val streamEvents: Boolean get() = streamReady && streamOnvif && streamHttpPort != 0

    /** The microphone permission is needed: for the loudness measuring or for the stream's sound. */
    val microphoneNeeded: Boolean get() = microphoneWanted || (streamEnabled && streamAudio)

    /** The front camera should run: it wakes the screen or feeds Home Assistant's Motion sensor. */
    val cameraWanted: Boolean get() = motionDetection || motionSensor

    /** The microphone should measure loudness: it wakes the screen or feeds Home Assistant's sound sensors. */
    val microphoneWanted: Boolean get() = soundDetection || soundSensor

    val effectiveDeviceName: String get() = deviceName.ifBlank { "${Build.MANUFACTURER} ${Build.MODEL}".trim() }

    /** Home Assistant's base URL: the setting, or the origin of the start page. Empty when neither is set. */
    val haBaseUrl: String get() = haUrl.trimEnd('/').ifBlank { originOf(startUrl) }

    /** The broker host: the setting, or Home Assistant's host. */
    val mqttHostOrDefault: String get() = mqttHost.ifBlank { hostOf(haBaseUrl) }

    companion object {
        const val SOUND_THRESHOLD_MIN = 3
        const val SOUND_THRESHOLD_MAX = 40
        const val SOUND_THRESHOLD_DEFAULT = 12
        const val LIGHT_THRESHOLD_MIN = 0.5f
        const val LIGHT_THRESHOLD_MAX = 4f
        const val LIGHT_THRESHOLD_DEFAULT = 1.5f
        const val SETTINGS_TAPS_MIN = 2
        const val SETTINGS_TAPS_MAX = 8
        const val SETTINGS_TAPS_DEFAULT = 5
        const val STREAM_PORT_DEFAULT = 8554
        /** The port Blue Iris tries for ONVIF when it inspects a camera, so its search finds the tablet as it is. */
        const val STREAM_HTTP_PORT_DEFAULT = 8999
        /** The default before that; a tablet still on it moves to the new one once. */
        const val STREAM_HTTP_PORT_OLD_DEFAULT = 8080
        /** Ports below 1024 are reserved for the system on Android. */
        const val STREAM_PORT_MIN = 1024
        const val STREAM_PORT_MAX = 65_535
        const val STREAM_PATH_DEFAULT = "live"
        const val STREAM_FPS_MIN = 5
        const val STREAM_FPS_MAX = 30
        const val STREAM_FPS_DEFAULT = 15
        const val STREAM_BITRATE_MIN = 250
        const val STREAM_BITRATE_MAX = 8000
        const val STREAM_BITRATE_DEFAULT = 1500
        /** 23:00 and 6:00, in minutes after midnight. */
        const val POWER_SAVE_START_DEFAULT = 23 * 60
        const val POWER_SAVE_END_DEFAULT = 6 * 60
        const val MINUTE_OF_DAY_MAX = 24 * 60 - 1
        const val POWER_SAVE_BATTERY_MIN = 5
        const val POWER_SAVE_BATTERY_MAX = 95
        const val POWER_SAVE_BATTERY_DEFAULT = 30
        const val POWER_SAVE_BRIGHTNESS_DEFAULT = 20
        const val POWER_SAVE_SCREEN_OFF_MIN = 5
        const val POWER_SAVE_SCREEN_OFF_MAX = 3600
        const val POWER_SAVE_SCREEN_OFF_DEFAULT = 30

        /** `http://host:8123/lovelace/0` -> `http://host:8123`; "" when it isn't a URL. */
        fun originOf(url: String): String = runCatching {
            val u = URI(url.trim())
            if (u.scheme == null || u.host == null) return ""
            buildString {
                append(u.scheme).append("://").append(u.host)
                if (u.port > 0) append(':').append(u.port)
            }
        }.getOrDefault("")

        fun hostOf(url: String): String = runCatching { URI(url.trim()).host ?: "" }.getOrDefault("")
    }
}

/** Settings in SharedPreferences, exposed as a [StateFlow] so every part of the app follows changes at once. */
class SettingsStore(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<KioskSettings> = _settings.asStateFlow()

    init {
        if (_settings.value.deviceId.isBlank()) update { it.copy(deviceId = newDeviceId()) }
    }

    @Synchronized
    fun update(change: (KioskSettings) -> KioskSettings) {
        val current = _settings.value
        val normalized = change(current).normalized()
        // A device id that normalizes to nothing keeps the previous one: topics and unique ids need it.
        val next = if (normalized.deviceId.isBlank()) normalized.copy(deviceId = current.deviceId) else normalized
        save(next)
        _settings.value = next
    }

    /** The settings exactly as they are stored (key to String, Int, Boolean or Float): what a backup holds. */
    @Synchronized
    fun stored(): Map<String, Any?> = HashMap(prefs.all)

    /**
     * Puts back [values] from a backup and returns how many were applied. A value only replaces a setting this version
     * stores, and only with the same type, so a damaged or foreign file can't leave something unreadable behind;
     * keys for which [skip] is true (the secrets) and settings the backup doesn't have stay as they are. Everything is
     * clamped to its range as usual.
     */
    @Synchronized
    fun restore(values: Map<String, Any>, skip: (String) -> Boolean): Int {
        val current = _settings.value
        save(current) // every setting is stored now, so each key's type is known
        val known = prefs.all
        val accepted = values.filter { (key, value) -> !skip(key) && known[key]?.javaClass == value.javaClass }
        prefs.edit {
            accepted.forEach { (key, value) ->
                when (value) {
                    is String -> putString(key, value)
                    is Int -> putInt(key, value)
                    is Boolean -> putBoolean(key, value)
                    is Float -> putFloat(key, value)
                }
            }
        }
        val loaded = load()
        val next = if (loaded.deviceId.isBlank()) loaded.copy(deviceId = current.deviceId) else loaded
        save(next)
        _settings.value = next
        return accepted.size
    }

    private fun load(): KioskSettings = with(prefs) {
        val d = KioskSettings()
        KioskSettings(
            startUrl = getString(K_START_URL, d.startUrl) ?: d.startUrl,
            screenBrightness = getInt(K_SCREEN_BRIGHTNESS, d.screenBrightness),
            autoBrightness = getBoolean(K_AUTO_BRIGHTNESS, d.autoBrightness),
            screensaverAfterSec = getInt(K_SCREENSAVER_AFTER, d.screensaverAfterSec),
            screensaverBrightness = getInt(K_SCREENSAVER_BRIGHTNESS, d.screensaverBrightness),
            screensaverClock = getBoolean(K_SCREENSAVER_CLOCK, d.screensaverClock),
            screenOffAfterSec = getInt(K_SCREEN_OFF_AFTER, d.screenOffAfterSec),
            screenOffMode = enum(getString(K_SCREEN_OFF_MODE, null), d.screenOffMode),
            motionDetection = getBoolean(K_MOTION, d.motionDetection),
            motionSensitivity = enum(getString(K_MOTION_SENSITIVITY, null), d.motionSensitivity),
            wakeOnLightChange = getBoolean(K_WAKE_ON_LIGHT, d.wakeOnLightChange),
            lightChangeThreshold = getFloat(K_LIGHT_THRESHOLD, d.lightChangeThreshold),
            soundDetection = getBoolean(K_SOUND, d.soundDetection),
            soundThreshold = getInt(K_SOUND_THRESHOLD, d.soundThreshold),
            motionSensor = getBoolean(K_MOTION_SENSOR, d.motionSensor),
            soundSensor = getBoolean(K_SOUND_SENSOR, d.soundSensor),
            cameraSnapshots = getBoolean(K_CAMERA_SNAPSHOTS, d.cameraSnapshots),
            speechSource = enum(getString(K_SPEECH_SOURCE, null), d.speechSource),
            tabletTtsEngine = getString(K_TABLET_TTS_ENGINE, d.tabletTtsEngine) ?: d.tabletTtsEngine,
            tabletTtsVoice = getString(K_TABLET_TTS_VOICE, d.tabletTtsVoice) ?: d.tabletTtsVoice,
            tabletTtsRate = getFloat(K_TABLET_TTS_RATE, d.tabletTtsRate),
            tabletTtsPitch = getFloat(K_TABLET_TTS_PITCH, d.tabletTtsPitch),
            haUrl = getString(K_HA_URL, d.haUrl) ?: d.haUrl,
            haToken = getString(K_HA_TOKEN, d.haToken) ?: d.haToken,
            ttsEngine = getString(K_TTS_ENGINE, d.ttsEngine) ?: d.ttsEngine,
            ttsLanguage = getString(K_TTS_LANGUAGE, d.ttsLanguage) ?: d.ttsLanguage,
            ttsVoice = getString(K_TTS_VOICE, d.ttsVoice) ?: d.ttsVoice,
            mqttEnabled = getBoolean(K_MQTT_ENABLED, d.mqttEnabled),
            mqttHost = getString(K_MQTT_HOST, d.mqttHost) ?: d.mqttHost,
            mqttPort = getInt(K_MQTT_PORT, d.mqttPort),
            mqttUser = getString(K_MQTT_USER, d.mqttUser) ?: d.mqttUser,
            mqttPassword = getString(K_MQTT_PASSWORD, d.mqttPassword) ?: d.mqttPassword,
            deviceId = getString(K_DEVICE_ID, d.deviceId) ?: d.deviceId,
            deviceName = getString(K_DEVICE_NAME, d.deviceName) ?: d.deviceName,
            kioskMode = getBoolean(K_KIOSK, d.kioskMode),
            settingsPin = getString(K_PIN, d.settingsPin) ?: d.settingsPin,
            settingsTapX = getFloat(K_TAP_X, d.settingsTapX),
            settingsTapY = getFloat(K_TAP_Y, d.settingsTapY),
            settingsTaps = getInt(K_TAPS, d.settingsTaps),
            updateUrl = getString(K_UPDATE_URL, d.updateUrl) ?: d.updateUrl,
            setupDone = getBoolean(K_SETUP_DONE, d.setupDone),
            streamEnabled = getBoolean(K_STREAM, d.streamEnabled),
            streamPort = getInt(K_STREAM_PORT, d.streamPort),
            streamPath = getString(K_STREAM_PATH, d.streamPath) ?: d.streamPath,
            streamUser = getString(K_STREAM_USER, d.streamUser) ?: d.streamUser,
            streamPassword = getString(K_STREAM_PASSWORD, d.streamPassword) ?: d.streamPassword,
            streamResolution = enum(getString(K_STREAM_RESOLUTION, null), d.streamResolution),
            streamFps = getInt(K_STREAM_FPS, d.streamFps),
            streamBitrateKbps = getInt(K_STREAM_BITRATE, d.streamBitrateKbps),
            streamLens = enum(getString(K_STREAM_LENS, null), d.streamLens),
            streamAudio = getBoolean(K_STREAM_AUDIO, d.streamAudio),
            streamHttpPort = getInt(K_STREAM_HTTP_PORT, d.streamHttpPort).let {
                if (it == KioskSettings.STREAM_HTTP_PORT_OLD_DEFAULT && !getBoolean(K_STREAM_HTTP_PORT_MOVED, false)) d.streamHttpPort else it
            },
            streamOnvif = getBoolean(K_STREAM_ONVIF, d.streamOnvif),
            powerSaving = getBoolean(K_POWER_SAVING, d.powerSaving),
            powerSaveSchedule = getBoolean(K_POWER_SCHEDULE, d.powerSaveSchedule),
            powerSaveStartMin = getInt(K_POWER_START, d.powerSaveStartMin),
            powerSaveEndMin = getInt(K_POWER_END, d.powerSaveEndMin),
            powerSaveOnBattery = getBoolean(K_POWER_ON_BATTERY, d.powerSaveOnBattery),
            powerSaveLowBattery = getBoolean(K_POWER_LOW_BATTERY, d.powerSaveLowBattery),
            powerSaveBatteryLevel = getInt(K_POWER_BATTERY_LEVEL, d.powerSaveBatteryLevel),
            powerSaveScreen = getBoolean(K_POWER_SCREEN, d.powerSaveScreen),
            powerSaveBrightness = getInt(K_POWER_BRIGHTNESS, d.powerSaveBrightness),
            powerSaveScreenOffSec = getInt(K_POWER_SCREEN_OFF, d.powerSaveScreenOffSec),
            powerSaveStream = getBoolean(K_POWER_STREAM, d.powerSaveStream),
            powerSaveMotion = getBoolean(K_POWER_MOTION, d.powerSaveMotion),
            powerSaveSound = getBoolean(K_POWER_SOUND, d.powerSaveSound),
            powerSaveReporting = getBoolean(K_POWER_REPORTING, d.powerSaveReporting),
        ).normalized()
    }

    private fun save(s: KioskSettings) = prefs.edit {
        putString(K_START_URL, s.startUrl)
        putInt(K_SCREEN_BRIGHTNESS, s.screenBrightness)
        putBoolean(K_AUTO_BRIGHTNESS, s.autoBrightness)
        putInt(K_SCREENSAVER_AFTER, s.screensaverAfterSec)
        putInt(K_SCREENSAVER_BRIGHTNESS, s.screensaverBrightness)
        putBoolean(K_SCREENSAVER_CLOCK, s.screensaverClock)
        putInt(K_SCREEN_OFF_AFTER, s.screenOffAfterSec)
        putString(K_SCREEN_OFF_MODE, s.screenOffMode.name)
        putBoolean(K_MOTION, s.motionDetection)
        putString(K_MOTION_SENSITIVITY, s.motionSensitivity.name)
        putBoolean(K_WAKE_ON_LIGHT, s.wakeOnLightChange)
        putFloat(K_LIGHT_THRESHOLD, s.lightChangeThreshold)
        putBoolean(K_SOUND, s.soundDetection)
        putInt(K_SOUND_THRESHOLD, s.soundThreshold)
        putBoolean(K_MOTION_SENSOR, s.motionSensor)
        putBoolean(K_SOUND_SENSOR, s.soundSensor)
        putBoolean(K_CAMERA_SNAPSHOTS, s.cameraSnapshots)
        putString(K_SPEECH_SOURCE, s.speechSource.name)
        putString(K_TABLET_TTS_ENGINE, s.tabletTtsEngine)
        putString(K_TABLET_TTS_VOICE, s.tabletTtsVoice)
        putFloat(K_TABLET_TTS_RATE, s.tabletTtsRate)
        putFloat(K_TABLET_TTS_PITCH, s.tabletTtsPitch)
        putString(K_HA_URL, s.haUrl)
        putString(K_HA_TOKEN, s.haToken)
        putString(K_TTS_ENGINE, s.ttsEngine)
        putString(K_TTS_LANGUAGE, s.ttsLanguage)
        putString(K_TTS_VOICE, s.ttsVoice)
        putBoolean(K_MQTT_ENABLED, s.mqttEnabled)
        putString(K_MQTT_HOST, s.mqttHost)
        putInt(K_MQTT_PORT, s.mqttPort)
        putString(K_MQTT_USER, s.mqttUser)
        putString(K_MQTT_PASSWORD, s.mqttPassword)
        putString(K_DEVICE_ID, s.deviceId)
        putString(K_DEVICE_NAME, s.deviceName)
        putBoolean(K_KIOSK, s.kioskMode)
        putString(K_PIN, s.settingsPin)
        putFloat(K_TAP_X, s.settingsTapX)
        putFloat(K_TAP_Y, s.settingsTapY)
        putInt(K_TAPS, s.settingsTaps)
        putString(K_UPDATE_URL, s.updateUrl)
        putBoolean(K_SETUP_DONE, s.setupDone)
        putBoolean(K_STREAM, s.streamEnabled)
        putInt(K_STREAM_PORT, s.streamPort)
        putString(K_STREAM_PATH, s.streamPath)
        putString(K_STREAM_USER, s.streamUser)
        putString(K_STREAM_PASSWORD, s.streamPassword)
        putString(K_STREAM_RESOLUTION, s.streamResolution.name)
        putInt(K_STREAM_FPS, s.streamFps)
        putInt(K_STREAM_BITRATE, s.streamBitrateKbps)
        putString(K_STREAM_LENS, s.streamLens.name)
        putBoolean(K_STREAM_AUDIO, s.streamAudio)
        putInt(K_STREAM_HTTP_PORT, s.streamHttpPort)
        putBoolean(K_STREAM_HTTP_PORT_MOVED, true) // from here on, 8080 is someone's own choice
        putBoolean(K_STREAM_ONVIF, s.streamOnvif)
        putBoolean(K_POWER_SAVING, s.powerSaving)
        putBoolean(K_POWER_SCHEDULE, s.powerSaveSchedule)
        putInt(K_POWER_START, s.powerSaveStartMin)
        putInt(K_POWER_END, s.powerSaveEndMin)
        putBoolean(K_POWER_ON_BATTERY, s.powerSaveOnBattery)
        putBoolean(K_POWER_LOW_BATTERY, s.powerSaveLowBattery)
        putInt(K_POWER_BATTERY_LEVEL, s.powerSaveBatteryLevel)
        putBoolean(K_POWER_SCREEN, s.powerSaveScreen)
        putInt(K_POWER_BRIGHTNESS, s.powerSaveBrightness)
        putInt(K_POWER_SCREEN_OFF, s.powerSaveScreenOffSec)
        putBoolean(K_POWER_STREAM, s.powerSaveStream)
        putBoolean(K_POWER_MOTION, s.powerSaveMotion)
        putBoolean(K_POWER_SOUND, s.powerSaveSound)
        putBoolean(K_POWER_REPORTING, s.powerSaveReporting)
    }

    private inline fun <reified E : Enum<E>> enum(name: String?, default: E): E =
        enumValues<E>().firstOrNull { it.name == name } ?: default

    companion object {
        private const val K_START_URL = "startUrl"
        private const val K_SCREEN_BRIGHTNESS = "screenBrightnessPct"
        private const val K_AUTO_BRIGHTNESS = "autoBrightness"
        private const val K_SCREENSAVER_AFTER = "screensaverAfterSec"
        private const val K_SCREENSAVER_BRIGHTNESS = "screensaverBrightnessPct"
        private const val K_SCREENSAVER_CLOCK = "screensaverClock"
        private const val K_SCREEN_OFF_AFTER = "screenOffAfterSec"
        private const val K_SCREEN_OFF_MODE = "screenOffMode"
        private const val K_MOTION = "motionDetection"
        private const val K_MOTION_SENSITIVITY = "motionSensitivity"
        private const val K_WAKE_ON_LIGHT = "wakeOnLightChange"
        private const val K_LIGHT_THRESHOLD = "lightChangeThresholdStops"
        private const val K_SOUND = "soundDetection"
        private const val K_SOUND_THRESHOLD = "soundThresholdDb"
        private const val K_MOTION_SENSOR = "motionSensor"
        private const val K_SOUND_SENSOR = "soundSensor"
        private const val K_CAMERA_SNAPSHOTS = "cameraSnapshots"
        private const val K_SPEECH_SOURCE = "speechSource"
        private const val K_TABLET_TTS_ENGINE = "tabletTtsEngine"
        private const val K_TABLET_TTS_VOICE = "tabletTtsVoice"
        private const val K_TABLET_TTS_RATE = "tabletTtsRate"
        private const val K_TABLET_TTS_PITCH = "tabletTtsPitch"
        private const val K_HA_URL = "haUrl"
        private const val K_HA_TOKEN = "haToken"
        private const val K_TTS_ENGINE = "ttsEngine"
        private const val K_TTS_LANGUAGE = "ttsLanguage"
        private const val K_TTS_VOICE = "ttsVoice"
        private const val K_MQTT_ENABLED = "mqttEnabled"
        private const val K_MQTT_HOST = "mqttHost"
        private const val K_MQTT_PORT = "mqttPort"
        private const val K_MQTT_USER = "mqttUser"
        private const val K_MQTT_PASSWORD = "mqttPassword"
        private const val K_DEVICE_ID = "deviceId"
        private const val K_DEVICE_NAME = "deviceName"
        private const val K_KIOSK = "kioskMode"
        private const val K_PIN = "settingsPin"
        private const val K_TAP_X = "settingsTapX"
        private const val K_TAP_Y = "settingsTapY"
        private const val K_TAPS = "settingsTaps"
        private const val K_UPDATE_URL = "updateUrl"
        private const val K_SETUP_DONE = "setupDone"
        private const val K_STREAM = "streamEnabled"
        private const val K_STREAM_PORT = "streamPort"
        private const val K_STREAM_PATH = "streamPath"
        private const val K_STREAM_USER = "streamUser"
        private const val K_STREAM_PASSWORD = "streamPassword"
        private const val K_STREAM_RESOLUTION = "streamResolution"
        private const val K_STREAM_FPS = "streamFps"
        private const val K_STREAM_BITRATE = "streamBitrateKbps"
        private const val K_STREAM_LENS = "streamLens"
        private const val K_STREAM_AUDIO = "streamAudio"
        private const val K_STREAM_HTTP_PORT = "streamHttpPort"
        private const val K_STREAM_HTTP_PORT_MOVED = "streamHttpPortMoved"
        private const val K_STREAM_ONVIF = "streamOnvif"
        private const val K_POWER_SAVING = "powerSaving"
        private const val K_POWER_SCHEDULE = "powerSaveSchedule"
        private const val K_POWER_START = "powerSaveStartMin"
        private const val K_POWER_END = "powerSaveEndMin"
        private const val K_POWER_ON_BATTERY = "powerSaveOnBattery"
        private const val K_POWER_LOW_BATTERY = "powerSaveLowBattery"
        private const val K_POWER_BATTERY_LEVEL = "powerSaveBatteryLevelPct"
        private const val K_POWER_SCREEN = "powerSaveScreen"
        private const val K_POWER_BRIGHTNESS = "powerSaveBrightnessPct"
        private const val K_POWER_SCREEN_OFF = "powerSaveScreenOffSec"
        private const val K_POWER_STREAM = "powerSaveStream"
        private const val K_POWER_MOTION = "powerSaveMotion"
        private const val K_POWER_SOUND = "powerSaveSound"
        private const val K_POWER_REPORTING = "powerSaveReporting"

        /** Clamps every value to its range so a bad command can't store nonsense. */
        fun KioskSettings.normalized(): KioskSettings = copy(
            startUrl = startUrl.trim(),
            screenBrightness = screenBrightness.coerceIn(0, 100),
            screensaverAfterSec = screensaverAfterSec.coerceIn(0, 86_400),
            screensaverBrightness = screensaverBrightness.coerceIn(0, 100),
            screenOffAfterSec = screenOffAfterSec.coerceIn(0, 86_400),
            soundThreshold = soundThreshold.coerceIn(KioskSettings.SOUND_THRESHOLD_MIN, KioskSettings.SOUND_THRESHOLD_MAX),
            lightChangeThreshold = lightChangeThreshold.takeIf { it.isFinite() }
                ?.coerceIn(KioskSettings.LIGHT_THRESHOLD_MIN, KioskSettings.LIGHT_THRESHOLD_MAX) ?: KioskSettings.LIGHT_THRESHOLD_DEFAULT,
            tabletTtsEngine = tabletTtsEngine.trim(),
            tabletTtsVoice = tabletTtsVoice.trim(),
            tabletTtsRate = tabletTtsRate.coerceIn(0.5f, 2f),
            tabletTtsPitch = tabletTtsPitch.coerceIn(0.5f, 2f),
            haUrl = haUrl.trim().trimEnd('/'),
            haToken = haToken.trim(),
            ttsEngine = ttsEngine.trim(),
            ttsLanguage = ttsLanguage.trim(),
            ttsVoice = ttsVoice.trim(),
            mqttHost = mqttHost.trim(),
            mqttPort = if (mqttPort in 1..65_535) mqttPort else 1883,
            mqttUser = mqttUser.trim(),
            // Home Assistant's discovery object id allows [a-zA-Z0-9_-] only, so no Unicode letters.
            deviceId = deviceId.trim().lowercase().filter { it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-' },
            deviceName = deviceName.trim(),
            settingsPin = settingsPin.filter { it.isDigit() }.take(8),
            // A position that isn't a number falls back to the top-left corner.
            settingsTapX = settingsTapX.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f,
            settingsTapY = settingsTapY.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f,
            settingsTaps = settingsTaps.coerceIn(KioskSettings.SETTINGS_TAPS_MIN, KioskSettings.SETTINGS_TAPS_MAX),
            updateUrl = updateUrl.trim(),
            streamPort = streamPort.takeIf { it in KioskSettings.STREAM_PORT_MIN..KioskSettings.STREAM_PORT_MAX } ?: KioskSettings.STREAM_PORT_DEFAULT,
            // Letters, digits and a few signs only: the path is typed into recorders and must survive every one of them.
            streamPath = streamPath.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "_-./" }.trim('/')
                .ifEmpty { KioskSettings.STREAM_PATH_DEFAULT },
            // No colon (it ends the name in a Basic login), no quotes or spaces (they break a Digest one).
            streamUser = streamUser.filter { !it.isWhitespace() && it !in ":\"\\" },
            streamFps = streamFps.coerceIn(KioskSettings.STREAM_FPS_MIN, KioskSettings.STREAM_FPS_MAX),
            streamBitrateKbps = streamBitrateKbps.coerceIn(KioskSettings.STREAM_BITRATE_MIN, KioskSettings.STREAM_BITRATE_MAX),
            powerSaveStartMin = powerSaveStartMin.coerceIn(0, KioskSettings.MINUTE_OF_DAY_MAX),
            powerSaveEndMin = powerSaveEndMin.coerceIn(0, KioskSettings.MINUTE_OF_DAY_MAX),
            powerSaveBatteryLevel = powerSaveBatteryLevel.coerceIn(KioskSettings.POWER_SAVE_BATTERY_MIN, KioskSettings.POWER_SAVE_BATTERY_MAX),
            powerSaveBrightness = powerSaveBrightness.coerceIn(0, 100),
            powerSaveScreenOffSec = powerSaveScreenOffSec.coerceIn(KioskSettings.POWER_SAVE_SCREEN_OFF_MIN, KioskSettings.POWER_SAVE_SCREEN_OFF_MAX),
        ).let { s ->
            // 0 switches the pictures over HTTP off; otherwise a port of its own.
            val http = s.streamHttpPort
            val ok = http == 0 || (http in KioskSettings.STREAM_PORT_MIN..KioskSettings.STREAM_PORT_MAX && http != s.streamPort)
            if (ok) s else s.copy(streamHttpPort = if (s.streamPort == KioskSettings.STREAM_HTTP_PORT_DEFAULT) KioskSettings.STREAM_HTTP_PORT_DEFAULT + 1 else KioskSettings.STREAM_HTTP_PORT_DEFAULT)
        }

        /** Eight hex characters: short enough for topics and entity ids, unique enough for a house. */
        fun newDeviceId(random: SecureRandom = SecureRandom()): String = "%08x".format(random.nextInt())
    }
}
