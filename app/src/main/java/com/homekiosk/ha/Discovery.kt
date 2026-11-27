package com.homekiosk.ha

import com.homekiosk.data.KioskSettings
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Everything Home Assistant shows about the tablet, at one moment. */
data class KioskSnapshot(
    val screenOn: Boolean,
    val screensaver: Boolean,
    val motionDetection: Boolean,
    val soundDetection: Boolean,
    /** How many dB above the room's background a sound has to be to wake the screen. */
    val soundThresholdDb: Int,
    val maintenance: Boolean,
    val kioskMode: Boolean,
    val brightnessPct: Int,
    val screensaverBrightnessPct: Int,
    val screensaverTimerSec: Int,
    val screenOffTimerSec: Int,
    val volumePct: Int,
    val url: String,
    val batteryPct: Int,
    val batteryTempC: Double,
    val plugged: Boolean,
    /** Room light in lux, or null without a light sensor and camera. */
    val illuminance: Double?,
    val ip: String,
    val wakeReason: String,
    val appVersion: String,
)

/** A command Home Assistant sent (an entity was operated). */
sealed class Command {
    data class Switch(val key: String, val on: Boolean) : Command()
    data class Number(val key: String, val value: Double) : Command()
    data class Text(val key: String, val text: String) : Command()
    data class Press(val key: String) : Command()
    data class Unknown(val key: String, val payload: String) : Command()
}

/**
 * The tablet as a Home Assistant MQTT device: the discovery payload that creates the entities, the state payload
 * they read, and the parsing of the commands they send. Pure functions, unit-tested.
 */
object Discovery {
    // Component keys: the last part of the unique id, the state JSON key and the command topic.
    const val SCREEN = "screen"
    const val SCREENSAVER = "screensaver"
    const val MOTION_DETECTION = "motion_detection"
    const val SOUND_DETECTION = "sound_detection"
    const val SOUND_THRESHOLD = "sound_threshold"
    const val SOUND = "sound"
    const val MAINTENANCE = "maintenance"
    const val KIOSK_MODE = "kiosk_mode"
    const val BRIGHTNESS = "brightness"
    const val SCREENSAVER_BRIGHTNESS = "screensaver_brightness"
    const val SCREENSAVER_TIMER = "screensaver_timer"
    const val SCREEN_OFF_TIMER = "screen_off_timer"
    const val VOLUME = "volume"
    const val URL = "url"
    const val SPEAK = "speak"
    const val MESSAGE = "message"
    const val PLAY_SOUND = "play_sound"
    const val RELOAD = "reload"
    const val START_PAGE = "start_page"
    const val RESTART = "restart"
    const val REBOOT = "reboot"
    const val SCREENSHOT = "screenshot"
    const val CLEAR_CACHE = "clear_cache"
    const val BATTERY = "battery"
    const val BATTERY_TEMPERATURE = "battery_temperature"
    const val PLUGGED = "plugged"
    const val ILLUMINANCE = "illuminance"
    const val IP = "ip"
    const val WAKE_REASON = "wake_reason"
    const val MOTION = "motion"
    const val CAMERA = "camera"
    const val UPDATE = "update"
    const val CHECK_UPDATE = "check_update"
    const val UPDATE_STATUS = "update_status"
    /** A sensor's state holds at most this many characters. */
    const val STATE_MAX = 255

    val SWITCHES = listOf(SCREEN, SCREENSAVER, MOTION_DETECTION, SOUND_DETECTION, MAINTENANCE, KIOSK_MODE)
    val NUMBERS = listOf(BRIGHTNESS, SCREENSAVER_BRIGHTNESS, SCREENSAVER_TIMER, SCREEN_OFF_TIMER, VOLUME, SOUND_THRESHOLD)
    val TEXTS = listOf(URL, SPEAK, MESSAGE, PLAY_SOUND)
    val BUTTONS = listOf(RELOAD, START_PAGE, RESTART, REBOOT, SCREENSHOT, CLEAR_CACHE, CHECK_UPDATE)

    const val MOTION_OFF_DELAY_SEC = 15
    /** Home Assistant's `text` entities hold at most this many characters. */
    const val TEXT_MAX = 255
    const val PAYLOAD_ON = "ON"
    const val PAYLOAD_OFF = "OFF"
    const val PAYLOAD_PRESS = "PRESS"
    const val PAYLOAD_INSTALL = "INSTALL"
    /** Home Assistant's `update` entities show at most this much of the release notes. */
    const val RELEASE_SUMMARY_MAX = 255
    const val PAYLOAD_ONLINE = "online"
    const val PAYLOAD_OFFLINE = "offline"

