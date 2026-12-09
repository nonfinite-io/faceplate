package io.nonfinite.faceplate.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.nonfinite.faceplate.BuildConfig
import io.nonfinite.faceplate.Graph
import io.nonfinite.faceplate.ambient.PresenceThresholds
import io.nonfinite.faceplate.data.KioskSettings
import io.nonfinite.faceplate.data.ScreenOffMode
import io.nonfinite.faceplate.data.Sensitivity
import io.nonfinite.faceplate.data.SpeechSource
import io.nonfinite.faceplate.data.StreamLens
import io.nonfinite.faceplate.data.StreamResolution
import io.nonfinite.faceplate.ha.MqttStatus
import io.nonfinite.faceplate.ha.TtsEngine
import io.nonfinite.faceplate.power.PowerSaver
import io.nonfinite.faceplate.power.PowerSaving
import io.nonfinite.faceplate.power.PowerSavingReason
import io.nonfinite.faceplate.stream.RtspServer
import io.nonfinite.faceplate.stream.StreamAddresses
import io.nonfinite.faceplate.stream.StreamState
import io.nonfinite.faceplate.stream.StreamStatus
import io.nonfinite.faceplate.update.Updates
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.pow
import kotlin.math.roundToInt

/** The tabs of the settings page, in the order they are listed. */
internal enum class SettingsTab(val label: String) {
    DASHBOARD("Dashboard"),
    SCREEN("Screen"),
    WAKE("Wake & sensors"),
    CAMERA_STREAM("Camera stream"),
    POWER("Power saving"),
    HOME_ASSISTANT("Home Assistant"),
    SPEECH("Speech"),
    KIOSK("Kiosk"),
    BACKUP_UPDATES("Backup & updates"),
    ABOUT("About"),
}

/**
 * Every setting, grouped into tabs: a list on the left on the (landscape) tablet, a strip along the top on a narrow
 * screen. Switches, sliders and choices apply at once; text fields when you leave them or switch tabs.
 */
