package io.nonfinite.faceplate.stream

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.os.Process
import android.os.SystemClock
import android.util.Log
import io.nonfinite.faceplate.ambient.SoundDetector
import io.nonfinite.faceplate.system.Permissions
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The microphone while the camera stream carries sound. It measures the loudness of every tenth of a second (what
 * the sound detector otherwise gets from its own listener: only one of them can have the microphone) and, while
 * someone is watching the stream, encodes the sound as AAC.
 */
class AudioCapture(
    private val context: Context,
    /** Loudness of a tenth of a second in dB relative to full scale, on the capture thread. */
    private val onLevel: (levelDb: Double, timeMs: Long) -> Unit,
    /** The microphone started or stopped delivering. */
    private val onActive: (Boolean) -> Unit,
    /** One AAC frame with its time on the `System.nanoTime` clock, in microseconds. */
    private val onFrame: (data: ByteArray, timeUs: Long) -> Unit,
) {
    @Volatile private var thread: Thread? = null
    @Volatile private var encoding = false

    /** What the stream description says about the sound; fixed, so it is known before the microphone is open. */
    val params: AudioParams? = Aac.config(SAMPLE_RATE, 1)?.let { AudioParams(SAMPLE_RATE, 1, it) }

    @Synchronized
    fun start() {
        if (thread != null) return
        if (!Permissions.granted(context, Manifest.permission.RECORD_AUDIO)) return
        thread = Thread(::run, "stream-audio").apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized
    fun stop() {
        val t = thread ?: return
        thread = null
        t.interrupt()
        // The microphone is free again when this returns (a read lasts a tenth of a second), for whoever wants it next.
        runCatching { t.join(STOP_WAIT_MS) }
    }

    /** Encode (someone is watching) or only measure. */
    fun setEncoding(on: Boolean) {
        encoding = on
    }

    private fun run() {
        val me = Thread.currentThread()
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        while (thread === me) {
            try {
                capture(me)
            } catch (e: Exception) {
                Log.w(TAG, "microphone stopped: ${e.message}")
            }
            if (thread !== me) break
            // Missing, busy (another app) or failed: try again later rather than spin.
            try {
                Thread.sleep(RETRY_MS)
            } catch (e: InterruptedException) {
                break
            }
        }
    }

    private fun capture(me: Thread) {
        val record = open() ?: run {
            Log.w(TAG, "no microphone available")
            return
        }
        var encoder: MediaCodec? = null
        var active = false
        try {
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                Log.w(TAG, "the microphone is in use")
                return
            }
            active = true
            onActive(true)
            val window = ShortArray(SAMPLE_RATE / WINDOWS_PER_SECOND)
            val bytes = ByteBuffer.allocate(window.size * 2).order(ByteOrder.nativeOrder())
            val info = MediaCodec.BufferInfo()
            var samples = 0L
            var startUs = 0L
            while (thread === me) {
                val n = record.read(window, 0, window.size)
                if (n <= 0) {
                    Log.w(TAG, "microphone read failed ($n)")
                    return
                }
                onLevel(SoundDetector.levelDb(window, n), SystemClock.elapsedRealtime())
                if (!encoding) {
                    encoder?.let { release(it) }
                    encoder = null
                    continue
                }
                val codec = encoder ?: newEncoder().also {
                    encoder = it
                    samples = 0
                    // The window just read ended now, so it began one window ago.
                    startUs = System.nanoTime() / 1000 - n * 1_000_000L / SAMPLE_RATE
                }
                val index = codec.dequeueInputBuffer(INPUT_TIMEOUT_US)
                if (index >= 0) {
                    val input = codec.getInputBuffer(index)
                    if (input != null) {
                        bytes.clear()
                        bytes.asShortBuffer().put(window, 0, n)
                        bytes.limit(n * 2)
                        input.clear()
                        input.put(bytes)
                        codec.queueInputBuffer(index, 0, n * 2, startUs + samples * 1_000_000L / SAMPLE_RATE, 0)
                    }
                }
                samples += n
                drain(codec, info)
            }
        } finally {
            encoder?.let { release(it) }
            runCatching { record.stop() }
            record.release()
            if (active) onActive(false)
        }
    }

    private fun drain(codec: MediaCodec, info: MediaCodec.BufferInfo) {
        while (true) {
            val index = codec.dequeueOutputBuffer(info, 0)
            if (index < 0) {
                // The format announcement isn't a frame; anything else means nothing is ready.
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
                return
            }
            val buffer = codec.getOutputBuffer(index)
            if (buffer != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                val data = ByteArray(info.size)
                buffer.position(info.offset)
                buffer.get(data)
                onFrame(data, info.presentationTimeUs)
            }
            codec.releaseOutputBuffer(index, false)
        }
    }

    private fun newEncoder(): MediaCodec {
        val codec = MediaCodec.createEncoderByType(MIME)
        try {
            val format = MediaFormat.createAudioFormat(MIME, SAMPLE_RATE, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, SAMPLE_RATE / WINDOWS_PER_SECOND * 2 * 2)
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
        } catch (e: Exception) {
            codec.release()
            throw e
        }
        return codec
    }

    private fun release(codec: MediaCodec) {
        runCatching { codec.stop() }
        runCatching { codec.release() }
    }

    /** The permission is checked in [start]. MIC is the plain microphone; CAMCORDER is the fallback where a tablet only offers that. */
    @SuppressLint("MissingPermission")
    private fun open(): AudioRecord? {
        for (source in intArrayOf(MediaRecorder.AudioSource.MIC, MediaRecorder.AudioSource.CAMCORDER)) {
            val minBytes = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (minBytes <= 0) continue
            val bytes = maxOf(minBytes, SAMPLE_RATE / WINDOWS_PER_SECOND * 2 * BUFFERED_WINDOWS)
            val record = try {
                AudioRecord(source, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bytes)
            } catch (e: Exception) {
                Log.w(TAG, "microphone refused ($source): ${e.message}")
                continue
            }
            if (record.state == AudioRecord.STATE_INITIALIZED) return record
            record.release()
        }
        return null
    }

    companion object {
        private const val TAG = "AudioCapture"
        private const val MIME = MediaFormat.MIMETYPE_AUDIO_AAC
        /** Plenty for a room's sound, a rate every Android microphone and every AAC decoder does, and little data. */
        const val SAMPLE_RATE = 16_000
        private const val BITRATE = 32_000
        private const val WINDOWS_PER_SECOND = 10
        private const val BUFFERED_WINDOWS = 4
        private const val INPUT_TIMEOUT_US = 20_000L
        private const val RETRY_MS = 5_000L
        private const val STOP_WAIT_MS = 1_000L
    }
}
