package io.nonfinite.faceplate.ha

import android.os.Build
import android.util.Log
import io.nonfinite.faceplate.BuildConfig
import io.nonfinite.faceplate.data.KioskSettings
import io.nonfinite.faceplate.device.Device
import io.nonfinite.faceplate.device.DeviceFacts
import io.nonfinite.faceplate.power.PowerSaving
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import org.eclipse.paho.client.mqttv3.IMqttActionListener
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.IMqttToken
import org.eclipse.paho.client.mqttv3.MqttAsyncClient
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import java.util.concurrent.Executors
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.roundToInt

/** Where the Home Assistant link stands, for the settings page and the service notification. */
sealed class MqttStatus {
    data object Off : MqttStatus()
    data class Connecting(val broker: String) : MqttStatus()
    data class Connected(val broker: String) : MqttStatus()
    data class Error(val broker: String, val message: String) : MqttStatus()
}

/**
 * The tablet as a Home Assistant device over MQTT: announces its entities with discovery, keeps their state
 * published, and acts on their commands. One instance, owned by the service; it reconnects by itself.
 */
@OptIn(FlowPreview::class)
class MqttBridge(
    private val scope: CoroutineScope,
    private val settings: StateFlow<KioskSettings>,
    private val device: Device,
    val status: MutableStateFlow<MqttStatus>,
) {
    private data class ConnectionKey(val enabled: Boolean, val host: String, val port: Int, val user: String, val password: String, val deviceId: String)

    private val commands = Executors.newSingleThreadExecutor()
    private val jobs = mutableListOf<Job>()
    private var client: MqttAsyncClient? = null
    private var topics: Topics? = null
    private var retry: Job? = null
    private var lastKey: ConnectionKey? = null
    private var lastState: String? = null
    private var lastMotionMs = 0L
    private var lastSoundMs = 0L
    private var lastMovedMs = 0L
    @Volatile private var wanted = false

    fun start() {
        wanted = true
        jobs += scope.launch(Dispatchers.IO) {
            settings.map { ConnectionKey(it.mqttEnabled, it.mqttHostOrDefault, it.mqttPort, it.mqttUser, it.mqttPassword, it.deviceId) }
                .distinctUntilChanged()
                .collectLatest { key ->
                    // A new device id is a new device for Home Assistant: take the old one down first.
                    lastKey?.let { old -> if (old.deviceId != key.deviceId) forgetDevice(Topics(old.deviceId)) }
                    lastKey = key
                    disconnect()
                    if (key.enabled && key.host.isNotBlank()) connect(key) else status.value = MqttStatus.Off
                }
        }
        // Anything an entity shows: settings, the screen, the page, the room light, the volume; plus a slow tick for
        // the battery. Debounced so a burst of changes is one publish.
        jobs += scope.launch(Dispatchers.Default) {
            merge(
                settings.map { },
                device.screen.state.map { },
                device.currentUrl.map { },
                device.maintenanceMode.map { },
                device.stateVersion.map { },
                device.sounds.playingUrl.map { },
                device.stream.status.map { },
                device.ambient.ambient.map { it.lux?.let { l -> (l / 5).roundToInt() } }.distinctUntilChanged().map { },
                device.ambient.ambient.map { it.micActive }.distinctUntilChanged().map { },
                device.power.state.map { it.reason }.distinctUntilChanged().map { },
                // Once a minute instead of every ten seconds while power saving slows the reporting down.
                flow { while (true) { emit(Unit); delay(PowerSaving.reportIntervalMs(settings.value, device.power.state.value.active)) } },
            ).debounce(300).collect { publishState(force = false) }
        }
        // The device name or the Home Assistant address changed: the discovery payload carries them.
        jobs += scope.launch(Dispatchers.Default) {
            settings.map { Triple(it.effectiveDeviceName, it.haBaseUrl, it.cameraSnapshots) }.distinctUntilChanged().drop(1).collect { publishDiscovery() }
        }
        // The update entity: versions, and the progress of an install.
        jobs += scope.launch(Dispatchers.Default) {
            device.updater.state.collect { publishUpdate() }
        }
        jobs += scope.launch(Dispatchers.Default) {
            device.motion.collect { t ->
                if (t - lastMotionMs >= MOTION_THROTTLE_MS) {
                    lastMotionMs = t
                    topics?.let { publish(it.motion, Discovery.PAYLOAD_ON.toByteArray(), qos = 0, retained = false) }
                }
            }
        }
        jobs += scope.launch(Dispatchers.Default) {
            device.sound.collect { t ->
                if (t - lastSoundMs >= MOTION_THROTTLE_MS) {
                    lastSoundMs = t
                    topics?.let { publish(it.sound, Discovery.PAYLOAD_ON.toByteArray(), qos = 0, retained = false) }
                }
            }
        }
        jobs += scope.launch(Dispatchers.Default) {
            device.moved.collect { t ->
                if (t - lastMovedMs >= MOTION_THROTTLE_MS) {
                    lastMovedMs = t
                    topics?.let { publish(it.moved, Discovery.PAYLOAD_ON.toByteArray(), qos = 0, retained = false) }
                }
            }
        }
        jobs += scope.launch(Dispatchers.Default) {
            while (true) {
                delay(CAMERA_INTERVAL_MS)
                // Pictures leave the tablet only while the Camera pictures setting is on.
                if (device.power.effective.value.cameraSnapshots && client?.isConnected == true) device.camshotJpeg()?.let { jpeg -> topics?.let { publish(it.camera, jpeg, qos = 0, retained = false) } }
            }
        }
    }

    /** Says goodbye to the broker on a worker thread (Paho's disconnect waits for the broker). */
    fun stop() {
        wanted = false
        jobs.forEach { it.cancel() }
        jobs.clear()
        commands.execute {
            disconnect()
            status.value = MqttStatus.Off
        }
        commands.shutdown()
    }

    private fun brokerLabel(k: ConnectionKey) = "${k.host}:${k.port}"

    @Synchronized
    private fun connect(key: ConnectionKey) {
        val t = Topics(key.deviceId)
        topics = t
        status.value = MqttStatus.Connecting(brokerLabel(key))
        val c = try {
            MqttAsyncClient("tcp://${key.host}:${key.port}", "${Topics.PREFIX}-${key.deviceId}", MemoryPersistence())
        } catch (e: Exception) {
            status.value = MqttStatus.Error(brokerLabel(key), e.message ?: "bad broker address")
            return
        }
        client = c
        val options = MqttConnectOptions().apply {
            isAutomaticReconnect = true
            isCleanSession = true
            connectionTimeout = 10
            keepAliveInterval = 30
            if (key.user.isNotBlank()) {
                userName = key.user
                password = key.password.toCharArray()
            }
            setWill(t.availability, Discovery.PAYLOAD_OFFLINE.toByteArray(), 1, true)
        }
        c.setCallback(object : MqttCallbackExtended {
            override fun connectComplete(reconnect: Boolean, serverURI: String) {
                if (client !== c) return // a replaced client that finished connecting late
                Log.i(TAG, "connected to $serverURI (reconnect=$reconnect)")
                status.value = MqttStatus.Connected(brokerLabel(key))
                runCatching {
                    c.subscribe(t.commandFilter, 1)
                    c.subscribe(t.haStatus, 0)
                }.onFailure { Log.w(TAG, "subscribe failed: ${it.message}") }
                publish(t.availability, Discovery.PAYLOAD_ONLINE.toByteArray(), qos = 1, retained = true)
                publishDiscovery()
                publishState(force = true)
                publishUpdate()
            }

            override fun connectionLost(cause: Throwable?) {
                Log.w(TAG, "connection lost: ${cause?.message}")
                status.value = MqttStatus.Error(brokerLabel(key), "connection lost, reconnecting")
            }

            override fun messageArrived(topic: String, message: MqttMessage) {
                if (client !== c) return
                val payload = String(message.payload)
                if (topic == t.haStatus) {
                    if (payload.trim() == Discovery.PAYLOAD_ONLINE) {
                        // Home Assistant (re)started and wants the discovery again; a small random delay spreads the load.
                        scope.launch(Dispatchers.Default) {
                            delay(ThreadLocalRandom.current().nextLong(500, 3000))
                            publish(t.availability, Discovery.PAYLOAD_ONLINE.toByteArray(), qos = 1, retained = true)
                            publishDiscovery()
                            publishState(force = true)
                            publishUpdate()
                        }
                    }
                    return
                }
                val key = t.commandKey(topic) ?: return
                val command = Discovery.parseCommand(key, payload)
                commands.execute {
                    try {
                        handle(command)
                    } catch (e: Exception) {
                        Log.w(TAG, "command $command failed", e)
                    }
                }
            }

            override fun deliveryComplete(token: IMqttDeliveryToken?) = Unit
        })
        try {
            c.connect(options, null, object : IMqttActionListener {
                override fun onSuccess(asyncActionToken: IMqttToken?) = Unit // connectComplete does the work

                override fun onFailure(asyncActionToken: IMqttToken?, exception: Throwable?) {
                    val reason = exception?.cause?.message ?: exception?.message ?: "connection refused"
                    Log.w(TAG, "connect failed: $reason")
                    status.value = MqttStatus.Error(brokerLabel(key), reason)
                    // Automatic reconnect only covers a lost connection; a refused first connect is retried here.
                    scheduleRetry(key)
                }
            })
        } catch (e: Exception) {
            status.value = MqttStatus.Error(brokerLabel(key), e.message ?: "connect failed")
            scheduleRetry(key)
        }
    }

    private fun scheduleRetry(key: ConnectionKey) {
        retry?.cancel()
        retry = scope.launch(Dispatchers.IO) {
            delay(RETRY_MS)
            if (wanted && client?.isConnected != true && settings.value.let {
                    ConnectionKey(it.mqttEnabled, it.mqttHostOrDefault, it.mqttPort, it.mqttUser, it.mqttPassword, it.deviceId) == key
                }
            ) {
                disconnect()
                connect(key)
            }
        }
    }

    @Synchronized
    private fun disconnect() {
        retry?.cancel()
        retry = null
        val c = client ?: return
        client = null
        lastState = null
        runCatching { if (c.isConnected) topics?.let { c.publish(it.availability, Discovery.PAYLOAD_OFFLINE.toByteArray(), 1, true) } }
        runCatching { if (c.isConnected) c.disconnect().waitForCompletion(2000) }
        // A connect still in progress (or an automatic reconnect cycle) refuses close(); force it so the client can't
        // come back to life with its callbacks wired to this bridge.
        runCatching { c.disconnectForcibly(0, 0, false) }
        runCatching { c.close(true) }
    }

    /** Removes a device Home Assistant knows under an old id: an empty retained payload on its discovery topic. */
    private fun forgetDevice(old: Topics) {
        publish(old.discovery, ByteArray(0), qos = 1, retained = true)
        publish(old.availability, ByteArray(0), qos = 1, retained = true)
        publish(old.state, ByteArray(0), qos = 1, retained = true)
        publish(old.update, ByteArray(0), qos = 1, retained = true)
        publish(old.updateStatus, ByteArray(0), qos = 1, retained = true)
    }

    private fun publish(topic: String, payload: ByteArray, qos: Int, retained: Boolean) {
        val c = client ?: return
        if (!c.isConnected) return
        try {
            c.publish(topic, payload, qos, retained)
        } catch (e: Exception) {
            Log.w(TAG, "publish to $topic failed: ${e.message}")
        }
    }

    private fun publishDiscovery() {
        val t = topics ?: return
        val s = settings.value
        val info = Discovery.DeviceInfo(
            name = s.effectiveDeviceName,
            manufacturer = Build.MANUFACTURER,
            model = Build.MODEL,
            swVersion = BuildConfig.VERSION_NAME,
            // Home Assistant drops the whole discovery payload over an invalid URL here, so only a proper http(s) origin.
            configurationUrl = KioskSettings.originOf(s.haBaseUrl).takeIf { it.startsWith("http") },
            canReboot = device.kiosk.isDeviceOwner,
            sensors = device.sensors.available,
            cameraPictures = s.cameraSnapshots,
            batteryStates = DeviceFacts.BATTERY_STATES,
            powerSources = DeviceFacts.POWER_SOURCES,
            batteryHealths = DeviceFacts.BATTERY_HEALTHS,
            orientations = DeviceFacts.ORIENTATIONS,
        )
        publish(t.discovery, Discovery.payload(t, info).toString().toByteArray(), qos = 1, retained = false)
    }

    @Synchronized
    private fun publishState(force: Boolean) {
        val t = topics ?: return
        if (client?.isConnected != true) return
        val json = Discovery.statePayload(device.snapshot()).toString()
        if (!force && json == lastState) return
        lastState = json
        publish(t.state, json.toByteArray(), qos = 1, retained = true)
    }

    private fun publishUpdate() {
        val t = topics ?: return
        val u = device.updater.state.value
        val json = Discovery.updatePayload(u.installed, u.latest?.version, u.latest?.notes.orEmpty(), u.busy, u.percent).toString()
        publish(t.update, json.toByteArray(), qos = 1, retained = true)
        publish(t.updateStatus, Discovery.updateStatus(u.message).toByteArray(), qos = 1, retained = true)
    }

    private fun handle(command: Command) {
        Log.i(TAG, "command: " + if (command is Command.Text) "Text(${command.key}, ${command.text.length} chars)" else command.toString())
        // A setting from SettingEntities: through the same store as the tablet's own settings page, which follows it.
        // The state follows by itself: the bridge republishes whenever the settings change.
        val setting = SettingEntities.find(command.key)
        if (setting != null) {
            var accepted = false
            device.settings.update { s -> setting.apply(s, command)?.also { accepted = true } ?: s }
            if (!accepted) Log.w(TAG, "ignored: ${setting.key} doesn't take that value")
            return
        }
        when (command) {
            is Command.Switch -> when (command.key) {
                Discovery.SCREEN -> device.setScreen(command.on)
                Discovery.SCREENSAVER -> device.setScreensaver(command.on)
                Discovery.MOTION_DETECTION -> device.setMotionDetection(command.on)
                Discovery.SOUND_DETECTION -> device.setSoundDetection(command.on)
                Discovery.MAINTENANCE -> device.setMaintenance(command.on)
                Discovery.KIOSK_MODE -> device.setKioskMode(command.on)
            }
            is Command.Number -> {
                val v = command.value.roundToInt()
                when (command.key) {
                    Discovery.BRIGHTNESS -> device.setBrightness(v)
                    Discovery.SCREENSAVER_BRIGHTNESS -> device.setScreensaverBrightness(v)
                    Discovery.SCREENSAVER_TIMER -> device.setScreensaverTimer(v)
                    Discovery.SCREEN_OFF_TIMER -> device.setScreenOffTimer(v)
                    Discovery.VOLUME -> device.setVolume(v)
                    Discovery.SOUND_THRESHOLD -> device.setSoundThreshold(v)
                }
            }
            is Command.Text -> when (command.key) {
                Discovery.URL -> command.text.trim().takeIf { it.isNotBlank() }?.let(device::loadUrl)
                Discovery.SPEAK -> device.speak(command.text)
                Discovery.MESSAGE -> device.showMessage(command.text)
                Discovery.PLAY_SOUND -> device.playSound(command.text)
            }
            is Command.Press -> when (command.key) {
                Discovery.RELOAD -> device.refresh()
                Discovery.START_PAGE -> device.loadStartUrl()
                Discovery.RESTART -> device.restartApp()
                Discovery.REBOOT -> if (!device.reboot()) Log.w(TAG, "reboot needs device owner")
                Discovery.SCREENSHOT -> device.screenshotJpeg()?.let { topics?.let { t -> publish(t.screenshot, it, qos = 0, retained = true) } }
                Discovery.CLEAR_CACHE -> { device.clearSiteData(); device.loadStartUrl() }
                Discovery.CHECK_UPDATE -> device.updater.checkNow()
                Discovery.STOP_AUDIO -> device.stopAudio()
                Discovery.FOREGROUND -> device.toForeground()
                Discovery.UPDATE -> {
                    // Without device owner Android asks on the tablet; make sure the question can be seen.
                    device.screen.wake("update")
                    device.updater.installNow()
                }
            }
            is Command.Unknown -> Log.w(TAG, "ignored: ${command.key} = ${command.payload.take(80)}")
        }
        // The state the entity shows changes with the command; publish soon (the collectors also see settings changes).
        device.stateVersion.value++
    }

    companion object {
        private const val TAG = "MqttBridge"
        private const val MOTION_THROTTLE_MS = 2_000L
        private const val CAMERA_INTERVAL_MS = 15_000L
        private const val RETRY_MS = 15_000L
    }
}
