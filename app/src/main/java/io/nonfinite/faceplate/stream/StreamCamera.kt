package io.nonfinite.faceplate.stream

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.YuvImage
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import io.nonfinite.faceplate.ambient.CameraWatcher
import io.nonfinite.faceplate.ambient.Luma
import io.nonfinite.faceplate.system.Permissions
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.abs

/**
 * The camera while the camera stream is on. One camera session feeds two things at once: a small picture a few
 * times a second (for the movement detector, the room-light estimate and still pictures), and, while someone is
 * watching the stream, the video encoder's input.
 *
 * Everything runs on the camera thread; a camera that fails or is taken away by another app is reopened after a
 * moment for as long as the stream is on.
 */
class StreamCamera(
    private val context: Context,
    /** A reduced frame for the detectors, about four times a second, on the camera thread. */
    private val onFrame: (CameraWatcher.Frame) -> Unit,
    /** The camera started or stopped delivering; [error] says why it isn't, when that isn't simply "switched off". */
    private val onState: (running: Boolean, error: String?) -> Unit,
) {
    private class Still(val nv21: ByteArray, val width: Int, val height: Int, val number: Long)

    private val manager = context.getSystemService(CameraManager::class.java)
    /** One thread for the camera's whole life, so a stop followed by a start can't overtake each other. */
    private val handler = Handler(HandlerThread("stream-camera").also { it.start() }.looper)
    private var wanted = false
    private var back = false
    private var fps = 15
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null
    private var encoder: Surface? = null
    private var opening = false
    private var running = false
    private var lastFrameMs = 0L
    private var exposureNs = 0L
    private var iso = 0
    private var stillNumber = 0L
    private val stillLock = ReentrantLock()
    private val stillArrived = stillLock.newCondition()
    @Volatile private var still: Still? = null
    @Volatile private var stillWantedUntilMs = 0L
    private var cachedJpeg: Picture? = null

    fun start(backCamera: Boolean, framesPerSecond: Int) {
        handler.post {
            wanted = true
            back = backCamera
            fps = framesPerSecond
            open()
        }
    }

    fun stop() {
        handler.post {
            wanted = false
            close(null)
            encoder = null
        }
    }

    /** The video encoder's input while someone is watching, or null: the session is rebuilt around it. */
    fun setEncoderSurface(surface: Surface?) {
        handler.post {
            if (encoder === surface) return@post
            encoder = surface
            if (device != null) startSession()
        }
    }

    /**
     * The camera's picture size for a stream of at most [width] x [height]: the largest one that fits, preferring
     * the same shape. Null while no camera can be asked.
     */
    fun videoSize(backCamera: Boolean, width: Int, height: Int): Size? = runCatching {
        val id = cameraId(backCamera) ?: return null
        val sizes = manager.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
        pickSize(sizes.map { it.width to it.height }, width, height)?.let { Size(it.first, it.second) }
    }.getOrNull()

    /**
     * The newest picture as JPEG. Still pictures are only kept while somebody asks for them, so the first call after
     * a pause waits a moment for the next frame. Null while the camera delivers nothing.
     */
    fun picture(quality: Int = 80): Picture? {
        val now = SystemClock.elapsedRealtime()
        stillWantedUntilMs = now + STILL_KEEP_MS
        var s = still
        if (s == null && running) {
            stillLock.withLock {
                val deadline = now + STILL_WAIT_MS
                while (still == null) {
                    val left = deadline - SystemClock.elapsedRealtime()
                    if (left <= 0 || !stillArrived.await(left, TimeUnit.MILLISECONDS)) break
                }
                s = still
            }
        }
        val frame = s ?: return null
        stillLock.withLock {
            cachedJpeg?.let { if (it.number == frame.number) return it }
        }
        val out = ByteArrayOutputStream(64 * 1024)
        YuvImage(frame.nv21, ImageFormat.NV21, frame.width, frame.height, null).compressToJpeg(Rect(0, 0, frame.width, frame.height), quality, out)
        return Picture(frame.number, out.toByteArray()).also { stillLock.withLock { cachedJpeg = it } }
    }

    private fun cameraId(backCamera: Boolean): String? {
        val facing = if (backCamera) CameraCharacteristics.LENS_FACING_BACK else CameraCharacteristics.LENS_FACING_FRONT
        val ids = manager.cameraIdList
        return ids.firstOrNull { manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == facing } ?: ids.firstOrNull()
    }

    /** The permission is checked right here; lint can't see through the helper. */
    @SuppressLint("MissingPermission")
    private fun open() {
        if (!wanted || opening || device != null) return
        if (!Permissions.granted(context, Manifest.permission.CAMERA)) {
            fail("The camera permission is missing")
            return
        }
        try {
            val id = cameraId(back)
            if (id == null) {
                fail("This tablet has no camera")
                return
            }
            opening = true
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    opening = false
                    if (!wanted) {
                        camera.close()
                        return
                    }
                    device = camera
                    startSession()
                }

                override fun onDisconnected(camera: CameraDevice) {
                    opening = false
                    camera.close()
                    if (device === camera || device == null) close("Another app is using the camera")
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    opening = false
                    camera.close()
                    if (device === camera || device == null) close("The camera failed (error $error)")
                }
            }, handler)
        } catch (e: Exception) {
            opening = false
            fail("The camera can't be opened: ${e.message}")
        }
    }

    private fun startSession() {
        val camera = device ?: return
        val h = handler
        try {
            session?.close()
            session = null
            val characteristics = manager.getCameraCharacteristics(camera.id)
            val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val r = reader ?: run {
                val sizes = map?.getOutputSizes(ImageFormat.YUV_420_888)?.map { it.width to it.height }.orEmpty()
                val size = pickSize(sizes, STILL_WIDTH, STILL_HEIGHT) ?: (STILL_WIDTH to STILL_HEIGHT)
                ImageReader.newInstance(size.first, size.second, ImageFormat.YUV_420_888, 2).also {
                    it.setOnImageAvailableListener(::onImage, h)
                    reader = it
                }
            }
            val video = encoder
            val targets = listOfNotNull(r.surface, video)
            val ranges = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)?.map { it.lower to it.upper }.orEmpty()
            val range = pickFpsRange(ranges, fps)
            val executor = Executor { h.post(it) }
            val callback = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (device !== camera || !wanted) {
                        s.close()
                        return
                    }
                    session = s
                    try {
                        val request = camera.createCaptureRequest(if (video != null) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW)
                        for (t in targets) request.addTarget(t)
                        request.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                        if (range != null) request.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(range.first, range.second))
                        s.setRepeatingRequest(request.build(), object : CameraCaptureSession.CaptureCallback() {
                            override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                                result.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { exposureNs = it }
                                result.get(CaptureResult.SENSOR_SENSITIVITY)?.let { iso = it }
                            }
                        }, h)
                        if (!running) {
                            running = true
                            onState(true, null)
                        }
                    } catch (e: Exception) {
                        close("The camera stopped: ${e.message}")
                    }
                }

                override fun onConfigureFailed(s: CameraCaptureSession) {
                    close("The camera doesn't accept this picture size")
                }
            }
            camera.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, targets.map { OutputConfiguration(it) }, executor, callback))
        } catch (e: Exception) {
            close("The camera can't start: ${e.message}")
        }
    }

    private fun onImage(r: ImageReader) {
        val image = try {
            r.acquireLatestImage()
        } catch (e: Exception) {
            null
        } ?: return
        try {
            val now = SystemClock.elapsedRealtime()
            if (now - lastFrameMs < FRAME_INTERVAL_MS) return
            lastFrameMs = now
            val y = image.planes[0]
            val grid = Luma.grid(y.buffer, y.rowStride, y.pixelStride, image.width, image.height)
            if (now < stillWantedUntilMs) keepStill(image) else still = null
            onFrame(CameraWatcher.Frame(grid.cells, grid.mean, exposureNs, iso, now))
        } catch (e: Exception) {
            Log.w(TAG, "frame skipped: ${e.message}")
        } finally {
            image.close()
        }
    }

    private fun keepStill(image: Image) {
        val y = image.planes[0]
        val u = image.planes[1]
        val v = image.planes[2]
        val nv21 = Luma.nv21(
            image.width, image.height,
            y.buffer, y.rowStride, y.pixelStride,
            u.buffer, u.rowStride, u.pixelStride,
            v.buffer, v.rowStride, v.pixelStride,
        )
        stillLock.withLock {
            still = Still(nv21, image.width, image.height, ++stillNumber)
            stillArrived.signalAll()
        }
    }

    private fun fail(message: String) {
        Log.w(TAG, message)
        onState(false, message)
        retryLater()
    }

    /** Closes the camera; with an [error] (it wasn't asked to stop) it is opened again in a moment. */
    private fun close(error: String?) {
        runCatching { session?.close() }
        session = null
        runCatching { device?.close() }
        device = null
        runCatching { reader?.close() }
        reader = null
        still = null
        val was = running
        running = false
        if (error != null) {
            Log.w(TAG, error)
            onState(false, error)
            retryLater()
        } else if (was) {
            onState(false, null)
        }
    }

    private fun retryLater() {
        if (wanted) handler.postDelayed({ if (wanted && device == null) open() }, RETRY_MS)
    }

    companion object {
        private const val TAG = "StreamCamera"
        private const val STILL_WIDTH = 640
        private const val STILL_HEIGHT = 480
        private const val FRAME_INTERVAL_MS = 240L
        private const val STILL_KEEP_MS = 20_000L
        private const val STILL_WAIT_MS = 1_500L
        private const val RETRY_MS = 5_000L

        /**
         * The largest of [sizes] that fits in [width] x [height], preferring the same shape; when none fits, the
         * smallest there is. Null for an empty list.
         */
        fun pickSize(sizes: List<Pair<Int, Int>>, width: Int, height: Int): Pair<Int, Int>? {
            if (sizes.isEmpty()) return null
            val fitting = sizes.filter { it.first <= width && it.second <= height }
            if (fitting.isEmpty()) return sizes.minByOrNull { it.first.toLong() * it.second }
            val shape = width.toDouble() / height
            val sameShape = fitting.filter { abs(it.first.toDouble() / it.second - shape) < 0.02 }
            return (sameShape.ifEmpty { fitting }).maxByOrNull { it.first.toLong() * it.second }
        }

        /**
         * The camera's frame-rate range for a stream of [fps]: one that tops out at [fps] (or as little above it as
         * there is), and among those the one that may go slowest, so a dark room gets longer exposures instead of noise.
         */
        fun pickFpsRange(ranges: List<Pair<Int, Int>>, fps: Int): Pair<Int, Int>? {
            if (ranges.isEmpty()) return null
            val atOrAbove = ranges.filter { it.second >= fps }
            val best = if (atOrAbove.isNotEmpty()) atOrAbove.minOf { it.second } else ranges.maxOf { it.second }
            return ranges.filter { it.second == best }.minByOrNull { it.first }
        }
    }
}
