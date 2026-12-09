package io.nonfinite.faceplate.backup

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import io.nonfinite.faceplate.BuildConfig
import io.nonfinite.faceplate.data.SettingsStore
import io.nonfinite.faceplate.ha.HaClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Where the backups stand, for the settings page. */
data class BackupState(
    /** A backup, a restore or the list is on its way. */
    val busy: Boolean = false,
    /** The last thing that happened, in words. */
    val message: String = "",
    /** What Home Assistant keeps, newest first; null until it was asked. */
    val list: List<BackupInfo>? = null,
    /** Back up by itself, once a day, when a setting changed. */
    val automatic: Boolean = true,
    /** When the last backup from this tablet reached Home Assistant, epoch ms; 0 = never. */
    val lastBackupMs: Long = 0,
)

/**
 * Backs the settings up to Home Assistant and restores them from there. The faceplate integration keeps the files in
 * its own folder in Home Assistant's config (not in www) and only answers a caller with the access token, the same
 * way the app's updates travel. The token, passwords and the PIN are never part of a backup ([SettingsBackup.isSecret]).
 */
class Backups(context: Context, private val scope: CoroutineScope, private val settings: SettingsStore, private val ha: HaClient) {
    /** The automatic switch and what was last sent. Kept apart from the settings, so it isn't part of a backup itself. */
    private val prefs = context.getSharedPreferences("backup", Context.MODE_PRIVATE)
    private val lock = Mutex()
    private val _state = MutableStateFlow(BackupState(automatic = prefs.getBoolean(K_AUTOMATIC, true), lastBackupMs = prefs.getLong(K_LAST_MS, 0)))
    val state: StateFlow<BackupState> = _state.asStateFlow()

    /** The automatic backup: a first look a few minutes after the app starts, then once a day. */
    fun start() {
        scope.launch {
            delay(FIRST_AUTOMATIC_MS)
            while (true) {
                automaticBackup()
                delay(AUTOMATIC_EVERY_MS)
            }
        }
    }

    fun setAutomatic(on: Boolean) {
        prefs.edit { putBoolean(K_AUTOMATIC, on) }
        _state.update { it.copy(automatic = on) }
    }

    /** The button: back up now, whether or not anything changed. */
    fun backUpNow() {
        scope.launch {
            lock.withLock {
                _state.update { it.copy(busy = true, message = "Backing up…") }
                val result = runCatching { send(automatic = false) }
                _state.update {
                    it.copy(busy = false, message = result.fold({ "Backed up to Home Assistant." }, { e -> "The backup failed: ${e.message}" }))
                }
                if (result.isSuccess) loadList()
            }
        }
    }

    /** Asks Home Assistant what it keeps. */
    fun refresh() {
        scope.launch {
            lock.withLock {
                _state.update { it.copy(busy = true) }
                loadList()
                _state.update { it.copy(busy = false) }
            }
        }
    }

    /** Puts the settings of [info] back. Everything that follows the settings (page, screen, MQTT) picks them up at once. */
    fun restore(info: BackupInfo) {
        scope.launch {
            lock.withLock {
                _state.update { it.copy(busy = true, message = "Restoring…") }
                val result = runCatching {
                    val values = SettingsBackup.decode(ha.backup(info))
                    settings.restore(values, SettingsBackup::isSecret)
                }
                _state.update {
                    it.copy(
                        busy = false,
                        message = result.fold(
                            { n -> "Restored $n settings from ${SettingsBackup.timeLabel(info.createdMs)}. The access token, passwords and PIN were left as they are." },
                            { e -> "The restore failed: ${e.message}" },
                        ),
                    )
                }
                // What is restored is what is backed up: no automatic backup of it tomorrow.
                if (result.isSuccess) prefs.edit { putString(K_LAST_FINGERPRINT, SettingsBackup.fingerprint(settings.stored())) }
            }
        }
    }

    /** Removes [info] from Home Assistant; the list is read again either way, so it shows what is really there. */
    fun delete(info: BackupInfo) {
        scope.launch {
            lock.withLock {
                _state.update { it.copy(busy = true, message = "Deleting…") }
                val result = runCatching { ha.deleteBackup(info) }
                val message = result.fold(
                    { "Deleted the backup from ${SettingsBackup.timeLabel(info.createdMs)}." },
                    { e -> "The backup wasn't deleted: ${e.message}" },
                )
                loadList()
                // A list that couldn't be read says so itself; otherwise say how the delete went.
                _state.update { if (it.list == null && result.isSuccess) it.copy(busy = false) else it.copy(busy = false, message = message) }
            }
        }
    }

    private suspend fun automaticBackup() {
        if (!_state.value.automatic) return
        val s = settings.settings.value
        if (s.haBaseUrl.isBlank() || s.haToken.isBlank()) return
        if (SettingsBackup.fingerprint(settings.stored()) == prefs.getString(K_LAST_FINGERPRINT, null)) return
        lock.withLock {
            runCatching { send(automatic = true) }
                .onFailure { Log.w(TAG, "automatic backup failed: ${it.message}") }
        }
    }

    private suspend fun send(automatic: Boolean) {
        val s = settings.settings.value
        val stored = settings.stored()
        ha.saveBackup(s.deviceId, SettingsBackup.encode(stored, s.deviceId, s.effectiveDeviceName, BuildConfig.VERSION_NAME, automatic))
        val now = System.currentTimeMillis()
        prefs.edit { putString(K_LAST_FINGERPRINT, SettingsBackup.fingerprint(stored)); putLong(K_LAST_MS, now) }
        _state.update { it.copy(lastBackupMs = now) }
    }

    private suspend fun loadList() {
        runCatching { ha.backups() }
            .onSuccess { list -> _state.update { it.copy(list = list) } }
            .onFailure { e -> _state.update { it.copy(list = null, message = "Can't list the backups: ${e.message}") } }
    }

    private companion object {
        const val TAG = "Backups"
        const val K_AUTOMATIC = "automatic"
        const val K_LAST_FINGERPRINT = "lastFingerprint"
        const val K_LAST_MS = "lastBackupMs"
        const val FIRST_AUTOMATIC_MS = 5 * 60_000L
        const val AUTOMATIC_EVERY_MS = 24 * 3_600_000L
    }
}
