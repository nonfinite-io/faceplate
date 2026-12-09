package io.nonfinite.faceplate.stream

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.util.Log
import io.nonfinite.faceplate.BuildConfig
import io.nonfinite.faceplate.ambient.AmbientController
import io.nonfinite.faceplate.data.KioskSettings
import io.nonfinite.faceplate.system.Permissions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.BindException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Where the camera stream stands, for the settings page and Home Assistant. */
enum class StreamState(val key: String, val label: String) {
    OFF("off", "Off"),
    /** Switched on, but power saving is holding it back for now. */
    PAUSED("paused", "Paused by power saving"),
    NEEDS_LOGIN("needs_login", "Needs a user name and password"),
    NEEDS_CAMERA("needs_camera", "Needs the camera permission"),
    STARTING("starting", "Starting"),
    READY("ready", "Ready, nobody is watching"),
    STREAMING("streaming", "Streaming"),
    ERROR("error", "Not working"),
}

data class StreamStatus(
    val state: StreamState = StreamState.OFF,
    /** How many players are being sent the stream right now. */
    val viewers: Int = 0,
    /** What is wrong, when something is. */
    val detail: String = "",
    /** The picture size the camera really delivers, e.g. "1280 × 720"; empty until someone watched. */
    val videoSize: String = "",
    /** The stream carries sound (it is switched on and the microphone is allowed). */
    val audio: Boolean = false,
)

/** The stream settings that need a restart of the servers and the camera when they change. */
data class StreamConfig(
    val port: Int,
    val path: String,
    val user: String,
    val password: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val bitrateKbps: Int,
    val backCamera: Boolean,
    val audio: Boolean,
    val httpPort: Int,
    /** Answer recorders that look for cameras the ONVIF way. */
    val onvif: Boolean,
    val deviceId: String,
    val deviceName: String,
) {
    companion object {
        fun of(s: KioskSettings) = StreamConfig(
            port = s.streamPort, path = s.streamPath, user = s.streamUser, password = s.streamPassword,
            width = s.streamResolution.width, height = s.streamResolution.height, fps = s.streamFps, bitrateKbps = s.streamBitrateKbps,
            backCamera = s.streamLens == io.nonfinite.faceplate.data.StreamLens.BACK, audio = s.streamAudio, httpPort = s.streamHttpPort,
            onvif = s.streamOnvif && s.streamHttpPort != 0, deviceId = s.deviceId, deviceName = s.effectiveDeviceName,
        )
    }
}

/** The addresses a recorder is given, without the login. */
object StreamAddresses {
    private fun host(ip: String) = if (ip.contains(':')) "[$ip]" else ip

    fun rtsp(ip: String, port: Int, path: String) = "rtsp://${host(ip)}:$port/${path.trim('/')}"
    fun snapshot(ip: String, httpPort: Int) = "http://${host(ip)}:$httpPort/snapshot.jpg"
    fun mjpeg(ip: String, httpPort: Int) = "http://${host(ip)}:$httpPort/mjpeg"
    fun onvif(ip: String, httpPort: Int) = "http://${host(ip)}:$httpPort${OnvifService.DEVICE_PATH}"
}

/**
 * The tablet as a network camera: an RTSP server (H.264 video, AAC sound) plus still pictures and MJPEG over HTTP, for
 * a video recorder on the home network. Runs inside [io.nonfinite.faceplate.service.StreamService], which keeps the camera and
 * the microphone available while the screen is dark or off.
 *
 * While it runs it owns the camera and, with sound, the microphone, and hands the movement and sound detectors what
 * they need. The camera stays open for that; the video and audio encoders only run while a player is connected.
 */
class CameraStream(private val context: Context, private val settings: StateFlow<KioskSettings>, private val ambient: AmbientController) : MediaSource {
    private val _status = MutableStateFlow(StreamStatus())
    val status: StateFlow<StreamStatus> = _status.asStateFlow()

