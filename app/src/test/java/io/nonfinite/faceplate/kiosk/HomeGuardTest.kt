package io.nonfinite.faceplate.kiosk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeGuardTest {
    private val homes = setOf(HomeGuard.FIRE_LAUNCHER)

    private fun returns(
        kioskMode: Boolean = true,
        paused: Boolean = false,
        pkg: String? = HomeGuard.FIRE_LAUNCHER,
        now: Long = 10_000,
        last: Long = 0,
    ) = HomeGuard.shouldReturn(kioskMode, paused, pkg, homes, now, last)

    @Test fun `the Fire home screen brings the kiosk back`() = assertTrue(returns())

    @Test fun `not outside kiosk mode`() = assertFalse(returns(kioskMode = false))

    @Test fun `not after Exit app`() = assertFalse(returns(paused = true))

    @Test fun `other apps and the tablet's Settings are left alone`() {
        assertFalse(returns(pkg = "com.android.settings"))
        assertFalse(returns(pkg = "com.amazon.silk"))
        assertFalse(returns(pkg = null))
    }

    @Test fun `no second return right after the first`() {
        assertFalse(returns(now = 10_000, last = 9_000))
        assertTrue(returns(now = 10_000, last = 10_000 - HomeGuard.MIN_INTERVAL_MS))
    }

    @Test fun `home packages leave out the app itself and Settings and always hold the Fire launcher`() {
        assertEquals(
            setOf(HomeGuard.FIRE_LAUNCHER, "com.other.launcher"),
            HomeGuard.homePackages(listOf("io.nonfinite.faceplate", "com.android.settings", "com.other.launcher"), "io.nonfinite.faceplate"),
        )
        assertEquals(setOf(HomeGuard.FIRE_LAUNCHER), HomeGuard.homePackages(emptyList(), "io.nonfinite.faceplate"))
    }
}
