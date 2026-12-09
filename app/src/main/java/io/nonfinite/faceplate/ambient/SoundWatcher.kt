package io.nonfinite.faceplate.ambient

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import android.os.SystemClock
import android.util.Log
import io.nonfinite.faceplate.system.Permissions

/**
 * Measures how loud the room is with the tablet's microphone, ten times a second. Each tenth of a second of audio is
 * reduced to one number (its loudness) and then overwritten by the next: nothing is recorded, stored, recognized or
 * sent anywhere.
 *
 * Kept cheap for a tablet that runs all day: the lowest sample rate the microphone offers, one background-priority
 * thread that sleeps in the blocking read, and a sum of squares per window.
 */
class SoundWatcher(
    private val context: Context,
    /** Called on the watcher's thread with the loudness of each window (dB relative to full scale). */
    private val onLevel: (levelDb: Double, timeMs: Long) -> Unit,
    /** Called on the watcher's thread when the microphone starts or stops delivering. */
    private val onActive: (Boolean) -> Unit = {},
) {
    @Volatile private var thread: Thread? = null

    @Volatile var active = false
        private set

    /** Starts listening; does nothing without the microphone permission or when already listening. */
    @Synchronized
    fun start() {
        if (thread != null) return
        if (!Permissions.granted(context, Manifest.permission.RECORD_AUDIO)) return
        thread = Thread(::run, "sound-watcher").apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized
    fun stop() {
        val t = thread ?: return
        thread = null
        t.interrupt() // only wakes the wait between attempts; a read returns within one window by itself
    }

    private fun run() {
        val me = Thread.currentThread()
        // Not audio priority: a late window only delays a wake by a moment.
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        while (thread === me) {
            listen(me)
            if (thread !== me) break
            // The microphone is missing, busy (another app) or failed: try again later rather than spin.
            try {
                Thread.sleep(RETRY_MS)
            } catch (e: InterruptedException) {
                break
            }
        }
    }

    private fun listen(me: Thread) {
        val record = open() ?: run {
            Log.w(TAG, "no microphone available")
            return
        }
        try {
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                Log.w(TAG, "the microphone is in use")
                return
            }
            setActive(true)
            val window = ShortArray(record.sampleRate / WINDOWS_PER_SECOND)
            while (thread === me) {
                val n = record.read(window, 0, window.size)
                if (n <= 0) {
                    Log.w(TAG, "microphone read failed ($n)")
                    return
                }
                onLevel(SoundDetector.levelDb(window, n), SystemClock.elapsedRealtime())
            }
        } catch (e: Exception) {
            Log.w(TAG, "microphone stopped: ${e.message}")
        } finally {
            setActive(false)
            runCatching { record.stop() }
            record.release()
        }
    }

    private fun setActive(on: Boolean) {
        if (active == on) return
        active = on
        onActive(on)
    }

    /**
     * The cheapest working microphone stream. VOICE_RECOGNITION comes without the automatic gain that would level
     * out exactly the differences in loudness this is after; MIC is the fallback. The permission is checked in [start].
     */
    @SuppressLint("MissingPermission")
    private fun open(): AudioRecord? {
        for (source in intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)) {
            for (rate in SAMPLE_RATES) {
                val minBytes = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                if (minBytes <= 0) continue
                val bytes = maxOf(minBytes, rate / WINDOWS_PER_SECOND * BYTES_PER_SAMPLE * BUFFERED_WINDOWS)
                val record = try {
                    AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bytes)
                } catch (e: Exception) {
                    Log.w(TAG, "microphone refused ($source, $rate Hz): ${e.message}")
                    continue
                }
                if (record.state == AudioRecord.STATE_INITIALIZED) return record
                record.release()
            }
        }
        return null
    }

    companion object {
        private const val TAG = "SoundWatcher"
        /** Lowest first: loudness needs no bandwidth. 44.1 kHz is the one rate every device has to support. */
        private val SAMPLE_RATES = intArrayOf(8000, 16000, 44100)
        private const val WINDOWS_PER_SECOND = 10
        private const val BYTES_PER_SAMPLE = 2
        private const val BUFFERED_WINDOWS = 4
        private const val RETRY_MS = 30_000L
    }
}
