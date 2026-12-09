package io.nonfinite.faceplate.stream

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.security.MessageDigest
import java.util.Base64
import java.util.Calendar
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.xml.parsers.DocumentBuilderFactory

/** What the camera says about itself to a recorder that asks the ONVIF way. */
class OnvifInfo(
    /** Stays the same for this tablet: `urn:uuid:…`. */
    val uuid: String,
    val name: String,
    val manufacturer: String,
    val model: String,
    val firmware: String,
    val serial: String,
    val rtspPort: Int,
    val rtspPath: String,
    val httpPort: Int,
    val width: Int,
    val height: Int,
    val fps: Int,
    val bitrateKbps: Int,
    val audio: Boolean,
) {
    companion object {
        /** The same id every time for the same tablet. */
        fun uuidFor(deviceId: String): String = "urn:uuid:" + UUID.nameUUIDFromBytes("faceplate:$deviceId".toByteArray(Charsets.UTF_8))
    }
}

/** Small XML helpers shared by the two ONVIF halves. */
internal object OnvifXml {
    const val SOAP = "http://www.w3.org/2003/05/soap-envelope"

    /** Parses a SOAP message, or null when it isn't one. Document types are refused outright: nothing here needs them. */
    fun parse(bytes: ByteArray): Document? {
        val text = String(bytes, Charsets.UTF_8)
        if (text.contains("<!DOCTYPE", ignoreCase = true) || text.contains("<!ENTITY", ignoreCase = true)) return null
        return try {
            val factory = DocumentBuilderFactory.newInstance()
            factory.isNamespaceAware = true
            factory.newDocumentBuilder().apply { setErrorHandler(null) }.parse(ByteArrayInputStream(bytes))
        } catch (e: Exception) {
            null
        }
    }

    fun Element.children(): List<Element> {
        val out = ArrayList<Element>()
        var n: Node? = firstChild
        while (n != null) {
            if (n is Element) out.add(n)
            n = n.nextSibling
        }
        return out
    }

    fun Element.child(name: String): Element? = children().firstOrNull { it.name() == name }

    /** The name without its prefix, whatever the parser calls it. */
    fun Element.name(): String = localName ?: tagName.substringAfter(':')

    fun escape(text: String): String = buildString {
        for (c in text) when (c) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&apos;")
            else -> if (c >= ' ' || c == '\t') append(c)
        }
    }

    fun host(ip: String) = if (ip.contains(':')) "[$ip]" else ip
}

/**
 * The small part of ONVIF a video recorder needs to set the camera up by itself: who are you, which stream do you have,
 * and where is it. Answers SOAP requests on the camera's HTTP port (as [CameraHttpServer]'s `extra`), with the stream's
 * user name and password as a WS-UsernameToken. Compatible with ONVIF recorders; not a certified ONVIF device.
 *
 * Everything here only describes the stream. Nothing can be changed through it.
 */
