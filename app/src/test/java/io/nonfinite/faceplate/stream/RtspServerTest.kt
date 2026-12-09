package io.nonfinite.faceplate.stream

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.Socket
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

class RtspServerTest {
    private val sps = byteArrayOf(0x67, 0x42, 0xC0.toByte(), 0x1F, 1, 2, 3)
    private val pps = byteArrayOf(0x68, 0xCE.toByte(), 0x3C, 0x80.toByte())
    private val demands = CopyOnWriteArrayList<Boolean>()
    private val viewers = CopyOnWriteArrayList<Int>()
    @Volatile private var withAudio = true
    private val source = object : MediaSource {
        override fun onDemand(wanted: Boolean) { demands.add(wanted) }
        override fun videoParams(waitMs: Long) = VideoParams(sps, pps)
        override fun audioParams() = if (withAudio) AudioParams(16_000, 1, Aac.config(16_000, 1)!!) else null
        override fun requestKeyFrame() = Unit
    }
    private val server = RtspServer(0, "live", StreamAuth("cam", "pw"), LoginThrottle(), source, onViewers = { viewers.add(it) })
    private val login = "Authorization: Basic " + Base64.getEncoder().encodeToString("cam:pw".toByteArray())

    @After
    fun stop() = server.stop()

    private class Reply(val status: String, val headers: Map<String, String>, val body: String) {
        val code: Int get() = status.split(' ')[1].toInt()
    }

    private class Client(port: Int) : AutoCloseable {
        private val socket = Socket("127.0.0.1", port).also { it.soTimeout = 5000 }
        val input: InputStream = socket.getInputStream()
        private var cseq = 0

        fun send(method: String, url: String, vararg headers: String): Reply {
            val text = buildString {
                append("$method $url RTSP/1.0\r\nCSeq: ${++cseq}\r\n")
                for (h in headers) append(h).append("\r\n")
                append("\r\n")
            }
            socket.getOutputStream().write(text.toByteArray())
            socket.getOutputStream().flush()
            val status = line()
            val map = HashMap<String, String>()
            while (true) {
                val l = line()
                if (l.isEmpty()) break
                // Several WWW-Authenticate lines are kept, joined.
                map.merge(l.substringBefore(':').trim().lowercase(), l.substringAfter(':').trim()) { a, b -> "$a | $b" }
            }
            assertEquals(cseq.toString(), map["cseq"])
            val body = ByteArray(map["content-length"]?.toInt() ?: 0)
            var read = 0
            while (read < body.size) read += input.read(body, read, body.size - read)
            return Reply(status, map, String(body))
        }

        private fun line(): String {
            val sb = StringBuilder()
            while (true) {
                val b = input.read()
                check(b >= 0) { "connection closed" }
                if (b == '\n'.code) return sb.toString().trimEnd('\r')
                sb.append(b.toChar())
            }
        }

        /** One interleaved frame: channel and payload. */
        fun frame(): Pair<Int, ByteArray> {
            assertEquals('$'.code, input.read())
            val channel = input.read()
            val size = (input.read() shl 8) or input.read()
            val data = ByteArray(size)
            var read = 0
            while (read < size) read += input.read(data, read, size - read)
            return channel to data
        }

        override fun close() = socket.close()
    }

    private fun await(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 5000
        while (!condition()) {
            assertTrue(what, System.currentTimeMillis() < end)
            Thread.sleep(10)
        }
    }

    @Test
    fun `addresses are taken apart`() {
        val t = RtspServer.parseTarget("rtsp://192.168.1.50:8554/live/trackID=1")
        assertEquals("/live", t.path)
        assertEquals(1, t.track)
        assertEquals("rtsp://192.168.1.50:8554/live", t.base)
        assertEquals("/live", RtspServer.parseTarget("rtsp://user:pw@tablet:8554/live/?x=1").path)
        assertNull(RtspServer.parseTarget("rtsp://tablet:8554/live").track)
        assertEquals("/", RtspServer.parseTarget("rtsp://tablet:8554").path)
        assertEquals("/cams/kitchen", RtspServer.parseTarget("/cams/kitchen/").path)
        assertEquals("/live", RtspServer.normalizePath(" live/ "))
    }

