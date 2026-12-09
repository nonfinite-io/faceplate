package io.nonfinite.faceplate.stream

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Socket
import java.util.Base64

class CameraHttpServerTest {
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2, 3, 0xFF.toByte(), 0xD9.toByte())
    @Volatile private var picture: Picture? = Picture(1, jpeg)
    private val auth = StreamAuth("cam", "pw")
    private val server = CameraHttpServer(0, auth, LoginThrottle(), { picture })
    private val basic = "Authorization: Basic " + Base64.getEncoder().encodeToString("cam:pw".toByteArray())

    @After
    fun stop() = server.stop()

    private class Reply(val code: Int, val headers: Map<String, String>, val body: ByteArray)

    private fun get(path: String, vararg headers: String, method: String = "GET", readAll: Boolean = true): Reply {
        Socket("127.0.0.1", server.localPort).use { socket ->
            socket.soTimeout = 5000
            socket.getOutputStream().write(("$method $path HTTP/1.1\r\nHost: tablet\r\n" + headers.joinToString("") { "$it\r\n" } + "\r\n").toByteArray())
            socket.getOutputStream().flush()
            val input = socket.getInputStream()
            fun line(): String {
                val sb = StringBuilder()
                while (true) {
                    val b = input.read()
                    if (b < 0 || b == '\n'.code) return sb.toString().trimEnd('\r')
                    sb.append(b.toChar())
                }
            }
            val code = line().split(' ')[1].toInt()
            val map = HashMap<String, String>()
            while (true) {
                val l = line()
                if (l.isEmpty()) break
                map.merge(l.substringBefore(':').trim().lowercase(), l.substringAfter(':').trim()) { a, b -> "$a | $b" }
            }
            val body = if (readAll) input.readBytes() else ByteArray(200).let { it.copyOf(input.read(it).coerceAtLeast(0)) }
            return Reply(code, map, body)
        }
    }

    @Test
    fun `a picture needs the login`() {
        server.start()
        val refused = get("/snapshot.jpg")
        assertEquals(401, refused.code)
        assertTrue(refused.headers["www-authenticate"]!!.contains("Digest") && refused.headers["www-authenticate"]!!.contains("Basic"))
        assertEquals(401, get("/snapshot.jpg", "Authorization: Basic " + Base64.getEncoder().encodeToString("cam:no".toByteArray())).code)
        val ok = get("/snapshot.jpg", basic)
        assertEquals(200, ok.code)
        assertEquals("image/jpeg", ok.headers["content-type"])
        assertArrayEquals(jpeg, ok.body)
        assertEquals(200, get("/snapshot?cache=1", basic).code)
    }

    @Test
    fun `digest works across connections`() {
        server.start()
        val challenge = get("/snapshot.jpg").headers["www-authenticate"]!!
        val nonce = Regex("nonce=\"([^\"]+)\"").find(challenge)!!.groupValues[1]
        fun header(password: String, n: String): String {
            val ha1 = StreamAuth.md5("cam:${StreamAuth.REALM}:$password")
            val response = StreamAuth.md5("$ha1:$n:${StreamAuth.md5("GET:/snapshot.jpg")}")
            return "Authorization: Digest username=\"cam\", realm=\"${StreamAuth.REALM}\", nonce=\"$n\", uri=\"/snapshot.jpg\", response=\"$response\""
        }
        assertEquals(200, get("/snapshot.jpg", header("pw", nonce)).code)
        assertEquals(401, get("/snapshot.jpg", header("nope", nonce)).code)
        // A nonce this server never handed out isn't taken, however well it is signed.
        assertEquals(401, get("/snapshot.jpg", header("pw", "0-made-up")).code)
    }

    @Test
    fun `other requests are turned away`() {
        server.start()
        assertEquals(404, get("/", basic).code)
        assertEquals(404, get("/config", basic).code)
        assertEquals(405, get("/snapshot.jpg", basic, method = "POST").code)
        picture = null
        assertEquals(503, get("/snapshot.jpg", basic).code)
    }

    @Test
    fun `motion jpeg sends picture after picture`() {
        server.start()
        val r = get("/mjpeg", basic, readAll = false)
        assertEquals(200, r.code)
        assertTrue(r.headers["content-type"]!!.startsWith("multipart/x-mixed-replace"))
        assertTrue(String(r.body, Charsets.ISO_8859_1).contains("Content-Type: image/jpeg"))
    }

    @Test
    fun `an extra handler answers first`() {
        val extra = CameraHttpServer(0, auth, LoginThrottle(), { picture }, extra = { request ->
            if (request.path == "/hello") HttpResponse(200, "OK", "text/plain", "hi ${String(request.body)}".toByteArray()) else null
        })
        extra.start()
        try {
            Socket("127.0.0.1", extra.localPort).use { socket ->
                socket.getOutputStream().write("POST /hello HTTP/1.1\r\nContent-Length: 5\r\n\r\nthere".toByteArray())
                val text = String(socket.getInputStream().readBytes())
                assertTrue(text.startsWith("HTTP/1.1 200 OK"))
                assertTrue(text.endsWith("hi there"))
            }
        } finally {
            extra.stop()
        }
    }
}
