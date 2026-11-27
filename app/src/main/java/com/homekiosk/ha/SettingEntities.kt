package com.homekiosk.ha

import com.homekiosk.data.KioskSettings
import com.homekiosk.data.ScreenOffMode
import com.homekiosk.data.Sensitivity
import com.homekiosk.data.SpeechSource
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
 * Left out on purpose: the settings PIN, the Home Assistant token and the MQTT password (secrets never travel over
 * MQTT), and the MQTT link's own switch, broker, port, user and device id (changing those over the link would cut it,
 * with no way back from Home Assistant).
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
        // Speech
        choice<SpeechSource>("speech_source", "Speech source", "mdi:account-voice", { it.label }, { it.speechSource }) { s, v -> s.copy(speechSource = v) },
        SettingEntity.Line("tts_engine", "Home Assistant speech engine", "mdi:account-voice", { it.ttsEngine }) { s, v -> s.copy(ttsEngine = v) },
        SettingEntity.Line("tts_voice", "Home Assistant voice", "mdi:account-voice", { it.ttsVoice }) { s, v -> s.copy(ttsVoice = v) },
        SettingEntity.Line("tts_language", "Speech language", "mdi:translate", { it.ttsLanguage }) { s, v -> s.copy(ttsLanguage = v) },
        SettingEntity.Line("tablet_tts_engine", "Tablet speech engine", "mdi:tablet", { it.tabletTtsEngine }) { s, v -> s.copy(tabletTtsEngine = v) },
        SettingEntity.Line("tablet_tts_voice", "Tablet voice", "mdi:tablet", { it.tabletTtsVoice }) { s, v -> s.copy(tabletTtsVoice = v) },
        SettingEntity.Range("tablet_tts_rate", "Tablet speech rate", "mdi:speedometer", 0.5, 2.0, 0.1, null, { it.tabletTtsRate.toDouble() }) { s, v -> s.copy(tabletTtsRate = v.toFloat()) },
        SettingEntity.Range("tablet_tts_pitch", "Tablet speech pitch", "mdi:music-clef-treble", 0.5, 2.0, 0.1, null, { it.tabletTtsPitch.toDouble() }) { s, v -> s.copy(tabletTtsPitch = v.toFloat()) },
        // Home Assistant and updates
        SettingEntity.Line("ha_url", "Home Assistant address", "mdi:home-assistant", { it.haUrl }) { s, v -> if (isPageUrl(v)) s.copy(haUrl = v) else null },
        SettingEntity.Line("update_url", "Update file address", "mdi:update", { it.updateUrl }) { s, v -> if (isPageUrl(v)) s.copy(updateUrl = v) else null },
        SettingEntity.Line("device_name", "Device name", "mdi:rename", { it.deviceName }) { s, v -> s.copy(deviceName = v) },
    )

    private val byKey = ALL.associateBy { it.key }

    fun find(key: String): SettingEntity? = byKey[key]
}
