package com.homekiosk.system

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/** Runtime permissions the kiosk asks for. */
object Permissions {
    /**
     * The service notification needs this from Android 13; Fire OS 8 (API 30) has no such permission. InlinedApi:
     * only the permission's name; [wanted] adds it on 33+ only.
     */
    @SuppressLint("InlinedApi")
    const val POST_NOTIFICATIONS = Manifest.permission.POST_NOTIFICATIONS

    /** All runtime permissions to request on a device running [sdk]. */
    fun wanted(sdk: Int): List<String> = buildList {
        add(Manifest.permission.CAMERA) // wake on movement, Home Assistant camera entity
        if (sdk >= Build.VERSION_CODES.TIRAMISU) add(POST_NOTIFICATIONS)
    }

    fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
