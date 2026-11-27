package com.homekiosk.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64

class OnvifTest {
    private val info = OnvifInfo(
        uuid = OnvifInfo.uuidFor("kitchen"), name = "Kitchen <tablet>", manufacturer = "Amazon", model = "KFMAWI", firmware = "0.4.0", serial = "kitchen",
        rtspPort = 8554, rtspPath = "live", httpPort = 8080, width = 1280, height = 720, fps = 15, bitrateKbps = 1500, audio = true,
    )
    private val throttle = LoginThrottle(maxFailures = 3)
    private var clock = 1_795_000_000_000L
    private val events = OnvifEvents(now = { clock }, motionHoldMs = 10_000, soundHoldMs = 5_000)
    private val service = OnvifService("cam", "secret pw", throttle, { info }, now = { clock }, events = events)

    private fun token(user: String, password: String, digest: Boolean = true): String {
        val nonce = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val created = "2026-11-27T03:00:00Z"
        val sent = if (digest) {
            val sha = MessageDigest.getInstance("SHA-1")
            sha.update(nonce + created.toByteArray() + password.toByteArray())
            Base64.getEncoder().encodeToString(sha.digest())
        } else {
            password
        }
        val type = if (digest) "PasswordDigest" else "PasswordText"
        return "<s:Header><wsse:Security xmlns:wsse=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd\" " +
            "xmlns:wsu=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd\"><wsse:UsernameToken>" +
            "<wsse:Username>$user</wsse:Username>" +
            "<wsse:Password Type=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#$type\">$sent</wsse:Password>" +
            "<wsse:Nonce>${Base64.getEncoder().encodeToString(nonce)}</wsse:Nonce><wsu:Created>$created</wsu:Created>" +
            "</wsse:UsernameToken></wsse:Security></s:Header>"
    }

    private fun ask(action: String, header: String = "", path: String = OnvifService.MEDIA_PATH, ns: String = OnvifService.MEDIA_NS, from: String = "192.168.40.9"): HttpResponse? {
        val body = "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\">$header<s:Body><$action xmlns=\"$ns\"/></s:Body></s:Envelope>"
        return service.handle(HttpRequest("POST", path, mapOf("host" to "tablet:8080"), body.toByteArray(), from, "192.168.40.20"))
    }

    private fun text(r: HttpResponse?) = String(r!!.body, Charsets.UTF_8)

    @Test
    fun `other addresses are left to the picture server`() {
        assertNull(service.handle(HttpRequest("GET", "/snapshot.jpg", emptyMap(), ByteArray(0), "a", "b")))
        assertEquals(405, service.handle(HttpRequest("GET", OnvifService.DEVICE_PATH, emptyMap(), ByteArray(0), "a", "b"))!!.code)
    }

    @Test
    fun `the clock and the addresses need no login`() {
        val time = ask("GetSystemDateAndTime", path = OnvifService.DEVICE_PATH, ns = OnvifService.DEVICE_NS)
        assertEquals(200, time!!.code)
        assertTrue(text(time).contains("<tt:Year>2026</tt:Year>"))
        val caps = text(ask("GetCapabilities", path = OnvifService.DEVICE_PATH, ns = OnvifService.DEVICE_NS))
        assertTrue(caps.contains("<tt:XAddr>http://192.168.40.20:8080/onvif/media_service</tt:XAddr>"))
        assertNotNull(OnvifXml.parse(caps.toByteArray()))
    }

    @Test
    fun `the stream's address needs the stream's login`() {
        val none = ask("GetStreamUri")
        assertEquals(400, none!!.code)
        assertTrue(text(none).contains("ter:NotAuthorized"))
        assertFalse(text(none).contains("rtsp://"))
        assertEquals(400, ask("GetStreamUri", token("cam", "wrong"))!!.code)
        assertEquals(400, ask("GetStreamUri", token("other", "secret pw"))!!.code)
        val ok = ask("GetStreamUri", token("cam", "secret pw"))
        assertEquals(200, ok!!.code)
        assertTrue(text(ok).contains("<tt:Uri>rtsp://192.168.40.20:8554/live</tt:Uri>"))
        assertFalse(text(ok).contains("secret"))
        assertTrue(text(ask("GetSnapshotUri", token("cam", "secret pw", digest = false))).contains("<tt:Uri>http://192.168.40.20:8080/snapshot.jpg</tt:Uri>"))
    }

