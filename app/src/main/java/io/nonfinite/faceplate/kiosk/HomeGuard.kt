package io.nonfinite.faceplate.kiosk

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import io.nonfinite.faceplate.KioskApp
import io.nonfinite.faceplate.ui.MainActivity

/**
 * The rules of the "return to the kiosk" service, as pure functions (unit-tested).
 *
 * Fire OS never lets another app be the home screen: it has no home-app chooser, its home settings page closes
 * itself, and the Home button always opens Amazon's launcher. What an app can do without adb is watch for that
 * launcher coming to the front and put itself back on top. That is what [HomeGuardService] does.
 */
object HomeGuard {
    /** Amazon's home screen on every Fire tablet; also matched when the launcher list can't be read. */
    const val FIRE_LAUNCHER = "com.amazon.firelauncher"

    /** Its HOME activity only shows before the tablet is unlocked after a restart; Settings itself must stay reachable. */
    private const val ANDROID_SETTINGS = "com.android.settings"

    /** At most one return per this long, so a launcher that redraws itself can't start a loop. */
    const val MIN_INTERVAL_MS = 1500L

    /**
     * Set when the kiosk was sent away on purpose (Exit app, or Home Assistant's "to background"): the service then
     * leaves the Fire home screen alone until the kiosk is opened again.
     */
    @Volatile var paused = false

    /** The packages that are a home screen, from the HOME activities Android lists ([own] and Settings left out). */
    fun homePackages(listed: Collection<String>, own: String): Set<String> =
        (listed + FIRE_LAUNCHER).filterNot { it == own || it == ANDROID_SETTINGS }.toSet()

    /** Whether the window that just came to the front ([eventPackage]) means the kiosk has to come back. */
    fun shouldReturn(
        kioskMode: Boolean,
        paused: Boolean,
        eventPackage: String?,
        homePackages: Set<String>,
        nowMs: Long,
        lastReturnMs: Long,
    ): Boolean = kioskMode && !paused && eventPackage != null && eventPackage in homePackages &&
        nowMs - lastReturnMs >= MIN_INTERVAL_MS

    /** Whether [service] is in Android's list of switched-on accessibility services ([enabledSetting], colon-separated). */
    fun isEnabled(enabledSetting: String?, service: ComponentName): Boolean =
        enabledSetting.orEmpty().split(':').any { ComponentName.unflattenFromString(it.trim()) == service }

    fun isEnabled(context: Context): Boolean = isEnabled(
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
        ComponentName(context, HomeGuardService::class.java),
    )
}

/**
 * An accessibility service with one job: in kiosk mode, when a home screen comes to the front, open the kiosk again.
 * Android starts it by itself after a restart, which also brings the kiosk up at boot. It reads nothing from the
 * screen (no window content), only which app's window was opened, and the Home key where Android passes it on.
 *
 * Switched on by hand under the tablet's Settings > Accessibility; an app can't switch it on itself.
 */
class HomeGuardService : AccessibilityService() {
    private var homePackages: Set<String> = setOf(HomeGuard.FIRE_LAUNCHER)
    private var lastReturn = 0L

    private val kioskMode: Boolean
        get() = (applicationContext as KioskApp).graph.settings.settings.value.kioskMode

    override fun onServiceConnected() {
        homePackages = HomeGuard.homePackages(listedHomePackages(), packageName)
        // After a restart (or right after being switched on): the kiosk comes up without anyone pressing anything.
        if (kioskMode && !HomeGuard.paused) openKiosk()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val now = SystemClock.elapsedRealtime()
        if (HomeGuard.shouldReturn(kioskMode, HomeGuard.paused, event.packageName?.toString(), homePackages, now, lastReturn)) {
            openKiosk()
        }
    }

    /**
     * Where Android hands the Home key to accessibility services (hardware keys; the on-screen button usually isn't),
     * it is taken here, so the Fire home screen doesn't even flash by.
     */
    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_HOME || !kioskMode || HomeGuard.paused) return false
        if (event.action == KeyEvent.ACTION_UP) openKiosk()
        return true
    }

    override fun onInterrupt() = Unit

    private fun openKiosk() {
        lastReturn = SystemClock.elapsedRealtime()
        runCatching {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { Log.w(TAG, "could not open the kiosk: ${it.message}") }
    }

    private fun listedHomePackages(): List<String> = runCatching {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        // The typed ResolveInfoFlags overload only exists from API 33; Fire OS 8 is API 30.
        @Suppress("DEPRECATION")
        packageManager.queryIntentActivities(home, 0).mapNotNull { it.activityInfo?.packageName }
    }.getOrDefault(emptyList())

    private companion object {
        const val TAG = "HomeGuard"
    }
}
