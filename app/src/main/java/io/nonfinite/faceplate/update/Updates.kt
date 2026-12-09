package io.nonfinite.faceplate.update

import android.content.pm.PackageInstaller
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import io.nonfinite.faceplate.data.KioskSettings
import java.net.URI

/** What Home Assistant says the newest version is (`latest.json`, kept by the faceplate integration). */
data class UpdateManifest(
    val version: String,
    /** Absolute URL of the APK, resolved against the manifest's own address. */
    val apkUrl: String,
    /** SHA-256 of the APK, lowercase hex. */
    val sha256: String,
    val notes: String,
)

/** Where the updater stands; the settings page and the Home Assistant update entity both show it. */
data class UpdateState(
    val installed: String,
    val latest: UpdateManifest? = null,
    val checking: Boolean = false,
    /** A download or install is running. */
    val busy: Boolean = false,
    /** Download progress 0-100 while [busy], else null. */
    val percent: Int? = null,
    /** The last thing that happened, in words. */
    val message: String = "",
) {
    val available: Boolean get() = latest != null && Updates.isNewer(latest.version, installed)
}

/** The updater's pure parts: the manifest, version comparison and the wording of failures. Unit-tested. */
object Updates {
    private val json = Json { ignoreUnknownKeys = true }
    private val SHA256 = Regex("[0-9a-f]{64}")

    /** Served by the faceplate integration in Home Assistant, to a caller with an access token only. */
    const val MANIFEST_PATH = "/api/faceplate/latest.json"

    /** Whether [url] is on the Home Assistant this tablet uses: only those requests carry the access token. */
    fun onHomeAssistant(url: String, haBaseUrl: String): Boolean {
        val origin = KioskSettings.originOf(url)
        return origin.isNotEmpty() && origin.equals(KioskSettings.originOf(haBaseUrl), ignoreCase = true)
    }

    /** Whether [url] is one Home Assistant only answers after a login (its `/api/`), unlike a file server elsewhere. */
    fun needsLogin(url: String, haBaseUrl: String): Boolean =
        onHomeAssistant(url, haBaseUrl) && runCatching { URI(url.trim()).path.orEmpty().startsWith("/api/") }.getOrDefault(false)

    /** The manifest address: the setting, or the default place on the Home Assistant the tablet uses. "" when unknown. */
    fun manifestUrl(setting: String, haBaseUrl: String): String =
        setting.trim().ifBlank { if (haBaseUrl.isBlank()) "" else haBaseUrl.trimEnd('/') + MANIFEST_PATH }

    /**
     * `{"version": "1.2.3", "apk": "faceplate-1.2.3.apk", "sha256": "…", "notes": "…"}`. `apk` is a file name next to
     * the manifest or a full URL; left out, it is `faceplate-<version>.apk`.
     */
    fun parseManifest(body: String, manifestUrl: String): UpdateManifest {
        val o = json.parseToJsonElement(body).jsonObject
        fun text(key: String): String = (o[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.trim().orEmpty()
        val version = text("version").removePrefix("v")
        require(versionCode(version) != null) { "the update file has no version like 1.2.3" }
        val sha256 = text("sha256").lowercase()
        require(SHA256.matches(sha256)) { "the update file has no sha256 checksum" }
        val apkUrl = URI(manifestUrl).resolve(text("apk").ifBlank { "faceplate-$version.apk" }).toString()
        require(apkUrl.startsWith("http://") || apkUrl.startsWith("https://")) { "the update file points at something that isn't http(s)" }
        return UpdateManifest(version, apkUrl, sha256, text("notes"))
    }

    /** `1.2.3` -> 10203, the same arithmetic as `app/build.gradle.kts`; null when it isn't three numbers. */
    fun versionCode(version: String): Int? {
        val parts = version.trim().removePrefix("v").split(".")
        if (parts.size != 3) return null
        val (major, minor, patch) = parts.map { p -> p.toIntOrNull()?.takeIf { it >= 0 } ?: return null }
        if (minor > 99 || patch > 99) return null
        return major * 10000 + minor * 100 + patch
    }

    fun isNewer(latest: String, installed: String): Boolean {
        val l = versionCode(latest) ?: return false
        val i = versionCode(installed) ?: return true
        return l > i
    }

    /** Why Android's package installer refused, in words a person can act on. */
    fun failureText(status: Int, detail: String): String = when {
        detail.contains("UPDATE_INCOMPATIBLE") || detail.contains("signatures do not match", ignoreCase = true) ->
            "The update is signed with a different key than the installed app, so Android won't install it over this one. " +
                "Install the release build by hand once (README, Updates)."
        status == PackageInstaller.STATUS_FAILURE_ABORTED -> "The update was cancelled on the tablet."
        status == PackageInstaller.STATUS_FAILURE_STORAGE -> "The tablet has too little free storage for the update."
        status == PackageInstaller.STATUS_FAILURE_BLOCKED -> "The tablet blocked the update${suffix(detail)}."
        else -> "Android refused the update${suffix(detail)}."
    }

    private fun suffix(detail: String) = if (detail.isBlank()) "" else ": ${detail.take(160)}"
}
