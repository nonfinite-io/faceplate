package io.nonfinite.faceplate.backup

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** One backup Home Assistant keeps, as its list describes it. */
data class BackupInfo(
    /** The device id of the tablet that made it (its folder in Home Assistant). */
    val device: String,
    /** The file name in that folder. */
    val name: String,
    /** When Home Assistant stored it, epoch ms; 0 when unknown. */
    val createdMs: Long,
    val deviceName: String,
    val appVersion: String,
    /** Made by the daily automatic backup, not by the button. */
    val automatic: Boolean,
)

/**
 * The settings backup's pure parts: what goes into the file, what is left out, and reading one back. Unit-tested.
 *
 * The file holds the settings exactly as the app stores them, sorted by type (JSON alone can't tell 1 from 1.0), so a
 * setting added in a later version is covered without anyone listing it here. The access token, passwords and the
 * PIN never go in: see [isSecret].
 */
object SettingsBackup {
    const val APP = "faceplate"

    /** What backups were marked with while the app was called Home Kiosk; they restore like any other. */
    const val LEGACY_APP = "homekiosk"
    const val FORMAT = 1
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Secrets stay on the tablet: the Home Assistant token, the MQTT password, the settings PIN and any other setting
     * named like a password, token or PIN. A restore keeps the ones the tablet has. (The token has to be on the tablet
     * anyway before it can fetch a backup.)
     */
    fun isSecret(key: String): Boolean = key.endsWith("Token") || key.endsWith("Password") || key.endsWith("Pin")

    /** The backup file for the stored settings [values] (key to String, Int, Boolean or Float; anything else is skipped). */
    fun encode(values: Map<String, Any?>, deviceId: String, deviceName: String, appVersion: String, automatic: Boolean): String {
        val kept = values.filterKeys { !isSecret(it) }.toSortedMap()
        fun section(pick: (Any?) -> JsonPrimitive?) = JsonObject(kept.mapNotNull { (k, v) -> pick(v)?.let { k to it } }.toMap())
        val root = linkedMapOf<String, JsonElement>(
            "app" to JsonPrimitive(APP),
            "format" to JsonPrimitive(FORMAT),
            "device_id" to JsonPrimitive(deviceId),
            "device_name" to JsonPrimitive(deviceName),
            "app_version" to JsonPrimitive(appVersion),
            "automatic" to JsonPrimitive(automatic),
            "settings" to JsonObject(
                linkedMapOf(
                    "strings" to section { v -> (v as? String)?.let { JsonPrimitive(it) } },
                    "ints" to section { v -> (v as? Int)?.let { JsonPrimitive(it) } },
                    "booleans" to section { v -> (v as? Boolean)?.let { JsonPrimitive(it) } },
                    "floats" to section { v -> (v as? Float)?.takeIf { it.isFinite() }?.let { JsonPrimitive(it) } },
                )
            ),
        )
        return JsonObject(root).toString()
    }

    /**
     * The settings in a backup file, key to String, Int, Boolean or Float. Secrets are dropped even if a file has
     * them. Throws [IllegalArgumentException] when [text] isn't a backup this version can read.
     */
    fun decode(text: String): Map<String, Any> {
        val root = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
        require(root != null && (root["app"] as? JsonPrimitive)?.content.let { it == APP || it == LEGACY_APP }) { "this isn't a faceplate settings backup" }
        val format = (root["format"] as? JsonPrimitive)?.intOrNull
        require(format == FORMAT) { "the backup was made by a newer version of the app" }
        val settings = root["settings"] as? JsonObject
        require(settings != null) { "the backup holds no settings" }
        val out = mutableMapOf<String, Any>()
        fun section(name: String, read: (JsonPrimitive) -> Any?) {
            (settings[name] as? JsonObject)?.forEach { (key, element) ->
                val primitive = (element as? JsonPrimitive)?.takeIf { it !is JsonNull } ?: return@forEach
                if (isSecret(key)) return@forEach
                read(primitive)?.let { out[key] = it }
            }
        }
        section("strings") { if (it.isString) it.content else null }
        section("ints") { if (it.isString) null else it.intOrNull }
        section("booleans") { if (it.isString) null else it.booleanOrNull }
        section("floats") { p -> if (p.isString) null else p.floatOrNull?.takeIf { it.isFinite() } }
        return out
    }