class OnvifService(
    private val user: String,
    private val password: String,
    private val throttle: LoginThrottle,
    private val info: () -> OnvifInfo,
    private val log: (String) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
    /** Movement and sound for recorders that ask for trigger events; null = the camera offers none. */
    private val events: OnvifEvents? = null,
) {
    /** Answers an ONVIF request; null when the request isn't one (the pictures' own paths go on as before). */
    fun handle(request: HttpRequest): HttpResponse? {
        val path = request.path.substringBefore('?').trimEnd('/').lowercase()
        val eventPath = events != null && (path == EVENT_PATH || path.startsWith("$EVENT_PATH/"))
        if (path != DEVICE_PATH && path != MEDIA_PATH && !eventPath) return null
        if (request.method != "POST") return HttpResponse(405, "Method Not Allowed", "text/plain", "Only POST.".toByteArray())
        val envelope = OnvifXml.parse(request.body)?.documentElement
        val body = envelope?.let { with(OnvifXml) { it.child("Body") } }
        val action = body?.let { with(OnvifXml) { it.children().firstOrNull() } }
            ?: return fault("s:Sender", "ter:WellFormed", "Not a SOAP request.")
        val name = with(OnvifXml) { action.name() }
        val media = path == MEDIA_PATH || action.namespaceURI == MEDIA_NS
        if (name !in OPEN) {
            when (login(envelope)) {
                Login.OK -> throttle.succeeded(request.remoteAddress)
                Login.WRONG -> {
                    throttle.failed(request.remoteAddress)
                    log("wrong ONVIF login from ${request.remoteAddress}")
                    return fault("s:Sender", "ter:NotAuthorized", "The user name or password is wrong.")
                }
                Login.NONE -> return fault("s:Sender", "ter:NotAuthorized", "Login needed.")
            }
        }
        val i = info()
        val host = OnvifXml.host(request.localAddress.ifEmpty { request.headers["host"].orEmpty().substringBeforeLast(':') })
        val base = "http://$host:${i.httpPort}"
        if (events != null && name in EVENT_ACTIONS) return eventAnswer(events, name, action, envelope, path, base)
        val answer = when (name) {
            "GetSystemDateAndTime" -> dateAndTime()
            "GetCapabilities" -> capabilities(base)
            "GetServices" -> services(base)
            "GetServiceCapabilities" -> when {
                events != null && (eventPath || action.namespaceURI == EVENT_NS) -> EVENT_SERVICE_CAPABILITIES
                media -> MEDIA_SERVICE_CAPABILITIES
                else -> DEVICE_SERVICE_CAPABILITIES
            }
            "GetHostname" -> "<tds:GetHostnameResponse><tds:HostnameInformation><tt:FromDHCP>false</tt:FromDHCP><tt:Name>${hostname(i)}</tt:Name></tds:HostnameInformation></tds:GetHostnameResponse>"
            "GetDeviceInformation" -> "<tds:GetDeviceInformationResponse>" +
                "<tds:Manufacturer>${x(i.manufacturer)}</tds:Manufacturer><tds:Model>${x(i.model)}</tds:Model>" +
                "<tds:FirmwareVersion>${x(i.firmware)}</tds:FirmwareVersion><tds:SerialNumber>${x(i.serial)}</tds:SerialNumber>" +
                "<tds:HardwareId>${x(i.model)}</tds:HardwareId></tds:GetDeviceInformationResponse>"
            "GetScopes" -> "<tds:GetScopesResponse>" + scopes(i).joinToString("") { "<tds:Scopes><tt:ScopeDef>Fixed</tt:ScopeDef><tt:ScopeItem>${x(it)}</tt:ScopeItem></tds:Scopes>" } + "</tds:GetScopesResponse>"
            "GetProfiles" -> "<trt:GetProfilesResponse>${profile(i, "trt:Profiles")}</trt:GetProfilesResponse>"
            "GetProfile" -> "<trt:GetProfileResponse>${profile(i, "trt:Profile")}</trt:GetProfileResponse>"
            "GetVideoSources" -> "<trt:GetVideoSourcesResponse><trt:VideoSources token=\"$VIDEO_SOURCE\"><tt:Framerate>${i.fps}</tt:Framerate>" +
                "<tt:Resolution><tt:Width>${i.width}</tt:Width><tt:Height>${i.height}</tt:Height></tt:Resolution></trt:VideoSources></trt:GetVideoSourcesResponse>"
            "GetVideoSourceConfigurations" -> "<trt:GetVideoSourceConfigurationsResponse>${videoSource(i, "trt:Configurations")}</trt:GetVideoSourceConfigurationsResponse>"
            "GetVideoSourceConfiguration" -> "<trt:GetVideoSourceConfigurationResponse>${videoSource(i, "trt:Configuration")}</trt:GetVideoSourceConfigurationResponse>"
            "GetVideoEncoderConfigurations" -> "<trt:GetVideoEncoderConfigurationsResponse>${videoEncoder(i, "trt:Configurations")}</trt:GetVideoEncoderConfigurationsResponse>"
            "GetVideoEncoderConfiguration" -> "<trt:GetVideoEncoderConfigurationResponse>${videoEncoder(i, "trt:Configuration")}</trt:GetVideoEncoderConfigurationResponse>"
            "GetAudioSources" -> "<trt:GetAudioSourcesResponse>" + (if (i.audio) "<trt:AudioSources token=\"$AUDIO_SOURCE\"><tt:Channels>1</tt:Channels></trt:AudioSources>" else "") + "</trt:GetAudioSourcesResponse>"
            "GetAudioSourceConfigurations" -> "<trt:GetAudioSourceConfigurationsResponse>" + (if (i.audio) audioSource("trt:Configurations") else "") + "</trt:GetAudioSourceConfigurationsResponse>"
            "GetAudioEncoderConfigurations" -> "<trt:GetAudioEncoderConfigurationsResponse>" + (if (i.audio) audioEncoder("trt:Configurations") else "") + "</trt:GetAudioEncoderConfigurationsResponse>"
            "GetStreamUri" -> "<trt:GetStreamUriResponse>${mediaUri("rtsp://$host:${i.rtspPort}/${i.rtspPath.trim('/')}")}</trt:GetStreamUriResponse>"
            "GetSnapshotUri" -> "<trt:GetSnapshotUriResponse>${mediaUri("$base/snapshot.jpg")}</trt:GetSnapshotUriResponse>"
            else -> return fault("s:Receiver", "ter:ActionNotSupported", "$name is not supported.")
        }
        return soap(200, "OK", answer)
    }

    private enum class Login { OK, WRONG, NONE }

    /**
     * The WS-UsernameToken of a request: the password as a digest over a nonce and the time (what recorders send), or
     * in plain. The time isn't checked against the tablet's clock, which nothing sets on a network without internet;
     * a replayed request could only read what this service says about the stream, never the stream itself.
     */
    private fun login(envelope: Element): Login = with(OnvifXml) {
        val token = envelope.child("Header")?.child("Security")?.child("UsernameToken") ?: return Login.NONE
        if (user.isEmpty() || password.isEmpty()) return Login.WRONG
        val name = token.child("Username")?.textContent?.trim().orEmpty()
        val sent = token.child("Password") ?: return Login.WRONG
        val userOk = StreamAuth.same(name, user)
        val passwordOk = if (sent.getAttribute("Type").endsWith("#PasswordDigest")) {
            val nonce = runCatching { Base64.getMimeDecoder().decode(token.child("Nonce")?.textContent?.trim().orEmpty()) }.getOrNull() ?: return Login.WRONG
            val created = token.child("Created")?.textContent?.trim().orEmpty()
            val sha = MessageDigest.getInstance("SHA-1")
            sha.update(nonce)
            sha.update(created.toByteArray(Charsets.UTF_8))
            sha.update(password.toByteArray(Charsets.UTF_8))
            StreamAuth.same(sent.textContent.trim(), Base64.getEncoder().encodeToString(sha.digest()))
        } else {
            StreamAuth.same(sent.textContent, password)
        }
        if (userOk && passwordOk) Login.OK else Login.WRONG
    }

    private fun x(text: String) = OnvifXml.escape(text)

    private fun hostname(i: OnvifInfo) = i.name.filter { it.isLetterOrDigit() || it == '-' }.ifEmpty { "Faceplate" }

    private fun dateAndTime(): String {
        val c = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = now() }
        return "<tds:GetSystemDateAndTimeResponse><tds:SystemDateAndTime><tt:DateTimeType>Manual</tt:DateTimeType>" +
            "<tt:DaylightSavings>false</tt:DaylightSavings><tt:TimeZone><tt:TZ>UTC0</tt:TZ></tt:TimeZone><tt:UTCDateTime>" +
            "<tt:Time><tt:Hour>${c.get(Calendar.HOUR_OF_DAY)}</tt:Hour><tt:Minute>${c.get(Calendar.MINUTE)}</tt:Minute><tt:Second>${c.get(Calendar.SECOND)}</tt:Second></tt:Time>" +
            "<tt:Date><tt:Year>${c.get(Calendar.YEAR)}</tt:Year><tt:Month>${c.get(Calendar.MONTH) + 1}</tt:Month><tt:Day>${c.get(Calendar.DAY_OF_MONTH)}</tt:Day></tt:Date>" +
            "</tt:UTCDateTime></tds:SystemDateAndTime></tds:GetSystemDateAndTimeResponse>"
    }

    private fun capabilities(base: String) = "<tds:GetCapabilitiesResponse><tds:Capabilities>" +
        "<tt:Device><tt:XAddr>$base$DEVICE_PATH</tt:XAddr>" +
        "<tt:Network><tt:IPFilter>false</tt:IPFilter><tt:ZeroConfiguration>false</tt:ZeroConfiguration><tt:IPVersion6>false</tt:IPVersion6><tt:DynDNS>false</tt:DynDNS></tt:Network>" +
        "<tt:System><tt:DiscoveryResolve>false</tt:DiscoveryResolve><tt:DiscoveryBye>false</tt:DiscoveryBye><tt:RemoteDiscovery>false</tt:RemoteDiscovery>" +
        "<tt:SystemBackup>false</tt:SystemBackup><tt:SystemLogging>false</tt:SystemLogging><tt:FirmwareUpgrade>false</tt:FirmwareUpgrade>" +
        "<tt:SupportedVersions><tt:Major>2</tt:Major><tt:Minor>40</tt:Minor></tt:SupportedVersions></tt:System>" +
        "<tt:Security><tt:TLS1.1>false</tt:TLS1.1><tt:TLS1.2>false</tt:TLS1.2><tt:OnboardKeyGeneration>false</tt:OnboardKeyGeneration>" +
        "<tt:AccessPolicyConfig>false</tt:AccessPolicyConfig><tt:X.509Token>false</tt:X.509Token><tt:SAMLToken>false</tt:SAMLToken>" +
        "<tt:KerberosToken>false</tt:KerberosToken><tt:RELToken>false</tt:RELToken></tt:Security></tt:Device>" +
        (if (events != null) "<tt:Events><tt:XAddr>$base$EVENT_PATH</tt:XAddr><tt:WSSubscriptionPolicySupport>false</tt:WSSubscriptionPolicySupport>" +
            "<tt:WSPullPointSupport>true</tt:WSPullPointSupport><tt:WSPausableSubscriptionManagerInterfaceSupport>false</tt:WSPausableSubscriptionManagerInterfaceSupport></tt:Events>" else "") +
        "<tt:Media><tt:XAddr>$base$MEDIA_PATH</tt:XAddr><tt:StreamingCapabilities><tt:RTPMulticast>false</tt:RTPMulticast>" +
        "<tt:RTP_TCP>true</tt:RTP_TCP><tt:RTP_RTSP_TCP>true</tt:RTP_RTSP_TCP></tt:StreamingCapabilities></tt:Media>" +
        "</tds:Capabilities></tds:GetCapabilitiesResponse>"

    private fun services(base: String): String {
        fun service(ns: String, path: String) = "<tds:Service><tds:Namespace>$ns</tds:Namespace><tds:XAddr>$base$path</tds:XAddr>" +
            "<tds:Version><tt:Major>2</tt:Major><tt:Minor>40</tt:Minor></tds:Version></tds:Service>"
        return "<tds:GetServicesResponse>${service(DEVICE_NS, DEVICE_PATH)}${service(MEDIA_NS, MEDIA_PATH)}" +
            (if (events != null) service(EVENT_NS, EVENT_PATH) else "") + "</tds:GetServicesResponse>"
    }

    private fun profile(i: OnvifInfo, element: String) = "<$element token=\"$PROFILE\" fixed=\"true\"><tt:Name>Main</tt:Name>" +
        videoSource(i, "tt:VideoSourceConfiguration") + (if (i.audio) audioSource("tt:AudioSourceConfiguration") else "") +
        videoEncoder(i, "tt:VideoEncoderConfiguration") + (if (i.audio) audioEncoder("tt:AudioEncoderConfiguration") else "") + "</$element>"

    private fun videoSource(i: OnvifInfo, element: String) = "<$element token=\"video_source_config\"><tt:Name>Camera</tt:Name><tt:UseCount>1</tt:UseCount>" +
        "<tt:SourceToken>$VIDEO_SOURCE</tt:SourceToken><tt:Bounds x=\"0\" y=\"0\" width=\"${i.width}\" height=\"${i.height}\"/></$element>"

    private fun videoEncoder(i: OnvifInfo, element: String) = "<$element token=\"video_encoder_config\"><tt:Name>H264</tt:Name><tt:UseCount>1</tt:UseCount>" +
        "<tt:Encoding>H264</tt:Encoding><tt:Resolution><tt:Width>${i.width}</tt:Width><tt:Height>${i.height}</tt:Height></tt:Resolution><tt:Quality>5</tt:Quality>" +
        "<tt:RateControl><tt:FrameRateLimit>${i.fps}</tt:FrameRateLimit><tt:EncodingInterval>1</tt:EncodingInterval><tt:BitrateLimit>${i.bitrateKbps}</tt:BitrateLimit></tt:RateControl>" +
        "<tt:H264><tt:GovLength>${i.fps * 2}</tt:GovLength><tt:H264Profile>Baseline</tt:H264Profile></tt:H264>$NO_MULTICAST<tt:SessionTimeout>PT60S</tt:SessionTimeout></$element>"

    private fun audioSource(element: String) = "<$element token=\"audio_source_config\"><tt:Name>Microphone</tt:Name><tt:UseCount>1</tt:UseCount>" +
        "<tt:SourceToken>$AUDIO_SOURCE</tt:SourceToken></$element>"

    private fun audioEncoder(element: String) = "<$element token=\"audio_encoder_config\"><tt:Name>AAC</tt:Name><tt:UseCount>1</tt:UseCount>" +
        "<tt:Encoding>AAC</tt:Encoding><tt:Bitrate>32</tt:Bitrate><tt:SampleRate>16</tt:SampleRate>$NO_MULTICAST<tt:SessionTimeout>PT60S</tt:SessionTimeout></$element>"

    private fun mediaUri(uri: String) = "<trt:MediaUri><tt:Uri>${x(uri)}</tt:Uri><tt:InvalidAfterConnect>false</tt:InvalidAfterConnect>" +
        "<tt:InvalidAfterReboot>false</tt:InvalidAfterReboot><tt:Timeout>PT0S</tt:Timeout></trt:MediaUri>"

    // ---- trigger events (pull point) ---------------------------------------------------------------------------------

    private fun eventAnswer(events: OnvifEvents, name: String, action: Element, envelope: Element, path: String, base: String): HttpResponse = with(OnvifXml) {
        // The subscription is named by the address the request went to; some recorders only put it in the To header.
        val to = envelope.child("Header")?.child("To")?.textContent.orEmpty()
        val id = path.substringAfter("$EVENT_PATH/sub/", "").ifEmpty { to.substringAfter("$EVENT_PATH/sub/", "").substringBefore('?').trim().lowercase() }
        val gone = { fault("s:Sender", "ter:InvalidArgVal", "No such subscription (any more); subscribe again.") }
        when (name) {
            "GetEventProperties" -> soap(200, "OK", EVENT_PROPERTIES, "$EVENT_NS/EventPortType/GetEventPropertiesResponse")
            "CreatePullPointSubscription" -> {
                val lifetime = OnvifEvents.duration(action.child("InitialTerminationTime")?.textContent) ?: OnvifEvents.DEFAULT_LIFETIME_MS
                val created = events.subscribe(lifetime)
                    ?: return fault("s:Receiver", "ter:Action", "Too many subscriptions; try again in a minute.")
                soap(
                    200, "OK",
                    "<tev:CreatePullPointSubscriptionResponse><tev:SubscriptionReference><wsa:Address>$base$EVENT_PATH/sub/$created</wsa:Address></tev:SubscriptionReference>" +
                        "<wsnt:CurrentTime>${utc(now())}</wsnt:CurrentTime><wsnt:TerminationTime>${utc(events.expires(created) ?: now())}</wsnt:TerminationTime>" +
                        "</tev:CreatePullPointSubscriptionResponse>",
                    "$EVENT_NS/EventPortType/CreatePullPointSubscriptionResponse",
                )
            }
            "PullMessages" -> {
                val timeout = OnvifEvents.duration(action.child("Timeout")?.textContent) ?: 0L
                val limit = action.child("MessageLimit")?.textContent?.trim()?.toIntOrNull() ?: 16
                val pulled = events.pull(id, timeout, limit) ?: return gone()
                soap(
                    200, "OK",
                    "<tev:PullMessagesResponse><tev:CurrentTime>${utc(now())}</tev:CurrentTime><tev:TerminationTime>${utc(events.expires(id) ?: now())}</tev:TerminationTime>" +
                        pulled.joinToString("") { notification(it) } + "</tev:PullMessagesResponse>",
                    "$EVENT_NS/PullPointSubscription/PullMessagesResponse",
                )
            }
            "Renew" -> {
                val until = events.renew(id, OnvifEvents.duration(action.child("TerminationTime")?.textContent) ?: OnvifEvents.DEFAULT_LIFETIME_MS) ?: return gone()
                soap(
                    200, "OK", "<wsnt:RenewResponse><wsnt:TerminationTime>${utc(until)}</wsnt:TerminationTime><wsnt:CurrentTime>${utc(now())}</wsnt:CurrentTime></wsnt:RenewResponse>",
                    "http://docs.oasis-open.org/wsn/bw-2/SubscriptionManager/RenewResponse",
                )
            }
            "Unsubscribe" -> {
                events.unsubscribe(id)
                soap(200, "OK", "<wsnt:UnsubscribeResponse/>", "http://docs.oasis-open.org/wsn/bw-2/SubscriptionManager/UnsubscribeResponse")
            }
            else -> if (events.synchronize(id)) soap(200, "OK", "<tev:SetSynchronizationPointResponse/>", "$EVENT_NS/PullPointSubscription/SetSynchronizationPointResponse") else gone()
        }
    }

    /** One change as recorders know it. Movement goes out under both names in use, since recorders listen for one or the other. */
    private fun notification(e: OnvifEvents.Event): String {
        val operation = if (e.initial) "Initialized" else "Changed"
        fun message(topic: String, source: String, item: String) =
            "<wsnt:NotificationMessage><wsnt:Topic Dialect=\"$TOPIC_DIALECT\">$topic</wsnt:Topic><wsnt:Message>" +
                "<tt:Message UtcTime=\"${utc(e.timeMs)}\" PropertyOperation=\"$operation\"><tt:Source>$source</tt:Source>" +
                "<tt:Data><tt:SimpleItem Name=\"$item\" Value=\"${e.active}\"/></tt:Data></tt:Message></wsnt:Message></wsnt:NotificationMessage>"
        return when (e.kind) {
            OnvifEvents.Kind.MOTION ->
                message("tns1:RuleEngine/CellMotionDetector/Motion", RULE_SOURCE, "IsMotion") +
                    message("tns1:VideoSource/MotionAlarm", "<tt:SimpleItem Name=\"Source\" Value=\"$VIDEO_SOURCE\"/>", "State")
            OnvifEvents.Kind.SOUND -> message("tns1:AudioAnalytics/Audio/DetectedSound", AUDIO_RULE_SOURCE, "IsSoundDetected")
        }
    }

    private fun utc(ms: Long): String {
        val c = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = ms }
        fun two(field: Int, add: Int = 0) = (c.get(field) + add).toString().padStart(2, '0')
        return "${c.get(Calendar.YEAR)}-${two(Calendar.MONTH, 1)}-${two(Calendar.DAY_OF_MONTH)}T${two(Calendar.HOUR_OF_DAY)}:${two(Calendar.MINUTE)}:${two(Calendar.SECOND)}Z"
    }

    private fun fault(code: String, subcode: String, reason: String): HttpResponse = soap(
        if (code == "s:Sender") 400 else 500, if (code == "s:Sender") "Bad Request" else "Internal Server Error",
        "<s:Fault><s:Code><s:Value>$code</s:Value><s:Subcode><s:Value>$subcode</s:Value></s:Subcode></s:Code>" +
            "<s:Reason><s:Text xml:lang=\"en\">${x(reason)}</s:Text></s:Reason></s:Fault>",
    )

    private fun soap(code: Int, reason: String, body: String, action: String? = null) = HttpResponse(
        code, reason, "application/soap+xml; charset=utf-8",
        ("<?xml version=\"1.0\" encoding=\"UTF-8\"?><s:Envelope xmlns:s=\"${OnvifXml.SOAP}\" xmlns:tds=\"$DEVICE_NS\" xmlns:trt=\"$MEDIA_NS\" " +
            "xmlns:tt=\"$SCHEMA_NS\" xmlns:ter=\"http://www.onvif.org/ver10/error\" xmlns:tev=\"$EVENT_NS\" " +
            "xmlns:wsnt=\"http://docs.oasis-open.org/wsn/b-2\" xmlns:wstop=\"http://docs.oasis-open.org/wsn/t-1\" " +
            "xmlns:wsa=\"http://www.w3.org/2005/08/addressing\" xmlns:tns1=\"http://www.onvif.org/ver10/topics\" " +
            "xmlns:xs=\"http://www.w3.org/2001/XMLSchema\">" + (if (action != null) "<s:Header><wsa:Action>$action</wsa:Action></s:Header>" else "") +
            "<s:Body>$body</s:Body></s:Envelope>").toByteArray(Charsets.UTF_8),
    )

    companion object {
        const val DEVICE_PATH = "/onvif/device_service"
        const val MEDIA_PATH = "/onvif/media_service"
        const val EVENT_PATH = "/onvif/event_service"
        const val EVENT_NS = "http://www.onvif.org/ver10/events/wsdl"
        const val DEVICE_NS = "http://www.onvif.org/ver10/device/wsdl"
        const val MEDIA_NS = "http://www.onvif.org/ver10/media/wsdl"
        const val SCHEMA_NS = "http://www.onvif.org/ver10/schema"
        private const val PROFILE = "main"
        private const val VIDEO_SOURCE = "camera"
        private const val AUDIO_SOURCE = "microphone"

        /** What a recorder may ask before it logs in, as ONVIF has it: it needs the clock and the addresses first. */
        private val OPEN = setOf("GetSystemDateAndTime", "GetCapabilities", "GetServices", "GetServiceCapabilities", "GetHostname")

        private const val NO_MULTICAST = "<tt:Multicast><tt:Address><tt:Type>IPv4</tt:Type><tt:IPv4Address>0.0.0.0</tt:IPv4Address></tt:Address>" +
            "<tt:Port>0</tt:Port><tt:TTL>0</tt:TTL><tt:AutoStart>false</tt:AutoStart></tt:Multicast>"
        private const val DEVICE_SERVICE_CAPABILITIES = "<tds:GetServiceCapabilitiesResponse><tds:Capabilities><tds:Network/>" +
            "<tds:Security UsernameToken=\"true\"/><tds:System/></tds:Capabilities></tds:GetServiceCapabilitiesResponse>"
        private const val MEDIA_SERVICE_CAPABILITIES = "<trt:GetServiceCapabilitiesResponse><trt:Capabilities SnapshotUri=\"true\">" +
            "<trt:ProfileCapabilities MaximumNumberOfProfiles=\"1\"/><trt:StreamingCapabilities RTP_TCP=\"true\" RTP_RTSP_TCP=\"true\"/>" +
            "</trt:Capabilities></trt:GetServiceCapabilitiesResponse>"

        private val EVENT_ACTIONS = setOf("GetEventProperties", "CreatePullPointSubscription", "PullMessages", "Renew", "Unsubscribe", "SetSynchronizationPoint")
        private const val TOPIC_DIALECT = "http://www.onvif.org/ver10/tev/topicExpression/ConcreteSet"
        private const val RULE_SOURCE = "<tt:SimpleItem Name=\"VideoSourceConfigurationToken\" Value=\"video_source_config\"/>" +
            "<tt:SimpleItem Name=\"VideoAnalyticsConfigurationToken\" Value=\"analytics\"/><tt:SimpleItem Name=\"Rule\" Value=\"Movement\"/>"
        private const val AUDIO_RULE_SOURCE = "<tt:SimpleItem Name=\"AudioSourceConfigurationToken\" Value=\"audio_source_config\"/>" +
            "<tt:SimpleItem Name=\"AudioAnalyticsConfigurationToken\" Value=\"analytics\"/><tt:SimpleItem Name=\"Rule\" Value=\"Sound\"/>"
        private const val EVENT_SERVICE_CAPABILITIES = "<tev:GetServiceCapabilitiesResponse><tev:Capabilities WSSubscriptionPolicySupport=\"false\" " +
            "WSPullPointSupport=\"true\" WSPausableSubscriptionManagerInterfaceSupport=\"false\" MaxNotificationProducers=\"0\" " +
            "MaxPullPoints=\"${OnvifEvents.MAX_SUBSCRIPTIONS}\" PersistentNotificationStorage=\"false\"/></tev:GetServiceCapabilitiesResponse>"

        private fun topic(source: String, data: String) = "<tt:MessageDescription IsProperty=\"true\"><tt:Source>$source</tt:Source>" +
            "<tt:Data><tt:SimpleItemDescription Name=\"$data\" Type=\"xs:boolean\"/></tt:Data></tt:MessageDescription>"
        private const val RULE_DESCRIPTION = "<tt:SimpleItemDescription Name=\"VideoSourceConfigurationToken\" Type=\"tt:ReferenceToken\"/>" +
            "<tt:SimpleItemDescription Name=\"VideoAnalyticsConfigurationToken\" Type=\"tt:ReferenceToken\"/><tt:SimpleItemDescription Name=\"Rule\" Type=\"xs:string\"/>"
        private const val AUDIO_RULE_DESCRIPTION = "<tt:SimpleItemDescription Name=\"AudioSourceConfigurationToken\" Type=\"tt:ReferenceToken\"/>" +
            "<tt:SimpleItemDescription Name=\"AudioAnalyticsConfigurationToken\" Type=\"tt:ReferenceToken\"/><tt:SimpleItemDescription Name=\"Rule\" Type=\"xs:string\"/>"

        /** The kinds of events on offer, for a recorder that asks before it subscribes. */
        private val EVENT_PROPERTIES = "<tev:GetEventPropertiesResponse>" +
            "<tev:TopicNamespaceLocation>http://www.onvif.org/onvif/ver10/topics/topicns.xml</tev:TopicNamespaceLocation>" +
            "<wsnt:FixedTopicSet>true</wsnt:FixedTopicSet><wstop:TopicSet>" +
            "<tns1:RuleEngine><CellMotionDetector><Motion wstop:topic=\"true\">${topic(RULE_DESCRIPTION, "IsMotion")}</Motion></CellMotionDetector></tns1:RuleEngine>" +
            "<tns1:VideoSource><MotionAlarm wstop:topic=\"true\">" +
            "${topic("<tt:SimpleItemDescription Name=\"Source\" Type=\"tt:ReferenceToken\"/>", "State")}</MotionAlarm></tns1:VideoSource>" +
            "<tns1:AudioAnalytics><Audio><DetectedSound wstop:topic=\"true\">${topic(AUDIO_RULE_DESCRIPTION, "IsSoundDetected")}</DetectedSound></Audio></tns1:AudioAnalytics>" +
            "</wstop:TopicSet><wsnt:TopicExpressionDialect>$TOPIC_DIALECT</wsnt:TopicExpressionDialect>" +
            "<wsnt:TopicExpressionDialect>http://docs.oasis-open.org/wsn/t-1/TopicExpression/Concrete</wsnt:TopicExpressionDialect>" +
            "<tev:MessageContentFilterDialect>http://www.onvif.org/ver10/tev/messageContentFilter/ItemFilter</tev:MessageContentFilterDialect>" +
            "<tev:MessageContentSchemaLocation>http://www.onvif.org/onvif/ver10/schema/onvif.xsd</tev:MessageContentSchemaLocation>" +
            "</tev:GetEventPropertiesResponse>"

        /** How the camera describes itself to a search and to GetScopes. */
        fun scopes(i: OnvifInfo): List<String> = listOfNotNull(
            "onvif://www.onvif.org/type/video_encoder",
            if (i.audio) "onvif://www.onvif.org/type/audio_encoder" else null,
            "onvif://www.onvif.org/Profile/Streaming",
            "onvif://www.onvif.org/hardware/${scopeText(i.model)}",
            "onvif://www.onvif.org/name/${scopeText(i.name)}",
        )

        private fun scopeText(text: String): String = buildString {
            for (b in text.trim().toByteArray(Charsets.UTF_8)) {
                val c = (b.toInt() and 0xFF).toChar()
                if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-._") append(c) else append('%').append(StreamAuth.hex(byteArrayOf(b)).uppercase())
            }
        }.ifEmpty { "Faceplate" }
    }
}