    class DeviceInfo(
        val name: String,
        val manufacturer: String,
        val model: String,
        val swVersion: String,
        /** Shown as the device's configuration link; the Home Assistant URL the tablet uses, or null. */
        val configurationUrl: String?,
        val canReboot: Boolean,
    )

    /**
     * The device-based discovery payload (`homeassistant/device/homekiosk_<id>/config`), sent on every connect and
     * whenever Home Assistant announces itself (not retained, as Home Assistant's docs prefer). Every component names
     * its own topics; only `qos` is shared from the root.
     */
    fun payload(t: Topics, info: DeviceInfo): JsonObject = buildJsonObject {
        putJsonObject("dev") {
            put("identifiers", JsonArray(listOf(JsonPrimitive("${Topics.PREFIX}_${t.deviceId}"))))
            put("name", info.name)
            put("manufacturer", info.manufacturer)
            put("model", info.model)
            put("sw_version", info.swVersion)
            info.configurationUrl?.let { put("configuration_url", it) }
        }
        putJsonObject("o") {
            put("name", "Home Kiosk")
            put("sw", info.swVersion)
            put("url", "https://github.com/ryanpie86/Fire-10-HD-Kiosk")
        }
        put("qos", 1)
        putJsonObject("cmps") {
            fun component(key: String, platform: String, name: String, block: MutableMap<String, JsonElement>.() -> Unit) {
                val m = linkedMapOf<String, JsonElement>(
                    "p" to JsonPrimitive(platform),
                    "name" to JsonPrimitive(name),
                    "unique_id" to JsonPrimitive("${Topics.PREFIX}_${t.deviceId}_$key"),
                    "availability_topic" to JsonPrimitive(t.availability),
                )
                m.block()
                put(key, JsonObject(m))
            }
            fun MutableMap<String, JsonElement>.state(key: String) {
                this["state_topic"] = JsonPrimitive(t.state)
                this["value_template"] = JsonPrimitive("{{ value_json.$key }}")
            }
            fun MutableMap<String, JsonElement>.command(key: String) {
                this["command_topic"] = JsonPrimitive(t.command(key))
            }
            fun MutableMap<String, JsonElement>.icon(name: String) {
                this["icon"] = JsonPrimitive(name)
            }
            fun MutableMap<String, JsonElement>.diagnostic() {
                this["entity_category"] = JsonPrimitive("diagnostic")
            }
            fun MutableMap<String, JsonElement>.config() {
                this["entity_category"] = JsonPrimitive("config")
            }

            // Switches
            component(SCREEN, "switch", "Screen") { state(SCREEN); command(SCREEN); icon("mdi:tablet") }
            component(SCREENSAVER, "switch", "Screensaver") { state(SCREENSAVER); command(SCREENSAVER); icon("mdi:weather-night") }
            component(MOTION_DETECTION, "switch", "Wake on movement") { state(MOTION_DETECTION); command(MOTION_DETECTION); icon("mdi:motion-sensor"); config() }
            component(SOUND_DETECTION, "switch", "Wake on sound") { state(SOUND_DETECTION); command(SOUND_DETECTION); icon("mdi:microphone"); config() }
            component(MAINTENANCE, "switch", "Maintenance mode") { state(MAINTENANCE); command(MAINTENANCE); icon("mdi:gesture-tap-hold"); config() }
            component(KIOSK_MODE, "switch", "Kiosk mode") { state(KIOSK_MODE); command(KIOSK_MODE); icon("mdi:lock"); config() }

            // Numbers
            fun MutableMap<String, JsonElement>.number(min: Int, max: Int, unit: String, mode: String) {
                this["min"] = JsonPrimitive(min); this["max"] = JsonPrimitive(max); this["step"] = JsonPrimitive(1)
                this["unit_of_measurement"] = JsonPrimitive(unit); this["mode"] = JsonPrimitive(mode)
            }
            component(BRIGHTNESS, "number", "Brightness") { state(BRIGHTNESS); command(BRIGHTNESS); number(0, 100, "%", "slider"); icon("mdi:brightness-6") }
            component(SCREENSAVER_BRIGHTNESS, "number", "Screensaver brightness") { state(SCREENSAVER_BRIGHTNESS); command(SCREENSAVER_BRIGHTNESS); number(0, 100, "%", "slider"); icon("mdi:brightness-4"); config() }
            component(SCREENSAVER_TIMER, "number", "Screensaver timer") { state(SCREENSAVER_TIMER); command(SCREENSAVER_TIMER); number(0, 86_400, "s", "box"); icon("mdi:timer-outline"); config() }
            component(SCREEN_OFF_TIMER, "number", "Screen off timer") { state(SCREEN_OFF_TIMER); command(SCREEN_OFF_TIMER); number(0, 86_400, "s", "box"); icon("mdi:timer-off-outline"); config() }
            component(VOLUME, "number", "Volume") { state(VOLUME); command(VOLUME); number(0, 100, "%", "slider"); icon("mdi:volume-high") }
            component(SOUND_THRESHOLD, "number", "Sound wake threshold") {
                state(SOUND_THRESHOLD); command(SOUND_THRESHOLD)
                number(KioskSettings.SOUND_THRESHOLD_MIN, KioskSettings.SOUND_THRESHOLD_MAX, "dB", "slider"); icon("mdi:volume-vibrate"); config()
            }

            // Text: the page shown (state) and the page to show (command)
            component(URL, "text", "Page") { state(URL); command(URL); this["max"] = JsonPrimitive(TEXT_MAX); icon("mdi:web") }

            // Notify: a line to speak, a message to show, a sound to play
            component(SPEAK, "notify", "Speak") { command(SPEAK); icon("mdi:account-voice") }
            component(MESSAGE, "notify", "Message") { command(MESSAGE); icon("mdi:message-text") }
            component(PLAY_SOUND, "notify", "Play sound") { command(PLAY_SOUND); icon("mdi:music-note") }

            // Buttons
            component(RELOAD, "button", "Reload page") { command(RELOAD); this["payload_press"] = JsonPrimitive(PAYLOAD_PRESS); icon("mdi:refresh") }
            component(START_PAGE, "button", "Start page") { command(START_PAGE); this["payload_press"] = JsonPrimitive(PAYLOAD_PRESS); icon("mdi:home") }
            component(RESTART, "button", "Restart app") { command(RESTART); this["payload_press"] = JsonPrimitive(PAYLOAD_PRESS); icon("mdi:restart"); config() }
            if (info.canReboot) {
                component(REBOOT, "button", "Reboot tablet") { command(REBOOT); this["payload_press"] = JsonPrimitive(PAYLOAD_PRESS); this["device_class"] = JsonPrimitive("restart"); config() }
            } else {
                // A component reduced to its platform is Home Assistant's "remove it" form (a tablet that lost device owner).
                put(REBOOT, JsonObject(mapOf("p" to JsonPrimitive("button"))))
            }
            component(SCREENSHOT, "button", "Take screenshot") { command(SCREENSHOT); this["payload_press"] = JsonPrimitive(PAYLOAD_PRESS); icon("mdi:monitor-screenshot"); diagnostic() }
            component(CLEAR_CACHE, "button", "Clear site data") { command(CLEAR_CACHE); this["payload_press"] = JsonPrimitive(PAYLOAD_PRESS); icon("mdi:broom"); config() }

            // The app itself: installed and newest version (from Home Assistant's www folder), and an Install button
            component(UPDATE, "update", "App") {
                this["state_topic"] = JsonPrimitive(t.update)
                command(UPDATE)
                this["payload_install"] = JsonPrimitive(PAYLOAD_INSTALL)
                this["title"] = JsonPrimitive("Home Kiosk")
            }
            // What the updater last did or is waiting for, in words: the place to look when an install doesn't finish.
            component(UPDATE_STATUS, "sensor", "Update status") {
                this["state_topic"] = JsonPrimitive(t.updateStatus)
                icon("mdi:update"); diagnostic()
            }
            component(CHECK_UPDATE, "button", "Check for update") { command(CHECK_UPDATE); this["payload_press"] = JsonPrimitive(PAYLOAD_PRESS); icon("mdi:update"); config() }

            // Sensors
            component(BATTERY, "sensor", "Battery") { state(BATTERY); this["device_class"] = JsonPrimitive("battery"); this["unit_of_measurement"] = JsonPrimitive("%"); this["state_class"] = JsonPrimitive("measurement"); diagnostic() }
            component(BATTERY_TEMPERATURE, "sensor", "Battery temperature") { state(BATTERY_TEMPERATURE); this["device_class"] = JsonPrimitive("temperature"); this["unit_of_measurement"] = JsonPrimitive("°C"); this["state_class"] = JsonPrimitive("measurement"); this["suggested_display_precision"] = JsonPrimitive(1); diagnostic() }
            component(ILLUMINANCE, "sensor", "Room light") {
                this["state_topic"] = JsonPrimitive(t.state)
                // A JSON null (no light sensor, camera off) renders as "None", which Home Assistant shows as unknown.
                this["value_template"] = JsonPrimitive("{{ value_json.$ILLUMINANCE }}")
                this["device_class"] = JsonPrimitive("illuminance"); this["unit_of_measurement"] = JsonPrimitive("lx"); this["state_class"] = JsonPrimitive("measurement"); this["suggested_display_precision"] = JsonPrimitive(0)
            }
            component(IP, "sensor", "IP address") { state(IP); icon("mdi:ip-network"); diagnostic() }
            component(WAKE_REASON, "sensor", "Last wake") { state(WAKE_REASON); icon("mdi:eye"); diagnostic() }
            component(PLUGGED, "binary_sensor", "Plugged in") { state(PLUGGED); this["device_class"] = JsonPrimitive("plug"); diagnostic() }
            component(MOTION, "binary_sensor", "Motion") {
                this["state_topic"] = JsonPrimitive(t.motion)
                this["device_class"] = JsonPrimitive("motion")
                this["off_delay"] = JsonPrimitive(MOTION_OFF_DELAY_SEC)
            }
            // Only the fact that there was a sound: the tablet measures loudness and never sends audio.
            component(SOUND, "binary_sensor", "Sound") {
                this["state_topic"] = JsonPrimitive(t.sound)
                this["device_class"] = JsonPrimitive("sound")
                this["off_delay"] = JsonPrimitive(MOTION_OFF_DELAY_SEC)
            }

            // Pictures
            component(CAMERA, "camera", "Camera") { this["topic"] = JsonPrimitive(t.camera); icon("mdi:camera-front") }
            // JPEG, not PNG: Mosquitto 2.1+ drops packets over 2 MB by default, and a tablet-size PNG can be that big.
            component(SCREENSHOT + "_image", "image", "Screenshot") { this["image_topic"] = JsonPrimitive(t.screenshot); this["content_type"] = JsonPrimitive("image/jpeg"); diagnostic() }
        }
    }

