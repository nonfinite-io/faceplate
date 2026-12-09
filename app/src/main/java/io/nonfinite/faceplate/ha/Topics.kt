package io.nonfinite.faceplate.ha

/** The MQTT topics of one tablet. Everything under `faceplate/<deviceId>/`. */
class Topics(val deviceId: String, val discoveryPrefix: String = "homeassistant") {
    val base = "$PREFIX/$deviceId"
    /** `online` / `offline`, retained; the broker publishes `offline` for us when the connection drops. */
    val availability = "$base/availability"
    /** One retained JSON object with every entity's state ([Discovery.statePayload]). */
    val state = "$base/state"
    /** `ON` whenever movement is seen; Home Assistant turns the sensor off by itself after [Discovery.MOTION_OFF_DELAY_SEC]. */
    val motion = "$base/motion"
    /** `ON` whenever the microphone hears a sound; Home Assistant turns the sensor off by itself, as with [motion]. */
    val sound = "$base/sound"
    /** `ON` whenever the accelerometer feels the tablet being bumped or picked up; switched off by Home Assistant, as with [motion]. */
    val moved = "$base/moved"
    /** The latest front-camera frame, JPEG bytes. */
    val camera = "$base/camera"
    /** The latest screenshot, JPEG bytes. */
    val screenshot = "$base/screenshot"
    /** The update entity's retained JSON ([Discovery.updatePayload]). */
    val update = "$base/update"
    /** The updater's last message, plain text, retained. */
    val updateStatus = "$base/update_status"
    /** Device-based discovery: one config for the device and all its entities. */
    val discovery = "$discoveryPrefix/device/${PREFIX}_$deviceId/config"
    /** Home Assistant's own birth/will topic; `online` means it wants the discovery again. */
    val haStatus = "$discoveryPrefix/status"

    fun command(key: String) = "$base/cmd/$key"
    val commandFilter = "$base/cmd/#"

    /** The command key of a topic, or null when it isn't one of ours. */
    fun commandKey(topic: String): String? {
        val prefix = "$base/cmd/"
        return if (topic.startsWith(prefix) && topic.length > prefix.length) topic.substring(prefix.length) else null
    }

    companion object {
        const val PREFIX = "faceplate"
    }
}
