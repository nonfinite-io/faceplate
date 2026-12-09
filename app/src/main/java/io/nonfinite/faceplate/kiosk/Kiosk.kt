package io.nonfinite.faceplate.kiosk

import android.app.Activity
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.core.net.toUri
import io.nonfinite.faceplate.R
import io.nonfinite.faceplate.system.Permissions

/**
 * Receiver that lets the app become device admin (Settings > Kiosk > Allow device admin: turns the display off) or
 * device owner (`adb shell dpm set-device-owner io.nonfinite.faceplate/.kiosk.KioskAdminReceiver`: the full kiosk lock).
 */
class KioskAdminReceiver : DeviceAdminReceiver()

/**
 * Kiosk mode = the app is the tablet's home screen, so Android starts it at boot and Home always returns to it.
 *
 * Three levels:
 * - **Plain app**: nothing special; Fire OS keeps its own launcher, and [HomeGuardService] (switched on once in the
 *   tablet's accessibility settings) brings the app back whenever that launcher shows.
 * - **Device admin** (one tap in Settings): the screen-off timer and Home Assistant's Screen switch can turn the
 *   display off (`lockNow`).
 * - **Device owner** (set via adb on a tablet with no accounts): the app becomes the home screen automatically, runs
 *   in lock-task mode (no status bar, home or recents), the lock screen is skipped, the screen stays on while
 *   charging, and `rebootDevice` works.
 */
class Kiosk(private val context: Context) {
    private val pm = context.packageManager
    private val dpm = context.getSystemService(DevicePolicyManager::class.java)
    val admin = ComponentName(context, KioskAdminReceiver::class.java)
    private val homeAlias = ComponentName(context, "${context.packageName}.KioskHome")

    val isDeviceOwner: Boolean get() = dpm?.isDeviceOwnerApp(context.packageName) == true
    val isDeviceAdmin: Boolean get() = dpm?.isAdminActive(admin) == true

    /** True when Android will open this app for the Home button and at boot. */
    val isDefaultHome: Boolean
        get() {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.resolveActivity(home, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
            } else {
                // The typed ResolveInfoFlags overload only exists from API 33; Fire OS 8 is API 30.
                @Suppress("DEPRECATION")
                pm.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
            }
            return resolved?.activityInfo?.packageName == context.packageName
        }

    /** Whether the app is registered as a home screen (the kiosk mode switch). */
    val isHomeEnabled: Boolean
        get() = pm.getComponentEnabledSetting(homeAlias) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    /** Whether the "return to the kiosk" accessibility service is switched on (see [HomeGuardService]). */
    val isHomeGuardEnabled: Boolean get() = HomeGuard.isEnabled(context)

    /** Fire OS: no other app can be the home screen there, see [HomeGuard]. */
    val isFireOs: Boolean get() = Build.MANUFACTURER.equals("Amazon", ignoreCase = true)

    /** Applies the kiosk policies for [enabled]. */
    fun apply(enabled: Boolean) {
        pm.setComponentEnabledSetting(
            homeAlias,
            if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
        if (!isDeviceOwner) return
        val dpm = dpm ?: return
        try {
            if (enabled) {
                dpm.setLockTaskPackages(admin, arrayOf(context.packageName))
                // Keep the power menu so the tablet can still be restarted/shut down.
                dpm.setLockTaskFeatures(admin, DevicePolicyManager.LOCK_TASK_FEATURE_GLOBAL_ACTIONS)
                Permissions.wanted(Build.VERSION.SDK_INT).forEach { permission ->
                    dpm.setPermissionGrantState(admin, context.packageName, permission,
                        DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED)
                }
                val homeFilter = IntentFilter(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    addCategory(Intent.CATEGORY_DEFAULT)
                }
                dpm.addPersistentPreferredActivity(admin, homeFilter, homeAlias)
                dpm.setKeyguardDisabled(admin, true) // only effective without a PIN/pattern
                dpm.setGlobalSetting(admin, Settings.Global.STAY_ON_WHILE_PLUGGED_IN, STAY_ON_ANY_CHARGER.toString())
            } else {
                dpm.clearPackagePersistentPreferredActivities(admin, context.packageName)
                dpm.setLockTaskPackages(admin, emptyArray())
                dpm.setKeyguardDisabled(admin, false)
                dpm.setGlobalSetting(admin, Settings.Global.STAY_ON_WHILE_PLUGGED_IN, "0")
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "device-owner policy refused: ${e.message}")
        }
    }

    /** Pins the app (only without prompts when device owner; then status bar, home and recents are blocked). */
    fun enterLockTask(activity: Activity) {
        if (isDeviceOwner && dpm?.isLockTaskPermitted(context.packageName) == true) {
            runCatching { activity.startLockTask() }
        }
    }

    fun exitLockTask(activity: Activity) {
        runCatching { activity.stopLockTask() }
    }

    /** Turns the display off right now. Needs device admin (force-lock); returns false otherwise. */
    fun lockNow(): Boolean {
        if (!isDeviceAdmin) return false
        return runCatching { dpm?.lockNow() }.isSuccess
    }

    /** Reboots the tablet. Only a device owner may; returns false otherwise. */
    fun reboot(): Boolean {
        if (!isDeviceOwner) return false
        return runCatching { dpm?.reboot(admin) }.isSuccess
    }

    /** The Wi-Fi MAC address; only a device owner may read it. */
    fun wifiMacAddress(): String? = if (isDeviceOwner) runCatching { dpm?.getWifiMacAddress(admin) }.getOrNull() else null

    /** Android's "activate device admin" screen for this app. */
    fun addDeviceAdminIntent(): Intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
        .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, admin)
        .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, context.getString(R.string.device_admin_description))

    fun removeDeviceAdmin() {
        runCatching { dpm?.removeActiveAdmin(admin) }
    }

    fun homeSettingsIntent(): Intent = Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** The tablet's accessibility settings, where "return to the kiosk" is switched on (Fire OS: under Services). */
    fun accessibilitySettingsIntent(): Intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun appDetailsIntent(): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun overlayPermissionIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${context.packageName}".toUri())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Android's "Install unknown apps" switch for this app: needed for updates unless device owner. */
    fun installSourcesIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Android leaves the app alone when idle ("unrestricted" battery use): it isn't paused and keeps its network. */
    val isBatteryUnrestricted: Boolean
        get() = runCatching {
            context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName)
        }.getOrNull() == true

    /**
     * Where battery use is set to unrestricted, best first; the caller opens the first one the tablet has. Android's
     * one-tap question closes at once without showing anything when the app is already unrestricted, and not every
     * Fire OS version has it, so the list of all apps and this app's own page follow.
     */
    fun batteryOptimizationIntents(): List<Intent> = listOf(
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${context.packageName}".toUri()),
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        appDetailsIntent(),
    ).map { it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }

    companion object {
        private const val TAG = "Kiosk"
        const val STAY_ON_ANY_CHARGER =
            BatteryManager.BATTERY_PLUGGED_AC or BatteryManager.BATTERY_PLUGGED_USB or BatteryManager.BATTERY_PLUGGED_WIRELESS
    }
}
