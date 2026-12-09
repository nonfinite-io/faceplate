package io.nonfinite.faceplate.ha

import io.nonfinite.faceplate.data.KioskSettings
import io.nonfinite.faceplate.data.ScreenOffMode
import io.nonfinite.faceplate.data.Sensitivity
import io.nonfinite.faceplate.data.StreamLens
import io.nonfinite.faceplate.data.StreamResolution
import io.nonfinite.faceplate.stream.StreamState
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryTest {
    private val t = Topics("ab12cd34")
    private val info = Discovery.DeviceInfo("Hallway tablet", "Amazon", "KFTRWI", "1.2.3", "http://ha:8123", canReboot = false)

    @Test
    fun `topics live under the device id`() {
        assertEquals("faceplate/ab12cd34/state", t.state)
        assertEquals("homeassistant/device/faceplate_ab12cd34/config", t.discovery)
        assertEquals("homeassistant/status", t.haStatus)
        assertEquals("faceplate/ab12cd34/cmd/screen", t.command("screen"))
        assertEquals("screen", t.commandKey("faceplate/ab12cd34/cmd/screen"))
        assertNull(t.commandKey("faceplate/ab12cd34/state"))
        assertNull(t.commandKey("faceplate/other/cmd/screen"))
        assertNull(t.commandKey("faceplate/ab12cd34/cmd/"))
    }

    @Test
    fun `discovery payload has the device, the origin and one component per entity`() {
        val p = Discovery.payload(t, info)
        val dev = p["dev"]!!.jsonObject
        assertEquals("faceplate_ab12cd34", dev["identifiers"]!!.jsonArray[0].jsonPrimitive.content)
        assertEquals("Hallway tablet", dev["name"]!!.jsonPrimitive.content)
        assertEquals("http://ha:8123", dev["configuration_url"]!!.jsonPrimitive.content)
        assertEquals("faceplate", p["o"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        val cmps = p["cmps"]!!.jsonObject
        val uniqueIds = cmps.values.mapNotNull { it.jsonObject["unique_id"]?.jsonPrimitive?.content }
        assertEquals(uniqueIds.size, uniqueIds.toSet().size)
        cmps.forEach { (key, c) ->
            val o = c.jsonObject
            assertTrue(key, o.containsKey("p"))
            if (key == Discovery.REBOOT) return@forEach // removed form, see below
            assertEquals(key, "faceplate_ab12cd34_$key", o["unique_id"]!!.jsonPrimitive.content)
            assertEquals(key, t.availability, o["availability_topic"]!!.jsonPrimitive.content)
        }
        for (k in Discovery.SWITCHES) {
            val c = cmps[k]!!.jsonObject
            assertEquals("switch", c["p"]!!.jsonPrimitive.content)
            assertEquals(t.command(k), c["command_topic"]!!.jsonPrimitive.content)
            assertEquals(t.state, c["state_topic"]!!.jsonPrimitive.content)
            assertEquals("{{ value_json.$k }}", c["value_template"]!!.jsonPrimitive.content)
        }
        for (k in Discovery.NUMBERS) assertEquals("number", cmps[k]!!.jsonObject["p"]!!.jsonPrimitive.content)
        assertEquals("text", cmps[Discovery.URL]!!.jsonObject["p"]!!.jsonPrimitive.content)
        assertEquals(255, cmps[Discovery.URL]!!.jsonObject["max"]!!.jsonPrimitive.content.toInt())
        for (k in listOf(Discovery.SPEAK, Discovery.MESSAGE, Discovery.PLAY_SOUND)) {
            val c = cmps[k]!!.jsonObject
            assertEquals("notify", c["p"]!!.jsonPrimitive.content)
            assertEquals(t.command(k), c["command_topic"]!!.jsonPrimitive.content)
            assertFalse(c.containsKey("state_topic"))
        }
        assertEquals("PRESS", cmps[Discovery.RELOAD]!!.jsonObject["payload_press"]!!.jsonPrimitive.content)
        assertEquals(t.motion, cmps[Discovery.MOTION]!!.jsonObject["state_topic"]!!.jsonPrimitive.content)
        assertEquals("motion", cmps[Discovery.MOTION]!!.jsonObject["device_class"]!!.jsonPrimitive.content)
        // Sound: a binary sensor on its own topic, plus the switch and the threshold that configure it.
        val sound = cmps[Discovery.SOUND]!!.jsonObject
        assertEquals("binary_sensor", sound["p"]!!.jsonPrimitive.content)
        assertEquals("faceplate/ab12cd34/sound", sound["state_topic"]!!.jsonPrimitive.content)
        assertEquals("sound", sound["device_class"]!!.jsonPrimitive.content)
        assertTrue(sound.containsKey("off_delay"))
        val threshold = cmps[Discovery.SOUND_THRESHOLD]!!.jsonObject
        assertEquals(3, threshold["min"]!!.jsonPrimitive.content.toInt())
        assertEquals(40, threshold["max"]!!.jsonPrimitive.content.toInt())
        assertEquals("dB", threshold["unit_of_measurement"]!!.jsonPrimitive.content)
        assertEquals(t.camera, cmps[Discovery.CAMERA]!!.jsonObject["topic"]!!.jsonPrimitive.content)
        assertEquals("image/jpeg", cmps["screenshot_image"]!!.jsonObject["content_type"]!!.jsonPrimitive.content)
        assertEquals("%", cmps[Discovery.BATTERY]!!.jsonObject["unit_of_measurement"]!!.jsonPrimitive.content)
        assertEquals("diagnostic", cmps[Discovery.BATTERY]!!.jsonObject["entity_category"]!!.jsonPrimitive.content)
    }

    @Test
    fun `reboot button only for a device owner, removed otherwise`() {
        // Not device owner: the component reduced to its platform, Home Assistant's "remove it" form.
        val removed = Discovery.payload(t, info)["cmps"]!!.jsonObject[Discovery.REBOOT]!!.jsonObject
        assertEquals(setOf("p"), removed.keys)
        assertEquals("button", removed["p"]!!.jsonPrimitive.content)
        val present = Discovery.payload(t, Discovery.DeviceInfo("x", "a", "m", "1", null, canReboot = true))["cmps"]!!.jsonObject[Discovery.REBOOT]!!.jsonObject
        assertEquals(t.command(Discovery.REBOOT), present["command_topic"]!!.jsonPrimitive.content)
    }

    private fun snapshot() = KioskSnapshot(
        screenOn = true, screensaver = false, motionDetection = true, soundDetection = true, soundThresholdDb = 15, maintenance = false, kioskMode = true,
        brightnessPct = 80, screensaverBrightnessPct = 5, screensaverTimerSec = 60, screenOffTimerSec = 600, volumePct = 40,
        url = "http://ha:8123/lovelace-wall/0", batteryPct = 100, batteryTempC = 24.3, plugged = true, illuminance = 123.46,
        ip = "192.168.1.50", wakeReason = "touch", appVersion = "1.2.3",
        settings = KioskSettings(
            startUrl = "http://ha:8123/kitchen", haToken = "secret-token", mqttPassword = "secret-password", settingsPin = "4711", tabletTtsRate = 1.1f,
            streamEnabled = true, streamUser = "stream-user", streamPassword = "stream-password",
        ),
        screenState = Discovery.SCREEN_AWAKE, brightnessNowPct = 64, soundLevelDb = 41.6, motionLevelPct = 7,
        batteryState = "charging", powerSource = "ac", batteryHealth = "good", batteryVolts = 4.1234,
        wifiSignalDbm = -58, wifiLinkMbps = 72, memoryFreeMb = 812, storageFreeGb = 11.26, uptimeSec = 3725, appUptimeSec = 59,
        cameraActive = true, microphoneActive = false, audioPlaying = false, onScreen = true, orientation = "landscape",
        tiltDeg = 88.4, near = null, pressureHpa = null, ambientTempC = null, humidityPct = null,
    )

    @Test
    fun `state payload carries every key the templates read`() {
        val s = Discovery.statePayload(snapshot())
        assertEquals("ON", s[Discovery.SCREEN]!!.jsonPrimitive.content)
        assertEquals("OFF", s[Discovery.SCREENSAVER]!!.jsonPrimitive.content)
        assertEquals("ON", s[Discovery.KIOSK_MODE]!!.jsonPrimitive.content)
        assertEquals("ON", s[Discovery.SOUND_DETECTION]!!.jsonPrimitive.content)
        assertEquals(15, s[Discovery.SOUND_THRESHOLD]!!.jsonPrimitive.content.toInt())
        assertEquals(80, s[Discovery.BRIGHTNESS]!!.jsonPrimitive.content.toInt())
        assertEquals(600, s[Discovery.SCREEN_OFF_TIMER]!!.jsonPrimitive.content.toInt())
        assertEquals("http://ha:8123/lovelace-wall/0", s[Discovery.URL]!!.jsonPrimitive.content)
        assertEquals("ON", s[Discovery.PLUGGED]!!.jsonPrimitive.content)
        assertEquals(123.5, s[Discovery.ILLUMINANCE]!!.jsonPrimitive.content.toDouble(), 0.001)
        assertEquals(JsonNull, Discovery.statePayload(snapshot().copy(illuminance = null))[Discovery.ILLUMINANCE])
        // A text entity holds at most 255 characters.
        val long = Discovery.statePayload(snapshot().copy(url = "http://x/" + "a".repeat(400)))
        assertEquals(255, long[Discovery.URL]!!.jsonPrimitive.content.length)
        // Every component that reads the shared state has its key in the payload.
        val cmps = Discovery.payload(t, info)["cmps"]!!.jsonObject
        cmps.forEach { (_, c) ->
            val o = c.jsonObject
            if (o["state_topic"]?.jsonPrimitive?.content == t.state) {
                val key = Regex("value_json\\.(\\w+)").find(o["value_template"]!!.jsonPrimitive.content)!!.groupValues[1]
                assertTrue(key, s.containsKey(key))
            }
        }
    }

    @Test
    fun `commands parse the way Home Assistant sends them`() {
        assertEquals(Command.Switch("screen", true), Discovery.parseCommand("screen", "ON"))
        assertEquals(Command.Switch("screen", false), Discovery.parseCommand("screen", "OFF"))
        assertEquals(Command.Number("brightness", 42.0), Discovery.parseCommand("brightness", "42"))
        assertEquals(Command.Number("brightness", 42.5), Discovery.parseCommand("brightness", "42.5"))
        assertEquals(Command.Text("speak", "Door is open"), Discovery.parseCommand("speak", "Door is open"))
        assertEquals(Command.Text("url", "http://x/y"), Discovery.parseCommand("url", "http://x/y"))
        assertEquals(Command.Press("reload"), Discovery.parseCommand("reload", "PRESS"))
        assertEquals(Command.Switch("sound_detection", true), Discovery.parseCommand("sound_detection", "ON"))
        assertEquals(Command.Number("sound_threshold", 18.0), Discovery.parseCommand("sound_threshold", "18"))
        assertEquals(Command.Unknown("screen", "maybe"), Discovery.parseCommand("screen", "maybe"))
        assertEquals(Command.Unknown("brightness", "bright"), Discovery.parseCommand("brightness", "bright"))
        assertEquals(Command.Unknown("fly", "1"), Discovery.parseCommand("fly", "1"))
        assertEquals(Command.Press("check_update"), Discovery.parseCommand("check_update", "PRESS"))
        assertEquals(Command.Press("update"), Discovery.parseCommand("update", "INSTALL"))
        assertEquals(Command.Unknown("update", "1.2.3"), Discovery.parseCommand("update", "1.2.3"))
    }

    @Test
    fun `the app is an update entity with an install command`() {
        val c = Discovery.payload(t, info)["cmps"]!!.jsonObject[Discovery.UPDATE]!!.jsonObject
        assertEquals("update", c["p"]!!.jsonPrimitive.content)
        assertEquals("faceplate/ab12cd34/update", c["state_topic"]!!.jsonPrimitive.content)
        assertFalse(c.containsKey("value_template")) // Home Assistant reads the JSON state itself
        assertEquals(t.command(Discovery.UPDATE), c["command_topic"]!!.jsonPrimitive.content)
        assertEquals("INSTALL", c["payload_install"]!!.jsonPrimitive.content)

        val idle = Discovery.updatePayload("0.1.1", null, "", inProgress = false, percent = null)
        assertEquals("0.1.1", idle["installed_version"]!!.jsonPrimitive.content)
        assertEquals("0.1.1", idle["latest_version"]!!.jsonPrimitive.content) // nothing newer known: up to date
        assertEquals("false", idle["in_progress"]!!.jsonPrimitive.content)
        assertEquals(JsonNull, idle["update_percentage"])
        // Home Assistant validates the update JSON's keys, so the status text travels on its own topic.
        assertEquals(setOf("installed_version", "latest_version", "release_summary", "in_progress", "update_percentage"), idle.keys)
        val status = Discovery.payload(t, info)["cmps"]!!.jsonObject[Discovery.UPDATE_STATUS]!!.jsonObject
        assertEquals("faceplate/ab12cd34/update_status", status["state_topic"]!!.jsonPrimitive.content)
        assertFalse(status.containsKey("value_template"))
        assertEquals("Not checked yet", Discovery.updateStatus(" "))
        assertEquals(255, Discovery.updateStatus("s".repeat(300)).length)

        val busy = Discovery.updatePayload("0.1.1", "0.1.2", "n".repeat(400), inProgress = true, percent = 40)
        assertEquals("0.1.2", busy["latest_version"]!!.jsonPrimitive.content)
        assertEquals(255, busy["release_summary"]!!.jsonPrimitive.content.length)
        assertEquals("true", busy["in_progress"]!!.jsonPrimitive.content)
        assertEquals(40, busy["update_percentage"]!!.jsonPrimitive.content.toInt())
    }

    private val everySensor = Discovery.DeviceInfo(
        "x", "a", "m", "1", null, canReboot = false,
        sensors = setOf(Discovery.TILT, Discovery.MOVED, Discovery.NEAR, Discovery.PRESSURE, Discovery.AMBIENT_TEMPERATURE, Discovery.HUMIDITY),
    )

    @Test
    fun `sensors of hardware the tablet lacks are not announced`() {
        val optional = listOf(Discovery.TILT, Discovery.MOVED, Discovery.NEAR, Discovery.PRESSURE, Discovery.AMBIENT_TEMPERATURE, Discovery.HUMIDITY)
        val without = Discovery.payload(t, info)["cmps"]!!.jsonObject
        for (k in optional) assertFalse(k, without.containsKey(k))
        val with = Discovery.payload(t, everySensor)["cmps"]!!.jsonObject
        for (k in optional) assertTrue(k, with.containsKey(k))
        assertEquals(t.moved, with[Discovery.MOVED]!!.jsonObject["state_topic"]!!.jsonPrimitive.content)
        // A Fire HD 10: the accelerometer only.
        val fire = Discovery.payload(t, Discovery.DeviceInfo("x", "a", "m", "1", null, false, sensors = setOf(Discovery.TILT, Discovery.MOVED)))["cmps"]!!.jsonObject
        assertTrue(fire.containsKey(Discovery.TILT))
        assertFalse(fire.containsKey(Discovery.NEAR))
    }

    @Test
    fun `the new sensors read the shared state and say unknown without a reading`() {
        val cmps = Discovery.payload(t, everySensor)["cmps"]!!.jsonObject
        assertEquals("sound_pressure", cmps[Discovery.SOUND_LEVEL]!!.jsonObject["device_class"]!!.jsonPrimitive.content)
        assertEquals("dB", cmps[Discovery.SOUND_LEVEL]!!.jsonObject["unit_of_measurement"]!!.jsonPrimitive.content)
        assertEquals("signal_strength", cmps[Discovery.WIFI_SIGNAL]!!.jsonObject["device_class"]!!.jsonPrimitive.content)
        assertEquals(Discovery.SCREEN_STATES, cmps[Discovery.SCREEN_STATE]!!.jsonObject["options"]!!.jsonArray.map { it.jsonPrimitive.content })
        val s = Discovery.statePayload(snapshot())
        assertEquals(42, s[Discovery.SOUND_LEVEL]!!.jsonPrimitive.content.toInt())
        assertEquals(7, s[Discovery.MOTION_LEVEL]!!.jsonPrimitive.content.toInt())
        assertEquals("awake", s[Discovery.SCREEN_STATE]!!.jsonPrimitive.content)
        assertEquals(4.12, s[Discovery.BATTERY_VOLTAGE]!!.jsonPrimitive.content.toDouble(), 0.0001)
        assertEquals(-58, s[Discovery.WIFI_SIGNAL]!!.jsonPrimitive.content.toInt())
        assertEquals(11.3, s[Discovery.STORAGE_FREE]!!.jsonPrimitive.content.toDouble(), 0.0001)
        assertEquals(3720, s[Discovery.UPTIME]!!.jsonPrimitive.content.toInt()) // whole minutes
        assertEquals(0, s[Discovery.APP_UPTIME]!!.jsonPrimitive.content.toInt())
        assertEquals("ON", s[Discovery.CAMERA_ACTIVE]!!.jsonPrimitive.content)
        assertEquals("OFF", s[Discovery.MICROPHONE_ACTIVE]!!.jsonPrimitive.content)
        assertEquals(88, s[Discovery.TILT]!!.jsonPrimitive.content.toInt())
        assertEquals(JsonNull, s[Discovery.NEAR])
        // Microphone and camera off, no Wi-Fi: unknown, not zero.
        val off = Discovery.statePayload(snapshot().copy(soundLevelDb = null, motionLevelPct = null, wifiSignalDbm = null, wifiLinkMbps = null, batteryVolts = null))
        for (k in listOf(Discovery.SOUND_LEVEL, Discovery.MOTION_LEVEL, Discovery.WIFI_SIGNAL, Discovery.WIFI_SPEED, Discovery.BATTERY_VOLTAGE)) assertEquals(k, JsonNull, off[k])
        assertEquals("ON", Discovery.statePayload(snapshot().copy(near = true))[Discovery.NEAR]!!.jsonPrimitive.content)
    }

    @Test
    fun `camera entity is removed while camera pictures are off`() {
        val off = Discovery.payload(t, Discovery.DeviceInfo("x", "a", "m", "1", null, false, cameraPictures = false))["cmps"]!!.jsonObject[Discovery.CAMERA]!!.jsonObject
        assertEquals(setOf("p"), off.keys)
        assertEquals("camera", off["p"]!!.jsonPrimitive.content)
    }

    @Test
    fun `every setting is an editable entity with its state`() {
        val cmps = Discovery.payload(t, info)["cmps"]!!.jsonObject
        val s = Discovery.statePayload(snapshot())
        val platforms = mapOf("auto_brightness" to "switch", "tablet_tts_rate" to "number", "screen_off_mode" to "select", "start_url" to "text")
        for (e in SettingEntities.ALL) {
            val c = cmps[e.key]!!.jsonObject
            assertEquals(e.key, t.command(e.key), c["command_topic"]!!.jsonPrimitive.content)
            assertEquals(e.key, t.state, c["state_topic"]!!.jsonPrimitive.content)
            assertEquals(e.key, "config", c["entity_category"]!!.jsonPrimitive.content)
            assertTrue(e.key, s.containsKey(e.key))
            platforms[e.key]?.let { assertEquals(e.key, it, c["p"]!!.jsonPrimitive.content) }
        }
        assertEquals("http://ha:8123/kitchen", s["start_url"]!!.jsonPrimitive.content)
        assertEquals(1.1, s["tablet_tts_rate"]!!.jsonPrimitive.content.toDouble(), 0.0)
        assertEquals("Dark screen", s["screen_off_mode"]!!.jsonPrimitive.content)
        assertEquals(ScreenOffMode.entries.map { it.label }, cmps["screen_off_mode"]!!.jsonObject["options"]!!.jsonArray.map { it.jsonPrimitive.content })
        // The setting keys don't collide with the entities that were there before.
        val keys = SettingEntities.ALL.map { it.key }
        assertEquals(keys.size, keys.toSet().size)
        assertTrue((keys intersect (Discovery.SWITCHES + Discovery.NUMBERS + Discovery.TEXTS + Discovery.BUTTONS).toSet()).isEmpty())
    }

    @Test
    fun `secrets and the link's own settings never reach Home Assistant`() {
        val discovery = Discovery.payload(t, info).toString()
        val state = Discovery.statePayload(snapshot()).toString()
        for (secret in listOf("secret-token", "secret-password", "4711", "stream-user", "stream-password")) {
            assertFalse(state.contains(secret))
            assertFalse(discovery.contains(secret))
        }
        for (key in listOf("pin", "settings_pin", "ha_token", "token", "mqtt_password", "mqtt_host", "mqtt_port", "mqtt_user", "mqtt_enabled", "device_id", "stream_user", "stream_password")) {
            assertNull(key, SettingEntities.find(key))
            assertEquals(Command.Unknown(key, "x"), Discovery.parseCommand(key, "x"))
        }
    }

    @Test
    fun `setting commands change the settings and bad values are refused`() {
        val base = KioskSettings()
        fun send(key: String, payload: String): KioskSettings? = SettingEntities.find(key)!!.apply(base, Discovery.parseCommand(key, payload))
        assertEquals(true, send("auto_brightness", "ON")!!.autoBrightness)
        assertEquals(false, send("camera_snapshots", "OFF")!!.cameraSnapshots)
        assertEquals(true, send("sound_sensor", "ON")!!.soundSensor)
        assertEquals(true, send("motion_sensor", "ON")!!.motionSensor)
        assertNull(send("auto_brightness", "maybe"))
        assertEquals(ScreenOffMode.DISPLAY_OFF, send("screen_off_mode", "Display off")!!.screenOffMode)
        assertEquals(Sensitivity.HIGH, send("motion_sensitivity", "high")!!.motionSensitivity)
        assertEquals(Sensitivity.LOW, send("motion_sensitivity", "LOW")!!.motionSensitivity)
        assertNull(send("motion_sensitivity", "extreme"))
        assertEquals(1.5f, send("tablet_tts_rate", "1.5")!!.tabletTtsRate, 0.0001f)
        assertEquals(2f, send("tablet_tts_pitch", "9")!!.tabletTtsPitch, 0.0001f) // clamped to the entity's range
        assertNull(send("tablet_tts_rate", "fast"))
        val started = send("start_url", " http://ha:8123/kitchen-tablet/home ")!!
        assertEquals("http://ha:8123/kitchen-tablet/home", started.startUrl)
        assertTrue(started.setupDone)
        assertNull(send("start_url", "javascript:alert(1)"))
        assertEquals("", send("start_url", "")!!.startUrl)
        assertEquals("Kitchen tablet", send("device_name", "Kitchen tablet")!!.deviceName)
        assertEquals("tts.google_en_com", send("tts_engine", "tts.google_en_com")!!.ttsEngine)
        assertNull(send("ha_url", "homeassistant"))
        assertEquals(0.5f, send("settings_tap_x", "50")!!.settingsTapX, 0.0001f)
        assertEquals(1f, send("settings_tap_y", "250")!!.settingsTapY, 0.0001f) // clamped to the entity's range
        assertEquals(2, send("settings_taps", "2")!!.settingsTaps)
        assertEquals(KioskSettings.SETTINGS_TAPS_MAX, send("settings_taps", "99")!!.settingsTaps)
        assertNull(send("settings_taps", "two"))
    }

    @Test
    fun `the camera stream has a switch, its settings and a status, and is typed where sliding makes no sense`() {
        val cmps = Discovery.payload(t, info)["cmps"]!!.jsonObject
        assertEquals("switch", cmps["camera_stream"]!!.jsonObject["p"]!!.jsonPrimitive.content)
        assertEquals("box", cmps["stream_port"]!!.jsonObject["mode"]!!.jsonPrimitive.content)
        assertEquals("slider", cmps["stream_fps"]!!.jsonObject["mode"]!!.jsonPrimitive.content)
        assertEquals("slider", cmps["tablet_tts_rate"]!!.jsonObject["mode"]!!.jsonPrimitive.content)
        assertEquals(Discovery.STREAM_STATES, cmps[Discovery.STREAM_STATUS]!!.jsonObject["options"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(StreamState.entries.map { it.key }, Discovery.STREAM_STATES)
        val s = Discovery.statePayload(snapshot().copy(streamState = StreamState.STREAMING.key, streamViewers = 2))
        assertEquals("ON", s["camera_stream"]!!.jsonPrimitive.content)
        assertEquals("streaming", s[Discovery.STREAM_STATUS]!!.jsonPrimitive.content)
        assertEquals(2, s[Discovery.STREAM_VIEWERS]!!.jsonPrimitive.content.toInt())
        assertEquals("off", Discovery.statePayload(snapshot())[Discovery.STREAM_STATUS]!!.jsonPrimitive.content)

        val base = KioskSettings()
        fun send(key: String, payload: String): KioskSettings? = SettingEntities.find(key)!!.apply(base, Discovery.parseCommand(key, payload))
        assertEquals(true, send("camera_stream", "ON")!!.streamEnabled)
        assertEquals(false, send("stream_audio", "OFF")!!.streamAudio)
        assertEquals(StreamResolution.SD, send("stream_resolution", "640 × 480")!!.streamResolution)
        assertEquals(StreamLens.BACK, send("stream_lens", "Back")!!.streamLens)
        assertEquals(30, send("stream_fps", "99")!!.streamFps) // clamped to the entity's range
        assertEquals(2000, send("stream_bitrate", "2000")!!.streamBitrateKbps)
        assertEquals(9554, send("stream_port", "9554")!!.streamPort)
        assertEquals(0, send("stream_http_port", "0")!!.streamHttpPort)
        assertEquals("cams/kitchen", send("stream_path", "cams/kitchen")!!.streamPath)
        assertNull(send("stream_path", ""))
    }

    @Test
    fun `new buttons parse`() {
        assertEquals(Command.Press("stop_audio"), Discovery.parseCommand("stop_audio", "PRESS"))
        assertEquals(Command.Press("foreground"), Discovery.parseCommand("foreground", "PRESS"))
    }

    @Test
    fun `power saving has its switch, its parts and what it is doing`() {
        val cmps = Discovery.payload(t, info)["cmps"]!!.jsonObject
        assertEquals("switch", cmps["power_saving"]!!.jsonObject["p"]!!.jsonPrimitive.content)
        assertEquals("binary_sensor", cmps[Discovery.POWER_SAVING_ACTIVE]!!.jsonObject["p"]!!.jsonPrimitive.content)
        assertEquals(listOf("off", "switch", "schedule", "low_battery", "on_battery"), cmps[Discovery.POWER_SAVING_REASON]!!.jsonObject["options"]!!.jsonArray.map { it.jsonPrimitive.content })
        val off = Discovery.statePayload(snapshot())
        assertEquals("OFF", off[Discovery.POWER_SAVING_ACTIVE]!!.jsonPrimitive.content)
        assertEquals("off", off[Discovery.POWER_SAVING_REASON]!!.jsonPrimitive.content)
        assertEquals("23:00", off["power_saving_start"]!!.jsonPrimitive.content)
        assertEquals("06:00", off["power_saving_end"]!!.jsonPrimitive.content)
        val on = Discovery.statePayload(snapshot().copy(powerSavingReason = "schedule"))
        assertEquals("ON", on[Discovery.POWER_SAVING_ACTIVE]!!.jsonPrimitive.content)
        assertEquals("schedule", on[Discovery.POWER_SAVING_REASON]!!.jsonPrimitive.content)

        val base = KioskSettings()
        fun send(key: String, payload: String): KioskSettings? = SettingEntities.find(key)!!.apply(base, Discovery.parseCommand(key, payload))
        assertEquals(true, send("power_saving", "ON")!!.powerSaving)
        assertEquals(22 * 60 + 30, send("power_saving_start", "22:30")!!.powerSaveStartMin)
        assertEquals(7 * 60, send("power_saving_end", "07:00:00")!!.powerSaveEndMin)
        assertNull(send("power_saving_start", "late"))
        assertEquals(95, send("power_saving_battery_level", "200")!!.powerSaveBatteryLevel)
        assertEquals(false, send("power_saving_stream", "OFF")!!.powerSaveStream)
    }
}
