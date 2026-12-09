package io.nonfinite.faceplate.update

import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.IntentCompat
import androidx.core.content.pm.PackageInfoCompat
import io.nonfinite.faceplate.BuildConfig
import io.nonfinite.faceplate.KioskApp
import io.nonfinite.faceplate.data.KioskSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Updates the app from Home Assistant, so the tablet never needs adb again: the faceplate integration there keeps
 * the newest APK and a small `latest.json`, and hands them out only to a caller with an access token (the tablet uses
 * the long-lived token from Settings). The tablet reads the manifest every hour and when asked, shows the result as
 * an `update` entity, and on *Install* downloads the APK, checks its SHA-256 and hands it to Android's package
 * installer. A device owner installs silently, and so does Android 12 and later; otherwise
 * Android asks on the tablet. Android itself only accepts an APK signed with the same key as the installed app.
 */
class Updater(private val context: Context, private val scope: CoroutineScope, private val settings: StateFlow<KioskSettings>) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
    private val lock = Mutex()
    private val _state = MutableStateFlow(UpdateState(installed = BuildConfig.VERSION_NAME))
    val state: StateFlow<UpdateState> = _state.asStateFlow()
    private var watchdog: Job? = null

    /** Whether Android lets this app install packages ("Install unknown apps"); a device owner doesn't need it. */
    val canRequestInstalls: Boolean get() = runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)

    /** Looks for an update shortly after the app starts and every hour after that (a tiny file on the LAN). */
    fun start() {
        scope.launch(Dispatchers.IO) {
            delay(FIRST_CHECK_MS)
            while (true) {
                lock.withLock { fetchManifest() }
                delay(CHECK_EVERY_MS)
            }
        }
    }

    fun checkNow() {
        scope.launch(Dispatchers.IO) { lock.withLock { fetchManifest() } }
    }

    /** Downloads and installs the newest version, if there is one. On success Android replaces the app and restarts it. */
    fun installNow() {
        scope.launch(Dispatchers.IO) {
            if (_state.value.busy) return@launch
            lock.withLock { install() }
        }
    }

    private fun fetchManifest(): UpdateManifest? {
        val s = settings.value
        val url = Updates.manifestUrl(s.updateUrl, s.haBaseUrl)
        if (url.isBlank()) {
            _state.update { it.copy(message = "Needs the Home Assistant address (or a start page) to look for updates.") }
            return null
        }
        _state.update { it.copy(checking = true) }
        return try {
            val request = request(url).header("Cache-Control", "no-cache").build()
            val manifest = http.newCall(request).execute().use { r ->
                if (r.code == 404) throw IOException("nothing is published at $url yet (is the faceplate integration set up in Home Assistant?)")
                refuseIfNotAllowed(r.code)
                if (!r.isSuccessful) throw IOException("HTTP ${r.code} from $url")
                Updates.parseManifest(r.body.string(), url)
            }
            val time = SimpleDateFormat("HH:mm", Locale.US).format(Date())
            _state.update {
                val newer = Updates.isNewer(manifest.version, it.installed)
                it.copy(
                    latest = manifest,
                    checking = false,
                    message = if (newer) "Version ${manifest.version} is available." else "Up to date (checked $time).",
                )
            }
            manifest
        } catch (e: Exception) {
            Log.w(TAG, "update check failed: ${e.message}")
            _state.update { it.copy(checking = false, message = "Couldn't check for updates: ${e.message}") }
            null
        }
    }

    /**
     * A request for [url]. Home Assistant gets the access token, nothing else does (and OkHttp drops it on a redirect
     * to another host). Without a token Home Assistant isn't asked at all: it counts that as a failed login.
     */
    private fun request(url: String): Request.Builder {
        val s = settings.value
        val builder = Request.Builder().url(url)
        if (Updates.onHomeAssistant(url, s.haBaseUrl)) {
            if (s.haToken.isNotBlank()) {
                builder.header("Authorization", "Bearer ${s.haToken}")
            } else if (Updates.needsLogin(url, s.haBaseUrl)) {
                throw IOException("Home Assistant only hands out updates with an access token; enter one under Settings, Home Assistant")
            }
        }
        return builder
    }

    private fun refuseIfNotAllowed(code: Int) {
        if (code == 401 || code == 403) throw IOException("Home Assistant didn't accept the access token (Settings, Home Assistant)")
    }

    private fun install() {
        val manifest = fetchManifest() ?: return
        if (!Updates.isNewer(manifest.version, _state.value.installed)) return
        try {
            _state.update { it.copy(busy = true, percent = 0, message = "Downloading ${manifest.version}…") }
            val apk = download(manifest)
            verify(apk)
            _state.update { it.copy(percent = 100, message = "Handing ${manifest.version} to Android…") }
            commit(apk)
            // Still the same message a moment later: Android took the file and hasn't answered yet.
            _state.update { if (it.busy && it.message.startsWith("Handing")) it.copy(message = "Installing ${manifest.version}: waiting for Android's answer…") else it }
            // The outcome arrives in InstallResultReceiver. On success Android ends this process and starts the new
            // version; if nothing arrives at all, don't show "installing" for ever.
            watchdog?.cancel()
            watchdog = scope.launch {
                delay(INSTALL_TIMEOUT_MS)
                if (_state.value.busy) onInstallFailed("The update didn't finish within five minutes. Last step: ${_state.value.message}")
            }
        } catch (e: Exception) {
            Log.w(TAG, "update failed", e)
            onInstallFailed("The update failed: ${e.message}")
        }
    }

    private fun download(manifest: UpdateManifest): File {
        val dir = File(context.cacheDir, "update")
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "faceplate-${manifest.version}.apk")
        val digest = MessageDigest.getInstance("SHA-256")
        http.newCall(request(manifest.apkUrl).build()).execute().use { r ->
            refuseIfNotAllowed(r.code)
            if (!r.isSuccessful) throw IOException("HTTP ${r.code} from ${manifest.apkUrl}")
            val total = r.body.contentLength()
            if (total > MAX_APK_BYTES) throw IOException("the file at ${manifest.apkUrl} is too big to be this app")
            r.body.byteStream().use { input ->
                file.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    var shown = 0
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        done += n
                        if (done > MAX_APK_BYTES) throw IOException("the file at ${manifest.apkUrl} is too big to be this app")
                        if (total > 0) {
                            // Steps of 5 %: each step is a publish to Home Assistant.
                            val percent = ((done * 100 / total).toInt() / 5 * 5).coerceIn(0, 95)
                            if (percent != shown) {
                                shown = percent
                                _state.update { it.copy(percent = percent) }
                            }
                        }
                    }
                }
            }
        }
        val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
        if (sha256 != manifest.sha256) {
            file.delete()
            throw IOException("the downloaded file doesn't match its checksum")
        }
        return file
    }

    /** The file must be this app, and newer; Android checks the signature when it installs. */
    private fun verify(apk: File) {
        val info = archiveInfo(apk) ?: throw IOException("the downloaded file isn't an Android app")
        if (info.packageName != context.packageName) throw IOException("the downloaded file is a different app (${info.packageName})")
        if (PackageInfoCompat.getLongVersionCode(info) <= BuildConfig.VERSION_CODE) throw IOException("the downloaded app isn't newer than the installed one")
    }

    private fun archiveInfo(apk: File): PackageInfo? {
        val pm = context.packageManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(apk.path, PackageManager.PackageInfoFlags.of(0))
        } else {
            // The typed PackageInfoFlags overload only exists from API 33; Fire OS 8 is API 30.
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apk.path, 0)
        }
    }

    private fun commit(apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            // Android 12 and later let an app update itself without a prompt (with UPDATE_PACKAGES_WITHOUT_USER_ACTION
            // in the manifest). Where Android still wants a confirmation it asks as before (InstallResultReceiver).
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                session.openWrite("faceplate.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                // Android fills the result into the intent, so it has to be mutable; it names our own receiver.
                val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val result = PendingIntent.getBroadcast(
                    context,
                    sessionId,
                    Intent(context, InstallResultReceiver::class.java).setAction(ACTION_INSTALL_RESULT),
                    PendingIntent.FLAG_UPDATE_CURRENT or mutable,
                )
                session.commit(result.intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(sessionId) }
            throw e
        }
    }

    internal fun onInstallMessage(message: String) {
        _state.update { it.copy(message = message) }
    }

    internal fun onInstallFailed(message: String) {
        watchdog?.cancel()
        _state.update { it.copy(busy = false, percent = null, message = message) }
    }

    companion object {
        private const val TAG = "Updater"
        const val ACTION_INSTALL_RESULT = "io.nonfinite.faceplate.action.INSTALL_RESULT"
        private const val FIRST_CHECK_MS = 30_000L
        private const val CHECK_EVERY_MS = 3_600_000L
        private const val INSTALL_TIMEOUT_MS = 300_000L
        private const val MAX_APK_BYTES = 300L * 1024 * 1024
    }
}

