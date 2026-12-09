package io.nonfinite.faceplate.system

import android.Manifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionsTest {
    @Test
    fun `Fire OS is only asked for the camera`() {
        assertEquals(listOf(Manifest.permission.CAMERA), Permissions.wanted(28))
        assertEquals(listOf(Manifest.permission.CAMERA), Permissions.wanted(30))
    }

    @Test
    fun `the microphone is asked for only with wake on sound`() {
        assertTrue(Manifest.permission.RECORD_AUDIO in Permissions.wanted(30, soundWake = true))
        assertFalse(Manifest.permission.RECORD_AUDIO in Permissions.wanted(37))
    }

    @Test
    fun `notifications are asked for from Android 13`() {
        assertFalse(Permissions.POST_NOTIFICATIONS in Permissions.wanted(32))
        assertTrue(Permissions.POST_NOTIFICATIONS in Permissions.wanted(33))
    }

    @Test
    fun `the local network is asked for from Android 17 and not before`() {
        assertFalse(Permissions.ACCESS_LOCAL_NETWORK in Permissions.wanted(36))
        assertTrue(Permissions.ACCESS_LOCAL_NETWORK in Permissions.wanted(37))
    }
}
