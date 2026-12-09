package io.nonfinite.faceplate.ha

import io.nonfinite.faceplate.data.KioskSettings
import io.nonfinite.faceplate.data.ScreenOffMode
import io.nonfinite.faceplate.data.Sensitivity
import io.nonfinite.faceplate.data.SpeechSource
import io.nonfinite.faceplate.data.StreamLens
import io.nonfinite.faceplate.data.StreamResolution
import io.nonfinite.faceplate.power.PowerSaving
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.roundToInt

/**
 * A setting Home Assistant can read and change: a switch, a number, a select or a text entity in the device's
 * Configuration section. [key] is the last part of the unique id, the state JSON key and the command topic.
 */
sealed class SettingEntity(val key: String, val name: String, val icon: String) {
    /** The value as the state JSON carries it. */
    abstract fun state(s: KioskSettings): JsonElement

    /** What a message on the command topic means. */
    abstract fun parse(payload: String): Command

    /** The settings with [command] applied, or null when the command doesn't fit this entity. */
    abstract fun apply(s: KioskSettings, command: Command): KioskSettings?

    class Toggle(
        key: String, name: String, icon: String,
        val get: (KioskSettings) -> Boolean,
        val set: (KioskSettings, Boolean) -> KioskSettings,
    ) : SettingEntity(key, name, icon) {
        override fun state(s: KioskSettings) = JsonPrimitive(if (get(s)) Discovery.PAYLOAD_ON else Discovery.PAYLOAD_OFF)

        override fun parse(payload: String): Command = when (payload.trim().uppercase()) {
            Discovery.PAYLOAD_ON, "TRUE", "1" -> Command.Switch(key, true)
            Discovery.PAYLOAD_OFF, "FALSE", "0" -> Command.Switch(key, false)
            else -> Command.Unknown(key, payload)
        }

        override fun apply(s: KioskSettings, command: Command) = (command as? Command.Switch)?.let { set(s, it.on) }
    }

    class Range(
        key: String, name: String, icon: String,
        val min: Double, val max: Double, val step: Double, val unit: String?,
        val get: (KioskSettings) -> Double,
        val set: (KioskSettings, Double) -> KioskSettings,
    ) : SettingEntity(key, name, icon) {
        // Two decimals: a float such as 1.1 would otherwise show up as 1.100000023841858.
        override fun state(s: KioskSettings) = JsonPrimitive((get(s) * 100).roundToInt() / 100.0)

        override fun parse(payload: String): Command =
            payload.trim().toDoubleOrNull()?.takeIf { it.isFinite() }?.let { Command.Number(key, it) } ?: Command.Unknown(key, payload)

        override fun apply(s: KioskSettings, command: Command) = (command as? Command.Number)?.let { set(s, it.value.coerceIn(min, max)) }
    }

    /** One of a few named options; Home Assistant shows and sends the option's label. */
    class Choice(
        key: String, name: String, icon: String,
        val options: List<String>,
        val get: (KioskSettings) -> String,
        /** Null when the text isn't one of the options. */
        val set: (KioskSettings, String) -> KioskSettings?,
    ) : SettingEntity(key, name, icon) {
        override fun state(s: KioskSettings) = JsonPrimitive(get(s))
        override fun parse(payload: String): Command = Command.Text(key, payload.trim())
        override fun apply(s: KioskSettings, command: Command) = (command as? Command.Text)?.let { set(s, it.text) }
    }

    class Line(
        key: String, name: String, icon: String,
        val get: (KioskSettings) -> String,
        /** Null when the text isn't acceptable (the setting stays as it is). */
        val set: (KioskSettings, String) -> KioskSettings?,
    ) : SettingEntity(key, name, icon) {
        override fun state(s: KioskSettings) = JsonPrimitive(get(s).take(Discovery.TEXT_MAX))
        override fun parse(payload: String): Command = Command.Text(key, payload.trim())
        override fun apply(s: KioskSettings, command: Command) = (command as? Command.Text)?.let { set(s, it.text) }
    }
}

/**
 * The settings Home Assistant edits, besides the ones [Discovery] has always had (brightness, the timers, wake on
 * movement and sound, kiosk mode). Changes go through the same settings store as the tablet's own settings page, so
 * both sides always show the same values.
 *
 * Left out on purpose: the settings PIN, the Home Assistant token, the MQTT password and the camera stream's user
 * name and password (secrets never travel over MQTT), and the MQTT link's own switch, broker, port, user and device
 * id (changing those over the link would cut it, with no way back from Home Assistant).
 */
