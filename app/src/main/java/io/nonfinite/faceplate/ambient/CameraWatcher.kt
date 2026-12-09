package io.nonfinite.faceplate.ambient

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

/**
 * Watches the tablet's front camera at low resolution and a few frames per second.
 * Frames stay on the tablet: the analyzer passes on a 32x24 luminance grid plus exposure data, and keeps the latest
 * frame so the remote API's camshot (Home Assistant's camera entity) can serve it as a JPEG.
 */
class CameraWatcher(private val context: Context, private val onFrame: (Frame) -> Unit) {
    class Frame(val grid: FloatArray, val meanY: Double, val exposureNs: Long, val iso: Int, val timeMs: Long)

    private class Latest(val nv21: ByteArray, val width: Int, val height: Int, val rotation: Int)

    private val executor = Executors.newSingleThreadExecutor()
    private var provider: ProcessCameraProvider? = null
    private var analysis: ImageAnalysis? = null
    private var wanted = false
    @Volatile private var exposureNs = 0L
    @Volatile private var iso = 0
    @Volatile private var latest: Latest? = null
    private var lastFrameMs = 0L

    @Volatile var active = false
        private set

    @OptIn(ExperimentalCamera2Interop::class)
    fun bind(owner: LifecycleOwner) {
        wanted = true
        if (analysis != null) return
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (!wanted || analysis != null) return@addListener
            try {
                val p = future.get()
                provider = p
                val builder = ImageAnalysis.Builder()
                    .setResolutionSelector(
                        ResolutionSelector.Builder().setResolutionStrategy(
                            ResolutionStrategy(Size(320, 240), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                        ).build()
                    )
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                Camera2Interop.Extender(builder).setSessionCaptureCallback(object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                        result.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { exposureNs = it }
                        result.get(CaptureResult.SENSOR_SENSITIVITY)?.let { iso = it }
                    }
                })
                val useCase = builder.build().also { it.setAnalyzer(executor, ::analyze) }
                val selector = if (p.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) CameraSelector.DEFAULT_FRONT_CAMERA
                else CameraSelector.DEFAULT_BACK_CAMERA
                p.bindToLifecycle(owner, selector, useCase)
                analysis = useCase
                active = true
            } catch (e: Exception) {
                Log.w(TAG, "camera unavailable: ${e.message}")
            }
        }, ContextCompat.getMainExecutor(context))
    }

    fun unbind() {
        wanted = false
        analysis?.let { provider?.unbind(it) }
        analysis = null
        active = false
        latest = null
    }

    /** The latest camera frame as a JPEG, or null while the camera isn't running. */
    fun snapshotJpeg(quality: Int = 80): ByteArray? {
        val l = latest ?: return null
        val out = ByteArrayOutputStream()
        YuvImage(l.nv21, ImageFormat.NV21, l.width, l.height, null).compressToJpeg(Rect(0, 0, l.width, l.height), quality, out)
        return out.toByteArray()
    }

    private fun analyze(image: ImageProxy) {
        image.use {
            val now = SystemClock.elapsedRealtime()
            if (now - lastFrameMs < FRAME_INTERVAL_MS) return
            lastFrameMs = now
            val y = it.planes[0]
            val grid = Luma.grid(y.buffer, y.rowStride, y.pixelStride, it.width, it.height)
            latest = Latest(toNv21(it), it.width, it.height, it.imageInfo.rotationDegrees)
            onFrame(Frame(grid.cells, grid.mean, exposureNs, iso, now))
        }
    }

    companion object {
        private const val TAG = "CameraWatcher"
        private const val FRAME_INTERVAL_MS = 250L

        /** Packs a YUV_420_888 image into NV21 (Y plane, then interleaved V/U), what [YuvImage] compresses. */
        fun toNv21(image: ImageProxy): ByteArray {
            val y = image.planes[0]
            val u = image.planes[1]
            val v = image.planes[2]
            return Luma.nv21(
                image.width, image.height,
                y.buffer, y.rowStride, y.pixelStride,
                u.buffer, u.rowStride, u.pixelStride,
                v.buffer, v.rowStride, v.pixelStride,
            )
        }
    }
}
