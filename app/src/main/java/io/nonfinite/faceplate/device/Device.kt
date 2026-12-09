package io.nonfinite.faceplate.device

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.nonfinite.faceplate.BuildConfig
import io.nonfinite.faceplate.ambient.AmbientController
import io.nonfinite.faceplate.data.KioskSettings
import io.nonfinite.faceplate.data.SettingsStore
import io.nonfinite.faceplate.data.SpeechSource
import io.nonfinite.faceplate.ha.Discovery
import io.nonfinite.faceplate.ha.HaClient
import io.nonfinite.faceplate.ha.KioskSnapshot
import io.nonfinite.faceplate.kiosk.Kiosk
import io.nonfinite.faceplate.power.PowerSaver
import io.nonfinite.faceplate.power.PowerSaving
import io.nonfinite.faceplate.screen.ScreenController
import io.nonfinite.faceplate.screen.ScreenPhase
import io.nonfinite.faceplate.service.StreamService
import io.nonfinite.faceplate.stream.CameraStream
import io.nonfinite.faceplate.stream.StreamConfig
import io.nonfinite.faceplate.stream.StreamState
import io.nonfinite.faceplate.system.Permissions
import io.nonfinite.faceplate.ui.MainActivity
import io.nonfinite.faceplate.update.Updater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** What the activity offers while it is on screen: the web view and the window. */
interface KioskHost {
    fun loadUrl(url: String)
    fun reload()
    fun clearCache()
    fun clearWebStorage()
    fun clearCookies()
    fun evaluateJavascript(code: String)
    /** JPEG of the window, or null when it can't be captured. Call from a worker thread. */
    fun screenshotJpeg(): ByteArray?
    fun moveToBack()
    fun restart()
    fun close()
    /** Opens another screen (Android's "update this app?") on top of the kiosk; false when it couldn't. */
    fun launch(intent: Intent): Boolean
}

/** The last thing the tablet said or tried to say, for the settings page. */
data class SpeechResult(val text: String, val via: String, val error: String? = null)

/**
 * The one object Home Assistant (through the MQTT bridge), the service and the UI act on. Lives in the Application;
 * the activity attaches as [KioskHost] while it is on screen. Anything that touches views runs on the main thread.
 */
class Device(private val context: Context, private val scope: CoroutineScope, val settings: SettingsStore, val kiosk: Kiosk) {
    private val main = Handler(Looper.getMainLooper())
    private val facts = DeviceFacts(context)
    val sounds = Sounds(context)
    val ha = HaClient(settings.settings)
    /** App updates from Home Assistant. */
    val updater = Updater(context, scope, settings.settings)
    private val _motion = MutableSharedFlow<Long>(extraBufferCapacity = 8)
    /** Emits (elapsed-realtime ms) whenever the front camera sees movement, whether or not it wakes the screen. */
    val motion: SharedFlow<Long> = _motion.asSharedFlow()
    private val _sound = MutableSharedFlow<Long>(extraBufferCapacity = 8)
    /** Emits (elapsed-realtime ms) whenever the microphone hears a sound that stands out from the room's background. */
    val sound: SharedFlow<Long> = _sound.asSharedFlow()
    /**
     * Power saving. What costs power (the screen, the detectors, the camera stream, the reporting) follows
     * [PowerSaver.effective] instead of the stored settings; the settings page and Home Assistant show the stored ones.
     */
    val power = PowerSaver(scope, settings.settings, battery = { facts.battery().let { b -> b.level.takeIf { b.levelKnown } to b.plugged } })
    val ambient: AmbientController = AmbientController(
        context, power.effective,
        onWake = { reason -> screen.wake(reason) },
        // Home Assistant's sensors only hear of it while they are switched on; a recorder's trigger events always do.
        onMotion = {
            if (power.effective.value.cameraWanted) _motion.tryEmit(it)
            stream.motionSeen()
        },
        onSound = {
            if (power.effective.value.microphoneWanted) _sound.tryEmit(it)
            stream.soundHeard()
        },
        ownSound = { sounds.isAudible },
    )
    private val _moved = MutableSharedFlow<Long>(extraBufferCapacity = 8)
    /** Emits (elapsed-realtime ms) whenever the accelerometer feels the tablet being bumped or picked up. */
    val moved: SharedFlow<Long> = _moved.asSharedFlow()
    /** The hardware sensors Home Assistant gets; the service starts and stops them with the MQTT link. */
    val sensors = SensorHub(context, onMoved = { _moved.tryEmit(it) }, onChange = { touch() })
    /** The tablet as a network camera for a video recorder; runs inside [StreamService] while it is switched on. */
    val stream = CameraStream(context, power.effective, ambient)
    private val _cameraPermission = MutableStateFlow(Permissions.granted(context, Manifest.permission.CAMERA))
    private val _microphonePermission = MutableStateFlow(Permissions.granted(context, Manifest.permission.RECORD_AUDIO))
    /** The microphone permission as last seen; the activity calls [refreshPermissions] when it may have changed. */
    val microphonePermission: StateFlow<Boolean> = _microphonePermission.asStateFlow()
    val screen: ScreenController = ScreenController(context, scope, power.effective, kiosk, ambient)