@Composable
fun SettingsScreen(
    graph: Graph,
    cameraPermission: Boolean,
    onRequestCamera: () -> Unit,
    microphonePermission: Boolean,
    onRequestMicrophone: () -> Unit,
    onPickTapSpot: () -> Unit,
    onClose: () -> Unit,
    onExit: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by graph.settings.settings.collectAsStateWithLifecycle()
    val ambient by graph.device.ambient.ambient.collectAsStateWithLifecycle()
    val mqtt by graph.mqttStatus.collectAsStateWithLifecycle()
    val lastSpeech by graph.device.lastSpeech.collectAsStateWithLifecycle()
    val tabletTts by graph.device.sounds.tabletTts.collectAsStateWithLifecycle()
    val appUpdate by graph.device.updater.state.collectAsStateWithLifecycle()
    val stream by graph.device.stream.status.collectAsStateWithLifecycle()
    val power by graph.device.power.state.collectAsStateWithLifecycle()
    val kiosk = graph.kiosk
    val focusManager = LocalFocusManager.current
    var tab by rememberSaveable { mutableStateOf(SettingsTab.DASHBOARD) }
    fun update(change: (KioskSettings) -> KioskSettings) = graph.settings.update(change)
    fun open(intent: Intent) = runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }

    // Status that changes while the page is open (device admin granted, IP address).
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(2000); tick++ } }
    val isAdmin = remember(tick) { kiosk.isDeviceAdmin }
    val isOwner = remember(tick) { kiosk.isDeviceOwner }
    val isDefaultHome = remember(tick) { kiosk.isDefaultHome }
    val homeGuard = remember(tick) { kiosk.isHomeGuardEnabled }
    val overlayAllowed = remember(tick) { Settings.canDrawOverlays(context) }
    val batteryUnrestricted = remember(tick) { kiosk.isBatteryUnrestricted }
    var batteryNoPage by remember { mutableStateOf(false) }
    val installsAllowed = remember(tick) { graph.device.updater.canRequestInstalls }
    val ipAddress = remember(tick) { graph.device.ipAddress() }
    val clockMinute = remember(tick) { PowerSaver.localMinuteOfDay() }
    var copied by remember { mutableStateOf("") }
    fun copy(text: String) {
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("faceplate", text))
        copied = text
    }

    // Home Assistant: connection check and the TTS engines, fetched when the address or token change.
    var haStatus by remember { mutableStateOf("") }
    var engines by remember { mutableStateOf<List<TtsEngine>>(emptyList()) }
    var enginesError by remember { mutableStateOf("") }
    LaunchedEffect(settings.haBaseUrl, settings.haToken) {
        haStatus = ""
        engines = emptyList()
        enginesError = ""
        if (settings.haToken.isNotBlank() && settings.haBaseUrl.isBlank()) haStatus = "Needs the Home Assistant address above (or a start page on the Dashboard tab)."
        if (settings.haBaseUrl.isBlank() || settings.haToken.isBlank()) return@LaunchedEffect
        delay(600) // typing
        haStatus = runCatching { graph.device.ha.info() }.fold(
            onSuccess = { "Connected: ${it.locationName}, Home Assistant ${it.version}" },
            onFailure = { "Can't reach Home Assistant: ${it.message}" },
        )
        runCatching { graph.device.ha.ttsEngines() }.fold(
            onSuccess = { engines = it },
            onFailure = { enginesError = "Can't list TTS engines: ${it.message}" },
        )
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Settings", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                Button(onClick = onClose) { Text("Done") }
            }
            HorizontalDivider()
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val wide = maxWidth >= 600.dp
                val selectTab = { t: SettingsTab -> focusManager.clearFocus(); tab = t }
                val pane: @Composable (Modifier) -> Unit = { modifier ->
                    // Keyed by tab: each tab starts at its top, and its text fields save what was typed when it is left.
                    key(tab) {
                        Column(
                            modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp)
                                .widthIn(max = 820.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            when (tab) {
                                SettingsTab.DASHBOARD -> {
                                    Section("Dashboard") {
                                        TextRow("Start page", settings.startUrl, KeyboardType.Uri) { v -> update { it.copy(startUrl = v) } }
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            OutlinedButton(onClick = { graph.device.loadStartUrl() }) { Text("Load start page") }
                                            OutlinedButton(onClick = { graph.device.refresh() }) { Text("Reload") }
                                            TextButton(onClick = { graph.device.clearSiteData(); graph.device.loadStartUrl() }) { Text("Clear site data (logs out)") }
                                        }
                                    }
                                }

                                SettingsTab.SCREEN -> {
                                    Section("Screen") {
                                        SliderRow("Brightness", "${settings.screenBrightness} %", settings.screenBrightness / 100f, enabled = !settings.autoBrightness) { v ->
                                            update { it.copy(screenBrightness = (v * 100).roundToInt()) }
                                        }
                                        SwitchRow(
                                            "Follow the room light",
                                            if (graph.device.ambient.hasLightSensor) "Dims in a dark room, up to the brightness above."
                                            else "No light sensor: the front camera estimates the room light (needs Wake on movement).",
                                            settings.autoBrightness,
                                        ) { v -> update { it.copy(autoBrightness = v) } }
                                        ChoiceRow("Screensaver after", timerChoices(settings.screensaverAfterSec), settings.screensaverAfterSec, ::timerLabel) { v -> update { it.copy(screensaverAfterSec = v) } }
                                        SliderRow("Screensaver brightness", "${settings.screensaverBrightness} %", settings.screensaverBrightness / 100f) { v ->
                                            update { it.copy(screensaverBrightness = (v * 100).roundToInt()) }
                                        }
                                        SwitchRow("Clock on the screensaver", null, settings.screensaverClock) { v -> update { it.copy(screensaverClock = v) } }
                                        ChoiceRow("Screen off after", timerChoices(settings.screenOffAfterSec), settings.screenOffAfterSec, ::timerLabel) { v -> update { it.copy(screenOffAfterSec = v) } }
                                        ChoiceRow("Screen off means", ScreenOffMode.entries, settings.screenOffMode, { it.label }) { v -> update { it.copy(screenOffMode = v) } }
                                        Hint(
                                            settings.screenOffMode.description +
                                                if (settings.screenOffMode == ScreenOffMode.DISPLAY_OFF && !isAdmin) " Device admin is not allowed yet (Kiosk tab), so the screen only goes dark." else ""
                                        )
                                    }
                                }

                                SettingsTab.WAKE -> {
                                    Section("Movement") {
                                        SwitchRow(
                                            "Wake on movement",
                                            when {
                                                !cameraPermission -> "Needs the camera permission."
                                                settings.streamReady -> "The camera stream has the camera and watches for movement as well."
                                                ambient.cameraActive && settings.cameraSnapshots -> "Front camera is watching. Home Assistant gets one small picture every 15 s (Camera pictures, below)."
                                                ambient.cameraActive -> "Front camera is watching. Frames never leave the tablet."
                                                else -> "Front camera, a few frames a second; frames never leave the tablet."
                                            },
                                            settings.motionDetection,
                                        ) { v -> update { it.copy(motionDetection = v) } }
                                        if (!cameraPermission) OutlinedButton(onClick = onRequestCamera) { Text("Allow camera") }
                                        val presence = PresenceThresholds.of(settings.motionSensitivity)
                                        ThresholdGraph(
                                            reading = { if (ambient.cameraActive) ambient.presenceLevel else null },
                                            threshold = presence.triggerFraction,
                                            max = 0.16f,
                                            offText = "Switch on Wake on movement (or Motion sensing, below) to see what the camera measures.",
                                        )
                                        SliderRow(
                                            "Sensitivity",
                                            "${settings.motionSensitivity.label}: ${(presence.triggerFraction * 100).roundToInt()} % of the view has to move",
                                            settings.motionSensitivity.ordinal / (Sensitivity.entries.size - 1f),
                                            steps = Sensitivity.entries.size - 2,
                                        ) { v -> update { it.copy(motionSensitivity = Sensitivity.entries[(v * (Sensitivity.entries.size - 1)).roundToInt()]) } }
                                        Hint(
                                            "The graph shows how much of the camera's view moved over the last $GRAPH_SECONDS seconds, now: ${(ambient.presenceLevel * 100).roundToInt()} %. " +
                                                "Red bars reach the line and count as movement" +
                                                (if (presence.confirmFrames > 1) " once ${presence.confirmFrames} camera frames in a row do" else "") +
                                                ". Higher sensitivity lowers the line."
                                        )
                                    }

                                    Section("Sound") {
                                        SwitchRow(
                                            "Wake on sound",
                                            when {
                                                !settings.soundDetection -> "The microphone measures how loud the room is. Nothing is recorded, recognized or sent anywhere."
                                                !microphonePermission -> "Needs the microphone permission."
                                                ambient.micActive -> "Listening. Only the loudness is measured; nothing is recorded or sent."
                                                else -> "Waiting for the microphone (it may be in use by another app)."
                                            },
                                            settings.soundDetection,
                                        ) { v -> update { it.copy(soundDetection = v) } }
                                        if (settings.microphoneWanted && !microphonePermission) {
                                            OutlinedButton(onClick = onRequestMicrophone) { Text("Allow microphone") }
                                            Hint("If nothing happens, allow it in the tablet's Settings > Apps > faceplate > Permissions.")
                                        }
                                        ThresholdGraph(
                                            reading = { if (ambient.micActive) ambient.soundOverDb.toFloat() else null },
                                            threshold = settings.soundThreshold.toFloat(),
                                            max = KioskSettings.SOUND_THRESHOLD_MAX + 5f,
                                            offText = "Switch on Wake on sound (or Sound sensing, below) to see what the microphone measures.",
                                        )
                                        SliderRow(
                                            "Sound threshold",
                                            "${settings.soundThreshold} dB above the background",
                                            (settings.soundThreshold - KioskSettings.SOUND_THRESHOLD_MIN).toFloat() / (KioskSettings.SOUND_THRESHOLD_MAX - KioskSettings.SOUND_THRESHOLD_MIN),
                                            enabled = settings.microphoneWanted,
                                        ) { v ->
                                            update { it.copy(soundThreshold = KioskSettings.SOUND_THRESHOLD_MIN + (v * (KioskSettings.SOUND_THRESHOLD_MAX - KioskSettings.SOUND_THRESHOLD_MIN)).roundToInt()) }
                                        }
                                        Hint(
                                            "The graph shows how far the room was above its usual background over the last $GRAPH_SECONDS seconds, now: ${ambient.soundOverDb} dB. " +
                                                "Red bars reach the line and count as a sound. A steady noise (fridge, dishwasher) becomes the background and stops counting."
                                        )
                                    }

                                    Section("Light") {
                                        SwitchRow(
                                            "Wake when the lights change",
                                            ambient.lux?.let { "Room light now: ${it.roundToInt()} lux" } ?: "No light reading yet.",
                                            settings.wakeOnLightChange,
                                        ) { v -> update { it.copy(wakeOnLightChange = v) } }
                                        ThresholdGraph(
                                            // A light sensor only reports when the light changes: a reading that isn't fresh means nothing is changing.
                                            reading = {
                                                when {
                                                    ambient.lux == null -> null
                                                    SystemClock.elapsedRealtime() - ambient.lightChangeAtMs < 1000 -> ambient.lightChangeStops
                                                    else -> 0f
                                                }
                                            },
                                            threshold = settings.lightChangeThreshold,
                                            max = KioskSettings.LIGHT_THRESHOLD_MAX + 1f,
                                            offText = if (graph.device.ambient.hasLightSensor) "Waiting for the light sensor."
                                            else "No light sensor: switch on Wake on movement and the front camera estimates the room light.",
                                        )
                                        SliderRow(
                                            "Light change needed",
                                            "about ${"%.1f".format(2.0.pow(settings.lightChangeThreshold.toDouble()))}× brighter or darker",
                                            (settings.lightChangeThreshold - KioskSettings.LIGHT_THRESHOLD_MIN) / (KioskSettings.LIGHT_THRESHOLD_MAX - KioskSettings.LIGHT_THRESHOLD_MIN),
                                        ) { v ->
                                            update { it.copy(lightChangeThreshold = ((KioskSettings.LIGHT_THRESHOLD_MIN + v * (KioskSettings.LIGHT_THRESHOLD_MAX - KioskSettings.LIGHT_THRESHOLD_MIN)) * 10).roundToInt() / 10f) }
                                        }
                                        Hint(
                                            "The graph shows how suddenly the room light changed over the last $GRAPH_SECONDS seconds. " +
                                                "Red bars pass the line and count as the lights changing; slow changes such as dusk never do."
                                        )
                                    }

                                    Section("Sensors for Home Assistant") {
                                        Hint("Home Assistant also gets the battery, Wi-Fi, memory, screen and tilt readings; they need no camera or microphone. Every setting in these tabs except the PIN, the token and the MQTT link can be changed from Home Assistant too.")
                                        SwitchRow(
                                            "Motion sensing",
                                            "Keeps the front camera watching for the Motion and Movement sensors while wake on movement is off. Movement is worked out on the tablet.",
                                            settings.motionSensor,
                                        ) { v -> update { it.copy(motionSensor = v) } }
                                        SwitchRow(
                                            "Sound sensing",
                                            "Keeps the microphone measuring for the Sound and Sound level sensors while wake on sound is off. Only loudness numbers are sent; nothing is recorded.",
                                            settings.soundSensor,
                                        ) { v -> update { it.copy(soundSensor = v) } }
                                        SwitchRow(
                                            "Camera pictures",
                                            "Sends a small front-camera picture to Home Assistant's Camera entity every 15 s while the camera is watching. Off: no picture leaves the tablet and the entity is removed.",
                                            settings.cameraSnapshots,
                                        ) { v -> update { it.copy(cameraSnapshots = v) } }
                                    }
                                }

                                SettingsTab.CAMERA_STREAM -> {
                                    Section("Camera stream") {
                                        SwitchRow(
                                            "Stream the camera",
                                            "Makes the tablet a network camera for a video recorder such as Blue Iris (RTSP: H.264 video, AAC sound). " +
                                                "While it is on, the camera stays on" + (if (settings.streamAudio) " and the microphone listens" else "") +
                                                ", also with the screen dark or off, and the tablet doesn't sleep.",
                                            settings.streamEnabled,
                                        ) { v -> update { it.copy(streamEnabled = v) } }
                                        Hint(streamStatusText(stream))
                                        if (settings.streamEnabled && !cameraPermission) Button(onClick = onRequestCamera) { Text("Allow camera") }
                                        if (settings.streamEnabled && settings.streamAudio && !microphonePermission) {
                                            Button(onClick = onRequestMicrophone) { Text("Allow microphone") }
                                            Hint("Without it the stream has no sound. If nothing happens, allow it in the tablet's Settings > Apps > faceplate > Permissions.")
                                        }
                                    }

                                    Section("Login") {
                                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                            Column(Modifier.weight(1f)) {
                                                TextRow("User name", settings.streamUser, KeyboardType.Ascii) { v -> update { it.copy(streamUser = v) } }
                                            }
                                            Column(Modifier.weight(1f)) {
                                                SecretRow("Password", settings.streamPassword.isNotEmpty(), KeyboardType.Password) { v -> update { it.copy(streamPassword = v) } }
                                            }
                                        }
                                        Hint(
                                            "Both are required; nothing is served without them. The recorder logs in with them (Digest or Basic). " +
                                                "They stay on the tablet and are not sent to Home Assistant. Ten wrong logins lock an address out for five minutes."
                                        )
                                    }

                                    Section("Addresses for the recorder") {
                                        if (ipAddress.isBlank()) {
                                            Hint("The tablet has no network address right now.")
                                        } else {
                                            val rtsp = StreamAddresses.rtsp(ipAddress, settings.streamPort, settings.streamPath)
                                            StatusRow("Video and sound (RTSP)", rtsp) { Button(onClick = { copy(rtsp) }) { Text(if (copied == rtsp) "Copied" else "Copy") } }
                                            if (settings.streamHttpPort != 0) {
                                                val snapshot = StreamAddresses.snapshot(ipAddress, settings.streamHttpPort)
                                                val mjpeg = StreamAddresses.mjpeg(ipAddress, settings.streamHttpPort)
                                                StatusRow("Still picture (JPEG)", snapshot) { Button(onClick = { copy(snapshot) }) { Text(if (copied == snapshot) "Copied" else "Copy") } }
                                                StatusRow("Motion JPEG", mjpeg) { Button(onClick = { copy(mjpeg) }) { Text(if (copied == mjpeg) "Copied" else "Copy") } }
                                                if (settings.streamOnvif) {
                                                    val onvif = StreamAddresses.onvif(ipAddress, settings.streamHttpPort)
                                                    StatusRow("ONVIF", onvif) { Button(onClick = { copy(onvif) }) { Text(if (copied == onvif) "Copied" else "Copy") } }
                                                }
                                            }
                                            Hint(
                                                "Blue Iris: add a camera, Network IP, type the tablet's address with port ${settings.streamPort}, the user name and password, " +
                                                    "and /${settings.streamPath} as the video path (RTSP H.264). Give the tablet a fixed address in your router so it keeps this one."
                                            )
                                        }
                                    }

                                    Section("Picture and sound") {
                                        ChoiceRow("Camera", StreamLens.entries, settings.streamLens, { it.label }) { v -> update { it.copy(streamLens = v) } }
                                        ChoiceRow("Picture size", StreamResolution.entries, settings.streamResolution, { it.label }) { v -> update { it.copy(streamResolution = v) } }
                                        ChoiceRow("Pictures per second", (STREAM_FPS_CHOICES + settings.streamFps).distinct().sorted(), settings.streamFps, { "$it" }) { v -> update { it.copy(streamFps = v) } }
                                        ChoiceRow("Bit rate", (STREAM_BITRATE_CHOICES + settings.streamBitrateKbps).distinct().sorted(), settings.streamBitrateKbps, ::bitrateLabel) { v -> update { it.copy(streamBitrateKbps = v) } }
                                        SwitchRow("Sound", "The microphone's sound travels with the picture (AAC, 16 kHz).", settings.streamAudio) { v -> update { it.copy(streamAudio = v) } }
                                        Hint(
                                            "The camera's nearest size at or below the chosen one is used" + (if (stream.videoSize.isNotEmpty()) " (now ${stream.videoSize})" else "") +
                                                ". 1280 × 720 at 15 pictures a second and 1.5 Mbit/s is easy on this tablet; more makes it warmer. " +
                                                "The picture is as the camera sees it: for a tablet mounted upright, rotate it in the recorder."
                                        )
                                    }

                                    Section("Network") {
                                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                            Column(Modifier.weight(1f)) {
                                                TextRow("RTSP port", settings.streamPort.toString(), KeyboardType.Number) { v -> v.toIntOrNull()?.let { p -> update { it.copy(streamPort = p) } } }
                                            }
                                            Column(Modifier.weight(1f)) {
                                                TextRow("Path", settings.streamPath, KeyboardType.Ascii) { v -> update { it.copy(streamPath = v) } }
                                            }
                                            Column(Modifier.weight(1f)) {
                                                TextRow("Pictures port (HTTP)", settings.streamHttpPort.toString(), KeyboardType.Number) { v -> v.toIntOrNull()?.let { p -> update { it.copy(streamHttpPort = p) } } }
                                            }
                                        }
                                        SwitchRow(
                                            "Let recorders find the camera (ONVIF)",
                                            "ONVIF-compatible: a recorder's camera search finds the tablet and, with the user name and password, reads the stream's " +
                                                "address by itself. In Blue Iris, Find/inspect looks on port ${KioskSettings.STREAM_HTTP_PORT_DEFAULT} by itself" +
                                                (if (settings.streamHttpPort != KioskSettings.STREAM_HTTP_PORT_DEFAULT && settings.streamHttpPort != 0) "; with ${settings.streamHttpPort} here, type that as its Discovery/ONVIF port" else "") +
                                                ". Movement and sound are offered as trigger events (in Blue Iris: Get ONVIF trigger events). Needs the pictures port.",
                                            settings.streamOnvif,
                                        ) { v -> update { it.copy(streamOnvif = v) } }
                                        Hint(
                                            "Ports from ${KioskSettings.STREAM_PORT_MIN} up (Android keeps the usual 80 and 554 from apps). Pictures port 0 switches the still picture, Motion JPEG and ONVIF off. " +
                                                "Up to ${RtspServer.MAX_VIEWERS} viewers at once. Nothing is encrypted: this is for the home network, not the internet."
                                        )
                                    }

                                    Section("With the other sensors") {
                                        Hint(
                                            "While the stream is on it has the camera (and with Sound, the microphone). Wake on movement, wake on sound and the " +
                                                "Home Assistant sensors keep working: they get what they need from the stream. Home Assistant has a switch for the stream " +
                                                "and its status, never the login."
                                        )
                                    }
                                }

                                SettingsTab.POWER -> {
                                    Section("Power saving") {
                                        val reason = power.reason
                                        SwitchRow(
                                            "Power saving",
                                            when {
                                                reason == null -> "Off. Nothing is turned down right now."
                                                reason == PowerSavingReason.SWITCH -> "On until this is switched off."
                                                else -> "On right now because ${reason.label}."
                                            },
                                            settings.powerSaving,
                                        ) { v -> update { it.copy(powerSaving = v) } }
                                        Hint(
                                            "While power saving is on, the parts chosen under \"What it turns down\" run lower and everything else works as usual. " +
                                                "No setting is changed: when it ends, the tablet is back to how it is set up. Home Assistant has this switch too, " +
                                                "so an automation can start and stop it."
                                        )
                                    }

                                    Section("Also switch on by itself") {
                                        SwitchRow(
                                            "On a schedule",
                                            "Every day from ${PowerSaving.formatTime(settings.powerSaveStartMin)} to ${PowerSaving.formatTime(settings.powerSaveEndMin)}" +
                                                (if (settings.powerSaveEndMin < settings.powerSaveStartMin) " the next morning" else "") +
                                                ", by the tablet's clock (now ${PowerSaving.formatTime(clockMinute)}).",
                                            settings.powerSaveSchedule,
                                        ) { v -> update { it.copy(powerSaveSchedule = v) } }
                                        SliderRow(
                                            "Starts at", PowerSaving.formatTime(settings.powerSaveStartMin),
                                            settings.powerSaveStartMin / QUARTER_HOUR_MAX, enabled = settings.powerSaveSchedule, steps = QUARTER_HOURS - 2,
                                        ) { v -> update { it.copy(powerSaveStartMin = quarterHour(v)) } }
                                        SliderRow(
                                            "Ends at", PowerSaving.formatTime(settings.powerSaveEndMin),
                                            settings.powerSaveEndMin / QUARTER_HOUR_MAX, enabled = settings.powerSaveSchedule, steps = QUARTER_HOURS - 2,
                                        ) { v -> update { it.copy(powerSaveEndMin = quarterHour(v)) } }
                                        if (settings.powerSaveSchedule && settings.powerSaveStartMin == settings.powerSaveEndMin) {
                                            Hint("The schedule starts and ends at the same time, so it never runs.")
                                        }
                                        SwitchRow(
                                            "While on battery",
                                            "Whenever the tablet is off its charger, a power cut included.",
                                            settings.powerSaveOnBattery,
                                        ) { v -> update { it.copy(powerSaveOnBattery = v) } }
                                        SwitchRow(
                                            "When the battery is low",
                                            "At ${settings.powerSaveBatteryLevel} % or less, on the charger or not.",
                                            settings.powerSaveLowBattery,
                                        ) { v -> update { it.copy(powerSaveLowBattery = v) } }
                                        SliderRow(
                                            "Low battery level", "${settings.powerSaveBatteryLevel} %",
                                            (settings.powerSaveBatteryLevel - KioskSettings.POWER_SAVE_BATTERY_MIN).toFloat() / BATTERY_LEVEL_SPAN,
                                            enabled = settings.powerSaveLowBattery, steps = BATTERY_LEVEL_SPAN / 5 - 1,
                                        ) { v -> update { it.copy(powerSaveBatteryLevel = KioskSettings.POWER_SAVE_BATTERY_MIN + (v * BATTERY_LEVEL_SPAN / 5).roundToInt() * 5) } }
                                    }

                                    Section("What it turns down") {
                                        SwitchRow(
                                            "Dim the screen and switch it off sooner",
                                            "Brightness is capped and the screen goes off after a short time without a touch.",
                                            settings.powerSaveScreen,
                                        ) { v -> update { it.copy(powerSaveScreen = v) } }
                                        SliderRow("Brightness at most", "${settings.powerSaveBrightness} %", settings.powerSaveBrightness / 100f, enabled = settings.powerSaveScreen) { v ->
                                            update { it.copy(powerSaveBrightness = (v * 100).roundToInt()) }
                                        }
                                        ChoiceRow(
                                            "Screen off after",
                                            (POWER_SCREEN_OFF_CHOICES + settings.powerSaveScreenOffSec).distinct().sorted(),
                                            settings.powerSaveScreenOffSec, ::timerLabel,
                                        ) { v -> update { it.copy(powerSaveScreenOffSec = v) } }
                                        SwitchRow(
                                            "Pause the camera stream",
                                            when {
                                                !settings.streamEnabled -> "The camera stream is switched off anyway."
                                                else -> "The biggest saving: the stream keeps the camera, the processor and Wi-Fi busy day and night. A recorder sees the camera as offline meanwhile."
                                            },
                                            settings.powerSaveStream,
                                        ) { v -> update { it.copy(powerSaveStream = v) } }
                                        SwitchRow(
                                            "Pause movement detection",
                                            "The front camera stops watching: walking up no longer wakes the screen (a touch does), and Home Assistant's Motion sensor rests.",
                                            settings.powerSaveMotion,
                                        ) { v -> update { it.copy(powerSaveMotion = v) } }
                                        SwitchRow(
                                            "Pause sound detection",
                                            "The microphone stops measuring: a sound no longer wakes the screen, and Home Assistant's Sound sensors rest.",
                                            settings.powerSaveSound,
                                        ) { v -> update { it.copy(powerSaveSound = v) } }
                                        SwitchRow(
                                            "Report to Home Assistant less often",
                                            "Readings such as the battery go out once a minute instead of every 10 seconds, and the camera pictures stop. Switches and commands stay instant.",
                                            settings.powerSaveReporting,
                                        ) { v -> update { it.copy(powerSaveReporting = v) } }
                                        Hint(
                                            "Not possible from an app on this tablet: stopping the charge at a set level, Android's own battery saver, and slowing the " +
                                                "processor. A smart plug on the charger that Home Assistant switches from the Battery sensor is the way to limit charging."
                                        )
                                    }
                                }

                                SettingsTab.HOME_ASSISTANT -> {
                                    Section("Home Assistant") {
                                        TextRow("Home Assistant address", settings.haUrl, KeyboardType.Uri, placeholder = KioskSettings.originOf(settings.startUrl).ifBlank { "http://homeassistant.local:8123" }) { v ->
                                            update { it.copy(haUrl = v) }
                                        }
                                        SecretRow("Long-lived access token", settings.haToken.isNotEmpty(), KeyboardType.Password) { v -> update { it.copy(haToken = v) } }
                                        Hint(
                                            when {
                                                settings.haToken.isBlank() -> "Create one in Home Assistant under your profile > Security > Long-lived access tokens. It lets the tablet ask Home Assistant to render speech."
                                                haStatus.isBlank() -> "Checking…"
                                                else -> haStatus
                                            }
                                        )
                                    }

                                    Section("MQTT link") {
                                        SwitchRow(
                                            "Link to Home Assistant over MQTT",
                                            "Home Assistant discovers the tablet as a device: switches for screen and screensaver, brightness and timers, the page shown, " +
                                                "Speak / Message / Play sound, battery, motion, sound, a camera and a screenshot. Nothing to configure in Home Assistant.",
                                            settings.mqttEnabled,
                                        ) { v -> update { it.copy(mqttEnabled = v) } }
                                        Hint(
                                            when (val s = mqtt) {
                                                MqttStatus.Off -> "Off."
                                                is MqttStatus.Connecting -> "Connecting to ${s.broker}…"
                                                is MqttStatus.Connected -> "Connected to ${s.broker}. The device \"${settings.effectiveDeviceName}\" is under Settings > Devices & services > MQTT."
                                                is MqttStatus.Error -> "${s.broker}: ${s.message}"
                                            }
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                            Column(Modifier.weight(2f)) {
                                                TextRow("Broker host", settings.mqttHost, KeyboardType.Uri, placeholder = KioskSettings.hostOf(settings.haBaseUrl).ifBlank { "the Home Assistant host" }) { v -> update { it.copy(mqttHost = v) } }
                                            }
                                            Column(Modifier.weight(1f)) {
                                                TextRow("Port", settings.mqttPort.toString(), KeyboardType.Number) { v -> v.toIntOrNull()?.let { p -> update { it.copy(mqttPort = p) } } }
                                            }
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                            Column(Modifier.weight(1f)) {
                                                TextRow("User", settings.mqttUser, KeyboardType.Ascii) { v -> update { it.copy(mqttUser = v) } }
                                            }
                                            Column(Modifier.weight(1f)) {
                                                SecretRow("Password", settings.mqttPassword.isNotEmpty(), KeyboardType.Password) { v -> update { it.copy(mqttPassword = v) } }
                                            }
                                        }
                                        Hint("With the Mosquitto add-on, any Home Assistant user name and password work, or a login you set in the add-on's configuration.")
                                        TextRow("Device name", settings.deviceName, KeyboardType.Text, placeholder = settings.effectiveDeviceName) { v -> update { it.copy(deviceName = v) } }
                                        Hint("Entity ids follow it: switch.${entitySlug(settings.effectiveDeviceName)}_screen, text.${entitySlug(settings.effectiveDeviceName)}_page, notify.${entitySlug(settings.effectiveDeviceName)}_speak…")
                                        TextRow("Device id", settings.deviceId, KeyboardType.Ascii) { v -> if (v.isNotBlank()) update { it.copy(deviceId = v) } }
                                        Hint("Part of the topics (faceplate/${settings.deviceId}/…) and the unique ids. Changing it makes Home Assistant see a new device; delete the old one there.")
                                    }
                                }

                                SettingsTab.SPEECH -> {
                                    Section("Speech") {
                                        ChoiceRow("Spoken by", SpeechSource.entries, settings.speechSource, { it.label }) { v -> update { it.copy(speechSource = v) } }
                                        if (settings.speechSource == SpeechSource.TABLET) {
                                            val engines = remember(tabletTts.engine) { graph.device.sounds.installedEngines() }
                                            val google = engines.firstOrNull { it.isGoogle }
                                            Hint(
                                                if (google != null) "Google Text-to-speech is installed. Standard voices work without internet once downloaded; " +
                                                    "voices marked (network) need Google reachable through the firewall."
                                                else "Google Text-to-speech isn't installed. With Google services on the tablet, install \"Speech Recognition & Synthesis\" " +
                                                    "from the Play Store (Google must be reachable through the firewall), then come back here. Until then the system voice is used."
                                            )
                                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                FilterChip(selected = settings.tabletTtsEngine.isBlank(), onClick = { update { it.copy(tabletTtsEngine = "", tabletTtsVoice = "") } }, label = { Text(if (google != null) "Automatic (Google)" else "Automatic (system)") })
                                                engines.forEach { e ->
                                                    FilterChip(selected = settings.tabletTtsEngine == e.packageName, onClick = { update { it.copy(tabletTtsEngine = e.packageName, tabletTtsVoice = "") } }, label = { Text(e.label) })
                                                }
                                            }
                                            TextRow("Language (optional)", settings.ttsLanguage, KeyboardType.Ascii, placeholder = "engine default, e.g. en-US") { v -> update { it.copy(ttsLanguage = v) } }
                                            val lang = settings.ttsLanguage.replace('_', '-').substringBefore('-').lowercase()
                                            val voices = tabletTts.voices.filter { lang.isBlank() || it.locale.lowercase().startsWith(lang) }
                                            Hint(
                                                when {
                                                    tabletTts.error != null -> tabletTts.error!!
                                                    !tabletTts.ready -> "Starting the engine…"
                                                    voices.isEmpty() -> "The engine lists no voices${if (lang.isNotBlank()) " for \"$lang\"" else ""}; download them with the button below."
                                                    else -> "${voices.size} voices${if (lang.isNotBlank()) " for $lang" else ""}. Pick one or keep the engine's default."
                                                }
                                            )
                                            if (voices.isNotEmpty()) {
                                                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    FilterChip(selected = settings.tabletTtsVoice.isBlank(), onClick = { update { it.copy(tabletTtsVoice = "") } }, label = { Text("Engine default") })
                                                    voices.forEach { v ->
                                                        FilterChip(
                                                            selected = settings.tabletTtsVoice == v.name,
                                                            onClick = { update { it.copy(tabletTtsVoice = v.name) } },
                                                            label = { Text(v.name + if (v.networkRequired) " (network)" else "") },
                                                        )
                                                    }
                                                }
                                            }
                                            SliderRow("Speed", "×${"%.2f".format(settings.tabletTtsRate)}", (settings.tabletTtsRate - 0.5f) / 1.5f) { v -> update { it.copy(tabletTtsRate = 0.5f + v * 1.5f) } }
                                            SliderRow("Pitch", "×${"%.2f".format(settings.tabletTtsPitch)}", (settings.tabletTtsPitch - 0.5f) / 1.5f) { v -> update { it.copy(tabletTtsPitch = 0.5f + v * 1.5f) } }
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                                OutlinedButton(onClick = { graph.device.speak("Hello from the ${settings.effectiveDeviceName}. The time is ${java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date())}.") }) { Text("Test speech") }
                                                OutlinedButton(onClick = { open(graph.device.sounds.installVoiceDataIntent()) }) { Text("Download voices") }
                                            }
                                        } else {
                                            Hint(
                                                "Home Assistant renders the line with the engine chosen here and the tablet plays the audio from Home Assistant over the LAN. " +
                                                    "The tablet needs no internet; Home Assistant does the Google part."
                                            )
                                            if (engines.isEmpty()) {
                                                Hint(enginesError.ifBlank { if (settings.haToken.isBlank()) "Needs the address and token on the Home Assistant tab; until then the tablet engine speaks." else "No TTS engine in Home Assistant yet: add Google Translate text-to-speech (or Google Cloud) under Settings > Integrations. Until then the tablet engine speaks." })
                                            }
                                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                engines.forEach { e ->
                                                    FilterChip(selected = settings.ttsEngine == e.engineId, onClick = { update { it.copy(ttsEngine = e.engineId) } }, label = { Text(e.name) })
                                                }
                                                if (settings.ttsEngine.isNotBlank() && engines.none { it.engineId == settings.ttsEngine }) {
                                                    FilterChip(selected = true, onClick = {}, label = { Text(settings.ttsEngine) })
                                                }
                                            }
                                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                                Column(Modifier.weight(1f)) {
                                                    TextRow("Language (optional)", settings.ttsLanguage, KeyboardType.Ascii, placeholder = "engine default, e.g. en-US") { v -> update { it.copy(ttsLanguage = v) } }
                                                }
                                                Column(Modifier.weight(1f)) {
                                                    TextRow("Voice (optional)", settings.ttsVoice, KeyboardType.Ascii, placeholder = "Google Cloud: en-US-Neural2-F") { v -> update { it.copy(ttsVoice = v) } }
                                                }
                                            }
                                            Hint(if (settings.ttsEngine.isBlank()) "No engine chosen yet: the tablet engine speaks." else "If Home Assistant can't render a line, the tablet engine speaks it instead.")
                                            OutlinedButton(onClick = { graph.device.speak("Hello from the ${settings.effectiveDeviceName}. The time is ${java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date())}.") }) { Text("Test speech") }
                                        }
                                        lastSpeech?.let { Hint(it.error?.let { e -> "$e; spoke with the tablet engine." } ?: "Last spoken via ${it.via}.") }
                                        Hint("From Home Assistant: the notify.send_message action on the Speak entity, e.g. notify.${entitySlug(settings.effectiveDeviceName)}_speak.")
                                    }
                                }

                                SettingsTab.KIOSK -> {
                                    Section("Kiosk") {
                                        SwitchRow(
                                            "Kiosk mode",
                                            when {
                                                !settings.kioskMode -> "The tablet always comes back to this app: after a restart and when Home is pressed. Back is off."
                                                isDefaultHome -> "This app is the home screen: it starts at boot and Home returns to it."
                                                homeGuard -> "On: the app comes back whenever the tablet's home screen shows, and opens after a restart."
                                                else -> "On, but one more step is needed below before Home and a restart come back here."
                                            },
                                            settings.kioskMode,
                                        ) { v -> update { it.copy(kioskMode = v) } }
                                        if (!isDefaultHome && !isOwner) {
                                            StatusRow(
                                                "Return to the kiosk",
                                                if (homeGuard) "Allowed. To stop it: Kiosk mode off, or switch it off in the tablet's Settings > Accessibility."
                                                else "Not allowed yet. Tap Allow, then Services (or Downloaded services) > faceplate: return to the kiosk > on.",
                                            ) {
                                                if (!homeGuard) Button(onClick = { open(kiosk.accessibilitySettingsIntent()) }) { Text("Allow") }
                                            }
                                            Hint(
                                                (if (kiosk.isFireOs) "Fire OS doesn't let any app replace its home screen, and there is no chooser for it. " else "") +
                                                    "With this allowed, the tablet's own home screen may show for a moment (up to a few seconds after the Home button) " +
                                                    "before the kiosk is back. The status bar and the recent-apps button still work; only device owner removes those. " +
                                                    "It reads nothing on the screen, only which app is in front. Exit app (About tab) lets you out until the app is opened again."
                                            )
                                            if (settings.kioskMode && !kiosk.isFireOs) {
                                                OutlinedButton(onClick = { open(kiosk.homeSettingsIntent()) }) { Text("Choose home app") }
                                                Hint("Or make this app the default home app in Android's settings; then the step above isn't needed.")
                                            }
                                        }
                                        StatusRow("Device admin", if (isAdmin) "Allowed: the screen can be turned off." else "Not allowed: the screen can only go dark.") {
                                            if (isAdmin) TextButton(onClick = { kiosk.removeDeviceAdmin() }) { Text("Remove") }
                                            else Button(onClick = { open(kiosk.addDeviceAdminIntent()) }) { Text("Allow") }
                                        }
                                        StatusRow(
                                            "Device owner",
                                            if (isOwner) "Yes: full kiosk lock (no status bar, home or recents), reboot from Home Assistant."
                                            else "No, and it isn't needed. It can only be set from a computer (adb), on a tablet with no accounts, and adds the full lock.",
                                        ) {}
                                        StatusRow(
                                            "Battery",
                                            when {
                                                batteryUnrestricted -> "Unrestricted: the tablet doesn't pause the app or its Home Assistant link."
                                                batteryNoPage -> "Not unrestricted, and this tablet has no page for it that the app can open. Look in the tablet's Settings > Apps > faceplate > Battery."
                                                else -> "Not unrestricted: the tablet may pause the app and its Home Assistant link while it sits idle."
                                            },
                                        ) {
                                            if (!batteryUnrestricted) {
                                                Button(onClick = { batteryNoPage = kiosk.batteryOptimizationIntents().none { open(it).isSuccess } }) { Text("Allow") }
                                            }
                                        }
                                        StatusRow(
                                            "Display over other apps",
                                            if (overlayAllowed) "Allowed: Home Assistant can bring the app to the front." else "Lets Home Assistant bring the app to the front while another app is open.",
                                        ) {
                                            if (!overlayAllowed) Button(onClick = { open(kiosk.overlayPermissionIntent()) }) { Text("Allow") }
                                        }
                                    }
                                    Section("Opening the settings") {
                                        StatusRow(
                                            "Tap spot",
                                            if (settings.settingsTapX == 0f && settings.settingsTapY == 0f) "The top-left corner."
                                            else "${(settings.settingsTapX * 100).roundToInt()} % from the left, ${(settings.settingsTapY * 100).roundToInt()} % from the top.",
                                        ) {
                                            Button(onClick = { focusManager.clearFocus(); onPickTapSpot() }) { Text("Choose on screen") }
                                        }
                                        ChoiceRow(
                                            "Taps",
                                            (KioskSettings.SETTINGS_TAPS_MIN..KioskSettings.SETTINGS_TAPS_MAX).toList(),
                                            settings.settingsTaps,
                                            { "$it" },
                                        ) { n -> update { it.copy(settingsTaps = n) } }
                                        Hint(
                                            "${settings.settingsTaps} quick taps on the spot open the settings. " +
                                                "${SettingsTapDetector.RESCUE_TAPS} quick taps in the top-left corner always open them too, in case the spot is forgotten."
                                        )
                                        SecretRow("Settings PIN", settings.settingsPin.isNotEmpty(), KeyboardType.NumberPassword) { v -> update { it.copy(settingsPin = v) } }
                                        Hint("Asked after the taps that open the settings.")
                                    }
                                }

                                // Backup first: the button to back up sits right above the one that installs an update.
                                SettingsTab.BACKUP_UPDATES -> BackupSection(graph) {
                                    Section("Updates") {
                                        StatusRow(
                                            "faceplate ${appUpdate.installed}",
                                            appUpdate.message.ifBlank { "Looks in Home Assistant for a newer version every hour." },
                                        ) {
                                            if (appUpdate.available) {
                                                Button(onClick = { graph.device.updater.installNow() }, enabled = !appUpdate.busy) { Text("Install ${appUpdate.latest?.version.orEmpty()}") }
                                            } else {
                                                OutlinedButton(onClick = { graph.device.updater.checkNow() }, enabled = !appUpdate.checking && !appUpdate.busy) { Text("Check now") }
                                            }
                                        }
                                        Hint("Back up first (Back up now, above): an update keeps the settings, and the backup is there if one ever doesn't.")
                                        Hint("New versions are also offered in Home Assistant, as this tablet's App update; Install there updates the tablet.")
                                        TextRow("Update file", settings.updateUrl, KeyboardType.Uri, placeholder = Updates.manifestUrl("", settings.haBaseUrl)) { v -> update { it.copy(updateUrl = v) } }
                                        Hint("Empty: the faceplate integration in Home Assistant, which wants the access token from the Home Assistant tab (README, Updates).")
                                        if (isOwner) {
                                            Hint("Device owner: updates install without a prompt.")
                                        } else {
                                            StatusRow(
                                                "Install unknown apps",
                                                if (installsAllowed) "Allowed. Android still asks on the tablet to confirm each update; a device owner installs without asking."
                                                else "Android has to allow faceplate to install its own updates.",
                                            ) {
                                                if (!installsAllowed) Button(onClick = { open(kiosk.installSourcesIntent()) }) { Text("Allow") }
                                            }
                                        }
                                    }
                                }

                                SettingsTab.ABOUT -> {
                                    Section("About") {
                                        Hint("faceplate ${BuildConfig.VERSION_NAME} · Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}) · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            OutlinedButton(onClick = { open(Intent(Settings.ACTION_SETTINGS)) }) { Text("Android settings") }
                                            OutlinedButton(onClick = { open(kiosk.appDetailsIntent()) }) { Text("App info") }
                                            TextButton(onClick = { scope.launch { onExit() } }) { Text("Exit app") }
                                        }
                                    }
                                }
                            }
                            DefaultsSection(tab) {
                                // What is being typed is saved first, so the field shows the default afterwards.
                                focusManager.clearFocus()
                                if (tab == SettingsTab.BACKUP_UPDATES) graph.backups.setAutomatic(true)
                                update { TabDefaults.apply(tab, it) }
                            }
                            Spacer(Modifier.height(24.dp))
                        }
                    }
                }
                if (wide) {
                    Row(Modifier.fillMaxSize()) {
                        TabRail(tab, selectTab)
                        VerticalDivider()
                        pane(Modifier.weight(1f).fillMaxHeight())
                    }
                } else {
                    Column(Modifier.fillMaxSize()) {
                        TabStrip(tab, selectTab)
                        HorizontalDivider()
                        pane(Modifier.fillMaxSize())
                    }
                }
            }
        }
    }
}