/** Android's package installer reports here: it wants a confirmation on the tablet, or the install failed. */
class InstallResultReceiver : BroadcastReceiver() {
    private companion object {
        const val TAG = "InstallResult"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Updater.ACTION_INSTALL_RESULT) return
        val device = (context.applicationContext as KioskApp).graph.device
        val updater = device.updater
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val detail = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        Log.i(TAG, "install result: status $status ($detail)")
        when (status) {
            // Not a device owner: Android shows its own "update this app?" screen, which someone has to accept.
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                val shown = confirm != null && device.launchOverKiosk(confirm)
                val locked = context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
                when {
                    !shown -> updater.onInstallFailed("Android wants the update confirmed on the tablet, but its prompt couldn't be shown.")
                    !updater.canRequestInstalls -> updater.onInstallMessage(
                        "Waiting on the tablet: Android has to allow faceplate to install apps first (Settings, Updates, Install unknown apps), then the update can be confirmed."
                    )
                    locked -> updater.onInstallMessage("Waiting on the tablet: unlock it, then confirm the update.")
                    else -> updater.onInstallMessage("Waiting for the update to be confirmed on the tablet.")
                }
            }
            // Normally never seen: Android has already replaced the app by then.
            PackageInstaller.STATUS_SUCCESS -> updater.onInstallMessage("Installed.")
            else -> updater.onInstallFailed(Updates.failureText(status, detail))
        }
    }
}