    @Test
    fun `transports are chosen from what the player offers`() {
        val tcp = RtspServer.parseTransport("RTP/AVP/TCP;unicast;interleaved=2-3", 1)!!
        assertTrue(tcp.tcp)
        assertEquals(2 to 3, tcp.first to tcp.second)
        val udp = RtspServer.parseTransport("RTP/AVP;unicast;client_port=5000-5001", 0)!!
        assertFalse(udp.tcp)
        assertEquals(5000 to 5001, udp.first to udp.second)
        // Multicast isn't offered; the next choice is taken.
        assertTrue(RtspServer.parseTransport("RTP/AVP;multicast;port=1-2, RTP/AVP/TCP;unicast", 1)!!.let { it.tcp && it.first == 2 && it.second == 3 })
        assertNull(RtspServer.parseTransport("RTP/AVP;unicast", 0)) // UDP without the player's ports
        assertNull(RtspServer.parseTransport("RAW/RAW/UDP", 0))
        assertNull(RtspServer.parseTransport("", 0))
    }

    @Test
    fun `requests are read around a player's own data`() {
        val bytes = byteArrayOf('$'.code.toByte(), 1, 0, 3, 9, 9, 9) +
            "\r\nPLAY rtsp://h/live RTSP/1.0\r\nCSeq: 7\r\nContent-Length: 2\r\n\r\nxxOPTIONS * RTSP/1.0\r\ncseq:8\r\n\r\n".toByteArray()
        val input = ByteArrayInputStream(bytes)
        val play = RtspServer.readRequest(input)!!
        assertEquals("PLAY", play.method)
        assertEquals("rtsp://h/live", play.url)
        assertEquals("7", play.headers["cseq"])
        assertEquals("OPTIONS", RtspServer.readRequest(input)!!.method)
        assertNull(RtspServer.readRequest(input))
    }

    @Test
    fun `the description names the codecs and their parameters`() {
        val sdp = Sdp.build("192.168.1.50", 1, VideoParams(sps, pps), AudioParams(16_000, 1, byteArrayOf(0x14, 0x08)))
        assertTrue(sdp.contains("a=rtpmap:96 H264/90000\r\n"))
        assertTrue(sdp.contains("profile-level-id=42C01F"))
        assertTrue(sdp.contains("sprop-parameter-sets=" + Base64.getEncoder().encodeToString(sps) + "," + Base64.getEncoder().encodeToString(pps)))
        assertTrue(sdp.contains("a=rtpmap:97 MPEG4-GENERIC/16000/1\r\n"))
        assertTrue(sdp.contains("config=1408"))
        assertTrue(sdp.contains("a=control:trackID=0") && sdp.contains("a=control:trackID=1"))
        assertFalse(Sdp.build("192.168.1.50", 1, VideoParams(sps, pps), null).contains("m=audio"))
    }

    @Test
    fun `nothing but OPTIONS works without the login`() {
        server.start()
        Client(server.localPort).use { c ->
            val url = "rtsp://127.0.0.1:${server.localPort}/live"
            assertEquals(200, c.send("OPTIONS", url).code)
            for (method in listOf("DESCRIBE", "SETUP", "PLAY", "GET_PARAMETER")) {
                val r = c.send(method, url, "Transport: RTP/AVP/TCP;unicast;interleaved=0-1")
                assertEquals(method, 401, r.code)
                assertTrue(r.headers["www-authenticate"]!!.contains("Digest") && r.headers["www-authenticate"]!!.contains("Basic"))
            }
        }
        // Nobody logged in, so the camera's encoder was never asked for.
        assertTrue(demands.isEmpty())
    }

    @Test
    fun `a wrong password and a wrong path are turned away`() {
        server.start()
        Client(server.localPort).use { c ->
            val wrong = "Authorization: Basic " + Base64.getEncoder().encodeToString("cam:nope".toByteArray())
            assertEquals(401, c.send("DESCRIBE", "rtsp://127.0.0.1/live", wrong).code)
            assertEquals(404, c.send("DESCRIBE", "rtsp://127.0.0.1/other", login).code)
            assertEquals(404, c.send("DESCRIBE", "rtsp://127.0.0.1/", login).code)
            assertEquals(405, c.send("RECORD", "rtsp://127.0.0.1/live", login).code)
        }
    }