    @Test
    fun `wrong logins lock the address out`() {
        repeat(3) { ask("GetProfiles", token("cam", "guess"), from = "10.0.0.66") }
        assertTrue(throttle.blocked("10.0.0.66"))
        assertFalse(throttle.blocked("192.168.40.9"))
    }

    @Test
    fun `the profile describes the stream and is well formed`() {
        val login = token("cam", "secret pw")
        val profiles = text(ask("GetProfiles", login))
        assertNotNull(OnvifXml.parse(profiles.toByteArray()))
        assertTrue(profiles.contains("<tt:Width>1280</tt:Width><tt:Height>720</tt:Height>"))
        assertTrue(profiles.contains("<tt:Encoding>H264</tt:Encoding>"))
        assertTrue(profiles.contains("<tt:Encoding>AAC</tt:Encoding>"))
        val device = text(ask("GetDeviceInformation", login, OnvifService.DEVICE_PATH, OnvifService.DEVICE_NS))
        assertTrue(device.contains("<tds:Model>KFMAWI</tds:Model>"))
        assertNotNull(OnvifXml.parse(text(ask("GetScopes", login, OnvifService.DEVICE_PATH, OnvifService.DEVICE_NS)).toByteArray()))
        val unknown = ask("SetVideoEncoderConfiguration", login)
        assertEquals(500, unknown!!.code)
        assertTrue(text(unknown).contains("ter:ActionNotSupported"))
    }

    @Test
    fun `document types are refused`() {
        val body = "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/hosts\">]><s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\"><s:Body><GetProfiles>&e;</GetProfiles></s:Body></s:Envelope>"
        val r = service.handle(HttpRequest("POST", OnvifService.MEDIA_PATH, emptyMap(), body.toByteArray(), "a", "b"))
        assertEquals(400, r!!.code)
        assertTrue(text(r).contains("ter:WellFormed"))
    }

    @Test
    fun `it answers on the pictures port`() {
        val server = CameraHttpServer(0, StreamAuth("cam", "secret pw"), throttle, { null }, extra = service::handle)
        server.start()
        try {
            val c = java.net.URI("http://127.0.0.1:${server.localPort}${OnvifService.DEVICE_PATH}").toURL().openConnection() as java.net.HttpURLConnection
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/soap+xml; charset=utf-8")
            c.outputStream.use {
                it.write("<s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\"><s:Body><GetServices xmlns=\"${OnvifService.DEVICE_NS}\"/></s:Body></s:Envelope>".toByteArray())
            }
            assertEquals(200, c.responseCode)
            assertTrue(c.contentType.startsWith("application/soap+xml"))
            assertTrue(String(c.inputStream.readBytes()).contains("http://127.0.0.1:8080/onvif/media_service"))
        } finally {
            server.stop()
        }
    }

    private fun event(body: String, path: String = OnvifService.EVENT_PATH, login: Boolean = true): HttpResponse? {
        val xml = "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\" xmlns:tev=\"${OnvifService.EVENT_NS}\" " +
            "xmlns:wsnt=\"http://docs.oasis-open.org/wsn/b-2\">${if (login) token("cam", "secret pw") else ""}<s:Body>$body</s:Body></s:Envelope>"
        return service.handle(HttpRequest("POST", path, emptyMap(), xml.toByteArray(), "192.168.40.9", "192.168.40.20"))
    }

    private fun subscribe(): String {
        val created = text(event("<tev:CreatePullPointSubscription><tev:InitialTerminationTime>PT2M</tev:InitialTerminationTime></tev:CreatePullPointSubscription>"))
        assertNotNull(OnvifXml.parse(created.toByteArray()))
        val address = Regex("<wsa:Address>http://192\\.168\\.40\\.20:8080(/onvif/event_service/sub/[0-9a-f]+)</wsa:Address>").find(created)!!.groupValues[1]
        return address
    }