    private val _currentUrl = MutableStateFlow("")
    val currentUrl: StateFlow<String> = _currentUrl.asStateFlow()
    private val _overlayMessage = MutableStateFlow("")
    val overlayMessage: StateFlow<String> = _overlayMessage.asStateFlow()
    /** Maintenance mode: the page is shown but touches are ignored. */
    private val _maintenanceMode = MutableStateFlow(false)
    val maintenanceMode: StateFlow<Boolean> = _maintenanceMode.asStateFlow()
    /** Settings opened by the hidden taps. */
    val openSettings = MutableStateFlow(false)
    private val _lastSpeech = MutableStateFlow<SpeechResult?>(null)
    val lastSpeech: StateFlow<SpeechResult?> = _lastSpeech.asStateFlow()
    /** Bumped whenever something an entity shows may have changed; the MQTT bridge republishes the state. */
    val stateVersion = MutableStateFlow(0L)

    @Volatile private var host: KioskHost? = null
    /** A URL asked for while no activity was on screen; loaded as soon as one attaches. */
    @Volatile private var pendingUrl: String? = null

    val isOnScreen: Boolean get() = host != null

    init {
        // The tablet engine (Google's when installed) is started once and follows the setting, so its voices are
        // listed in Settings and the first spoken line doesn't wait for it.
        scope.launch {
            settings.settings.map { it.tabletTtsEngine }.distinctUntilChanged().collect { sounds.selectEngine(it) }
        }
        // The microphone listens exactly while wake on sound or sound sensing is on (and permitted): also with the
        // display off, which is when a sound is the only thing left that can wake it without a touch.
        scope.launch {
            // While the camera stream carries sound it has the microphone and measures the loudness itself.
            combine(power.effective.map { it.microphoneWanted to (it.streamReady && it.streamAudio) }, _microphonePermission, _cameraPermission) { (wanted, streamSound), allowed, camera ->
                wanted && allowed && !(streamSound && camera)
            }
                .distinctUntilChanged()
                .collect { on -> if (on) ambient.microphone.start() else ambient.microphone.stop() }
        }
        // The camera stream follows its switch: it needs its login and the camera permission, and every change to its
        // settings (or to the microphone permission) goes to the service, which restarts what changed.
        scope.launch {
            // A stream that is switched on but paused by power saving says so instead of "off".
            val wanted = power.state.map {
                val off = when {
                    it.effective.streamEnabled -> null
                    it.streamPaused -> StreamState.PAUSED
                    else -> StreamState.OFF
                }
                Triple(off, it.effective.streamReady, StreamConfig.of(it.effective))
            }.distinctUntilChanged()
            combine(wanted, _cameraPermission, _microphonePermission) { s, camera, _ -> s to camera }
                .collect { (s, camera) ->
                    val (off, ready, _) = s
                    val idle = when {
                        off != null -> off
                        !ready -> StreamState.NEEDS_LOGIN
                        !camera -> StreamState.NEEDS_CAMERA
                        else -> null
                    }
                    if (idle == null) {
                        StreamService.start(context)
                    } else {
                        stream.setIdleState(idle)
                        StreamService.stop(context)
                    }
                }
        }
        updater.start()
    }

    /** A runtime permission may have been granted or taken away. */
    fun refreshPermissions() {
        _cameraPermission.value = Permissions.granted(context, Manifest.permission.CAMERA)
        _microphonePermission.value = Permissions.granted(context, Manifest.permission.RECORD_AUDIO)
    }

    /**
     * The kiosk came on screen. Android only lets a service use the camera and the microphone in the background when
     * it was started while the app was visible, so a stream service started at boot is started once more from here.
     */
    fun onKioskVisible() {
        if (power.effective.value.streamReady && _cameraPermission.value) StreamService.start(context)
    }

    fun attach(h: KioskHost) {
        host = h
        touch()
        pendingUrl?.let { pendingUrl = null; onMain { h.loadUrl(it) } }
    }

    fun detach(h: KioskHost) {
        if (host === h) host = null
        touch()
    }

    fun onPageChanged(url: String) {
        _currentUrl.value = url
        touch()
    }

    fun dismissOverlayMessage() {
        _overlayMessage.value = ""
    }

    private fun touch() {
        stateVersion.value++
    }

    // ---- state ----------------------------------------------------------------------------------------------------