    @Test
    fun `a player logs in, sets up both tracks and gets the pictures and the sound`() {
        server.start()
        Client(server.localPort).use { c ->
            val url = "rtsp://127.0.0.1:${server.localPort}/live"
            val describe = c.send("DESCRIBE", url, login, "Accept: application/sdp")
            assertEquals(200, describe.code)
            assertEquals("application/sdp", describe.headers["content-type"])
            assertEquals("$url/", describe.headers["content-base"])
            assertTrue(describe.body.contains("m=video") && describe.body.contains("m=audio"))
            assertEquals(listOf(true), demands.toList())

            val video = c.send("SETUP", "$url/trackID=0", login, "Transport: RTP/AVP/TCP;unicast;interleaved=0-1")
            assertEquals(200, video.code)
            assertTrue(video.headers["transport"]!!.startsWith("RTP/AVP/TCP;unicast;interleaved=0-1"))
            val session = video.headers["session"]!!.substringBefore(';')
            val audio = c.send("SETUP", "$url/trackID=1", login, "Transport: RTP/AVP/TCP;unicast;interleaved=2-3", "Session: $session")
            assertEquals(200, audio.code)
            assertEquals(454, c.send("PLAY", url, login, "Session: someone-else").code)
            assertEquals(200, c.send("PLAY", url, login, "Session: $session").code)
            await("one viewer") { viewers.lastOrNull() == 1 }

            // A picture that isn't complete in itself is held back; the key frame starts the stream.
            val delta = byteArrayOf(0, 0, 0, 1, 0x41, 1, 2, 3)
            val key = byteArrayOf(0, 0, 0, 1, 0x65, 4, 5, 6, 7)
            val now = System.nanoTime() / 1000
            server.sendVideo(delta, 0, delta.size, now, false)
            server.sendVideo(key, 0, key.size, now, true)
            val aac = ByteArray(50) { it.toByte() }
            server.sendAudio(aac, 0, aac.size, now)

            val report = c.frame()
            assertEquals(1, report.first) // the video's RTCP channel
            assertEquals(200, report.second[1].toInt() and 0xFF)
            // The parameter sets travel in front of the key frame.
            val types = (1..3).map { c.frame() }.map { (channel, packet) ->
                assertEquals(0, channel)
                assertEquals(96, packet[1].toInt() and 0x7F)
                packet[RtpTrack.HEADER_SIZE].toInt() and 0x1F
            }
            assertEquals(listOf(H264.NAL_SPS, H264.NAL_PPS, H264.NAL_IDR), types)
            assertEquals(3, c.frame().first) // the audio's sender report
            val sound = c.frame()
            assertEquals(2, sound.first)
            assertEquals(97, sound.second[1].toInt() and 0x7F)
            assertEquals(RtpTrack.HEADER_SIZE + 4 + aac.size, sound.second.size)

            assertEquals(200, c.send("GET_PARAMETER", url, login, "Session: $session").code)
            assertEquals(200, c.send("TEARDOWN", url, login, "Session: $session").code)
        }
        await("nobody watching") { viewers.lastOrNull() == 0 }
        await("the encoder may stop") { demands.lastOrNull() == false }
    }

    @Test
    fun `a stream without sound has one track`() {
        withAudio = false
        server.start()
        Client(server.localPort).use { c ->
            val url = "rtsp://127.0.0.1:${server.localPort}/live"
            assertFalse(c.send("DESCRIBE", url, login).body.contains("m=audio"))
            assertEquals(404, c.send("SETUP", "$url/trackID=1", login, "Transport: RTP/AVP/TCP;unicast;interleaved=2-3").code)
            val udp = c.send("SETUP", "$url/trackID=0", login, "Transport: RTP/AVP;unicast;client_port=40000-40001")
            assertEquals(200, udp.code)
            assertNotNull(Regex("server_port=(\\d+)-(\\d+)").find(udp.headers["transport"]!!))
            assertEquals(461, c.send("SETUP", "$url/trackID=0", login, "Transport: RTP/AVP;multicast").code)
        }
    }

    @Test
    fun `too many wrong logins end the connection`() {
        server.start()
        Client(server.localPort).use { c ->
            val wrong = "Authorization: Basic " + Base64.getEncoder().encodeToString("cam:nope".toByteArray())
            repeat(5) { assertEquals(401, c.send("DESCRIBE", "rtsp://127.0.0.1/live", wrong).code) }
            assertEquals(-1, c.input.read())
        }
    }
}