    /** Home Assistant's list (`{"backups": [...]}`), in its order: newest first. Entries it can't read are skipped. */
    fun parseList(text: String): List<BackupInfo> {
        val root = json.parseToJsonElement(text) as? JsonObject ?: throw IllegalArgumentException("Home Assistant's answer isn't a backup list")
        val list = root["backups"] as? JsonArray ?: throw IllegalArgumentException("Home Assistant's answer isn't a backup list")
        return list.mapNotNull { element ->
            val o = element as? JsonObject ?: return@mapNotNull null
            fun text(key: String) = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
            val device = text("device")
            val name = text("name")
            if (!SAFE_DEVICE.matches(device) || !SAFE_NAME.matches(name)) return@mapNotNull null
            BackupInfo(
                device = device,
                name = name,
                createdMs = createdMs(name),
                deviceName = text("device_name"),
                appVersion = text("app_version"),
                automatic = (o["automatic"] as? JsonPrimitive)?.booleanOrNull == true,
            )
        }
    }

    /** The file name in Home Assistant's answer to a saved backup (`{"name": "20261127-031500.json"}`). */
    fun savedName(body: String): String {
        val name = runCatching { ((json.parseToJsonElement(body) as? JsonObject)?.get("name") as? JsonPrimitive)?.content }.getOrNull().orEmpty()
        require(SAFE_NAME.matches(name)) { "Home Assistant didn't confirm the backup" }
        return name
    }

    /** The time in a backup's file name (`20261127-031500.json`, UTC) as epoch ms; 0 when it has none. */
    fun createdMs(name: String): Long = runCatching {
        val format = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC"); isLenient = false }
        format.parse(name.take(15))?.time ?: 0L
    }.getOrDefault(0L)

    /** "27 Nov 2026, 03:15" in [zone] (the tablet's own time zone by default). */
    fun timeLabel(ms: Long, zone: TimeZone = TimeZone.getDefault()): String =
        if (ms <= 0) "unknown time" else SimpleDateFormat("d MMM yyyy, HH:mm", Locale.US).apply { timeZone = zone }.format(Date(ms))

    /** One line for the restore list. */
    fun describe(info: BackupInfo, ownDeviceId: String, zone: TimeZone = TimeZone.getDefault()): String = buildString {
        append(timeLabel(info.createdMs, zone))
        if (info.automatic) append(" · automatic")
        if (info.appVersion.isNotBlank()) append(" · app ").append(info.appVersion)
        if (info.device != ownDeviceId) append(" · from ").append(info.deviceName.ifBlank { info.device })
    }

    /**
     * A fingerprint of the settings a backup would hold: the automatic backup only sends one when it changed.
     * The same for the same settings whatever the order they are stored in.
     */
    fun fingerprint(values: Map<String, Any?>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        values.filterKeys { !isSecret(it) }.toSortedMap().forEach { (k, v) -> digest.update("$k=$v\n".toByteArray()) }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Path of this tablet's backup folder and of one backup, below Home Assistant's address. */
    const val LIST_PATH = "/api/faceplate/backups"
    fun savePath(deviceId: String): String = "$LIST_PATH/$deviceId"
    fun filePath(info: BackupInfo): String = "$LIST_PATH/${info.device}/${info.name}"

    private val SAFE_DEVICE = Regex("[a-z0-9_-]{1,64}")
    private val SAFE_NAME = Regex("\\d{8}-\\d{6}(-\\d+)?\\.json")
}
