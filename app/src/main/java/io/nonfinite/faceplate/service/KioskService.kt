package io.nonfinite.faceplate.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import io.nonfinite.faceplate.KioskApp
import io.nonfinite.faceplate.R
import io.nonfinite.faceplate.ha.MqttBridge
import io.nonfinite.faceplate.ha.MqttStatus
import io.nonfinite.faceplate.ui.MainActivity
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Foreground service that keeps the Home Assistant link (the MQTT bridge) up, also while the kiosk page isn't on
 * screen. Starts at boot and whenever the app runs with the link enabled; stops when it is disabled.
 */
class KioskService : LifecycleService() {
    private var bridge: MqttBridge? = null

    override fun onCreate() {
        super.onCreate()
        val graph = (application as KioskApp).graph
        startInForeground(notification("Connecting to Home Assistant…"))
        bridge = MqttBridge(graph.scope, graph.settings.settings, graph.device, graph.mqttStatus).also { it.start() }
        // The accelerometer and its kind only feed Home Assistant, so they run with the link.
        graph.device.sensors.start()
        lifecycleScope.launch {
            graph.settings.settings.map { it.mqttEnabled }.distinctUntilChanged().collect { if (!it) stopSelf() }
        }
        lifecycleScope.launch {
            graph.mqttStatus.collect { s ->
                val text = when (s) {
                    MqttStatus.Off -> "Home Assistant link is off"
                    is MqttStatus.Connecting -> "Connecting to ${s.broker}…"
                    is MqttStatus.Connected -> "Linked to Home Assistant (${s.broker})"
                    is MqttStatus.Error -> "Home Assistant link: ${s.message}"
                }
                getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification(text))
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        return START_STICKY
    }

    override fun onDestroy() {
        (application as KioskApp).graph.device.sensors.stop()
        bridge?.stop()
        bridge = null
        super.onDestroy()
    }

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm?.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.notification_channel_service), NotificationManager.IMPORTANCE_MIN)
        )
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun startInForeground(n: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
    }

    companion object {
        private const val CHANNEL = "service"
        private const val NOTIFICATION_ID = 1

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, KioskService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, KioskService::class.java))
        }
    }
}
