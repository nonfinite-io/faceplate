package io.nonfinite.faceplate.ha

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** A text-to-speech engine Home Assistant offers (`tts/engine/list`). */
data class TtsEngine(val engineId: String, val name: String, val languages: List<String>)

/** `GET /api/config`, the bits shown in Settings. */
data class HaInfo(val version: String, val locationName: String)

/** The JSON of Home Assistant's REST and WebSocket API, as pure functions (unit-tested). */
object HaJson {
    private val json = Json { ignoreUnknownKeys = true }

    /** `POST /api/tts_get_url` body: the engine (a `tts.*` entity id), the text, and the optional language / voice. */
    fun ttsRequest(engineId: String, message: String, language: String?, voice: String?): String = buildJsonObject {
        put("engine_id", engineId)
        put("message", message)
        put("cache", true)
        if (!language.isNullOrBlank()) put("language", language)
        if (!voice.isNullOrBlank()) putJsonObject("options") { put("voice", voice) }
    }.toString()

    /** The `path` of a `tts_get_url` reply (`/api/tts_proxy/...mp3`); the `url` is built from Home Assistant's own idea of its address, so the caller prefixes the base URL it uses. */
    fun ttsPath(body: String): String {
        val o = json.parseToJsonElement(body).jsonObject
        return o["path"]?.jsonPrimitive?.content?.takeIf { it.startsWith("/") }
            ?: throw IllegalStateException("tts_get_url answered without a path: ${body.take(200)}")
    }

    fun info(body: String): HaInfo {
        val o = json.parseToJsonElement(body).jsonObject
        return HaInfo(o["version"]?.jsonPrimitive?.content ?: "?", o["location_name"]?.jsonPrimitive?.content ?: "Home Assistant")
    }

    /** `ws://host:8123/api/websocket` for `http://host:8123`. */
    fun websocketUrl(baseUrl: String): String {
        val b = baseUrl.trimEnd('/')
        val ws = when {
            b.startsWith("https://") -> "wss://" + b.removePrefix("https://")
            b.startsWith("http://") -> "ws://" + b.removePrefix("http://")
            else -> "ws://$b"
        }
        return "$ws/api/websocket"
    }

    fun authMessage(token: String): String = buildJsonObject { put("type", "auth"); put("access_token", token) }.toString()

    fun listEnginesMessage(id: Int): String = buildJsonObject { put("id", id); put("type", "tts/engine/list") }.toString()

    /** The `type` of a WebSocket message. */
    fun messageType(text: String): String? = runCatching { json.parseToJsonElement(text).jsonObject["type"]?.jsonPrimitive?.content }.getOrNull()

    fun messageId(text: String): Int? = runCatching { json.parseToJsonElement(text).jsonObject["id"]?.jsonPrimitive?.content?.toInt() }.getOrNull()

    fun errorMessage(text: String): String = runCatching {
        val o = json.parseToJsonElement(text).jsonObject
        o["error"]?.jsonObject?.get("message")?.jsonPrimitive?.content ?: o["message"]?.jsonPrimitive?.content
    }.getOrNull() ?: "unknown error"

    /**
     * The engines in a `tts/engine/list` result message. Entity-based engines have no `name` in the list (it is the
     * entity's friendly name, fetched separately); the id is used until then. Legacy providers Home Assistant marks
     * `deprecated` (the same engine also listed as an entity) are left out.
     */
    fun engines(resultMessage: String): List<TtsEngine> {
        val o = json.parseToJsonElement(resultMessage).jsonObject
        if (o["success"]?.jsonPrimitive?.content == "false") throw IllegalStateException(errorMessage(resultMessage))
        val providers = o["result"]?.jsonObject?.get("providers")?.jsonArray ?: return emptyList()
        return providers.map { it.jsonObject }
            .filter { it["deprecated"]?.jsonPrimitive?.content != "true" }
            .map { e ->
                val id = e["engine_id"]?.jsonPrimitive?.content ?: ""
                TtsEngine(
                    engineId = id,
                    name = e["name"]?.jsonPrimitive?.content ?: id,
                    languages = e["supported_languages"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList(),
                )
            }.filter { it.engineId.isNotEmpty() }
    }

    /** `attributes.friendly_name` of a `GET /api/states/<entity>` reply. */
    fun friendlyName(body: String): String? = runCatching {
        json.parseToJsonElement(body).jsonObject["attributes"]?.jsonObject?.get("friendly_name")?.jsonPrimitive?.content
    }.getOrNull()

    /** A nicer label for an engine id when Home Assistant gives no name: `tts.google_en_com` -> `Google en com`. */
    fun labelFor(engineId: String): String =
        engineId.removePrefix("tts.").split('_', '.').filter { it.isNotEmpty() }.joinToString(" ").replaceFirstChar { it.uppercase() }

    fun parseObject(text: String): JsonObject = json.parseToJsonElement(text).jsonObject
}