    /** The retained state object every entity reads with `value_json.<key>`. */
    fun statePayload(s: KioskSnapshot): JsonObject = buildJsonObject {
        fun onOff(b: Boolean) = if (b) PAYLOAD_ON else PAYLOAD_OFF
        put(SCREEN, onOff(s.screenOn))
        put(SCREENSAVER, onOff(s.screensaver))
        put(MOTION_DETECTION, onOff(s.motionDetection))
        put(SOUND_DETECTION, onOff(s.soundDetection))
        put(SOUND_THRESHOLD, s.soundThresholdDb)
        put(MAINTENANCE, onOff(s.maintenance))
        put(KIOSK_MODE, onOff(s.kioskMode))
        put(BRIGHTNESS, s.brightnessPct)
        put(SCREENSAVER_BRIGHTNESS, s.screensaverBrightnessPct)
        put(SCREENSAVER_TIMER, s.screensaverTimerSec)
        put(SCREEN_OFF_TIMER, s.screenOffTimerSec)
        put(VOLUME, s.volumePct)
        put(URL, s.url.take(TEXT_MAX))
        put(BATTERY, s.batteryPct)
        put(BATTERY_TEMPERATURE, s.batteryTempC)
        put(PLUGGED, onOff(s.plugged))
        put(ILLUMINANCE, s.illuminance?.let { JsonPrimitive(Math.round(it * 10) / 10.0) } ?: JsonNull)
        put(IP, s.ip)
        put(WAKE_REASON, s.wakeReason)
        put("app_version", s.appVersion)
    }

