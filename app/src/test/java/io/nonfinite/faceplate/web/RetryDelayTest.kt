package io.nonfinite.faceplate.web

import org.junit.Assert.assertEquals
import org.junit.Test

class RetryDelayTest {
    @Test
    fun `retry delay doubles from 5 s and settles at a minute`() {
        assertEquals(5_000L, KioskWebView.retryDelayMs(1))
        assertEquals(10_000L, KioskWebView.retryDelayMs(2))
        assertEquals(20_000L, KioskWebView.retryDelayMs(3))
        assertEquals(40_000L, KioskWebView.retryDelayMs(4))
        assertEquals(60_000L, KioskWebView.retryDelayMs(5))
        assertEquals(60_000L, KioskWebView.retryDelayMs(50))
    }
}
