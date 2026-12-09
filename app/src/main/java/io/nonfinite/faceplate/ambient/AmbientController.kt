package io.nonfinite.faceplate.ambient

import android.content.Context
import android.os.SystemClock
import io.nonfinite.faceplate.data.KioskSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.log10
import kotlin.math.roundToInt

/** What the tablet's own sensors currently see. */
data class Ambient(
    val lightSource: LightSource = LightSource.NONE,
    /** Smoothed room light in lux, or null without a light sensor and camera. */
    val lux: Double? = null,
    /** How far the latest light reading was from the settled level, in stops, and when it was taken (elapsed realtime). */
    val lightChangeStops: Float = 0f,
    val lightChangeAtMs: Long = 0L,
    /** Fraction of the camera grid that moved in the last frame. */
    val presenceLevel: Float = 0f,
    val cameraActive: Boolean = false,
    /** The microphone is delivering loudness readings (wake on sound). */
    val micActive: Boolean = false,
    /** How many dB the room is above its usual background right now; 0 while the microphone is off. */
    val soundOverDb: Int = 0,
)

/**
 * Uses the tablet's own sensors like a wall panel does: someone walking up, a sound in the room or the lights changing
 * wakes the screen, and the brightness can follow the room light.
 */
class AmbientController(
    context: Context,
    private val settings: StateFlow<KioskSettings>,
    /** Called (from a sensor or camera thread) with the reason when the screen should wake. */
    private val onWake: (reason: String) -> Unit,
    /** Called (from the camera thread) with the frame time whenever movement is seen, wake or not. */
    private val onMotion: (timeMs: Long) -> Unit = {},
    /** Called (from the microphone thread) with the time whenever a sound stands out from the room's background. */
    private val onSound: (timeMs: Long) -> Unit = {},
    /** True while the tablet itself is playing something, which the microphone would otherwise hear as a sound. */
    private val ownSound: () -> Boolean = { false },
) {
    private val presence = PresenceDetector(PresenceThresholds.of(settings.value.motionSensitivity))
    private val lightChange = LightChangeDetector(settings.value.lightChangeThreshold.toDouble())
    // LED flicker would otherwise make the brightness (and the lights-changed wake) chase single sensor readings.
    private val flicker = LuxFlickerFilter()
    private val steadyLux = SteadyLux()
    private val lightSensor = LightSensorSource(context) { onLux(it, LightSource.SENSOR) }
    val camera = CameraWatcher(context, ::onCameraFrame)
    private val sound = SoundDetector(settings.value.soundThreshold)
    val microphone = SoundWatcher(context, ::onSoundLevel, ::onMicrophoneActive)
    // What Home Assistant's Sound level and Movement sensors report: a few seconds, not one instant.
    private val soundLevels = RollingWindow(SENSOR_WINDOW_MS)
    private val motionLevels = RollingWindow(SENSOR_WINDOW_MS)

    private var lightSource = LightSource.NONE
    private val _ambient = MutableStateFlow(Ambient())
    val ambient: StateFlow<Ambient> = _ambient.asStateFlow()

    /** The camera stream has the camera (or the microphone) open and feeds the detectors in the watchers' place. */
    @Volatile private var streamCamera = false
    @Volatile private var streamMicrophone = false

    /** A camera is delivering frames: the watcher's, or the camera stream's. */
    val cameraRunning: Boolean get() = camera.active || streamCamera

    /** The microphone is delivering: the loudness watcher's, or the camera stream's. */
    val microphoneRunning: Boolean get() = microphone.active || streamMicrophone

    val hasLightSensor: Boolean get() = lightSensor.available

    /** The camera stream opened or closed the camera. */
    fun setStreamCamera(on: Boolean) {
        streamCamera = on
        synchronized(this) { _ambient.value = _ambient.value.copy(cameraActive = cameraRunning, presenceLevel = 0f) }
    }

    /**
     * A reduced frame from the camera stream. The detectors only look at it while movement is wanted (wake on movement,
     * motion sensing, or a recorder's trigger events); the picture itself is the stream's business.
     */
    fun onStreamFrame(frame: CameraWatcher.Frame) {
        if (settings.value.cameraWanted || settings.value.streamEvents) onCameraFrame(frame)
    }

    /** The camera stream opened or closed the microphone. */
    fun setStreamMicrophone(on: Boolean) {
        streamMicrophone = on
        onMicrophoneActive(on)
    }

    /** The loudness of a tenth of a second of the camera stream's sound, while loudness is wanted (wake on sound or sound sensing). */
    fun onStreamSoundLevel(levelDb: Double, timeMs: Long) {
        if (settings.value.microphoneWanted || settings.value.streamEvents) onSoundLevel(levelDb, timeMs)
    }

    fun start() = lightSensor.start()

    fun stop() = lightSensor.stop()

    /** Our own screen lights up the room and the camera's view: ignore that for a moment. */
    @Synchronized
    fun suppressSelfChange(nowMs: Long = SystemClock.elapsedRealtime()) {
        presence.suppress(nowMs + SELF_CHANGE_GRACE_MS)
        lightChange.suppress(nowMs + SELF_CHANGE_GRACE_MS)
    }

    /** The room light the brightness follows, advanced to now (sensors only report changes). */
    @Synchronized
    fun lux(nowMs: Long = SystemClock.elapsedRealtime()): Double? {
        steadyLux.advance(nowMs)
        return steadyLux.lux
    }

    /**
     * How loud the room was over the last seconds, in dB above digital silence (0 = silent, about 90 = as loud as the
     * microphone can take). Not a calibrated sound pressure level: good for comparing and for thresholds. Null while
     * the microphone is off.
     */
    @Synchronized
    fun soundLevelDb(nowMs: Long = SystemClock.elapsedRealtime()): Double? =
        if (!microphoneRunning) null else soundLevels.meanDb(nowMs)?.let { it - SoundDetector.MIN_DB }

    /** The largest share of the camera's view that moved in the last seconds, 0-100 %. Null while the camera is off. */
    @Synchronized
    fun motionLevelPercent(nowMs: Long = SystemClock.elapsedRealtime()): Int? =
        if (!cameraRunning) null else motionLevels.max(nowMs)?.let { (it * 100).roundToInt() }

    /**
     * The detectors are updated under this object's monitor; the callbacks run outside it, because [onWake] takes
     * the screen controller's monitor, which in turn calls [lux] here (a lock-order inversion otherwise).
     */
    private fun onLux(lux: Double, source: LightSource) {
        // Prefer the real light sensor; the camera estimate is only a fallback.
        if (source == LightSource.CAMERA && lightSensor.available) return
        val jumped = synchronized(this) {
            lightSource = source
            val t = SystemClock.elapsedRealtime()
            val filtered = flicker.add(lux, t)
            steadyLux.update(filtered, t)
            lightChange.thresholdStops = settings.value.lightChangeThreshold.toDouble() // applied live
            val jumped = lightChange.update(filtered, t)
            _ambient.value = _ambient.value.copy(
                lightSource = lightSource, lux = steadyLux.lux, cameraActive = cameraRunning,
                lightChangeStops = lightChange.changeStops.toFloat(), lightChangeAtMs = t,
            )
            jumped
        }
        if (jumped && settings.value.wakeOnLightChange) onWake("lights changed")
    }

    /** Runs on the camera executor. */
    private fun onCameraFrame(frame: CameraWatcher.Frame) {
        val moved = synchronized(this) {
            presence.thresholds = PresenceThresholds.of(settings.value.motionSensitivity) // applied live
            val moved = presence.process(frame.grid, frame.timeMs)
            motionLevels.add(presence.level.toDouble(), frame.timeMs)
            _ambient.value = _ambient.value.copy(presenceLevel = presence.level, cameraActive = cameraRunning)
            moved
        }
        if (moved) {
            onMotion(frame.timeMs)
            if (settings.value.motionDetection) onWake("movement")
        }
        CameraLux.estimate(frame.meanY, frame.exposureNs, frame.iso)?.let { onLux(it, LightSource.CAMERA) }
    }

    /** Runs on the microphone thread, ten times a second: keep it light. */
    private fun onSoundLevel(levelDb: Double, timeMs: Long) {
        val candidate = synchronized(this) {
            sound.thresholdDb = settings.value.soundThreshold // applied live
            val candidate = sound.process(levelDb, timeMs)
            soundLevels.add(if (levelDb.isNaN()) SoundDetector.MIN_DB else levelDb.coerceIn(SoundDetector.MIN_DB, 0.0), timeMs)
            val over = sound.overDb.roundToInt().coerceAtLeast(0)
            if (_ambient.value.soundOverDb != over) _ambient.value = _ambient.value.copy(soundOverDb = over)
            candidate
        }
        if (!candidate) return
        // Asked only when something was heard: what the tablet says or plays itself is not a sound in the room.
        if (ownSound()) {
            synchronized(this) { sound.suppress(timeMs + OWN_SOUND_GRACE_MS) }
            return
        }
        onSound(timeMs)
        if (settings.value.soundDetection) onWake("sound")
    }

    /** Runs on the microphone thread. A restarted microphone learns the room's background anew. */
    private fun onMicrophoneActive(on: Boolean) = synchronized(this) {
        sound.reset()
        soundLevels.clear()
        _ambient.value = _ambient.value.copy(micActive = on || microphoneRunning, soundOverDb = 0)
    }

    companion object {
        private const val SELF_CHANGE_GRACE_MS = 2500L
        private const val OWN_SOUND_GRACE_MS = 1000L
        private const val SENSOR_WINDOW_MS = 10_000L

        /** Log curve: 0 lux -> min, 1000+ lux (bright daylight indoors) -> max. */
        fun brightnessFor(lux: Double, min: Float, max: Float): Float {
            val t = (log10(lux.coerceAtLeast(0.0) + 1.0) / 3.0).coerceIn(0.0, 1.0).toFloat()
            return min + (max - min) * t
        }
    }
}