    private val thread = HandlerThread("stream").also { it.start() }
    private val handler = Handler(thread.looper)
    private val throttle = LoginThrottle()
    private val camera = StreamCamera(context, ambient::onStreamFrame, ::onCameraState)
    private val audio = AudioCapture(context, ambient::onStreamSoundLevel, ambient::setStreamMicrophone, ::onAudioFrame)

    // Everything below is only touched on the stream thread, except where marked.
    private var config: StreamConfig? = null
    private var idleState = StreamState.OFF
    private var rtsp: RtspServer? = null
    private var http: CameraHttpServer? = null
    private var discovery: OnvifDiscovery? = null
    @Volatile private var events: OnvifEvents? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var encoder: VideoEncoder? = null
    private var demand = false
    private var cameraError: String? = null
    private var serverError: String? = null
    private var encoderError: String? = null
    private var httpError: String? = null
    private var cameraRunning = false
    private var viewers = 0
    private var videoSize = ""
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private val stopEncoder = Runnable { if (!demand) releaseEncoder() }

    private val paramsLock = ReentrantLock()
    private val paramsArrived = paramsLock.newCondition()
    @Volatile private var videoParams: VideoParams? = null
    @Volatile private var liveRtsp: RtspServer? = null
    @Volatile private var liveEncoder: VideoEncoder? = null
    @Volatile private var audioOn = false

    /** Starts the stream with the settings as they are now; called again after a change, it restarts what changed. */
    fun start() {
        handler.post {
            val wanted = StreamConfig.of(settings.value)
            if (config == wanted) return@post
            if (config != null) shutDown()
            startUp(wanted)
        }
    }

    fun stop() {
        handler.post {
            if (config == null) return@post
            shutDown()
            _status.value = StreamStatus(idleState)
        }
    }

    /** Why the stream isn't running (switched off, no login yet, no camera permission), for the status. */
    fun setIdleState(state: StreamState) {
        handler.post {
            idleState = state
            if (config == null) _status.value = StreamStatus(state)
        }
    }

    /** The detectors saw movement or heard a sound: recorders that asked for trigger events are told. Any thread. */
    fun motionSeen() {
        events?.motion()
    }

    fun soundHeard() {
        events?.sound()
    }

    /** The newest camera picture while the stream runs, else null. Any thread; may wait a moment for a frame. */
    fun picture(): Picture? = if (liveRtsp != null) camera.picture() else null

    private fun startUp(c: StreamConfig) {
        config = c
        cameraError = null
        serverError = null
        encoderError = null
        httpError = null
        videoParams = null
        videoSize = ""
        viewers = 0
        demand = false
        val auth = StreamAuth(c.user, c.password)
        val server = RtspServer(c.port, c.path, auth, throttle, this, onViewers = { n -> handler.post { viewers = n; publish() } }, log = { Log.i(TAG, it) })
        try {
            server.start()
            rtsp = server
            liveRtsp = server
        } catch (e: Exception) {
            serverError = if (e is BindException) "Port ${c.port} is already in use on the tablet" else "The stream can't open port ${c.port}: ${e.message}"
        }
        if (c.httpPort != 0 && serverError == null) {
            val info = if (c.onvif) onvifInfo(c) else null
            val triggers = if (info != null) OnvifEvents() else null
            val onvif = info?.let { i -> OnvifService(c.user, c.password, throttle, { i }, log = { Log.i(TAG, it) }, events = triggers) }
            val web = CameraHttpServer(c.httpPort, auth, throttle, ::picture, log = { Log.i(TAG, it) }, extra = onvif?.let { o -> o::handle })
            try {
                web.start()
                http = web
                if (info != null) startDiscovery(info)
                triggers?.start()
                events = triggers
            } catch (e: Exception) {
                // The stream itself works without it; the settings page says the pictures don't.
                Log.w(TAG, "no HTTP on port ${c.httpPort}: ${e.message}")
                httpError = "Still pictures are off: port ${c.httpPort} is already in use on the tablet"
            }
        }
        if (serverError == null) {
            holdLocks()
            camera.start(c.backCamera, c.fps)
            audioOn = c.audio && Permissions.granted(context, Manifest.permission.RECORD_AUDIO) && audio.params != null
            if (audioOn) audio.start()
        }
        publish()
    }