    /**
     * The update entity's state: Home Assistant reads `installed_version`, `latest_version`, `release_summary`,
     * `in_progress` and `update_percentage` from a JSON state. Until a newer version is known, latest = installed
     * (the entity shows "up to date").
     */
    fun updatePayload(installed: String, latest: String?, notes: String, inProgress: Boolean, percent: Int?): JsonObject = buildJsonObject {
        put("installed_version", installed)
        put("latest_version", latest ?: installed)
        put("release_summary", notes.take(RELEASE_SUMMARY_MAX))
        put("in_progress", inProgress)
        put("update_percentage", if (inProgress && percent != null) JsonPrimitive(percent) else JsonNull)
    }

    /** The Update status sensor's state: the updater's last message. Kept out of [updatePayload], whose keys Home Assistant validates. */
    fun updateStatus(message: String): String = message.take(STATE_MAX).ifBlank { "Not checked yet" }

    /** What an MQTT message on a command topic means. */
    fun parseCommand(key: String, payload: String): Command {
        val p = payload.trim()
        return when (key) {
            in SWITCHES -> when (p.uppercase()) {
                PAYLOAD_ON, "TRUE", "1" -> Command.Switch(key, true)
                PAYLOAD_OFF, "FALSE", "0" -> Command.Switch(key, false)
                else -> Command.Unknown(key, payload)
            }
            in NUMBERS -> p.toDoubleOrNull()?.let { Command.Number(key, it) } ?: Command.Unknown(key, payload)
            in TEXTS -> Command.Text(key, payload)
            in BUTTONS -> Command.Press(key)
            UPDATE -> if (p == PAYLOAD_INSTALL) Command.Press(key) else Command.Unknown(key, payload)
            else -> Command.Unknown(key, payload)
        }
    }
}
