package io.nonfinite.faceplate.stream

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface

/**
 * The tablet's hardware H.264 encoder, fed straight from the camera through [surface] (no copies of the picture in
 * the app). Delivers the parameter sets once and then one encoded picture at a time, on its own thread.
 */
class VideoEncoder(
    width: Int,
    height: Int,
    fps: Int,
    bitrate: Int,
    private val onParams: (VideoParams) -> Unit,
    /** One encoded picture (Annex B) with its time on the `System.nanoTime` clock, in microseconds. */
    private val onFrame: (data: ByteArray, timeUs: Long, keyFrame: Boolean) -> Unit,
    private val onFailure: (String) -> Unit,
) {
    private val thread = HandlerThread("stream-video").also { it.start() }
    private val codec: MediaCodec = MediaCodec.createEncoderByType(MIME)
    val surface: Surface
    @Volatile private var released = false
    private var haveParams = false
    /** The camera stamps its frames on its own clock; this moves them onto ours, measured at the first frame. */
    private var clockOffsetUs = Long.MIN_VALUE
    private var lastKeyRequestMs = 0L

    init {
        try {
            val format = MediaFormat.createVideoFormat(MIME, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, KEY_FRAME_INTERVAL_SEC)
            }
            codec.setCallback(object : MediaCodec.Callback() {
                override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = Unit // the camera fills the surface

                override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                    if (released) return
                    try {
                        val buffer = codec.getOutputBuffer(index)
                        if (buffer != null && info.size > 0) {
                            val data = ByteArray(info.size)
                            buffer.position(info.offset)
                            buffer.get(data)
                            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                                params(data)
                            } else {
                                val now = System.nanoTime() / 1000
                                if (clockOffsetUs == Long.MIN_VALUE) clockOffsetUs = now - info.presentationTimeUs
                                onFrame(data, info.presentationTimeUs + clockOffsetUs, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0)
                            }
                        }
                        codec.releaseOutputBuffer(index, false)
                    } catch (e: IllegalStateException) {
                        if (!released) onFailure("The video encoder stopped: ${e.message}")
                    }
                }

                override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
                    // Some encoders only announce the parameter sets here, not as a buffer of their own.
                    val sps = format.getByteBuffer("csd-0") ?: return
                    val pps = format.getByteBuffer("csd-1") ?: return
                    val a = ByteArray(sps.remaining()).also { sps.duplicate().get(it) }
                    val b = ByteArray(pps.remaining()).also { pps.duplicate().get(it) }
                    params(a + b)
                }

                override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
                    if (!released) onFailure("The video encoder failed: ${e.diagnosticInfo}")
                }
            }, Handler(thread.looper))
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            surface = codec.createInputSurface()
            codec.start()
        } catch (e: Exception) {
            runCatching { codec.release() }
            thread.quitSafely()
            throw e
        }
    }

    /** SPS and PPS out of an Annex B buffer. */
    private fun params(data: ByteArray) {
        if (haveParams) return
        val nals = H264.split(data)
        val sps = nals.firstOrNull { it.type(data) == H264.NAL_SPS } ?: return
        val pps = nals.firstOrNull { it.type(data) == H264.NAL_PPS } ?: return
        haveParams = true
        onParams(VideoParams(data.copyOfRange(sps.offset, sps.offset + sps.length), data.copyOfRange(pps.offset, pps.offset + pps.length)))
    }

    /** Asks for a complete picture now (a viewer joined), at most once a second. */
    fun requestKeyFrame() {
        val now = SystemClock.elapsedRealtime()
        synchronized(this) {
            if (released || now - lastKeyRequestMs < KEY_REQUEST_INTERVAL_MS) return
            lastKeyRequestMs = now
        }
        try {
            codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
        } catch (e: IllegalStateException) {
            Log.w(TAG, "no key frame on request: ${e.message}")
        }
    }

    fun release() {
        synchronized(this) {
            if (released) return
            released = true
        }
        runCatching { codec.stop() }
        runCatching { codec.release() }
        runCatching { surface.release() }
        thread.quitSafely()
    }

    companion object {
        private const val TAG = "VideoEncoder"
        private const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC
        /** A viewer that joins or loses pictures waits at most this long for the next complete one. */
        private const val KEY_FRAME_INTERVAL_SEC = 2
        private const val KEY_REQUEST_INTERVAL_MS = 1000L
    }
}
