package io.nonfinite.faceplate.device

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import android.view.Surface
import java.net.Inet4Address
import java.net.NetworkInterface

/** Facts about the tablet for `deviceInfo`: battery, memory, storage, network. */
class DeviceFacts(private val context: Context) {
    data class Battery(
        val level: Int,
        val plugged: Boolean,
        val temperatureC: Double,
        /** charging, discharging, not_charging, full or unknown. */
        val state: String,
        /** ac, usb, wireless, dock or none. */
        val source: String,
        /** good, overheat, cold, dead, over_voltage, failure or unknown. */
        val health: String,
        /** Null when the tablet doesn't report it. */
        val volts: Double?,
        /** False when the tablet didn't report a level ([level] is 0 then). */
        val levelKnown: Boolean = true,
    )

    fun battery(): Battery {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val plugged = (intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val tenthsC = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else 0
        val pluggedType = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN) ?: BatteryManager.BATTERY_STATUS_UNKNOWN
        val health = intent?.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN) ?: BatteryManager.BATTERY_HEALTH_UNKNOWN
        val milliVolts = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        return Battery(
            percent, plugged, tenthsC / 10.0,
            state = batteryState(status),
            source = powerSource(pluggedType),
            health = batteryHealth(health),
            volts = if (milliVolts > 0) milliVolts / 1000.0 else null,
            levelKnown = level >= 0 && scale > 0,
        )
    }

    data class Wifi(val signalDbm: Int, val linkMbps: Int?)

    /**
     * The Wi-Fi link's signal and speed, or null when the tablet isn't on Wi-Fi. The network's name isn't read: it
     * would need the location permission. Deprecated from Android 12, but the replacement (a network callback) only
     * exists from there on and Fire OS is older.
     */
    @Suppress("DEPRECATION")
    fun wifi(): Wifi? = runCatching {
        val info = context.applicationContext.getSystemService(WifiManager::class.java)?.connectionInfo ?: return null
        val rssi = info.rssi
        // -127 is Android's "no reading"; anything at or above 0 dBm isn't a real signal either.
        if (info.networkId == -1 || rssi <= -127 || rssi >= 0) return null
        Wifi(rssi, info.linkSpeed.takeIf { it > 0 })
    }.getOrNull()

    /** Seconds since the tablet was started. */
    fun uptimeSeconds(): Long = SystemClock.elapsedRealtime() / 1000

    /** Seconds since the app's process was started. */
    fun appUptimeSeconds(): Long = ((SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()) / 1000).coerceAtLeast(0)

    /** How the screen is turned: landscape or portrait. */
    fun orientation(): String =
        if (context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) ORIENTATION_PORTRAIT else ORIENTATION_LANDSCAPE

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
        const val ORIENTATION_LANDSCAPE = "landscape"
        const val ORIENTATION_PORTRAIT = "portrait"
        val ORIENTATIONS = listOf(ORIENTATION_LANDSCAPE, ORIENTATION_PORTRAIT)
        val BATTERY_STATES = listOf("charging", "discharging", "not_charging", "full", "unknown")
        val POWER_SOURCES = listOf("ac", "usb", "wireless", "dock", "none")
        val BATTERY_HEALTHS = listOf("good", "overheat", "cold", "dead", "over_voltage", "failure", "unknown")

        /** `BatteryManager.EXTRA_STATUS` as one of [BATTERY_STATES]. */
        fun batteryState(status: Int): String = when (status) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "charging"
            BatteryManager.BATTERY_STATUS_DISCHARGING -> "discharging"
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "not_charging"
            BatteryManager.BATTERY_STATUS_FULL -> "full"
            else -> "unknown"
        }

        /** `BatteryManager.EXTRA_PLUGGED` as one of [POWER_SOURCES]. */
        fun powerSource(plugged: Int): String = when (plugged) {
            BatteryManager.BATTERY_PLUGGED_AC -> "ac"
            BatteryManager.BATTERY_PLUGGED_USB -> "usb"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
            PLUGGED_DOCK -> "dock"
            else -> "none"
        }

        /** `BatteryManager.EXTRA_HEALTH` as one of [BATTERY_HEALTHS]. */
        fun batteryHealth(health: Int): String = when (health) {
            BatteryManager.BATTERY_HEALTH_GOOD -> "good"
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "overheat"
            BatteryManager.BATTERY_HEALTH_COLD -> "cold"
            BatteryManager.BATTERY_HEALTH_DEAD -> "dead"
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "over_voltage"
            BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> "failure"
            else -> "unknown"
        }

        /** `BatteryManager.BATTERY_PLUGGED_DOCK`, which only has a name from Android 13. */
        private const val PLUGGED_DOCK = 8

        /** Display rotation as degrees (0, 90, 180, 270). */
        fun orientationDegrees(rotation: Int): Int = when (rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
    }
}
