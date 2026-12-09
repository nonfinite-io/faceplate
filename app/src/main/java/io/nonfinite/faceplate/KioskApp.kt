package io.nonfinite.faceplate

import android.app.Application
import io.nonfinite.faceplate.backup.Backups
import io.nonfinite.faceplate.data.SettingsStore
import io.nonfinite.faceplate.device.Device
import io.nonfinite.faceplate.ha.MqttStatus
import io.nonfinite.faceplate.kiosk.Kiosk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow

/** The app's long-lived objects, one of each. */
class Graph(app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val settings = SettingsStore(app)
    val kiosk = Kiosk(app)
    val device = Device(app, scope, settings, kiosk)
    /** Settings backups in Home Assistant. */
    val backups = Backups(app, scope, settings, device.ha).also { it.start() }
    /** Written by the MQTT bridge in the service, read by the settings page. */
    val mqttStatus = MutableStateFlow<MqttStatus>(MqttStatus.Off)
}

class KioskApp : Application() {
    lateinit var graph: Graph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = Graph(this)
    }
}
