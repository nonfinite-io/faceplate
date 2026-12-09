package io.nonfinite.faceplate.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import io.nonfinite.faceplate.KioskApp
import io.nonfinite.faceplate.R
import io.nonfinite.faceplate.stream.StreamState
import io.nonfinite.faceplate.stream.StreamStatus
import io.nonfinite.faceplate.system.Permissions
import io.nonfinite.faceplate.ui.MainActivity
import kotlinx.coroutines.launch

/**
 * Foreground service of the camera stream. Android only lets an app use the camera and the microphone while it isn't
 * on screen (the display is off, another app is in front) from a foreground service of the camera and microphone
 * kind; this is that service, and it runs exactly while the stream is switched on.
 */
class StreamService : LifecycleService() {
    private val stream get() = (application as KioskApp).graph.device.stream

    override fun onCreate() {
        super.onCreate()
        startInForeground()
        lifecycleScope.launch {
            stream.status.collect { getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification(text(it))) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        // Again on every start: the microphone may have been allowed since, and a start from the visible app is what
        // gives the service the camera in the background.
        startInForeground()
        stream.start()
        stream.refreshPermissions()
        return START_STICKY
    }

    override fun onDestroy() {
        stream.stop()
        super.onDestroy()
    }

    private fun text(s: StreamStatus): String = when (s.state) {
        StreamState.STREAMING -> if (s.viewers == 1) "Camera stream: 1 viewer" else "Camera stream: ${s.viewers} viewers"
        StreamState.ERROR -> "Camera stream: ${s.detail}"
        StreamState.READY -> "Camera stream is on"
        else -> "Camera stream: ${s.state.label}"
    }

    private fun notification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm?.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.notification_channel_service), NotificationManager.IMPORTANCE_MIN)
        )
        val open = PendingIntent.getActivity(
            this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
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

    private fun startInForeground() {
        val n = notification(text(stream.status.value))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            startForeground(NOTIFICATION_ID, n)
            return
        }
        val settings = (application as KioskApp).graph.settings.settings.value
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        if (settings.streamAudio && Permissions.granted(this, Manifest.permission.RECORD_AUDIO)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        try {
            startForeground(NOTIFICATION_ID, n, types)
        } catch (e: Exception) {
            // Newer Android versions refuse a camera service that is started while the app isn't on screen (after a
            // restart of the tablet). The stream then works whenever the kiosk is on screen, and fully once the
            // kiosk has been opened, which starts the service again.
            Log.w(TAG, "no camera service from the background: ${e.message}")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                runCatching { startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) }
            }
        }
    }

    companion object {
        private const val TAG = "StreamService"
        private const val CHANNEL = "service"
        private const val NOTIFICATION_ID = 2

        fun start(context: Context) {
            // Refused on newer Android versions while the app is in the background; the kiosk starts it when it shows.
            runCatching { ContextCompat.startForegroundService(context, Intent(context, StreamService::class.java)) }
                .onFailure { Log.w(TAG, "the stream service can't start now: ${it.message}") }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, StreamService::class.java))
        }
    }
}