    private fun shutDown() {
        handler.removeCallbacks(stopEncoder)
        liveRtsp = null
        rtsp?.stop()
        rtsp = null
        http?.stop()
        http = null
        stopDiscovery()
        events?.stop()
        events = null
        releaseEncoder()
        audioOn = false
        audio.setEncoding(false)
        audio.stop()
        camera.stop()
        releaseLocks()
        config = null
        demand = false
        cameraRunning = false
        viewers = 0
        ambient.setStreamCamera(false)
    }

    /** The microphone permission was granted (or taken) while the stream runs. */
    fun refreshPermissions() {
        handler.post {
            val c = config ?: return@post
            val on = c.audio && Permissions.granted(context, Manifest.permission.RECORD_AUDIO) && audio.params != null
            if (on == audioOn) return@post
            audioOn = on
            if (on) {
                audio.start()
                audio.setEncoding(demand)
            } else {
                audio.stop()
            }
            publish()
        }
    }

    private fun onvifInfo(c: StreamConfig): OnvifInfo {
        val size = camera.videoSize(c.backCamera, c.width, c.height)
        return OnvifInfo(
            uuid = OnvifInfo.uuidFor(c.deviceId), name = c.deviceName, manufacturer = Build.MANUFACTURER.orEmpty(), model = Build.MODEL.orEmpty(),
            firmware = BuildConfig.VERSION_NAME, serial = c.deviceId, rtspPort = c.port, rtspPath = c.path, httpPort = c.httpPort,
            width = size?.width ?: c.width, height = size?.height ?: c.height, fps = c.fps, bitrateKbps = c.bitrateKbps,
            audio = c.audio && Permissions.granted(context, Manifest.permission.RECORD_AUDIO),
        )
    }

    /** Listens for recorders searching the network. Wi-Fi drops such packets for apps unless the multicast lock is held. */
    private fun startDiscovery(info: OnvifInfo) {
        try {
            val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
            multicastLock = wifi?.createMulticastLock("faceplate:onvif")?.apply {
                setReferenceCounted(false)
                acquire()
            }
            discovery = OnvifDiscovery({ info }, log = { Log.i(TAG, it) }).also { it.start() }
        } catch (e: Exception) {
            // Recorders can still be given the address by hand.
            Log.w(TAG, "no ONVIF discovery: ${e.message}")
            stopDiscovery()
        }
    }

    private fun stopDiscovery() {
        discovery?.stop()
        discovery = null
        runCatching { multicastLock?.let { if (it.isHeld) it.release() } }
        multicastLock = null
    }

    // ---- MediaSource: called from the RTSP server's threads -----------------------------------------------------------

    override fun onDemand(wanted: Boolean) {
        handler.post {
            if (config == null) return@post
            demand = wanted
            handler.removeCallbacks(stopEncoder)
            if (wanted) {
                audio.setEncoding(true)
                if (encoder == null) startEncoder()
            } else {
                audio.setEncoding(false)
                // A recorder that reconnects right away finds the encoder still warm.
                handler.postDelayed(stopEncoder, ENCODER_LINGER_MS)
            }
        }
    }