    fun snapshot(): KioskSnapshot {
        val s = settings.settings.value
        val sc = screen.state.value
        val battery = facts.battery()
        val wifi = facts.wifi()
        return KioskSnapshot(
            screenOn = sc.screenOn,
            screensaver = sc.phase == ScreenPhase.SCREENSAVER,
            motionDetection = s.motionDetection,
            soundDetection = s.soundDetection,
            soundThresholdDb = s.soundThreshold,
            maintenance = _maintenanceMode.value,
            kioskMode = s.kioskMode,
            brightnessPct = s.screenBrightness,
            screensaverBrightnessPct = s.screensaverBrightness,
            screensaverTimerSec = s.screensaverAfterSec,
            screenOffTimerSec = s.screenOffAfterSec,
            volumePct = sounds.volumePercent(),
            url = _currentUrl.value,
            batteryPct = battery.level,
            batteryTempC = battery.temperatureC,
            plugged = battery.plugged,
            illuminance = ambient.lux(),
            ip = facts.ip4(),
            wakeReason = sc.wakeReason,
            appVersion = BuildConfig.VERSION_NAME,
            settings = s,
            screenState = when (sc.phase) {
                ScreenPhase.AWAKE -> Discovery.SCREEN_AWAKE
                ScreenPhase.SCREENSAVER -> Discovery.SCREEN_SCREENSAVER
                ScreenPhase.OFF -> Discovery.SCREEN_OFF
            },
            brightnessNowPct = percent(sc.brightness),
            soundLevelDb = ambient.soundLevelDb(),
            motionLevelPct = ambient.motionLevelPercent(),
            batteryState = battery.state,
            powerSource = battery.source,
            batteryHealth = battery.health,
            batteryVolts = battery.volts,
            wifiSignalDbm = wifi?.signalDbm,
            wifiLinkMbps = wifi?.linkMbps,
            memoryFreeMb = facts.memory().freeBytes / MEGABYTE,
            storageFreeGb = runCatching { facts.storage().freeBytes.toDouble() / GIGABYTE }.getOrDefault(0.0),
            uptimeSec = facts.uptimeSeconds(),
            appUptimeSec = facts.appUptimeSeconds(),
            cameraActive = ambient.cameraRunning,
            microphoneActive = ambient.microphoneRunning,
            audioPlaying = sounds.isAudible,
            onScreen = isOnScreen,
            orientation = facts.orientation(),
            tiltDeg = sensors.tiltDegrees,
            near = sensors.near,
            pressureHpa = sensors.pressureHpa,
            ambientTempC = sensors.temperatureC,
            humidityPct = sensors.humidityPercent,
            streamState = stream.status.value.state.key,
            streamViewers = stream.status.value.viewers,
            powerSavingReason = power.state.value.reason?.key ?: PowerSaving.REASON_OFF,
        )
    }

    /** The tablet's address on the home network, or "" without one. */
    fun ipAddress(): String = facts.ip4()

    // ---- switches and numbers (Home Assistant entities and the settings page) ----------------------------------------

    fun setScreen(on: Boolean) = if (on) screen.wake("Home Assistant") else screen.screenOff()
    fun setScreensaver(on: Boolean) = if (on) screen.startScreensaver() else screen.stopScreensaver()
    fun setMotionDetection(on: Boolean) = settings.update { it.copy(motionDetection = on) }
    fun setSoundDetection(on: Boolean) = settings.update { it.copy(soundDetection = on) }
    fun setSoundThreshold(db: Int) = settings.update { it.copy(soundThreshold = db) }
    fun setMaintenance(on: Boolean) { _maintenanceMode.value = on; touch() }
    fun setKioskMode(on: Boolean) = settings.update { it.copy(kioskMode = on) }
    fun setBrightness(percent: Int) = settings.update { it.copy(screenBrightness = percent) }
    fun setScreensaverBrightness(percent: Int) = settings.update { it.copy(screensaverBrightness = percent) }
    fun setScreensaverTimer(seconds: Int) = settings.update { it.copy(screensaverAfterSec = seconds) }
    fun setScreenOffTimer(seconds: Int) = settings.update { it.copy(screenOffAfterSec = seconds) }
    fun setVolume(percent: Int) { sounds.setVolume(percent); touch() }

    // ---- the page -------------------------------------------------------------------------------------------------

    fun loadUrl(url: String) {
        val u = url.trim()
        if (!u.startsWith("http://") && !u.startsWith("https://")) {
            Log.w(TAG, "only http(s) pages are shown, got: ${u.take(80)}")
            return
        }
        val h = host
        if (h == null) {
            pendingUrl = u
            toForeground()
        } else {
            onMain { h.loadUrl(u) }
        }
        screen.wake("page change")
    }

    fun loadStartUrl() {
        val url = settings.settings.value.startUrl
        if (url.isNotBlank()) loadUrl(url)
    }

    fun refresh() = onMain { host?.reload() }
    fun clearCache() = onMain { host?.clearCache() }

