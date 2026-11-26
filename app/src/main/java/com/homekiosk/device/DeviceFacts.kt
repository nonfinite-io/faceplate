package com.homekiosk.device

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.view.Surface
import java.net.Inet4Address
import java.net.NetworkInterface

/** Facts about the tablet for `deviceInfo`: battery, memory, storage, network. */
class DeviceFacts(private val context: Context) {
    data class Battery(val level: Int, val plugged: Boolean, val temperatureC: Double)

    fun battery(): Battery {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val plugged = (intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val tenthsC = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else 0
        return Battery(percent, plugged, tenthsC / 10.0)
    }

    data class Memory(val freeBytes: Long, val totalBytes: Long)

    fun memory(): Memory {
        val info = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info)
        return Memory(info.availMem, info.totalMem)
    }

    fun storage(): Memory {
        val stat = StatFs(Environment.getDataDirectory().path)
        return Memory(stat.availableBytes, stat.totalBytes)
    }

    /** The tablet's IPv4 address on the home network, or "" when it has none. */
    fun ip4(): String {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val active = cm?.activeNetwork?.let { cm.getLinkProperties(it) }
        active?.linkAddresses?.firstOrNull { it.address is Inet4Address }?.let { return it.address.hostAddress ?: "" }
        // Fallback: any non-loopback IPv4 interface.
        return runCatching {
            NetworkInterface.getNetworkInterfaces().toList().asSequence()
                .flatMap { it.inetAddresses.toList().asSequence() }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { !it.isLoopbackAddress }?.hostAddress
        }.getOrNull() ?: ""
    }

    fun hostname(): String = runCatching { java.net.InetAddress.getLocalHost().hostName }.getOrNull() ?: Build.MODEL

    companion object {
        /** Display rotation as degrees (0, 90, 180, 270). */
        fun orientationDegrees(rotation: Int): Int = when (rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
    }
}
