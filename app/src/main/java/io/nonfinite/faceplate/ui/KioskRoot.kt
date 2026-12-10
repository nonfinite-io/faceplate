package io.nonfinite.faceplate.ui

import android.os.SystemClock
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.text.KeyboardOptions
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.nonfinite.faceplate.Graph
import io.nonfinite.faceplate.backup.SettingsBackup
import io.nonfinite.faceplate.data.KioskSettings
import io.nonfinite.faceplate.screen.ScreenPhase
import io.nonfinite.faceplate.web.KioskWebView
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

/** The whole screen: the page, then the overlays on top of it, then the settings when open. */
@Composable
fun KioskRoot(
    graph: Graph,
    web: KioskWebView,
    cameraPermission: Boolean,
    onRequestCamera: () -> Unit,
    microphonePermission: Boolean,
    onRequestMicrophone: () -> Unit,
    onExit: () -> Unit,
) {
    val device = graph.device
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val screen by device.screen.state.collectAsStateWithLifecycle()
    val overlayMessage by device.overlayMessage.collectAsStateWithLifecycle()
    val maintenance by device.maintenanceMode.collectAsStateWithLifecycle()
    val openSettings by device.openSettings.collectAsStateWithLifecycle()
    val loadError by web.error.collectAsStateWithLifecycle()
    var pinAsked by remember { mutableStateOf(false) }
    // The settings page stepped aside so the spot for the hidden taps can be chosen on the dashboard itself.
    var pickingTapSpot by remember { mutableStateOf(false) }
    LaunchedEffect(openSettings) { if (!openSettings) pickingTapSpot = false }
    // Whether a PIN is asked is decided when the page opens: setting one from inside the page must not relock it.
    val pinRequired = remember(openSettings) { openSettings && settings.settingsPin.isNotEmpty() }
    BackHandler(enabled = openSettings) {
        device.openSettings.value = false
        pinAsked = false
    }
    // A form on screen (settings, the welcome page) keeps the screen awake: typing on the keyboard doesn't reach the
    // activity's touch handler, so the idle timers would dim or switch off mid-edit.
    if (openSettings || settings.startUrl.isBlank()) {
        LaunchedEffect(Unit) {
            while (true) {
                device.screen.wake("settings")
                delay(20_000)
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (settings.startUrl.isBlank()) {
            WelcomeScreen(graph)
        } else {
            WebViewHost(web, settings.startUrl)
            PullIndicator(web)
            loadError?.let { LoadErrorOverlay(it, onRetry = web::reload) }
        }
        if (overlayMessage.isNotBlank()) OverlayMessage(overlayMessage, onDismiss = device::dismissOverlayMessage)
        if (maintenance && !openSettings) MaintenanceOverlay()
        when (screen.phase) {
            ScreenPhase.SCREENSAVER -> Screensaver(clock = settings.screensaverClock)
            ScreenPhase.OFF -> Box(Modifier.fillMaxSize().background(Color.Black))
            ScreenPhase.AWAKE -> Unit
        }
        if (openSettings) {
            if (pinRequired && !pinAsked) {
                PinDialog(
                    onDismiss = { device.openSettings.value = false },
                    onPin = { if (it.take(8) == settings.settingsPin) pinAsked = true },
                )
            } else {
                // Hidden, not removed, while the spot is chosen: the page keeps its tab and what was typed.
                Box(Modifier.fillMaxSize().alpha(if (pickingTapSpot) 0f else 1f)) {
                    SettingsScreen(
                        graph = graph,
                        cameraPermission = cameraPermission,
                        onRequestCamera = onRequestCamera,
                        microphonePermission = microphonePermission,
                        onRequestMicrophone = onRequestMicrophone,
                        onPickTapSpot = { pickingTapSpot = true },
                        onClose = { device.openSettings.value = false; pinAsked = false },
                        onExit = onExit,
                    )
                }
                if (pickingTapSpot) {
                    TapSpotPicker(
                        startX = settings.settingsTapX,
                        startY = settings.settingsTapY,
                        taps = settings.settingsTaps,
                        onSave = { x, y ->
                            graph.settings.update { it.copy(settingsTapX = x, settingsTapY = y) }
                            pickingTapSpot = false
                        },
                        onCancel = { pickingTapSpot = false },
                    )
                }
            }
        }
    }
}

/**
 * Hosts the activity's one web view; loads the start page when nothing is loaded yet (a page Home Assistant asked for
 * before the activity existed is already pending then and must not be replaced).
 */
@Composable
private fun WebViewHost(web: KioskWebView, startUrl: String) {
    LaunchedEffect(Unit) { if (web.view.url.isNullOrEmpty()) web.load(startUrl) }
    AndroidView(
        // The view survives a trip through the welcome page still attached to its old holder; detach it first.
        factory = { (web.view.parent as? ViewGroup)?.removeView(web.view); web.view },
        modifier = Modifier.fillMaxSize(),
    )
}

/** The pull-down reload: a disc that follows the finger down from the top edge, then spins until the page is back. */
@Composable
private fun PullIndicator(web: KioskWebView) {
    val progress by web.pullProgress.collectAsStateWithLifecycle()
    val refreshing by web.refreshing.collectAsStateWithLifecycle()
    if (progress <= 0f && !refreshing) return
    val shown = if (refreshing) 1f else progress
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Surface(
            modifier = Modifier.offset(y = (-48 + 96 * shown).dp).size(48.dp),
            shape = CircleShape,
            tonalElevation = 6.dp,
            shadowElevation = 6.dp,
        ) {
            if (refreshing) {
                CircularProgressIndicator(Modifier.padding(12.dp), strokeWidth = 3.dp)
            } else {
                CircularProgressIndicator(progress = { progress }, modifier = Modifier.padding(12.dp), strokeWidth = 3.dp)
            }
        }
    }
}

@Composable
private fun LoadErrorOverlay(error: io.nonfinite.faceplate.web.LoadError, onRetry: () -> Unit) {
    var secondsLeft by remember(error) { mutableStateOf(0L) }
    LaunchedEffect(error) {
        while (true) {
            secondsLeft = ((error.retryAtMs - SystemClock.elapsedRealtime()) / 1000).coerceAtLeast(0)
            delay(500)
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        Card(Modifier.widthIn(max = 520.dp).padding(24.dp)) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Can't reach the dashboard", style = MaterialTheme.typography.titleLarge)
                Text(error.url, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(error.description, style = MaterialTheme.typography.bodyMedium)
                Text(
                    if (secondsLeft > 0) "Trying again in $secondsLeft s (attempt ${error.attempt})" else "Trying again…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = onRetry) { Text("Retry now") }
            }
        }
    }
}

/** A message from Home Assistant (`notify.<tablet>_overlay_message`); tap to dismiss. */
@Composable
private fun OverlayMessage(text: String, onDismiss: () -> Unit) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.TopCenter) {
        Card(onClick = onDismiss, modifier = Modifier.widthIn(max = 720.dp)) {
            Text(text, Modifier.padding(horizontal = 24.dp, vertical = 16.dp), style = MaterialTheme.typography.titleMedium)
        }
    }
}

