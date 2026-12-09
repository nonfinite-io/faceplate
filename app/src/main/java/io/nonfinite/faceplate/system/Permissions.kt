package io.nonfinite.faceplate.system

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

    /**
     * Android 17 (API 37) only lets an app that holds this talk to addresses on the home network: Home Assistant, the
     * MQTT broker, and the recorders that connect to the camera stream. Older versions don't know the permission and
     * need nothing. By name, so it also compiles against an SDK that hasn't got the constant.
     */
    const val ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    const val LOCAL_NETWORK_FROM_SDK = 37

    /** All runtime permissions to request on a device running [sdk]; the microphone only with wake on sound on. */
    fun wanted(sdk: Int, soundWake: Boolean = false): List<String> = buildList {
        add(Manifest.permission.CAMERA) // wake on movement, Home Assistant camera entity
        if (soundWake) add(Manifest.permission.RECORD_AUDIO) // wake on sound: loudness only
        if (sdk >= Build.VERSION_CODES.TIRAMISU) add(POST_NOTIFICATIONS)
        if (sdk >= LOCAL_NETWORK_FROM_SDK) add(ACCESS_LOCAL_NETWORK)
    }

    fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
