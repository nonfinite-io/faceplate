package io.nonfinite.faceplate.ha

import io.nonfinite.faceplate.data.KioskSettings
import io.nonfinite.faceplate.power.PowerSaving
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
    /** The settings as they are, for the entities of [SettingEntities]. */
    val settings: KioskSettings,
    /** awake, screensaver or off. */
    val screenState: String,
    /** The backlight right now (auto brightness, screensaver and the dark screen move it), 0-100 %. */
    val brightnessNowPct: Int,
    /** How loud the room is, see `AmbientController.soundLevelDb`; null while the microphone is off. */
    val soundLevelDb: Double?,
    /** How much of the camera's view moved lately, 0-100 %; null while the camera is off. */
    val motionLevelPct: Int?,
    val batteryState: String,
    val powerSource: String,
    val batteryHealth: String,
    val batteryVolts: Double?,
    /** Null when the tablet isn't on Wi-Fi. */
    val wifiSignalDbm: Int?,
    val wifiLinkMbps: Int?,
    val memoryFreeMb: Long,
    val storageFreeGb: Double,
    val uptimeSec: Long,
    val appUptimeSec: Long,
    val cameraActive: Boolean,
    val microphoneActive: Boolean,
    val audioPlaying: Boolean,
    /** The kiosk page is what is on the tablet's screen (not Android's settings or another app). */
    val onScreen: Boolean,
    /** landscape or portrait. */
    val orientation: String,
    // Hardware a tablet may not have: null without the sensor (its entity isn't announced then) or before a reading.
    val tiltDeg: Double?,
    val near: Boolean?,
    val pressureHpa: Double?,
    val ambientTempC: Double?,
    val humidityPct: Double?,
    /** Where the camera stream stands: one of [Discovery.STREAM_STATES]. */
    val streamState: String = Discovery.STREAM_STATES.first(),
    /** How many players are watching the camera stream. */
    val streamViewers: Int = 0,
    /** Why power saving is active: one of [PowerSaving.REASONS], "off" while it isn't. */
    val powerSavingReason: String = PowerSaving.REASON_OFF,
)

/** A command Home Assistant sent (an entity was operated). */
sealed class Command {
    /** The entity it is for: the last part of its command topic. */
    abstract val key: String

    data class Switch(override val key: String, val on: Boolean) : Command()
    data class Number(override val key: String, val value: Double) : Command()
    data class Text(override val key: String, val text: String) : Command()
    data class Press(override val key: String) : Command()
    data class Unknown(override val key: String, val payload: String) : Command()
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
    const val STOP_AUDIO = "stop_audio"
    const val FOREGROUND = "foreground"
    const val SCREEN_STATE = "screen_state"
    const val BRIGHTNESS_NOW = "brightness_now"
    const val SOUND_LEVEL = "sound_level"
    const val MOTION_LEVEL = "motion_level"
    const val BATTERY_STATE = "battery_state"
    const val POWER_SOURCE = "power_source"
    const val BATTERY_HEALTH = "battery_health"
    const val BATTERY_VOLTAGE = "battery_voltage"
    const val WIFI_SIGNAL = "wifi_signal"
    const val WIFI_SPEED = "wifi_speed"
    const val MEMORY_FREE = "memory_free"
    const val STORAGE_FREE = "storage_free"
    const val UPTIME = "uptime"
    const val APP_UPTIME = "app_uptime"
    const val CAMERA_ACTIVE = "camera_active"
    const val MICROPHONE_ACTIVE = "microphone_active"
    const val AUDIO_PLAYING = "audio_playing"
    const val ON_SCREEN = "on_screen"
    const val ORIENTATION = "orientation"
    // Hardware a tablet may not have; announced only when DeviceInfo.sensors names them.
    const val TILT = "tilt"
    const val MOVED = "moved"
    const val NEAR = "near"
    const val PRESSURE = "pressure"
    const val AMBIENT_TEMPERATURE = "ambient_temperature"
    const val HUMIDITY = "humidity"
    const val STREAM_STATUS = "stream_status"
    const val STREAM_VIEWERS = "stream_viewers"
    /** The keys of `StreamState`, in its order. */
    val STREAM_STATES = listOf("off", "paused", "needs_login", "needs_camera", "starting", "ready", "streaming", "error")
    const val POWER_SAVING_ACTIVE = "power_saving_active"
    const val POWER_SAVING_REASON = "power_saving_reason"

