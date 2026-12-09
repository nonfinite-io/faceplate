package io.nonfinite.faceplate.ha

import io.nonfinite.faceplate.backup.BackupInfo
import io.nonfinite.faceplate.backup.SettingsBackup
import io.nonfinite.faceplate.data.KioskSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Home Assistant's own API, with the long-lived access token from Settings: text to speech through Home Assistant's
 * TTS engines (`/api/tts_get_url`), the engine list (WebSocket `tts/engine/list`) and a connection check.
 */
class HaClient(private val settings: StateFlow<KioskSettings>) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private fun base(): String = settings.value.haBaseUrl.ifBlank { throw IllegalStateException("Home Assistant address is not set") }
    private fun token(): String = settings.value.haToken.ifBlank { throw IllegalStateException("Home Assistant access token is not set") }

    private fun request(path: String): Request.Builder =
        Request.Builder().url(base() + path).header("Authorization", "Bearer ${token()}").header("Accept", "application/json")

    private fun Response.bodyOrThrow(): String {
        val text = body.string()
        if (!isSuccessful) throw IOException("HTTP $code from Home Assistant: ${text.take(200).ifBlank { message }}")
        return text
    }

    /** Version and location name: proves the address and the token work. */
    suspend fun info(): HaInfo = withContext(Dispatchers.IO) {
        http.newCall(request("/api/config").get().build()).execute().use { HaJson.info(it.bodyOrThrow()) }
    }

    /**
     * Asks Home Assistant to render [text] with the engine from Settings and returns the audio URL on the Home Assistant
     * address this tablet uses (not the one Home Assistant thinks it has).
     */
    suspend fun ttsAudioUrl(text: String): String = withContext(Dispatchers.IO) {
        val s = settings.value
        val engine = s.ttsEngine.ifBlank { throw IllegalStateException("No Home Assistant TTS engine chosen") }
        val body = HaJson.ttsRequest(engine, text, s.ttsLanguage, s.ttsVoice).toRequestBody(JSON)
        http.newCall(request("/api/tts_get_url").post(body).build()).execute().use { base() + HaJson.ttsPath(it.bodyOrThrow()) }
    }

    /** Stores [backup] (a settings backup file) in Home Assistant under this tablet's [deviceId]; returns its file name there. */
    suspend fun saveBackup(deviceId: String, backup: String): String = withContext(Dispatchers.IO) {
        http.newCall(request(SettingsBackup.savePath(deviceId)).post(backup.toRequestBody(JSON)).build()).execute().use {
            SettingsBackup.savedName(it.backupBodyOrThrow())
        }
    }

    /** The settings backups Home Assistant keeps, of every tablet, newest first. */
    suspend fun backups(): List<BackupInfo> = withContext(Dispatchers.IO) {
        http.newCall(request(SettingsBackup.LIST_PATH).get().build()).execute().use { SettingsBackup.parseList(it.backupBodyOrThrow()) }
    }

    /** One backup file's text. */
    suspend fun backup(info: BackupInfo): String = withContext(Dispatchers.IO) {
        http.newCall(request(SettingsBackup.filePath(info)).get().build()).execute().use { it.backupBodyOrThrow() }
    }

    /** Removes one backup from Home Assistant. */
    suspend fun deleteBackup(info: BackupInfo) {
        withContext(Dispatchers.IO) {
            http.newCall(request(SettingsBackup.filePath(info)).delete().build()).execute().use { r ->
                // An integration from before 0.4.4 knows the address but not how to delete there.
                if (r.code == 405) throw IOException("Home Assistant's faceplate integration is older than 0.4.4 and can't delete backups yet")
                if (r.code == 404) throw IOException("Home Assistant no longer has that backup")
                r.backupBodyOrThrow()
            }
        }
    }

    /** The backups live in the faceplate integration; without it (or with one older than 0.4.0) the address doesn't exist. */
    private fun Response.backupBodyOrThrow(): String {
        if (code == 404) throw IOException("Home Assistant has no place for backups yet: its faceplate integration is missing or older than 0.4.0")
        if (code == 401 || code == 403) throw IOException("Home Assistant didn't accept the access token (Settings, Home Assistant)")
        return bodyOrThrow()
    }

    /** The TTS engines Home Assistant has, with their friendly names. */
    suspend fun ttsEngines(): List<TtsEngine> = withContext(Dispatchers.IO) {
        val engines = withTimeout(15_000) { listEngines() }
        engines.map { e ->
            if (e.name != e.engineId) e
            else e.copy(name = friendlyName(e.engineId) ?: HaJson.labelFor(e.engineId))
        }
    }

    private fun friendlyName(entityId: String): String? = runCatching {
        http.newCall(request("/api/states/$entityId").get().build()).execute().use { HaJson.friendlyName(it.bodyOrThrow()) }
    }.getOrNull()

    private suspend fun listEngines(): List<TtsEngine> {
        val result = CompletableDeferred<List<TtsEngine>>()
        val req = Request.Builder().url(HaJson.websocketUrl(base())).build()
        val socket = http.newWebSocket(req, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                when (HaJson.messageType(text)) {
                    "auth_required" -> webSocket.send(HaJson.authMessage(token()))
                    "auth_ok" -> webSocket.send(HaJson.listEnginesMessage(LIST_ID))
                    "auth_invalid" -> result.completeExceptionally(IOException("Home Assistant refused the token: ${HaJson.errorMessage(text)}"))
                    "result" -> if (HaJson.messageId(text) == LIST_ID) {
                        runCatching { HaJson.engines(text) }.onSuccess { result.complete(it) }.onFailure { result.completeExceptionally(it) }
                        webSocket.close(1000, null)
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                result.completeExceptionally(IOException("WebSocket to Home Assistant failed: ${t.message}", t))
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                if (!result.isCompleted) result.completeExceptionally(IOException("Home Assistant closed the connection ($code $reason)"))
                webSocket.close(code, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!result.isCompleted) result.completeExceptionally(IOException("Home Assistant closed the connection ($code $reason)"))
            }
        })
        try {
            return result.await()
        } finally {
            socket.cancel()
        }
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private const val LIST_ID = 1
    }
}
