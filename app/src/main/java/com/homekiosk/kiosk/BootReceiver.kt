package com.homekiosk.kiosk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.homekiosk.KioskApp
import com.homekiosk.service.KioskService
import com.homekiosk.ui.MainActivity

/**
 * After a reboot (or an app update): brings the Home Assistant link back up and, in kiosk mode, the kiosk itself.
 * As the home screen Android already opens the app; this covers the case where it isn't the default yet.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val settings = (context.applicationContext as KioskApp).graph.settings.settings.value
        if (settings.mqttEnabled) KioskService.start(context)
        if (!settings.kioskMode) return
        val kiosk = Kiosk(context)
        kiosk.apply(true)
        if (kiosk.isDefaultHome && intent.action == Intent.ACTION_BOOT_COMPLETED) return // Android opens us itself
        // May be refused by the background-activity-start rules unless device owner / "display over other apps".
        runCatching {
            context.startActivity(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            )
        }
    }
}