/** Maintenance mode: the page stays visible but can't be touched (the activity swallows the touches). */
@Composable
private fun MaintenanceOverlay() {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.BottomEnd) {
        Card {
            Text("Maintenance mode: touch is off", Modifier.padding(horizontal = 16.dp, vertical = 10.dp), style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** Black screen with (optionally) the time, at the screensaver brightness set in the window. */
@Composable
private fun Screensaver(clock: Boolean) {
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        if (clock) {
            var now by remember { mutableStateOf(Date()) }
            LaunchedEffect(Unit) {
                while (true) {
                    now = Date()
                    delay(10_000)
                }
            }
            Text(
                DateFormat.getTimeInstance(DateFormat.SHORT).format(now),
                color = Color(0xFF9AA4AE),
                fontSize = 96.sp,
                fontWeight = FontWeight.Light,
            )
        }
    }
}

@Composable
private fun PinDialog(onDismiss: () -> Unit, onPin: (String) -> Unit) {
    var pin by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Settings PIN") },
        text = {
            OutlinedTextField(
                value = pin,
                onValueChange = { pin = it.filter(Char::isDigit).take(8); wrong = false },
                singleLine = true,
                isError = wrong,
                supportingText = if (wrong) ({ Text("Wrong PIN") }) else null,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            )
        },
        confirmButton = { TextButton(onClick = { onPin(pin); wrong = true }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** How many backups the welcome page offers: the newest ones; the rest are on the settings page. */
private const val WELCOME_BACKUPS_SHOWN = 5

/**
 * First run: where is the dashboard, how to reach Home Assistant's API and the broker. Everything but the address is
 * optional. A tablet that was set up before (a reinstall, a replacement) can take its settings from a backup in Home
 * Assistant instead: that needs the address and an access token, which a backup never holds.
 */
@Composable
private fun WelcomeScreen(graph: Graph) {
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    var url by remember { mutableStateOf("http://homeassistant.local:8123/") }
    // The user is seeded from the settings and re-seeded when they change elsewhere (the settings page can be open on
    // top). The token and password are not: a saved secret never comes back to the screen, and an empty field keeps it.
    var token by remember(settings.haToken) { mutableStateOf("") }
    var mqttUser by remember(settings.mqttUser) { mutableStateOf(settings.mqttUser) }
    var mqttPassword by remember(settings.mqttPassword) { mutableStateOf("") }
    val backups by graph.backups.state.collectAsStateWithLifecycle()
    // Restore was chosen: the list of backups shows. The backup tapped once; a second tap restores it.
    var restoring by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf<String?>(null) }
    val urlOk = url.startsWith("http://") || url.startsWith("https://")
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), contentAlignment = Alignment.Center) {
        Card(Modifier.widthIn(max = 600.dp).padding(24.dp)) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("faceplate", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "This tablet becomes a wall panel for your Home Assistant dashboard. Home Assistant finds it as a device over " +
                        "MQTT (screen, brightness, page, speech, camera…); lines it sends are spoken by the tablet's text-to-speech " +
                        "engine (Google's when installed) or by a Home Assistant engine.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = url, onValueChange = { url = it }, label = { Text("Dashboard address") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                OutlinedTextField(
                    value = token, onValueChange = { token = it }, label = { Text("Home Assistant access token (optional: speech via a Home Assistant engine)") },
                    placeholder = if (settings.haToken.isNotEmpty()) ({ Text("Saved. Type a new one to replace it.") }) else null,
                    singleLine = true, modifier = Modifier.fillMaxWidth(), visualTransformation = PasswordVisualTransformation(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = mqttUser, onValueChange = { mqttUser = it }, label = { Text("MQTT user") }, singleLine = true, modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = mqttPassword, onValueChange = { mqttPassword = it }, label = { Text("MQTT password") }, singleLine = true,
                        placeholder = if (settings.mqttPassword.isNotEmpty()) ({ Text("Saved") }) else null,
                        modifier = Modifier.weight(1f), visualTransformation = PasswordVisualTransformation(),
                    )
                }
                Text(
                    "The broker is assumed to run on the Home Assistant host (the Mosquitto add-on); change that and everything else " +
                        "later with five quick taps in the top-left corner (the place and the number of taps can be changed there). Device id ${settings.deviceId}.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Start,
                )
                Button(
                    onClick = {
                        graph.settings.update {
                            it.copy(
                                startUrl = url,
                                // Pin the Home Assistant address to the dashboard's origin unless one was set already.
                                haUrl = it.haUrl.ifBlank { KioskSettings.originOf(url) },
                                haToken = token.ifEmpty { it.haToken }, mqttUser = mqttUser,
                                mqttPassword = mqttPassword.ifEmpty { it.mqttPassword }, setupDone = true,
                            )
                        }
                        graph.device.loadStartUrl() // the web view may still show the previous page
                    },
                    enabled = urlOk,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Show the dashboard") }
                OutlinedButton(
                    onClick = {
                        // The address typed here is the one to ask; the dashboard address itself comes with the backup.
                        graph.settings.update {
                            it.copy(
                                haUrl = KioskSettings.originOf(url), haToken = token.ifEmpty { it.haToken }, mqttUser = mqttUser,
                                mqttPassword = mqttPassword.ifEmpty { it.mqttPassword },
                            )
                        }
                        restoring = true
                        confirming = null
                        graph.backups.refresh()
                    },
                    enabled = urlOk && (token.isNotEmpty() || settings.haToken.isNotEmpty()) && !backups.busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (restoring) "Look for backups again" else "Restore a backup from Home Assistant") }
                if (!restoring) {
                    Text(
                        "Set up before? With the address and an access token above, this tablet takes its settings from a backup " +
                            "kept in Home Assistant. The MQTT password is not part of a backup: enter it above as well.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    val list = backups.list
                    val status = when {
                        backups.busy -> "Asking Home Assistant…"
                        list == null -> backups.message.ifBlank { "The backups couldn't be listed." }
                        list.isEmpty() -> "Home Assistant has no backups. It keeps them once the faceplate integration is installed there."
                        else -> backups.message
                    }
                    if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    list.orEmpty().take(WELCOME_BACKUPS_SHOWN).forEach { info ->
                        val id = "${info.device}/${info.name}"
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(SettingsBackup.describe(info, settings.deviceId), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            Button(
                                onClick = {
                                    if (confirming == id) {
                                        confirming = null
                                        graph.backups.restore(info)
                                    } else {
                                        confirming = id
                                    }
                                },
                                enabled = !backups.busy,
                            ) { Text(if (confirming == id) "Tap again to restore" else "Restore") }
                        }
                    }
                }
            }
        }
    }
}