private val TIMER_CHOICES = listOf(0, 30, 60, 120, 300, 600, 1200, 1800, 3600)
private val POWER_SCREEN_OFF_CHOICES = listOf(10, 30, 60, 120, 300)
/** The schedule's sliders move in quarter hours: 96 stops from 0:00 to 23:45. */
private const val QUARTER_HOURS = 96
private const val QUARTER_HOUR_MAX = (QUARTER_HOURS - 1) * 15f
private const val BATTERY_LEVEL_SPAN = KioskSettings.POWER_SAVE_BATTERY_MAX - KioskSettings.POWER_SAVE_BATTERY_MIN

private fun quarterHour(slider: Float): Int = (slider * (QUARTER_HOURS - 1)).roundToInt().coerceIn(0, QUARTER_HOURS - 1) * 15

private val STREAM_FPS_CHOICES = listOf(5, 10, 15, 20, 25, 30)
private val STREAM_BITRATE_CHOICES = listOf(500, 1000, 1500, 2000, 3000, 4000, 6000)

private fun bitrateLabel(kbps: Int): String = if (kbps < 1000) "$kbps kbit/s" else "${"%.1f".format(kbps / 1000.0)} Mbit/s"

/** The camera stream's status line on its settings tab. */
internal fun streamStatusText(s: StreamStatus): String {
    val size = if (s.videoSize.isNotEmpty()) ", ${s.videoSize}" else ""
    val sound = if (s.audio) ", with sound" else ", no sound"
    val note = if (s.detail.isNotEmpty()) " ${s.detail}." else ""
    return when (s.state) {
        StreamState.OFF -> "Off."
        StreamState.PAUSED -> "Paused by power saving. It comes back by itself when power saving ends (Power saving tab)."
        StreamState.NEEDS_LOGIN -> "Waiting for a user name and a password below: the stream starts once both are set."
        StreamState.NEEDS_CAMERA -> "Needs the camera permission."
        StreamState.STARTING -> "Starting the camera…"
        StreamState.READY -> "On$sound. Nobody is watching right now.$note"
        StreamState.STREAMING -> "Streaming to ${s.viewers} ${if (s.viewers == 1) "viewer" else "viewers"}$size$sound.$note"
        StreamState.ERROR -> "Not working: ${s.detail}."
    }
}

