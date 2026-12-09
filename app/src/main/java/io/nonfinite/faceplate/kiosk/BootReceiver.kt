package io.nonfinite.faceplate.kiosk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.nonfinite.faceplate.KioskApp
import io.nonfinite.faceplate.service.KioskService
import io.nonfinite.faceplate.ui.MainActivity

/**
 * After a reboot (or an app update): brings the Home Assistant link back up and, in kiosk mode, the kiosk itself.
 * As the home screen Android already opens the app; this covers the case where it isn't the default yet.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val settings = (context.applicationContext as KioskApp).graph.settings.settings.value
        if (settings.mqttEnabled) KioskService.start(context)
        // An update (from Home Assistant, see update/Updater) closed the app: the dashboard comes back by itself.
        val updated = intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        if (!settings.kioskMode && !updated) return
        if (settings.kioskMode) {
            val kiosk = Kiosk(context)
            kiosk.apply(true)
            if (kiosk.isDefaultHome && !updated) return // Android opens us itself
        }
        // May be refused by the background-activity-start rules unless device owner / "display over other apps".
        runCatching {
            context.startActivity(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
        }
    }
}
