package io.nonfinite.faceplate.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class StreamAuthTest {
    private val auth = StreamAuth("cam", "s3cret: pass")

    private fun basic(user: String, password: String) = "Basic " + Base64.getEncoder().encodeToString("$user:$password".toByteArray())

    private fun digest(user: String, password: String, method: String, uri: String, nonce: String): String {
        val ha1 = StreamAuth.md5("$user:${StreamAuth.REALM}:$password")
        val ha2 = StreamAuth.md5("$method:$uri")
        val response = StreamAuth.md5("$ha1:$nonce:$ha2")
        return "Digest username=\"$user\", realm=\"${StreamAuth.REALM}\", nonce=\"$nonce\", uri=\"$uri\", response=\"$response\""
    }

    @Test
    fun `basic login needs both parts right`() {
        assertTrue(auth.accepts(basic("cam", "s3cret: pass"), "DESCRIBE", "n"))
        assertFalse(auth.accepts(basic("cam", "wrong"), "DESCRIBE", "n"))
        assertFalse(auth.accepts(basic("other", "s3cret: pass"), "DESCRIBE", "n"))
        assertFalse(auth.accepts("Basic !!!", "DESCRIBE", "n"))
        assertFalse(auth.accepts(null, "DESCRIBE", "n"))
        assertFalse(auth.accepts("Bearer abc", "DESCRIBE", "n"))
    }

    @Test
    fun `digest login is tied to the nonce, the method and the password`() {
        val nonce = auth.newNonce()
        val uri = "rtsp://192.168.1.50:8554/live"
        assertTrue(auth.accepts(digest("cam", "s3cret: pass", "DESCRIBE", uri, nonce), "DESCRIBE", nonce))
        assertFalse(auth.accepts(digest("cam", "wrong", "DESCRIBE", uri, nonce), "DESCRIBE", nonce))
        assertFalse(auth.accepts(digest("cam", "s3cret: pass", "DESCRIBE", uri, nonce), "SETUP", nonce))
        assertFalse(auth.accepts(digest("cam", "s3cret: pass", "DESCRIBE", uri, "another"), "DESCRIBE", nonce))
        assertFalse(auth.accepts(digest("eve", "s3cret: pass", "DESCRIBE", uri, nonce), "DESCRIBE", nonce))
    }

    @Test
    fun `nobody logs in while no login is set`() {
        val open = StreamAuth("", "")
        assertFalse(open.accepts(basic("", ""), "DESCRIBE", "n"))
        assertFalse(StreamAuth("cam", "").accepts(basic("cam", ""), "DESCRIBE", "n"))
    }

    @Test
    fun `the challenge offers digest and basic`() {
        val c = auth.challenges("abc")
        assertTrue(c[0].startsWith("Digest ") && c[0].contains("nonce=\"abc\""))
        assertTrue(c[1].startsWith("Basic "))
        assertEquals(32, auth.newNonce().length)
    }

    @Test
    fun `digest parameters are read with and without quotes`() {
        val p = StreamAuth.parseParams("username=\"a b\", realm=\"R\", nonce=abc, uri=\"rtsp://h/x?y=1,2\", Response=\"ff\"")
        assertEquals("a b", p["username"])
        assertEquals("abc", p["nonce"])
        assertEquals("rtsp://h/x?y=1,2", p["uri"])
        assertEquals("ff", p["response"])
    }

    @Test
    fun `wrong logins lock an address out for a while`() {
        var now = 0L
        val throttle = LoginThrottle(maxFailures = 3, windowMs = 1000, now = { now })
        repeat(2) { throttle.failed("10.0.0.9") }
        assertFalse(throttle.blocked("10.0.0.9"))
        throttle.failed("10.0.0.9")
        assertTrue(throttle.blocked("10.0.0.9"))
        assertFalse(throttle.blocked("10.0.0.10"))
        now = 1500
        assertFalse(throttle.blocked("10.0.0.9"))
        repeat(2) { throttle.failed("10.0.0.9") }
        throttle.succeeded("10.0.0.9")
        throttle.failed("10.0.0.9")
        assertFalse(throttle.blocked("10.0.0.9"))
    }
}
