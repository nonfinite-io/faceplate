package com.homekiosk.ui

import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.homekiosk.Graph
import com.homekiosk.backup.SettingsBackup

/** How many backups the restore list shows; Home Assistant keeps 20 per tablet. */
private const val SHOWN = 20

/** The Backup tab: back the settings up to Home Assistant, and put a backup back. */
@Composable
internal fun BackupSection(graph: Graph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val state by graph.backups.state.collectAsStateWithLifecycle()
    val ready = settings.haBaseUrl.isNotBlank() && settings.haToken.isNotBlank()
    // The backup whose Restore was tapped once; a second tap restores it.
    var confirming by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(ready, settings.haBaseUrl) { if (ready) graph.backups.refresh() }

    Section("Backup") {
        if (!ready) {
            Hint("Backups are kept in Home Assistant: enter its address and an access token on the Home Assistant tab first.")
        }
        StatusRow(
            "Back up to Home Assistant",
            if (state.lastBackupMs > 0) "Last backup from this tablet: ${SettingsBackup.timeLabel(state.lastBackupMs)}." else "No backup from this tablet yet.",
        ) {
            Button(onClick = { confirming = null; graph.backups.backUpNow() }, enabled = ready && !state.busy) { Text("Back up now") }
        }
        SwitchRow("Back up automatically", "Once a day, and only when a setting changed.", state.automatic) { graph.backups.setAutomatic(it) }
        if (state.message.isNotBlank()) Hint(state.message)
        Hint(
            "Home Assistant keeps the newest 20 backups of each tablet in its own config folder, and only hands them to a " +
                "caller with the access token. The access token, the passwords and the settings PIN are never part of a backup."
        )
    }

    Section("Restore") {
        val list = state.list
        when {
            !ready -> Hint("Nothing to show yet.")
            list == null -> StatusRow(if (state.busy) "Asking Home Assistant…" else "The backups couldn't be listed", "") {
                OutlinedButton(onClick = { graph.backups.refresh() }, enabled = !state.busy) { Text("Look again") }
            }
            list.isEmpty() -> Hint("Home Assistant has no backups yet.")
            else -> {
                Hint("Restoring replaces the settings on this tablet with the backup's. The access token, passwords and PIN stay as they are.")
                list.take(SHOWN).forEach { info ->
                    val id = "${info.device}/${info.name}"
                    val foreign = info.device != settings.deviceId
                    StatusRow(
                        SettingsBackup.describe(info, settings.deviceId),
                        if (foreign) "Another tablet's backup: this tablet also takes over its name and its entities in Home Assistant." else "",
                    ) {
                        Button(
                            onClick = {
                                if (confirming == id) {
                                    confirming = null
                                    graph.backups.restore(info)
                                } else {
                                    confirming = id
                                }
                            },
                            enabled = !state.busy,
                        ) { Text(if (confirming == id) "Tap again to restore" else "Restore") }
                    }
                }
            }
        }
    }
}
