package io.nonfinite.faceplate.device

import android.os.BatteryManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PostureTest {
    private val g = 9.81

    @Test
    fun `tilt is the angle between the screen and a table top`() {
        assertEquals(0.0, Posture.tiltDegrees(0.0, 0.0, g)!!, 0.01) // flat, screen up
        assertEquals(90.0, Posture.tiltDegrees(0.0, g, 0.0)!!, 0.01) // upright on a wall
        assertEquals(90.0, Posture.tiltDegrees(g, 0.0, 0.0)!!, 0.01) // upright, turned
        assertEquals(180.0, Posture.tiltDegrees(0.0, 0.0, -g)!!, 0.01) // face down
        assertEquals(45.0, Posture.tiltDegrees(0.0, g, g)!!, 0.01)
        assertNull(Posture.tiltDegrees(0.0, 0.1, 0.1)) // free fall
    }

    @Test
    fun `a still tablet is not a bump, a knock is, once`() {
        val d = BumpDetector(thresholdMs2 = 1.5, retriggerMs = 2_000)
        assertNull(d.gravity)
        assertFalse(d.process(0.0, g, 0.0, 0))
        for (i in 1..20) assertFalse(d.process(0.02, g + 0.03, -0.02, i * 200L)) // sensor noise
        assertTrue(d.process(1.2, g + 1.5, 0.8, 5_000))
        assertFalse(d.process(-1.5, g - 1.2, 0.5, 5_200)) // still the same knock
        for (i in 0..20) d.process(0.0, g, 0.0, 5_400 + i * 200L)
        assertTrue(d.process(2.0, g, 2.0, 12_000))
        assertEquals(90.0, d.gravity!!.let { (x, y, z) -> Posture.tiltDegrees(x, y, z)!! }, 5.0)
    }

    @Test
    fun `a slow change of posture is followed without a bump`() {
        val d = BumpDetector()
        d.process(0.0, g, 0.0, 0)
        var t = 0L
        // From upright to lying flat over a minute.
        for (i in 1..300) {
            t += 200
            val a = Math.toRadians(90.0 - i * 0.3)
            assertFalse(d.process(0.0, g * Math.sin(a), g * Math.cos(a), t))
        }
        assertEquals(0.0, d.gravity!!.let { (x, y, z) -> Posture.tiltDegrees(x, y, z)!! }, 2.0)
    }

    @Test
    fun `battery extras become words`() {
        assertEquals("charging", DeviceFacts.batteryState(BatteryManager.BATTERY_STATUS_CHARGING))
        assertEquals("full", DeviceFacts.batteryState(BatteryManager.BATTERY_STATUS_FULL))
        assertEquals("unknown", DeviceFacts.batteryState(-5))
        assertEquals("ac", DeviceFacts.powerSource(BatteryManager.BATTERY_PLUGGED_AC))
        assertEquals("usb", DeviceFacts.powerSource(BatteryManager.BATTERY_PLUGGED_USB))
        assertEquals("none", DeviceFacts.powerSource(0))
        assertEquals("good", DeviceFacts.batteryHealth(BatteryManager.BATTERY_HEALTH_GOOD))
        assertEquals("overheat", DeviceFacts.batteryHealth(BatteryManager.BATTERY_HEALTH_OVERHEAT))
        // Every word is one of the options Home Assistant is told about.
        for (i in -1..10) {
            assertTrue(DeviceFacts.batteryState(i) in DeviceFacts.BATTERY_STATES)
            assertTrue(DeviceFacts.powerSource(i) in DeviceFacts.POWER_SOURCES)
            assertTrue(DeviceFacts.batteryHealth(i) in DeviceFacts.BATTERY_HEALTHS)
        }
    }
}