object SettingEntities {
    private inline fun <reified E : Enum<E>> choice(
        key: String, name: String, icon: String,
        crossinline label: (E) -> String,
        crossinline get: (KioskSettings) -> E,
        crossinline set: (KioskSettings, E) -> KioskSettings,
    ): SettingEntity.Choice {
        val values = enumValues<E>()
        return SettingEntity.Choice(
            key, name, icon,
            options = values.map { label(it) },
            get = { label(get(it)) },
            // The label as Home Assistant sends it; the enum's own name is accepted too (hand-written automations).
            set = { s, text -> values.firstOrNull { label(it).equals(text, ignoreCase = true) || it.name.equals(text, ignoreCase = true) }?.let { set(s, it) } },
        )
    }

    private fun isPageUrl(text: String) = text.isEmpty() || text.startsWith("http://") || text.startsWith("https://")

    val ALL: List<SettingEntity> = listOf(
        // The page
        SettingEntity.Line("start_url", "Start page address", "mdi:home-edit", { it.startUrl }) { s, v ->
            if (isPageUrl(v)) s.copy(startUrl = v, setupDone = s.setupDone || v.isNotEmpty()) else null
        },
        // Screen
        SettingEntity.Toggle("auto_brightness", "Auto brightness", "mdi:brightness-auto", { it.autoBrightness }) { s, v -> s.copy(autoBrightness = v) },
        SettingEntity.Toggle("screensaver_clock", "Screensaver clock", "mdi:clock-outline", { it.screensaverClock }) { s, v -> s.copy(screensaverClock = v) },
        choice<ScreenOffMode>("screen_off_mode", "Screen off mode", "mdi:monitor-off", { it.label }, { it.screenOffMode }) { s, v -> s.copy(screenOffMode = v) },
        // Wake
        choice<Sensitivity>("motion_sensitivity", "Movement sensitivity", "mdi:motion-sensor", { it.label }, { it.motionSensitivity }) { s, v -> s.copy(motionSensitivity = v) },
        SettingEntity.Toggle("wake_on_light", "Wake on light change", "mdi:lightbulb-on-outline", { it.wakeOnLightChange }) { s, v -> s.copy(wakeOnLightChange = v) },
        SettingEntity.Range(
            "light_threshold", "Light change threshold", "mdi:lightbulb-on-outline",
            KioskSettings.LIGHT_THRESHOLD_MIN.toDouble(), KioskSettings.LIGHT_THRESHOLD_MAX.toDouble(), 0.1, null,
            { it.lightChangeThreshold.toDouble() },
        ) { s, v -> s.copy(lightChangeThreshold = v.toFloat()) },
        // Sensors for Home Assistant
        SettingEntity.Toggle("motion_sensor", "Motion sensing", "mdi:motion-sensor", { it.motionSensor }) { s, v -> s.copy(motionSensor = v) },
        SettingEntity.Toggle("sound_sensor", "Sound sensing", "mdi:microphone-outline", { it.soundSensor }) { s, v -> s.copy(soundSensor = v) },
        SettingEntity.Toggle("camera_snapshots", "Camera pictures", "mdi:camera-front", { it.cameraSnapshots }) { s, v -> s.copy(cameraSnapshots = v) },
        // Camera stream (the tablet as a network camera). It only runs once a user name and password are set on the tablet.
        SettingEntity.Toggle("camera_stream", "Camera stream", "mdi:cctv", { it.streamEnabled }) { s, v -> s.copy(streamEnabled = v) },
        SettingEntity.Toggle("stream_audio", "Camera stream sound", "mdi:microphone", { it.streamAudio }) { s, v -> s.copy(streamAudio = v) },
        choice<StreamResolution>("stream_resolution", "Camera stream picture size", "mdi:aspect-ratio", { it.label }, { it.streamResolution }) { s, v -> s.copy(streamResolution = v) },
        choice<StreamLens>("stream_lens", "Camera stream camera", "mdi:camera-flip", { it.label }, { it.streamLens }) { s, v -> s.copy(streamLens = v) },
        SettingEntity.Range(
            "stream_fps", "Camera stream frame rate", "mdi:filmstrip",
            KioskSettings.STREAM_FPS_MIN.toDouble(), KioskSettings.STREAM_FPS_MAX.toDouble(), 1.0, "fps",
            { it.streamFps.toDouble() },
        ) { s, v -> s.copy(streamFps = v.roundToInt()) },
        SettingEntity.Range(
            "stream_bitrate", "Camera stream bit rate", "mdi:speedometer",
            KioskSettings.STREAM_BITRATE_MIN.toDouble(), KioskSettings.STREAM_BITRATE_MAX.toDouble(), 50.0, "kbit/s",
            { it.streamBitrateKbps.toDouble() },
        ) { s, v -> s.copy(streamBitrateKbps = v.roundToInt()) },
        SettingEntity.Range(
            "stream_port", "Camera stream port", "mdi:lan",
            KioskSettings.STREAM_PORT_MIN.toDouble(), KioskSettings.STREAM_PORT_MAX.toDouble(), 1.0, null,
            { it.streamPort.toDouble() },
        ) { s, v -> s.copy(streamPort = v.roundToInt()) },
        SettingEntity.Range(
            "stream_http_port", "Camera pictures port", "mdi:lan",
            0.0, KioskSettings.STREAM_PORT_MAX.toDouble(), 1.0, null,
            { it.streamHttpPort.toDouble() },
        ) { s, v -> s.copy(streamHttpPort = v.roundToInt()) },
        SettingEntity.Toggle("stream_onvif", "Camera stream ONVIF", "mdi:radar", { it.streamOnvif }) { s, v -> s.copy(streamOnvif = v) },
        SettingEntity.Line("stream_path", "Camera stream path", "mdi:link-variant", { it.streamPath }) { s, v -> if (v.isEmpty()) null else s.copy(streamPath = v) },
        // Power saving: the switch, what else starts it, and what it turns down while it is active.
        SettingEntity.Toggle("power_saving", "Power saving", "mdi:leaf", { it.powerSaving }) { s, v -> s.copy(powerSaving = v) },
        SettingEntity.Toggle("power_saving_schedule", "Power saving on a schedule", "mdi:calendar-clock", { it.powerSaveSchedule }) { s, v -> s.copy(powerSaveSchedule = v) },
        // A time of day as text (23:00): MQTT has no time entity.
        SettingEntity.Line("power_saving_start", "Power saving starts at", "mdi:clock-start", { PowerSaving.formatTime(it.powerSaveStartMin) }) { s, v ->
            PowerSaving.parseTime(v)?.let { s.copy(powerSaveStartMin = it) }
        },
        SettingEntity.Line("power_saving_end", "Power saving ends at", "mdi:clock-end", { PowerSaving.formatTime(it.powerSaveEndMin) }) { s, v ->
            PowerSaving.parseTime(v)?.let { s.copy(powerSaveEndMin = it) }
        },
        SettingEntity.Toggle("power_saving_on_battery", "Power saving on battery", "mdi:power-plug-off", { it.powerSaveOnBattery }) { s, v -> s.copy(powerSaveOnBattery = v) },
        SettingEntity.Toggle("power_saving_low_battery", "Power saving on low battery", "mdi:battery-low", { it.powerSaveLowBattery }) { s, v -> s.copy(powerSaveLowBattery = v) },
        SettingEntity.Range(
            "power_saving_battery_level", "Power saving battery level", "mdi:battery-low",
            KioskSettings.POWER_SAVE_BATTERY_MIN.toDouble(), KioskSettings.POWER_SAVE_BATTERY_MAX.toDouble(), 1.0, "%",
            { it.powerSaveBatteryLevel.toDouble() },
        ) { s, v -> s.copy(powerSaveBatteryLevel = v.roundToInt()) },
        SettingEntity.Toggle("power_saving_screen", "Power saving dims the screen", "mdi:brightness-4", { it.powerSaveScreen }) { s, v -> s.copy(powerSaveScreen = v) },
        SettingEntity.Range("power_saving_brightness", "Power saving brightness", "mdi:brightness-4", 0.0, 100.0, 1.0, "%", { it.powerSaveBrightness.toDouble() }) { s, v ->
            s.copy(powerSaveBrightness = v.roundToInt())
        },
        SettingEntity.Range(
            "power_saving_screen_off", "Power saving screen off timer", "mdi:timer-off-outline",
            KioskSettings.POWER_SAVE_SCREEN_OFF_MIN.toDouble(), KioskSettings.POWER_SAVE_SCREEN_OFF_MAX.toDouble(), 1.0, "s",
            { it.powerSaveScreenOffSec.toDouble() },
        ) { s, v -> s.copy(powerSaveScreenOffSec = v.roundToInt()) },
        SettingEntity.Toggle("power_saving_stream", "Power saving pauses the camera stream", "mdi:cctv-off", { it.powerSaveStream }) { s, v -> s.copy(powerSaveStream = v) },
        SettingEntity.Toggle("power_saving_motion", "Power saving pauses movement detection", "mdi:motion-sensor-off", { it.powerSaveMotion }) { s, v -> s.copy(powerSaveMotion = v) },
        SettingEntity.Toggle("power_saving_sound", "Power saving pauses sound detection", "mdi:microphone-off", { it.powerSaveSound }) { s, v -> s.copy(powerSaveSound = v) },
        SettingEntity.Toggle("power_saving_reporting", "Power saving slows reporting", "mdi:timer-sand", { it.powerSaveReporting }) { s, v -> s.copy(powerSaveReporting = v) },
        // Speech
        choice<SpeechSource>("speech_source", "Speech source", "mdi:account-voice", { it.label }, { it.speechSource }) { s, v -> s.copy(speechSource = v) },
        SettingEntity.Line("tts_engine", "Home Assistant speech engine", "mdi:account-voice", { it.ttsEngine }) { s, v -> s.copy(ttsEngine = v) },
        SettingEntity.Line("tts_voice", "Home Assistant voice", "mdi:account-voice", { it.ttsVoice }) { s, v -> s.copy(ttsVoice = v) },
        SettingEntity.Line("tts_language", "Speech language", "mdi:translate", { it.ttsLanguage }) { s, v -> s.copy(ttsLanguage = v) },
        SettingEntity.Line("tablet_tts_engine", "Tablet speech engine", "mdi:tablet", { it.tabletTtsEngine }) { s, v -> s.copy(tabletTtsEngine = v) },
        SettingEntity.Line("tablet_tts_voice", "Tablet voice", "mdi:tablet", { it.tabletTtsVoice }) { s, v -> s.copy(tabletTtsVoice = v) },
        SettingEntity.Range("tablet_tts_rate", "Tablet speech rate", "mdi:speedometer", 0.5, 2.0, 0.1, null, { it.tabletTtsRate.toDouble() }) { s, v -> s.copy(tabletTtsRate = v.toFloat()) },
        SettingEntity.Range("tablet_tts_pitch", "Tablet speech pitch", "mdi:music-clef-treble", 0.5, 2.0, 0.1, null, { it.tabletTtsPitch.toDouble() }) { s, v -> s.copy(tabletTtsPitch = v.toFloat()) },
        // The hidden taps that open the settings. Ten taps in the top-left corner open them whatever is set here.
        SettingEntity.Range("settings_tap_x", "Settings tap spot from left", "mdi:gesture-tap", 0.0, 100.0, 1.0, "%", { it.settingsTapX * 100.0 }) { s, v ->
            s.copy(settingsTapX = (v / 100).toFloat())
        },
        SettingEntity.Range("settings_tap_y", "Settings tap spot from top", "mdi:gesture-tap", 0.0, 100.0, 1.0, "%", { it.settingsTapY * 100.0 }) { s, v ->
            s.copy(settingsTapY = (v / 100).toFloat())
        },
        SettingEntity.Range(
            "settings_taps", "Settings taps", "mdi:gesture-double-tap",
            KioskSettings.SETTINGS_TAPS_MIN.toDouble(), KioskSettings.SETTINGS_TAPS_MAX.toDouble(), 1.0, null,
            { it.settingsTaps.toDouble() },
        ) { s, v -> s.copy(settingsTaps = v.roundToInt()) },
        // Home Assistant and updates
        SettingEntity.Line("ha_url", "Home Assistant address", "mdi:home-assistant", { it.haUrl }) { s, v -> if (isPageUrl(v)) s.copy(haUrl = v) else null },
        SettingEntity.Line("update_url", "Update file address", "mdi:update", { it.updateUrl }) { s, v -> if (isPageUrl(v)) s.copy(updateUrl = v) else null },
        SettingEntity.Line("device_name", "Device name", "mdi:rename", { it.deviceName }) { s, v -> s.copy(deviceName = v) },
    )

    private val byKey = ALL.associateBy { it.key }

    fun find(key: String): SettingEntity? = byKey[key]
}