    /** Cache, web storage and cookies: logs out of Home Assistant in the page. */
    fun clearSiteData() = onMain { host?.let { it.clearCache(); it.clearWebStorage(); it.clearCookies() } }

    fun restartApp() = onMain { host?.restart() ?: toForeground() }
    fun exitApp() = onMain { host?.close() }

    /** False when the tablet can't be rebooted (not device owner). */
    fun reboot(): Boolean = kiosk.reboot()

    fun toForeground() {
        screen.wake("Home Assistant")
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        runCatching { context.startActivity(intent) }.onFailure { Log.w(TAG, "can't come to the foreground: ${it.message}") }
    }

    /**
     * Shows a system screen someone has to answer, from the kiosk activity when it is on screen (a screen started
     * from the application itself can end up behind the kiosk or the lock screen).
     */
    fun launchOverKiosk(intent: Intent): Boolean {
        screen.wake("update")
        val h = host
        if (h != null) return h.launch(intent)
        return runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { Log.w(TAG, "can't open ${intent.action}: ${it.message}") }.isSuccess
    }

    fun toBackground() = onMain { host?.moveToBack() }

    // ---- sound and speech -------------------------------------------------------------------------------------------

    /**
     * Speaks [text]. *Tablet engine*: the tablet's own text-to-speech (Google's when installed) with the voice, rate and
     * pitch from Settings. *Home Assistant engine*: Home Assistant renders the audio (Google Translate, Google Cloud,
     * Home Assistant Cloud...) and the tablet plays it, falling back to the tablet engine when that fails.
     */
    fun speak(text: String) {
        val line = text.trim()
        if (line.isEmpty()) return
        screen.wake("speech")
        scope.launch(Dispatchers.IO) {
            val s = settings.settings.value
            val useHa = s.speechSource == SpeechSource.HOME_ASSISTANT && s.ttsEngine.isNotBlank() && s.haToken.isNotBlank()
            if (useHa) {
                try {
                    val url = ha.ttsAudioUrl(line)
                    _lastSpeech.value = SpeechResult(line, "Home Assistant (${s.ttsEngine})")
                    onMain {
                        // tts_get_url answers before the engine has rendered; a failed render shows up as the audio URL
                        // failing to play (HTTP 500), so the fallback hangs off the player.
                        sounds.playUrl(url) {
                            Log.w(TAG, "Home Assistant audio didn't play, speaking on the tablet")
                            _lastSpeech.value = SpeechResult(line, "tablet", "Home Assistant audio failed to play")
                            speakOnTablet(line, s)
                        }
                    }
                    return@launch
                } catch (e: Exception) {
                    Log.w(TAG, "Home Assistant TTS failed, speaking on the tablet: ${e.message}")
                    _lastSpeech.value = SpeechResult(line, "tablet", "Home Assistant TTS failed: ${e.message}")
                }
            } else {
                val engine = sounds.tabletTts.value.engine ?: "default"
                _lastSpeech.value = SpeechResult(line, "tablet ($engine)")
            }
            onMain { speakOnTablet(line, s) }
        }
    }

    private fun speakOnTablet(line: String, s: KioskSettings) =
        sounds.speakOnDevice(line, Sounds.parseLocale(s.ttsLanguage), queue = false, voice = s.tabletTtsVoice, rate = s.tabletTtsRate, pitch = s.tabletTtsPitch)

    /** Stops whatever the tablet is saying or playing. */
    fun stopAudio() = onMain {
        sounds.stop()
        sounds.stopSpeech()
    }

    fun playSound(url: String) {
        val u = url.trim()
        if (u.startsWith("http://") || u.startsWith("https://")) onMain { sounds.playUrl(u) }
        else Log.w(TAG, "play_sound wants an http(s) URL, got: ${u.take(80)}")
    }

    fun showMessage(text: String) {
        _overlayMessage.value = text
        if (text.isNotBlank()) screen.wake("message")
    }

    // ---- pictures -------------------------------------------------------------------------------------------------

    fun camshotJpeg(): ByteArray? = stream.picture()?.jpeg ?: ambient.camera.snapshotJpeg()

    /** Driven from a worker thread: PixelCopy answers on the main thread, which must stay free. */
    fun screenshotJpeg(): ByteArray? = host?.screenshotJpeg()

    /** Runs [block] on the main thread without waiting. */
    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    companion object {
        private const val TAG = "Device"
        private const val MEGABYTE = 1_000_000L
        private const val GIGABYTE = 1_000_000_000.0

        /** 0-100 % to the window's 0..1. */
        fun fraction(percent: Int): Float = (percent.coerceIn(0, 100) / 100f)

        fun percent(fraction: Float): Int = (fraction.coerceIn(0f, 1f) * 100).roundToInt()
    }
}