/**
 * Lets recorders find the camera on the home network (WS-Discovery, the search ONVIF uses): listens for the search
 * that recorders send to everyone, and tells the one who asked where the camera's ONVIF address is. It only ever
 * answers a search; it announces nothing by itself.
 */
class OnvifDiscovery(private val info: () -> OnvifInfo, private val log: (String) -> Unit = {}) {
    @Volatile private var socket: MulticastSocket? = null
    @Volatile private var running = false
    private val messageNumber = AtomicInteger()
    private val instanceId = System.currentTimeMillis() / 1000

    fun start() {
        if (running) return
        val group = InetSocketAddress(InetAddress.getByName(GROUP), PORT)
        val s = MulticastSocket(PORT)
        var joined = 0
        for (nic in NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()) {
            val usable = runCatching { nic.isUp && !nic.isLoopback && nic.supportsMulticast() && nic.inetAddresses.toList().any { it.address.size == 4 } }.getOrDefault(false)
            if (usable && runCatching { s.joinGroup(group, nic) }.isSuccess) joined++
        }
        if (joined == 0) {
            s.close()
            throw java.io.IOException("no network to listen on")
        }
        socket = s
        running = true
        Thread({ listen(s) }, "onvif-discovery").apply { isDaemon = true }.start()
    }