    private fun pull(path: String, timeout: String = "PT0S") =
        event("<tev:PullMessages><tev:Timeout>$timeout</tev:Timeout><tev:MessageLimit>10</tev:MessageLimit></tev:PullMessages>", path)

    @Test
    fun `the event service is announced and needs the login`() {
        val caps = text(ask("GetCapabilities", path = OnvifService.DEVICE_PATH, ns = OnvifService.DEVICE_NS))
        assertTrue(caps.contains("<tt:Events><tt:XAddr>http://192.168.40.20:8080/onvif/event_service</tt:XAddr>"))
        assertTrue(caps.contains("<tt:WSPullPointSupport>true</tt:WSPullPointSupport>"))
        assertTrue(text(ask("GetServices", path = OnvifService.DEVICE_PATH, ns = OnvifService.DEVICE_NS)).contains(OnvifService.EVENT_NS))
        assertEquals(400, event("<tev:CreatePullPointSubscription/>", login = false)!!.code)
        assertEquals(0, events.subscriptionCount)
        val properties = text(event("<tev:GetEventProperties/>"))
        assertNotNull(OnvifXml.parse(properties.toByteArray()))
        assertTrue(properties.contains("CellMotionDetector") && properties.contains("MotionAlarm") && properties.contains("DetectedSound"))
        assertTrue(text(ask("GetServiceCapabilities", path = OnvifService.EVENT_PATH, ns = OnvifService.EVENT_NS)).contains("WSPullPointSupport=\"true\""))
        // Without events, the camera doesn't offer the service at all.
        val plain = OnvifService("cam", "secret pw", throttle, { info })
        assertNull(plain.handle(HttpRequest("POST", OnvifService.EVENT_PATH, emptyMap(), ByteArray(0), "a", "b")))
    }

    @Test
    fun `a recorder is told how things stand, then every change`() {
        val sub = subscribe()
        val first = text(pull(sub))
        assertNotNull(OnvifXml.parse(first.toByteArray()))
        assertEquals(3, Regex("PropertyOperation=\"Initialized\"").findAll(first).count()) // movement under both names, and sound
        assertTrue(first.contains("<tt:SimpleItem Name=\"IsMotion\" Value=\"false\"/>"))
        assertFalse(text(pull(sub)).contains("NotificationMessage")) // nothing new

        events.motion()
        clock += 3_000
        events.motion() // still the same movement
        val moved = text(pull(sub))
        assertEquals(2, Regex("PropertyOperation=\"Changed\"").findAll(moved).count())
        assertTrue(moved.contains("tns1:RuleEngine/CellMotionDetector/Motion") && moved.contains("<tt:SimpleItem Name=\"IsMotion\" Value=\"true\"/>"))
        assertTrue(moved.contains("tns1:VideoSource/MotionAlarm") && moved.contains("<tt:SimpleItem Name=\"State\" Value=\"true\"/>"))

        events.sound()
        clock += 6_000
        events.tick() // the sound is over, the movement not yet
        val heard = text(pull(sub))
        assertTrue(heard.contains("<tt:SimpleItem Name=\"IsSoundDetected\" Value=\"true\"/>"))
        assertTrue(heard.contains("<tt:SimpleItem Name=\"IsSoundDetected\" Value=\"false\"/>"))
        assertFalse(heard.contains("IsMotion"))
        clock += 5_000
        events.tick()
        assertTrue(text(pull(sub)).contains("<tt:SimpleItem Name=\"IsMotion\" Value=\"false\"/>"))
    }

    @Test
    fun `a waiting recorder is answered as soon as something moves`() {
        val sub = subscribe()
        pull(sub)
        Thread {
            Thread.sleep(200)
            events.motion()
        }.start()
        val started = System.nanoTime()
        val answer = text(pull(sub, "PT20S"))
        assertTrue(answer.contains("Value=\"true\""))
        assertTrue((System.nanoTime() - started) / 1_000_000 < 10_000)
    }

