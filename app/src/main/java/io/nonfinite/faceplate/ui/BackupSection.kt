package io.nonfinite.faceplate.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.nonfinite.faceplate.Graph
import io.nonfinite.faceplate.backup.SettingsBackup

/** How many backups the restore list shows; Home Assistant keeps 20 per tablet. */
private const val SHOWN = 20

/**
 * The backup part of the Backup & updates tab: back the settings up to Home Assistant, and put a backup back.
 * [afterBackup] (the updates) comes between the two, so backing up is the first thing on the tab and the list of
 * backups to restore, which can be long, the last.
 */
@Composable
internal fun BackupSection(graph: Graph, afterBackup: @Composable () -> Unit = {}) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val state by graph.backups.state.collectAsStateWithLifecycle()
    val ready = settings.haBaseUrl.isNotBlank() && settings.haToken.isNotBlank()
    // The backup whose Restore was tapped once; a second tap restores it. The same for Delete.
    var confirming by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(ready, settings.haBaseUrl) { if (ready) graph.backups.refresh() }

    Section("Backup") {
        if (!ready) {
            Hint("Backups are kept in Home Assistant: enter its address and an access token on the Home Assistant tab first.")
        }
        StatusRow(
            "Back up to Home Assistant",
            if (state.lastBackupMs > 0) "Last backup from this tablet: ${SettingsBackup.timeLabel(state.lastBackupMs)}." else "No backup from this tablet yet.",
        ) {
            Button(onClick = { confirming = null; deleting = null; graph.backups.backUpNow() }, enabled = ready && !state.busy) { Text("Back up now") }
        }
        SwitchRow("Back up automatically", "Once a day, and only when a setting changed.", state.automatic) { graph.backups.setAutomatic(it) }
        if (state.message.isNotBlank()) Hint(state.message)
        Hint(
            "Home Assistant keeps the newest 20 backups of each tablet in its own config folder, and only hands them to a " +
                "caller with the access token. The access token, the passwords and the settings PIN are never part of a backup."
        )
    }

    afterBackup()

    Section("Restore") {
        val list = state.list
        when {
            !ready -> Hint("Nothing to show yet.")
            list == null -> StatusRow(if (state.busy) "Asking Home Assistant…" else "The backups couldn't be listed", "") {
                OutlinedButton(onClick = { graph.backups.refresh() }, enabled = !state.busy) { Text("Look again") }
            }
            list.isEmpty() -> Hint("Home Assistant has no backups yet.")
            else -> {
                Hint(
                    "Restoring replaces the settings on this tablet with the backup's. The access token, passwords and PIN stay as they are. " +
                        "Delete removes a backup from Home Assistant for good."
                )
                list.take(SHOWN).forEach { info ->
                    val id = "${info.device}/${info.name}"
                    val foreign = info.device != settings.deviceId
                    StatusRow(
                        SettingsBackup.describe(info, settings.deviceId),
                        if (foreign) "Another tablet's backup: this tablet also takes over its name and its entities in Home Assistant." else "",
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    deleting = null
                                    if (confirming == id) {
                                        confirming = null
                                        graph.backups.restore(info)
                                    } else {
                                        confirming = id
                                    }
                                },
                                enabled = !state.busy,
                            ) { Text(if (confirming == id) "Tap again to restore" else "Restore") }
                            // Filled like Restore, in the error colour: it can't be undone.
                            Button(
                                onClick = {
                                    confirming = null
                                    if (deleting == id) {
                                        deleting = null
                                        graph.backups.delete(info)
                                    } else {
                                        deleting = id
                                    }
                                },
                                enabled = !state.busy,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError,
                                ),
                            ) { Text(if (deleting == id) "Tap again to delete" else "Delete") }
                        }
                    }
                }
            }
        }
    }
}