    fun stop() {
        running = false
        runCatching { socket?.close() }
        socket = null
    }

    private fun listen(s: MulticastSocket) {
        val buffer = ByteArray(8192)
        while (running) {
            try {
                val packet = DatagramPacket(buffer, buffer.size)
                s.receive(packet)
                val local = localAddressToward(packet.address) ?: continue
                val answer = answer(packet.data.copyOf(packet.length), info(), local, UUID.randomUUID().toString(), instanceId, messageNumber.incrementAndGet()) ?: continue
                val bytes = answer.toByteArray(Charsets.UTF_8)
                s.send(DatagramPacket(bytes, bytes.size, packet.address, packet.port))
            } catch (e: java.io.IOException) {
                if (running) log("discovery: $e")
                if (s.isClosed) break
            } catch (e: Exception) {
                log("discovery: $e") // a stray exception in a thread would take the whole app down
            }
        }
    }

    /** The tablet's own address as the one who asked sees it. */
    private fun localAddressToward(peer: InetAddress): String? = runCatching {
        DatagramSocket().use {
            it.connect(peer, PORT)
            it.localAddress.hostAddress?.substringBefore('%')
        }
    }.getOrNull()?.takeIf { it.isNotEmpty() && it != "0.0.0.0" }

    companion object {
        const val GROUP = "239.255.255.250"
        const val PORT = 3702
        private const val ADDRESSING = "http://schemas.xmlsoap.org/ws/2004/08/addressing"
        private const val DISCOVERY = "http://schemas.xmlsoap.org/ws/2005/04/discovery"

        /** The answer to a search, or null when the packet isn't a search for a camera. */
        fun answer(packet: ByteArray, i: OnvifInfo, localAddress: String, messageId: String, instanceId: Long, messageNumber: Int): String? = with(OnvifXml) {
            val envelope = parse(packet)?.documentElement ?: return null
            val probe = envelope.child("Body")?.child("Probe") ?: return null
            val relatesTo = envelope.child("Header")?.child("MessageID")?.textContent?.trim().orEmpty()
            if (relatesTo.isEmpty()) return null
            val types = probe.child("Types")?.textContent?.trim().orEmpty()
            if (types.isNotEmpty() && types.split(Regex("\\s+")).none { it.substringAfter(':') in setOf("NetworkVideoTransmitter", "Device") }) return null
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?><s:Envelope xmlns:s=\"$SOAP\" xmlns:a=\"$ADDRESSING\" xmlns:d=\"$DISCOVERY\" " +
                "xmlns:dn=\"http://www.onvif.org/ver10/network/wsdl\" xmlns:tds=\"${OnvifService.DEVICE_NS}\"><s:Header>" +
                "<a:MessageID>urn:uuid:$messageId</a:MessageID><a:RelatesTo>${escape(relatesTo)}</a:RelatesTo>" +
                "<a:To>$ADDRESSING/role/anonymous</a:To><a:Action>$DISCOVERY/ProbeMatches</a:Action>" +
                "<d:AppSequence InstanceId=\"$instanceId\" MessageNumber=\"$messageNumber\"/></s:Header><s:Body><d:ProbeMatches><d:ProbeMatch>" +
                "<a:EndpointReference><a:Address>${escape(i.uuid)}</a:Address></a:EndpointReference>" +
                "<d:Types>dn:NetworkVideoTransmitter tds:Device</d:Types><d:Scopes>${escape(OnvifService.scopes(i).joinToString(" "))}</d:Scopes>" +
                "<d:XAddrs>http://${host(localAddress)}:${i.httpPort}${OnvifService.DEVICE_PATH}</d:XAddrs><d:MetadataVersion>1</d:MetadataVersion>" +
                "</d:ProbeMatch></d:ProbeMatches></s:Body></s:Envelope>"
        }
    }
}