    override fun videoParams(waitMs: Long): VideoParams? {
        videoParams?.let { return it }
        if (waitMs <= 0) return null
        val deadline = System.currentTimeMillis() + waitMs
        paramsLock.withLock {
            while (videoParams == null) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0 || !paramsArrived.await(left, TimeUnit.MILLISECONDS)) break
            }
        }
        return videoParams
    }

    override fun audioParams(): AudioParams? = if (audioOn) audio.params else null

    override fun requestKeyFrame() {
        liveEncoder?.requestKeyFrame()
    }

    // ---- the encoder ------------------------------------------------------------------------------------------------

    private fun startEncoder() {
        val c = config ?: return
        val size = camera.videoSize(c.backCamera, c.width, c.height)
        val width = size?.width ?: c.width
        val height = size?.height ?: c.height
        try {
            val e = VideoEncoder(
                width, height, c.fps, c.bitrateKbps * 1000,
                onParams = { p ->
                    videoParams = p
                    paramsLock.withLock { paramsArrived.signalAll() }
                },
                onFrame = { data, timeUs, key -> liveRtsp?.sendVideo(data, 0, data.size, timeUs, key) },
                onFailure = { message -> handler.post { encoderFailed(message) } },
            )
            encoder = e
            liveEncoder = e
            encoderError = null
            videoSize = "$width × $height"
            camera.setEncoderSurface(e.surface)
        } catch (e: Exception) {
            encoderFailed("The tablet can't encode $width × $height video: ${e.message}")
        }
        publish()
    }

    private fun encoderFailed(message: String) {
        Log.w(TAG, message)
        releaseEncoder()
        encoderError = message
        publish()
        // Try again while someone is still waiting for the stream.
        handler.postDelayed({ if (demand && encoder == null && config != null) startEncoder() }, ENCODER_RETRY_MS)
    }

    private fun releaseEncoder() {
        val e = encoder ?: return
        encoder = null
        liveEncoder = null
        // The camera lets go of the surface before the encoder that owns it goes away.
        camera.setEncoderSurface(null)
        handler.postDelayed({ e.release() }, ENCODER_RELEASE_DELAY_MS)
    }

    private fun onAudioFrame(data: ByteArray, timeUs: Long) {
        liveRtsp?.sendAudio(data, 0, data.size, timeUs)
    }

    /** Called on the camera thread. */
    private fun onCameraState(running: Boolean, error: String?) {
        handler.post {
            if (config == null) return@post
            cameraRunning = running
            cameraError = error
            ambient.setStreamCamera(running)
            publish()
        }
    }

    private fun publish() {
        val server = serverError
        val cam = cameraError
        val note = listOfNotNull(encoderError, httpError).joinToString(". ")
        _status.value = when {
            config == null -> StreamStatus(idleState)
            server != null -> StreamStatus(StreamState.ERROR, 0, server)
            cam != null -> StreamStatus(StreamState.ERROR, viewers, cam, videoSize, audioOn)
            !cameraRunning -> StreamStatus(StreamState.STARTING, viewers, "", videoSize, audioOn)
            viewers > 0 -> StreamStatus(StreamState.STREAMING, viewers, note, videoSize, audioOn)
            else -> StreamStatus(StreamState.READY, 0, note, videoSize, audioOn)
        }
    }

    /**
     * A recorder connects at any hour: the processor and the Wi-Fi stay awake while the stream is on, also with the
     * display off. No timeout on purpose (the lock is released when the stream is switched off); the tablet is a
     * wall panel on its charger. The high-performance Wi-Fi lock is the one that also holds with the display off;
     * newer Android versions map it to their own equivalent.
     */
    @SuppressLint("WakelockTimeout")
    @Suppress("DEPRECATION")
    private fun holdLocks() {
        runCatching {
            val power = context.getSystemService(PowerManager::class.java)
            wakeLock = power?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "faceplate:stream")?.apply {
                setReferenceCounted(false)
                acquire()
            }
            val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
            wifiLock = wifi?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "faceplate:stream")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.onFailure { Log.w(TAG, "no wake lock: ${it.message}") }
    }

    private fun releaseLocks() {
        runCatching { wakeLock?.let { if (it.isHeld) it.release() } }
        runCatching { wifiLock?.let { if (it.isHeld) it.release() } }
        wakeLock = null
        wifiLock = null
    }

    companion object {
        private const val TAG = "CameraStream"
        private const val ENCODER_LINGER_MS = 10_000L
        private const val ENCODER_RETRY_MS = 5_000L
        private const val ENCODER_RELEASE_DELAY_MS = 500L
    }
}