/** The usual choices plus the current value, which Home Assistant may have set to anything. */
private fun timerChoices(current: Int): List<Int> = (TIMER_CHOICES + current).distinct().sorted()

private fun timerLabel(sec: Int): String = when {
    sec == 0 -> "Off"
    sec < 60 -> "$sec s"
    sec < 3600 -> "${sec / 60} min"
    else -> "${sec / 3600} h"
}

/** Roughly how Home Assistant turns a device name into the entity id part. */
internal fun entitySlug(name: String): String =
    name.lowercase().map { if (it.isLetterOrDigit()) it else '_' }.joinToString("").replace(Regex("_+"), "_").trim('_')

/** The tabs down the left side: tall rows, easy to hit on a wall tablet. */
@Composable
private fun TabRail(selected: SettingsTab, onSelect: (SettingsTab) -> Unit) {
    Column(
        Modifier.width(220.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        SettingsTab.entries.forEach { tab ->
            val isSelected = tab == selected
            Surface(
                selected = isSelected,
                onClick = { onSelect(tab) },
                shape = MaterialTheme.shapes.large,
                color = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                contentColor = if (isSelected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            ) {
                Box(Modifier.padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
                    Text(tab.label, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

/** The same tabs as a strip along the top, for a screen too narrow for the list (the tablet held upright). */
@Composable
private fun TabStrip(selected: SettingsTab, onSelect: (SettingsTab) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SettingsTab.entries.forEach { tab ->
            FilterChip(selected = tab == selected, onClick = { onSelect(tab) }, label = { Text(tab.label) })
        }
    }
}

@Composable
internal fun Section(title: String, content: @Composable () -> Unit) {
    Spacer(Modifier.height(12.dp))
    Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) { content() }
}

@Composable
internal fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun SwitchRow(title: String, description: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (description != null) Hint(description)
        }
        Spacer(Modifier.width(16.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
internal fun StatusRow(title: String, description: String, action: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Hint(description)
        }
        Spacer(Modifier.width(16.dp))
        action()
    }
}

@Composable
private fun SliderRow(title: String, valueLabel: String, value: Float, enabled: Boolean = true, steps: Int = 0, onChange: (Float) -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth()) {
            Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(valueLabel, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(value = value, onValueChange = onChange, enabled = enabled, steps = steps)
    }
}

@Composable
private fun <T> ChoiceRow(title: String, options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    Column {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { o -> FilterChip(selected = o == selected, onClick = { onSelect(o) }, label = { Text(label(o)) }) }
        }
    }
}

/**
 * A text setting. The typed text is saved when the field loses focus, Done is pressed on the keyboard, or the page
 * closes; not on every keystroke, since a broker host or device id typed letter by letter would reconnect (and create
 * Home Assistant devices) letter by letter.
 */
@Composable
private fun TextRow(
    title: String,
    value: String,
    keyboard: KeyboardType,
    placeholder: String? = null,
    onChange: (String) -> Unit,
) {
    // Re-seeded from the stored value after each commit, so what the store kept (trimmed, clamped) is what shows.
    var text by remember(title, value) { mutableStateOf(value) }
    val commit = { if (text != value) onChange(text) }
    val focusManager = LocalFocusManager.current
    DisposableEffect(title) { onDispose { commit() } }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        label = { Text(title) },
        placeholder = placeholder?.let { { Text(it) } },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)
            .onFocusChanged { if (!it.isFocused) commit() },
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { commit(); focusManager.clearFocus() }),
    )
}

/**
 * A token, password or PIN. The saved value never comes back to the screen: the field starts empty and only says
 * whether something is saved. Typing replaces it (saved like [TextRow], on leaving the field), and "Show" uncovers
 * only what is being typed right now. Leaving the field empty keeps the saved value; "Remove" takes it away.
 */
@Composable
private fun SecretRow(title: String, saved: Boolean, keyboard: KeyboardType, onChange: (String) -> Unit) {
    var text by remember(title) { mutableStateOf("") }
    var reveal by remember(title) { mutableStateOf(false) }
    var confirmRemove by remember(title, saved) { mutableStateOf(false) }
    val save by rememberUpdatedState(onChange)
    val commit = {
        if (text.isNotEmpty()) save(text)
        text = ""
        reveal = false
    }
    val focusManager = LocalFocusManager.current
    DisposableEffect(title) { onDispose { commit() } }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it; confirmRemove = false },
        label = { Text(title) },
        supportingText = {
            Text(
                when {
                    text.isNotEmpty() && saved -> "Replaces the saved one when you leave this field."
                    saved -> "Saved and hidden. Type a new one to replace it."
                    else -> "Not set."
                }
            )
        },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)
            .onFocusChanged { if (!it.isFocused) { commit(); confirmRemove = false } },
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { commit(); focusManager.clearFocus() }),
        visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = when {
            text.isNotEmpty() -> ({ TextButton(onClick = { reveal = !reveal }) { Text(if (reveal) "Hide" else "Show") } })
            saved -> ({
                TextButton(onClick = { if (confirmRemove) save("") else confirmRemove = true }) {
                    Text(if (confirmRemove) "Tap again to remove" else "Remove")
                }
            })
            else -> null
        },
    )
}
