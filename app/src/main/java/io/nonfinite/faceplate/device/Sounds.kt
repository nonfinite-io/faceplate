package io.nonfinite.faceplate.device

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.util.Log
import androidx.core.net.toUri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import kotlin.math.roundToInt

/** An installed text-to-speech engine. */
data class TtsEngineInfo(val packageName: String, val label: String) {
    val isGoogle: Boolean get() = packageName == Sounds.GOOGLE_TTS
}

/** A voice of the tablet's engine. */
data class TabletVoice(val name: String, val locale: String, val networkRequired: Boolean, val quality: Int)

/** The tablet engine as the settings page sees it. */
data class TabletTtsState(
    /** The engine in use (package), or null before one is chosen. */
    val engine: String? = null,
    val ready: Boolean = false,
    val error: String? = null,
    val voices: List<TabletVoice> = emptyList(),
)

/**
 * Sound playback (the audio Home Assistant's TTS renders, chimes), the tablet's own text-to-speech engine (Google's
 * when installed) with its voices, and the media volume.
 */
class Sounds(private val context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsPackage: String? = null
    private val pendingSpeech = ArrayDeque<Pending>()
    private var player: MediaPlayer? = null

    private class Pending(val text: String, val locale: Locale?, val voice: String, val rate: Float, val pitch: Float)

    private val _playingUrl = MutableStateFlow<String?>(null)
    /** The sound currently playing, or null. */
    val playingUrl: StateFlow<String?> = _playingUrl.asStateFlow()

    private val _tabletTts = MutableStateFlow(TabletTtsState())
    val tabletTts: StateFlow<TabletTtsState> = _tabletTts.asStateFlow()

    /** The engines installed on the tablet. */
    fun installedEngines(): List<TtsEngineInfo> {
        val probe = tts ?: TextToSpeech(context) { }
        val engines = runCatching { probe.engines.map { TtsEngineInfo(it.name, it.label) } }.getOrDefault(emptyList())
        if (probe !== tts) probe.shutdown()
        return engines.sortedWith(compareByDescending<TtsEngineInfo> { it.isGoogle }.thenBy { it.label })
    }

    /** The engine to use: [preferred] when set, else Google's when installed, else the system default (null). */
    fun resolveEngine(preferred: String): String? = preferred.ifBlank { preferredEngine(context) }

    /** Switches to [preferred] (see [resolveEngine]); the voices follow once the engine reports ready. */
    @Synchronized
    fun selectEngine(preferred: String) {
        val pkg = resolveEngine(preferred)
        if (tts != null && pkg == ttsPackage) return
        tts?.shutdown()
        tts = null
        ttsReady = false
        ttsPackage = pkg
        _tabletTts.value = TabletTtsState(engine = pkg ?: "default")
        tts = newEngine(pkg)
    }

    /** Speaks with the tablet's own engine. [voice] is a [Voice.name] or empty for the engine's default. */
    @Synchronized
    fun speakOnDevice(text: String, locale: Locale?, queue: Boolean, voice: String = "", rate: Float = 1f, pitch: Float = 1f) {
        if (tts == null) selectEngine(ttsPackage ?: "")
        if (!ttsReady) {
            if (!queue) pendingSpeech.clear()
            pendingSpeech.addLast(Pending(text, locale, voice, rate, pitch))
            return
        }
        say(Pending(text, locale, voice, rate, pitch), queue)
    }

    private fun newEngine(pkg: String?): TextToSpeech {
        val listener = TextToSpeech.OnInitListener { status ->
            synchronized(this) {
                ttsReady = status == TextToSpeech.SUCCESS
                if (!ttsReady) {
                    // Drop the dead engine so the next line tries again (e.g. the engine wasn't up yet right after boot).
                    Log.w(TAG, "text to speech unavailable ($status)")
                    tts?.shutdown()
                    tts = null
                    pendingSpeech.clear()
                    _tabletTts.value = _tabletTts.value.copy(ready = false, error = "The engine didn't start (status $status). Is it installed and does it have voice data?")
                    return@synchronized
                }
                _tabletTts.value = _tabletTts.value.copy(ready = true, error = null, voices = readVoices())
                while (pendingSpeech.isNotEmpty()) say(pendingSpeech.removeFirst(), queue = true)
            }
        }
        return if (pkg != null) TextToSpeech(context, listener, pkg) else TextToSpeech(context, listener)
    }

    private fun readVoices(): List<TabletVoice> {
        val e = tts ?: return emptyList()
        val voices: Set<Voice> = runCatching { e.voices }.getOrNull() ?: return emptyList()
        return voices.map { v ->
            TabletVoice(v.name, v.locale.toLanguageTag(), v.isNetworkConnectionRequired, v.quality)
        }.sortedWith(compareBy<TabletVoice> { it.locale }.thenBy { it.networkRequired }.thenByDescending { it.quality }.thenBy { it.name })
    }

    private fun say(p: Pending, queue: Boolean) {
        val e = tts ?: return
        val voice = p.voice.takeIf { it.isNotBlank() }?.let { name -> runCatching { e.voices?.firstOrNull { it.name == name } }.getOrNull() }
        if (voice != null) e.voice = voice else if (p.locale != null) e.language = p.locale
        e.setSpeechRate(p.rate)
        e.setPitch(p.pitch)
        e.speak(p.text, if (queue) TextToSpeech.QUEUE_ADD else TextToSpeech.QUEUE_FLUSH, null, "faceplate-${System.nanoTime()}")
    }

    @Synchronized
    fun stopSpeech() {
        pendingSpeech.clear()
        tts?.stop()
    }

    /** Android's "download voice data" screen of the engine (Google's lists the languages to download). */
    fun installVoiceDataIntent(): Intent = Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).apply {
        ttsPackage?.let { setPackage(it) }
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** Plays [url] on the media stream, once; [onError] when it can't be played. */
    fun playUrl(url: String, onError: (() -> Unit)? = null) = play(url, loop = false, stream = null, onError = onError)

    /** Plays [url] on [stream] (an AudioManager.STREAM_* value, default music), once or looped. */
    @Synchronized
    fun play(url: String, loop: Boolean, stream: Int?, onError: (() -> Unit)? = null) {
        stop()
        val usage = when (stream) {
            AudioManager.STREAM_ALARM -> AudioAttributes.USAGE_ALARM
            AudioManager.STREAM_NOTIFICATION -> AudioAttributes.USAGE_NOTIFICATION
            AudioManager.STREAM_RING -> AudioAttributes.USAGE_NOTIFICATION_RINGTONE
            else -> AudioAttributes.USAGE_MEDIA
        }
        val p = MediaPlayer()
        try {
            p.setAudioAttributes(AudioAttributes.Builder().setUsage(usage).build())
            p.setDataSource(context, url.toUri())
            p.isLooping = loop
            p.setOnPreparedListener { it.start() }
            p.setOnCompletionListener { if (!loop) stop() }
            p.setOnErrorListener { _, what, extra ->
                Log.w(TAG, "playback failed: $what/$extra")
                stop()
                onError?.invoke()
                true
            }
            p.prepareAsync()
            player = p
            _playingUrl.value = url
        } catch (e: Exception) {
            Log.w(TAG, "can't play $url: ${e.message}")
            p.release()
            onError?.invoke()
        }
    }

    @Synchronized
    fun stop() {
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
        _playingUrl.value = null
    }

    /** Something is coming out of the speaker on the media stream: speech, a chime, a camera stream in the page. */
    val isAudible: Boolean get() = runCatching { audio?.isMusicActive == true }.getOrDefault(false)

    /** Sets [stream] (default music) to [percent] of its maximum. */
    fun setVolume(percent: Int, stream: Int? = null) {
        val am = audio ?: return
        val s = stream ?: AudioManager.STREAM_MUSIC
        val max = am.getStreamMaxVolume(s)
        am.setStreamVolume(s, (percent.coerceIn(0, 100) / 100f * max).roundToInt().coerceIn(0, max), 0)
    }

    fun volumePercent(stream: Int = AudioManager.STREAM_MUSIC): Int {
        val am = audio ?: return 0
        val max = am.getStreamMaxVolume(stream)
        return if (max == 0) 0 else am.getStreamVolume(stream) * 100 / max
    }

    fun release() {
        stop()
        tts?.shutdown()
        tts = null
        ttsReady = false
    }

    companion object {
        private const val TAG = "Sounds"
        const val GOOGLE_TTS = "com.google.android.tts"

        /** Google's engine when installed, else null for the system default (Amazon's on a plain Fire OS). */
        fun preferredEngine(context: Context): String? = runCatching {
            // TextToSpeech.getEngines() needs an instance; the package check is cheaper and enough here.
            val intent = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE).setPackage(GOOGLE_TTS)
            val found = context.packageManager.queryIntentServices(intent, 0).isNotEmpty()
            if (found) GOOGLE_TTS else null
        }.getOrNull()

        /** "en_US", "en-US", "de" -> a Locale; null for empty. */
        fun parseLocale(tag: String?): Locale? {
            val t = tag?.trim()?.replace('_', '-') ?: return null
            if (t.isEmpty()) return null
            return Locale.forLanguageTag(t)
        }
    }
}