    @Test
    fun `subscriptions can be renewed, resynchronized and ended, and end by themselves`() {
        val sub = subscribe()
        pull(sub)
        assertTrue(text(event("<wsnt:Renew><wsnt:TerminationTime>PT5M</wsnt:TerminationTime></wsnt:Renew>", sub)).contains("<wsnt:TerminationTime>"))
        assertEquals(200, event("<tev:SetSynchronizationPoint/>", sub)!!.code)
        assertTrue(text(pull(sub)).contains("Initialized"))
        assertEquals(200, event("<wsnt:Unsubscribe/>", sub)!!.code)
        assertEquals(400, pull(sub)!!.code)
        assertEquals(0, events.subscriptionCount)

        val forgotten = subscribe()
        clock += 3_600_000
        events.tick()
        assertEquals(400, pull(forgotten)!!.code)
        repeat(OnvifEvents.MAX_SUBSCRIPTIONS) { subscribe() }
        assertEquals(500, event("<tev:CreatePullPointSubscription/>")!!.code)
    }

    @Test
    fun `durations are read as recorders write them`() {
        assertEquals(60_000L, OnvifEvents.duration("PT60S"))
        assertEquals(90_000L, OnvifEvents.duration("PT1M30S"))
        assertEquals(3_600_000L, OnvifEvents.duration("PT1H"))
        assertEquals(1_000L, OnvifEvents.duration("PT1.5S"))
        assertNull(OnvifEvents.duration("2026-11-27T03:00:00Z"))
        assertNull(OnvifEvents.duration("P"))
        assertNull(OnvifEvents.duration(null))
    }

    private fun probe(types: String) = ("<?xml version=\"1.0\"?><e:Envelope xmlns:e=\"http://www.w3.org/2003/05/soap-envelope\" " +
        "xmlns:w=\"http://schemas.xmlsoap.org/ws/2004/08/addressing\" xmlns:d=\"http://schemas.xmlsoap.org/ws/2005/04/discovery\" " +
        "xmlns:dn=\"http://www.onvif.org/ver10/network/wsdl\"><e:Header><w:MessageID>uuid:1234</w:MessageID>" +
        "<w:To>urn:schemas-xmlsoap-org:ws:2005:04:discovery</w:To><w:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action></e:Header>" +
        "<e:Body><d:Probe>$types</d:Probe></e:Body></e:Envelope>").toByteArray()

    @Test
    fun `a search for cameras is answered with the ONVIF address`() {
        val answer = OnvifDiscovery.answer(probe("<d:Types>dn:NetworkVideoTransmitter</d:Types>"), info, "192.168.40.20", "abcd", 1, 1)!!
        assertNotNull(OnvifXml.parse(answer.toByteArray()))
        assertTrue(answer.contains("<a:RelatesTo>uuid:1234</a:RelatesTo>"))
        assertTrue(answer.contains("<d:XAddrs>http://192.168.40.20:8080/onvif/device_service</d:XAddrs>"))
        assertTrue(answer.contains(info.uuid))
        assertTrue(answer.contains("onvif://www.onvif.org/name/Kitchen%20%3Ctablet%3E"))
        assertNotNull(OnvifDiscovery.answer(probe(""), info, "192.168.40.20", "abcd", 1, 2))
    }

    @Test
    fun `a search for something else gets no answer`() {
        assertNull(OnvifDiscovery.answer(probe("<d:Types>wsdp:Printer</d:Types>"), info, "192.168.40.20", "abcd", 1, 1))
        assertNull(OnvifDiscovery.answer("M-SEARCH * HTTP/1.1\r\n\r\n".toByteArray(), info, "192.168.40.20", "abcd", 1, 1))
        assertEquals(OnvifInfo.uuidFor("kitchen"), OnvifInfo.uuidFor("kitchen"))
    }
}