    const val SCREEN_AWAKE = "awake"
    const val SCREEN_SCREENSAVER = "screensaver"
    const val SCREEN_OFF = "off"
    val SCREEN_STATES = listOf(SCREEN_AWAKE, SCREEN_SCREENSAVER, SCREEN_OFF)

    val SWITCHES = listOf(SCREEN, SCREENSAVER, MOTION_DETECTION, SOUND_DETECTION, MAINTENANCE, KIOSK_MODE)
    val NUMBERS = listOf(BRIGHTNESS, SCREENSAVER_BRIGHTNESS, SCREENSAVER_TIMER, SCREEN_OFF_TIMER, VOLUME, SOUND_THRESHOLD)
    val TEXTS = listOf(URL, SPEAK, MESSAGE, PLAY_SOUND)
    val BUTTONS = listOf(RELOAD, START_PAGE, RESTART, REBOOT, SCREENSHOT, CLEAR_CACHE, CHECK_UPDATE, STOP_AUDIO, FOREGROUND)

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
        /** The optional hardware sensors this tablet has: [TILT], [MOVED], [NEAR], [PRESSURE], [AMBIENT_TEMPERATURE], [HUMIDITY]. */
        val sensors: Set<String> = emptySet(),
        /** The front camera's pictures go to Home Assistant (the Camera pictures setting). */
        val cameraPictures: Boolean = true,
        val batteryStates: List<String> = emptyList(),
        val powerSources: List<String> = emptyList(),
        val batteryHealths: List<String> = emptyList(),
        val orientations: List<String> = emptyList(),
    )

    /**
     * The device-based discovery payload (`homeassistant/device/faceplate_<id>/config`), sent on every connect and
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
            put("name", "faceplate")
            put("sw", info.swVersion)
            put("url", "https://github.com/ryanpie86/Android-Home-Kiosk")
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

            // The app itself: installed and newest version (from Home Assistant), and an Install button
            component(UPDATE, "update", "App") {
                this["state_topic"] = JsonPrimitive(t.update)
                command(UPDATE)
                this["payload_install"] = JsonPrimitive(PAYLOAD_INSTALL)
                this["title"] = JsonPrimitive("faceplate")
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

            component(STOP_AUDIO, "button", "Stop audio") { command(STOP_AUDIO); this["payload_press"] = JsonPrimitive(PAYLOAD_PRESS); icon("mdi:volume-off") }
            component(FOREGROUND, "button", "Show kiosk") { command(FOREGROUND); this["payload_press"] = JsonPrimitive(PAYLOAD_PRESS); icon("mdi:application-export"); config() }

            // The rest of the settings, see SettingEntities
            for (e in SettingEntities.ALL) {
                when (e) {
                    is SettingEntity.Toggle -> component(e.key, "switch", e.name) { state(e.key); command(e.key); icon(e.icon); config() }
                    is SettingEntity.Range -> component(e.key, "number", e.name) {
                        state(e.key); command(e.key); icon(e.icon); config()
                        this["min"] = JsonPrimitive(e.min); this["max"] = JsonPrimitive(e.max); this["step"] = JsonPrimitive(e.step)
                        e.unit?.let { this["unit_of_measurement"] = JsonPrimitive(it) }
                        // A port number or a bit rate is typed, not dragged.
                        this["mode"] = JsonPrimitive(if (e.max - e.min > 1000) "box" else "slider")
                    }
                    is SettingEntity.Choice -> component(e.key, "select", e.name) {
                        state(e.key); command(e.key); icon(e.icon); config()
                        this["options"] = JsonArray(e.options.map { JsonPrimitive(it) })
                    }
                    is SettingEntity.Line -> component(e.key, "text", e.name) {
                        state(e.key); command(e.key); icon(e.icon); config()
                        this["max"] = JsonPrimitive(TEXT_MAX)
                    }
                }
            }

            // More sensors: the room, the screen, power, the network, the tablet itself
            fun MutableMap<String, JsonElement>.measurement(deviceClass: String?, unit: String, precision: Int? = null) {
                deviceClass?.let { this["device_class"] = JsonPrimitive(it) }
                this["unit_of_measurement"] = JsonPrimitive(unit)
                this["state_class"] = JsonPrimitive("measurement")
                precision?.let { this["suggested_display_precision"] = JsonPrimitive(it) }
            }
            fun MutableMap<String, JsonElement>.oneOf(options: List<String>) {
                this["device_class"] = JsonPrimitive("enum")
                this["options"] = JsonArray(options.map { JsonPrimitive(it) })
            }
            fun MutableMap<String, JsonElement>.onOff(key: String, deviceClass: String?) {
                state(key)
                deviceClass?.let { this["device_class"] = JsonPrimitive(it) }
            }
            // Loudness only, measured on the tablet; unknown (a JSON null) while the microphone is off.
            component(SOUND_LEVEL, "sensor", "Sound level") { state(SOUND_LEVEL); measurement("sound_pressure", "dB", 0) }
            component(MOTION_LEVEL, "sensor", "Movement") { state(MOTION_LEVEL); measurement(null, "%", 0); icon("mdi:motion-sensor") }
            component(SCREEN_STATE, "sensor", "Screen state") { state(SCREEN_STATE); oneOf(SCREEN_STATES); icon("mdi:tablet"); diagnostic() }
            component(BRIGHTNESS_NOW, "sensor", "Current brightness") { state(BRIGHTNESS_NOW); measurement(null, "%", 0); icon("mdi:brightness-percent"); diagnostic() }
            component(BATTERY_STATE, "sensor", "Battery state") { state(BATTERY_STATE); oneOf(info.batteryStates); icon("mdi:battery-charging"); diagnostic() }
            component(POWER_SOURCE, "sensor", "Power source") { state(POWER_SOURCE); oneOf(info.powerSources); icon("mdi:power-plug"); diagnostic() }
            component(BATTERY_HEALTH, "sensor", "Battery health") { state(BATTERY_HEALTH); oneOf(info.batteryHealths); icon("mdi:battery-heart-variant"); diagnostic() }
            component(BATTERY_VOLTAGE, "sensor", "Battery voltage") { state(BATTERY_VOLTAGE); measurement("voltage", "V", 2); diagnostic() }
            component(WIFI_SIGNAL, "sensor", "Wi-Fi signal") { state(WIFI_SIGNAL); measurement("signal_strength", "dBm", 0); diagnostic() }
            component(WIFI_SPEED, "sensor", "Wi-Fi link speed") { state(WIFI_SPEED); measurement("data_rate", "Mbit/s", 0); diagnostic() }
            component(MEMORY_FREE, "sensor", "Free memory") { state(MEMORY_FREE); measurement("data_size", "MB", 0); icon("mdi:memory"); diagnostic() }
            component(STORAGE_FREE, "sensor", "Free storage") { state(STORAGE_FREE); measurement("data_size", "GB", 1); icon("mdi:harddisk"); diagnostic() }
            // Durations without a state class: nobody needs long-term statistics of an uptime.
            component(UPTIME, "sensor", "Uptime") { state(UPTIME); this["device_class"] = JsonPrimitive("duration"); this["unit_of_measurement"] = JsonPrimitive("s"); icon("mdi:timer-outline"); diagnostic() }
            component(APP_UPTIME, "sensor", "App uptime") { state(APP_UPTIME); this["device_class"] = JsonPrimitive("duration"); this["unit_of_measurement"] = JsonPrimitive("s"); icon("mdi:timer-outline"); diagnostic() }
            component(ORIENTATION, "sensor", "Orientation") { state(ORIENTATION); oneOf(info.orientations); icon("mdi:screen-rotation"); diagnostic() }
            component(CAMERA_ACTIVE, "binary_sensor", "Camera watching") { onOff(CAMERA_ACTIVE, "running"); icon("mdi:camera-front"); diagnostic() }
            component(MICROPHONE_ACTIVE, "binary_sensor", "Microphone listening") { onOff(MICROPHONE_ACTIVE, "running"); icon("mdi:microphone"); diagnostic() }
            component(AUDIO_PLAYING, "binary_sensor", "Audio playing") { onOff(AUDIO_PLAYING, "running"); icon("mdi:speaker-wireless") }
            component(ON_SCREEN, "binary_sensor", "Kiosk on screen") { onOff(ON_SCREEN, null); icon("mdi:monitor-dashboard"); diagnostic() }

            // The camera stream: its switch is among the settings above; the login never leaves the tablet.
            component(STREAM_STATUS, "sensor", "Camera stream status") { state(STREAM_STATUS); oneOf(STREAM_STATES); icon("mdi:cctv"); diagnostic() }
            component(STREAM_VIEWERS, "sensor", "Camera stream viewers") { state(STREAM_VIEWERS); measurement(null, "viewers", 0); icon("mdi:account-eye"); diagnostic() }

            // Power saving: its switch, triggers and parts are among the settings above. Active is what automations
            // want; the reason says which trigger it was.
            component(POWER_SAVING_ACTIVE, "binary_sensor", "Power saving active") { onOff(POWER_SAVING_ACTIVE, null); icon("mdi:leaf") }
            component(POWER_SAVING_REASON, "sensor", "Power saving reason") { state(POWER_SAVING_REASON); oneOf(PowerSaving.REASONS); icon("mdi:leaf"); diagnostic() }

            // Hardware only some tablets have: announced when this one has it, never created otherwise.
            if (TILT in info.sensors) component(TILT, "sensor", "Tilt") { state(TILT); measurement(null, "°", 0); icon("mdi:angle-acute"); diagnostic() }
            if (MOVED in info.sensors) component(MOVED, "binary_sensor", "Tablet moved") {
                this["state_topic"] = JsonPrimitive(t.moved)
                this["device_class"] = JsonPrimitive("vibration")
                this["off_delay"] = JsonPrimitive(MOTION_OFF_DELAY_SEC)
            }
            if (NEAR in info.sensors) component(NEAR, "binary_sensor", "Something near") { onOff(NEAR, "occupancy") }
            if (PRESSURE in info.sensors) component(PRESSURE, "sensor", "Air pressure") { state(PRESSURE); measurement("atmospheric_pressure", "hPa", 1) }
            if (AMBIENT_TEMPERATURE in info.sensors) component(AMBIENT_TEMPERATURE, "sensor", "Room temperature") { state(AMBIENT_TEMPERATURE); measurement("temperature", "°C", 1) }
            if (HUMIDITY in info.sensors) component(HUMIDITY, "sensor", "Humidity") { state(HUMIDITY); measurement("humidity", "%", 0) }

            // Pictures
            if (info.cameraPictures) {
                component(CAMERA, "camera", "Camera") { this["topic"] = JsonPrimitive(t.camera); icon("mdi:camera-front") }
            } else {
                // Switched off: Home Assistant removes the entity (the same form as the reboot button above).
                put(CAMERA, JsonObject(mapOf("p" to JsonPrimitive("camera"))))
            }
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
        for (e in SettingEntities.ALL) put(e.key, e.state(s.settings))
        fun number(v: Number?): JsonElement = v?.let { JsonPrimitive(it) } ?: JsonNull
        fun tenths(v: Double?): JsonElement = v?.let { JsonPrimitive(Math.round(it * 10) / 10.0) } ?: JsonNull
        put(SCREEN_STATE, s.screenState)
        put(BRIGHTNESS_NOW, s.brightnessNowPct)
        put(SOUND_LEVEL, number(s.soundLevelDb?.let { Math.round(it) }))
        put(MOTION_LEVEL, number(s.motionLevelPct))
        put(BATTERY_STATE, s.batteryState)
        put(POWER_SOURCE, s.powerSource)
        put(BATTERY_HEALTH, s.batteryHealth)
        put(BATTERY_VOLTAGE, s.batteryVolts?.let { JsonPrimitive(Math.round(it * 100) / 100.0) } ?: JsonNull)
        put(WIFI_SIGNAL, number(s.wifiSignalDbm))
        put(WIFI_SPEED, number(s.wifiLinkMbps))
        put(MEMORY_FREE, s.memoryFreeMb)
        put(STORAGE_FREE, tenths(s.storageFreeGb))
        // Whole minutes, so the state only changes once a minute.
        put(UPTIME, s.uptimeSec / 60 * 60)
        put(APP_UPTIME, s.appUptimeSec / 60 * 60)
        put(CAMERA_ACTIVE, onOff(s.cameraActive))
        put(MICROPHONE_ACTIVE, onOff(s.microphoneActive))
        put(AUDIO_PLAYING, onOff(s.audioPlaying))
        put(ON_SCREEN, onOff(s.onScreen))
        put(ORIENTATION, s.orientation)
        put(TILT, number(s.tiltDeg?.let { Math.round(it) }))
        put(NEAR, s.near?.let { JsonPrimitive(onOff(it)) } ?: JsonNull)
        put(PRESSURE, tenths(s.pressureHpa))
        put(AMBIENT_TEMPERATURE, tenths(s.ambientTempC))
        put(HUMIDITY, number(s.humidityPct?.let { Math.round(it) }))
        put(STREAM_STATUS, s.streamState)
        put(STREAM_VIEWERS, s.streamViewers)
        put(POWER_SAVING_ACTIVE, onOff(s.powerSavingReason != PowerSaving.REASON_OFF))
        put(POWER_SAVING_REASON, s.powerSavingReason)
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
        SettingEntities.find(key)?.let { return it.parse(payload) }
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
