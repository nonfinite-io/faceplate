package io.nonfinite.faceplate.stream

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** What a player needs to know about the picture before the first frame: the encoder's parameter sets. */
class VideoParams(val sps: ByteArray, val pps: ByteArray)

/** The sound of the stream: AAC-LC at [sampleRate], described by its AudioSpecificConfig. */
class AudioParams(val sampleRate: Int, val channels: Int, val config: ByteArray)

/** Where the RTSP server gets its pictures and sound from. Called from the server's threads. */
interface MediaSource {
    /** Someone who logged in wants the stream ([wanted]), or the last one has left. */
    fun onDemand(wanted: Boolean)

    /** The encoder's parameter sets, waiting up to [waitMs] for it to start; null when it didn't. */
    fun videoParams(waitMs: Long): VideoParams?

    /** Null when the stream carries no sound. */
    fun audioParams(): AudioParams?

    /** A viewer joined or fell behind and needs a complete picture to start from. */
    fun requestKeyFrame()
}

/** One RTSP request: `DESCRIBE rtsp://tablet:8554/live RTSP/1.0` and its headers (names in lower case). */
class RtspRequest(val method: String, val url: String, val headers: Map<String, String>)

/** The stream description (SDP) a player gets for DESCRIBE. */
object Sdp {
    const val VIDEO_PAYLOAD = 96
    const val AUDIO_PAYLOAD = 97
    const val VIDEO_CLOCK = 90_000

    fun build(serverAddress: String, sessionId: Long, video: VideoParams, audio: AudioParams?): String {
        val family = if (serverAddress.contains(':')) "IP6" else "IP4"
        val any = if (family == "IP6") "::" else "0.0.0.0"
        val b64 = Base64.getEncoder()
        return buildString {
            append("v=0\r\n")
            append("o=- $sessionId 1 IN $family $serverAddress\r\n")
            append("s=faceplate\r\n")
            append("c=IN $family $any\r\n")
            append("t=0 0\r\n")
            append("a=control:*\r\n")
            append("a=range:npt=0-\r\n")
            append("m=video 0 RTP/AVP $VIDEO_PAYLOAD\r\n")
            append("a=rtpmap:$VIDEO_PAYLOAD H264/$VIDEO_CLOCK\r\n")
            append("a=fmtp:$VIDEO_PAYLOAD packetization-mode=1")
            // Bytes 1-3 of the SPS: profile, constraints, level.
            if (video.sps.size >= 4) append(";profile-level-id=").append(StreamAuth.hex(video.sps.copyOfRange(1, 4)).uppercase())
            append(";sprop-parameter-sets=").append(b64.encodeToString(video.sps)).append(',').append(b64.encodeToString(video.pps))
            append("\r\n")
            append("a=control:trackID=0\r\n")
            if (audio != null) {
                append("m=audio 0 RTP/AVP $AUDIO_PAYLOAD\r\n")
                append("a=rtpmap:$AUDIO_PAYLOAD MPEG4-GENERIC/${audio.sampleRate}/${audio.channels}\r\n")
                append("a=fmtp:$AUDIO_PAYLOAD streamtype=5;profile-level-id=1;mode=AAC-hbr;sizelength=13;indexlength=3;indexdeltalength=3;config=")
                append(StreamAuth.hex(audio.config)).append("\r\n")
                append("a=control:trackID=1\r\n")
            }
        }
    }
}

/**
 * A small RTSP 1.0 server for one live stream: H.264 video and, when there is any, AAC audio, over TCP (interleaved)
 * or UDP, for a handful of viewers on the home network. Every request except OPTIONS needs the login, the address
 * must name the configured path, and repeated wrong passwords lock an address out for a while.
 *
 * The encoders call [sendVideo] and [sendAudio]; each viewer has its own bounded queue and writer thread, so a slow
 * viewer loses pictures instead of holding up the encoder or the other viewers.
 */
class RtspServer(
    private val port: Int,
    path: String,
    private val auth: StreamAuth,
    private val throttle: LoginThrottle,
    private val source: MediaSource,
    /** Called with the number of viewers that are playing whenever it changes. */
    private val onViewers: (Int) -> Unit = {},
    private val log: (String) -> Unit = {},
    private val maxViewers: Int = MAX_VIEWERS,
    /** The media clock [sendVideo] and [sendAudio] stamp their frames with, in microseconds. */
    private val clockUs: () -> Long = { System.nanoTime() / 1000 },
) {
    private val path = normalizePath(path)
    private val random = SecureRandom()
    private val video = RtpTrack(Sdp.VIDEO_PAYLOAD, Sdp.VIDEO_CLOCK, random)
    @Volatile private var audio: RtpTrack? = null
    private val connections = CopyOnWriteArrayList<Connection>()
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var running = false
    private val demandLock = Any()
    private var demand = false
    private var viewerCount = 0

    /** The port the server listens on (the configured one, or the one the system picked for port 0). */
    val localPort: Int get() = serverSocket?.localPort ?: port

    /** Opens the port and starts accepting viewers. Throws when the port can't be opened (in use, not allowed). */
    @Throws(IOException::class)
    fun start() {
        if (running) return
        val s = ServerSocket()
        s.reuseAddress = true
        s.bind(InetSocketAddress(port))
        serverSocket = s
        running = true
        Thread({ acceptLoop(s) }, "rtsp-accept").apply { isDaemon = true }.start()
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        for (c in connections) c.close()
    }

    /**
     * One encoded picture (Annex B, as MediaCodec delivers it) taken at [timeUs] on the media clock. Called from the
     * video encoder's thread.
     */
    fun sendVideo(data: ByteArray, offset: Int, length: Int, timeUs: Long, keyFrame: Boolean) {
        if (connections.none { it.playing }) return
        val nals = H264.split(data, offset, length)
        if (nals.isEmpty()) return
        val key = keyFrame || nals.any { it.type(data) == H264.NAL_IDR }
        val timestamp = video.timestamp(timeUs)
        val packets = ArrayList<ByteArray>(length / H264.MAX_PAYLOAD + 4)
        if (key && nals.none { it.type(data) == H264.NAL_SPS }) {
            // A viewer that joins now starts decoding here, so the parameter sets travel with every key frame.
            source.videoParams(0)?.let { p ->
                H264.packetize(video, p.sps, H264.Nal(0, p.sps.size), timestamp, false, packets)
                H264.packetize(video, p.pps, H264.Nal(0, p.pps.size), timestamp, false, packets)
            }
        }
        for (i in nals.indices) H264.packetize(video, data, nals[i], timestamp, i == nals.lastIndex, packets)
        val now = clockUs()
        for (c in connections) c.offer(VIDEO_TRACK, packets, true, key, now) { video.senderReport(wallClockMs(timeUs, now), timestamp) }
    }

    /** One encoded AAC frame taken at [timeUs] on the media clock. Called from the audio encoder's thread. */
    fun sendAudio(data: ByteArray, offset: Int, length: Int, timeUs: Long) {
        val track = audio ?: return
        if (length <= 0 || length > MAX_AAC_FRAME || connections.none { it.playing }) return
        val timestamp = track.timestamp(timeUs)
        val packets = listOf(Aac.packet(track, data, offset, length, timestamp))
        val now = clockUs()
        for (c in connections) c.offer(AUDIO_TRACK, packets, false, false, now) { track.senderReport(wallClockMs(timeUs, now), timestamp) }
    }

    private fun wallClockMs(timeUs: Long, nowUs: Long): Long = System.currentTimeMillis() - (nowUs - timeUs) / 1000

    private fun acceptLoop(server: ServerSocket) {
        while (running) {
            val socket = try {
                server.accept()
            } catch (e: IOException) {
                break // closed by stop()
            }
            val address = socket.inetAddress?.hostAddress.orEmpty()
            if (connections.size >= MAX_CONNECTIONS || throttle.blocked(address)) {
                runCatching { socket.close() }
                continue
            }
            try {
                socket.tcpNoDelay = true
                socket.keepAlive = true
                socket.soTimeout = IDLE_TIMEOUT_MS
                val c = Connection(socket, address)
                connections.add(c)
                c.start()
            } catch (e: Exception) {
                runCatching { socket.close() }
            }
        }
    }

    /** The audio track, made when the first player asks for the stream description. */
    @Synchronized
    private fun audioTrack(params: AudioParams): RtpTrack {
        val existing = audio
        if (existing != null && existing.clockRate == params.sampleRate) return existing
        return RtpTrack(Sdp.AUDIO_PAYLOAD, params.sampleRate, random).also { audio = it }
    }

    private fun refresh() {
        val wanted: Boolean
        val changedDemand: Boolean
        val viewers: Int
        val changedViewers: Boolean
        synchronized(demandLock) {
            wanted = running && connections.any { it.interested }
            changedDemand = wanted != demand
            demand = wanted
            viewers = connections.count { it.playing }
            changedViewers = viewers != viewerCount
            viewerCount = viewers
        }
        if (changedDemand) source.onDemand(wanted)
        if (changedViewers) onViewers(viewers)
    }

    private sealed class Transport {
        class Tcp(val rtpChannel: Int, val rtcpChannel: Int) : Transport()
        class Udp(val rtp: DatagramSocket, val rtcp: DatagramSocket, val address: InetAddress, val rtpPort: Int, val rtcpPort: Int) : Transport()
    }

    private class Outgoing(val track: Int, val rtcp: Boolean, val bytes: ByteArray)

    private inner class Connection(private val socket: Socket, private val address: String) {
        private val nonce = auth.newNonce()
        private val sessionId = StreamAuth.hex(ByteArray(8).also { random.nextBytes(it) })
        private val input: InputStream = BufferedInputStream(socket.getInputStream())
        private val output = BufferedOutputStream(socket.getOutputStream(), 64 * 1024)
        private val writeLock = Any()
        private val queue = ArrayBlockingQueue<Outgoing>(QUEUE_PACKETS)
        private val transports = arrayOfNulls<Transport>(2)
        private val lastReportUs = LongArray(2)
        private var waitingForKeyFrame = true
        private var stalledSinceUs = 0L
        private var failures = 0
        @Volatile private var closed = false
        @Volatile var interested = false
            private set
        @Volatile var playing = false
            private set

        fun start() {
            Thread(::readLoop, "rtsp-$address").apply { isDaemon = true }.start()
            Thread(::writeLoop, "rtsp-send-$address").apply { isDaemon = true }.start()
        }

        fun close() {
            synchronized(this) {
                if (closed) return
                closed = true
            }
            playing = false
            interested = false
            runCatching { socket.close() }
            for (t in transports) if (t is Transport.Udp) {
                t.rtp.close()
                t.rtcp.close()
            }
            connections.remove(this)
            refresh()
        }

        /** Queues the packets of one frame for this viewer, or drops the frame when the viewer can't keep up. */
        @Synchronized
        fun offer(track: Int, packets: List<ByteArray>, isVideo: Boolean, keyFrame: Boolean, nowUs: Long, report: () -> ByteArray) {
            if (!playing || closed || transports[track] == null) return
            if (isVideo && waitingForKeyFrame) {
                if (!keyFrame) {
                    if (queue.size < QUEUE_PACKETS / 4) source.requestKeyFrame()
                    return
                }
                waitingForKeyFrame = false
            }
            if (queue.remainingCapacity() < packets.size + 1) {
                // A picture with a hole in it only smears; the viewer continues at the next complete one.
                if (isVideo) waitingForKeyFrame = true
                if (stalledSinceUs == 0L) {
                    stalledSinceUs = nowUs
                } else if (nowUs - stalledSinceUs > STALLED_US) {
                    log("$address takes no data any more, closing")
                    Thread({ close() }, "rtsp-close").apply { isDaemon = true }.start()
                }
                return
            }
            stalledSinceUs = 0L
            if (lastReportUs[track] == 0L || nowUs - lastReportUs[track] > REPORT_INTERVAL_US) {
                lastReportUs[track] = nowUs
                queue.offer(Outgoing(track, true, report()))
            }
            for (p in packets) queue.offer(Outgoing(track, false, p))
        }

        private fun writeLoop() {
            try {
                while (!closed) {
                    val o = queue.poll(1, TimeUnit.SECONDS) ?: continue
                    send(o)
                    if (queue.isEmpty()) synchronized(writeLock) { output.flush() }
                }
            } catch (e: IOException) {
                // the viewer is gone
            } catch (e: InterruptedException) {
                // shutting down
            } catch (e: Exception) {
                log("sending to $address failed: $e") // a stray exception in a thread would take the whole app down
            } finally {
                close()
            }
        }

        private fun send(o: Outgoing) {
            when (val t = transports[o.track] ?: return) {
                is Transport.Tcp -> synchronized(writeLock) {
                    output.write('$'.code)
                    output.write(if (o.rtcp) t.rtcpChannel else t.rtpChannel)
                    output.write(o.bytes.size shr 8)
                    output.write(o.bytes.size and 0xFF)
                    output.write(o.bytes)
                }
                is Transport.Udp -> try {
                    val via = if (o.rtcp) t.rtcp else t.rtp
                    via.send(DatagramPacket(o.bytes, o.bytes.size, t.address, if (o.rtcp) t.rtcpPort else t.rtpPort))
                } catch (e: IOException) {
                    // A lost datagram is a lost datagram; the control connection tells when the viewer is gone.
                }
            }
        }

        private fun readLoop() {
            try {
                while (!closed) {
                    val request = readRequest(input) ?: break
                    if (!handle(request)) break
                }
            } catch (e: SocketTimeoutException) {
                log("$address went quiet, closing")
            } catch (e: IOException) {
                // the viewer is gone
            } catch (e: Exception) {
                log("request from $address failed: $e")
            } finally {
                close()
            }
        }

        private fun respond(request: RtspRequest, code: Int, reason: String, headers: List<Pair<String, String>> = emptyList(), body: String? = null) {
            val bytes = body?.toByteArray(Charsets.UTF_8)
            val head = buildString {
                append("RTSP/1.0 $code $reason\r\n")
                request.headers["cseq"]?.let { append("CSeq: $it\r\n") }
                append("Server: faceplate\r\n")
                for ((name, value) in headers) append("$name: $value\r\n")
                if (bytes != null) append("Content-Length: ${bytes.size}\r\n")
                append("\r\n")
            }
            synchronized(writeLock) {
                output.write(head.toByteArray(Charsets.UTF_8))
                if (bytes != null) output.write(bytes)
                output.flush()
            }
        }

        private fun session() = "Session" to "$sessionId;timeout=$SESSION_TIMEOUT_SEC"

        /** Answers one request; false ends the connection. */
        private fun handle(request: RtspRequest): Boolean {
            if (request.method == "OPTIONS") {
                respond(request, 200, "OK", listOf("Public" to METHODS))
                return true
            }
            if (!auth.accepts(request.headers["authorization"], request.method, nonce)) {
                val tried = request.headers.containsKey("authorization")
                if (tried) {
                    throttle.failed(address)
                    failures++
                    log("wrong login from $address")
                    try {
                        Thread.sleep(FAILED_LOGIN_DELAY_MS)
                    } catch (e: InterruptedException) {
                        return false
                    }
                }
                respond(request, 401, "Unauthorized", auth.challenges(nonce).map { "WWW-Authenticate" to it })
                return failures < MAX_FAILURES_PER_CONNECTION && !throttle.blocked(address)
            }
            throttle.succeeded(address)
            val target = parseTarget(request.url)
            if (target.path != path) {
                respond(request, 404, "Not Found")
                return true
            }
            request.headers["session"]?.substringBefore(';')?.trim()?.let {
                if (it != sessionId) {
                    respond(request, 454, "Session Not Found")
                    return true
                }
            }
            when (request.method) {
                "DESCRIBE" -> describe(request, target)
                "SETUP" -> setup(request, target)
                "PLAY" -> play(request)
                "PAUSE" -> {
                    playing = false
                    refresh()
                    respond(request, 200, "OK", listOf(session()))
                }
                "GET_PARAMETER", "SET_PARAMETER" -> respond(request, 200, "OK", listOf(session()))
                "TEARDOWN" -> {
                    respond(request, 200, "OK", listOf(session()))
                    return false
                }
                else -> respond(request, 405, "Method Not Allowed", listOf("Allow" to METHODS))
            }
            return true
        }

        private fun wantStream() {
            if (interested) return
            interested = true
            refresh()
        }

        private fun describe(request: RtspRequest, target: Target) {
            wantStream()
            val videoParams = source.videoParams(PARAMS_WAIT_MS)
            if (videoParams == null) {
                respond(request, 503, "Service Unavailable")
                return
            }
            val audioParams = source.audioParams()?.also { audioTrack(it) }
            val server = socket.localAddress?.hostAddress?.substringBefore('%') ?: "0.0.0.0"
            val sdp = Sdp.build(server, (System.currentTimeMillis() / 1000), videoParams, audioParams)
            respond(request, 200, "OK", listOf("Content-Base" to "${target.base}/", "Content-Type" to "application/sdp"), sdp)
        }

        private fun setup(request: RtspRequest, target: Target) {
            wantStream()
            val track = target.track ?: VIDEO_TRACK
            val rtp = when (track) {
                VIDEO_TRACK -> video
                AUDIO_TRACK -> audio ?: source.audioParams()?.let { audioTrack(it) }
                else -> null
            }
            if (rtp == null) {
                respond(request, 404, "Not Found")
                return
            }
            if (transports.all { it == null } && connections.count { it !== this && it.hasTransport() } >= maxViewers) {
                respond(request, 453, "Not Enough Bandwidth")
                return
            }
            val wanted = parseTransport(request.headers["transport"].orEmpty(), track)
            if (wanted == null) {
                respond(request, 461, "Unsupported Transport")
                return
            }
            val ssrc = "%08X".format(rtp.ssrc)
            (transports[track] as? Transport.Udp)?.let {
                it.rtp.close()
                it.rtcp.close()
            }
            val header: String
            if (wanted.tcp) {
                transports[track] = Transport.Tcp(wanted.first, wanted.second)
                header = "RTP/AVP/TCP;unicast;interleaved=${wanted.first}-${wanted.second};ssrc=$ssrc;mode=\"PLAY\""
            } else {
                val pair = try {
                    udpPair()
                } catch (e: IOException) {
                    respond(request, 500, "Internal Server Error")
                    return
                }
                transports[track] = Transport.Udp(pair.first, pair.second, socket.inetAddress, wanted.first, wanted.second)
                header = "RTP/AVP;unicast;client_port=${wanted.first}-${wanted.second};server_port=${pair.first.localPort}-${pair.second.localPort};ssrc=$ssrc;mode=\"PLAY\""
            }
            respond(request, 200, "OK", listOf("Transport" to header, session(), "Cache-Control" to "no-cache"))
        }

        fun hasTransport(): Boolean = transports.any { it != null }

        private fun play(request: RtspRequest) {
            if (!hasTransport()) {
                respond(request, 455, "Method Not Valid in This State")
                return
            }
            // Over TCP the pictures themselves show the viewer is there; over UDP only its keep-alive requests do.
            socket.soTimeout = if (transports.any { it is Transport.Udp }) UDP_IDLE_TIMEOUT_MS else 0
            respond(request, 200, "OK", listOf(session(), "Range" to "npt=0.000-"))
            synchronized(this) {
                waitingForKeyFrame = true
                lastReportUs.fill(0L)
                stalledSinceUs = 0L
            }
            playing = true
            source.requestKeyFrame()
            refresh()
        }

        /** Two UDP ports next to each other, RTP on the even one, as players expect. */
        private fun udpPair(): Pair<DatagramSocket, DatagramSocket> {
            repeat(UDP_PORT_TRIES) {
                val base = UDP_PORT_BASE + random.nextInt(UDP_PORT_SPAN / 2) * 2
                val rtp = try {
                    DatagramSocket(base)
                } catch (e: IOException) {
                    return@repeat
                }
                val rtcp = try {
                    DatagramSocket(base + 1)
                } catch (e: IOException) {
                    rtp.close()
                    return@repeat
                }
                return rtp to rtcp
            }
            throw IOException("no free UDP ports")
        }
    }

    /** What a SETUP's Transport header asks for: TCP with two channel numbers, or UDP with the viewer's two ports. */
    class WantedTransport(val tcp: Boolean, val first: Int, val second: Int)

    /** The address of a request, taken apart: the stream's path, the track a SETUP names, and the address without the track. */
    class Target(val path: String, val track: Int?, val base: String)

    companion object {
        const val VIDEO_TRACK = 0
        const val AUDIO_TRACK = 1
        const val MAX_VIEWERS = 4
        private const val MAX_CONNECTIONS = 12
        private const val METHODS = "OPTIONS, DESCRIBE, SETUP, PLAY, PAUSE, TEARDOWN, GET_PARAMETER, SET_PARAMETER"
        private const val SESSION_TIMEOUT_SEC = 60
        /** A connection that hasn't started playing has this long between requests. */
        private const val IDLE_TIMEOUT_MS = 30_000
        private const val UDP_IDLE_TIMEOUT_MS = 130_000
        private const val PARAMS_WAIT_MS = 6_000L
        private const val FAILED_LOGIN_DELAY_MS = 500L
        private const val MAX_FAILURES_PER_CONNECTION = 5
        /** About two seconds of 720p video. */
        private const val QUEUE_PACKETS = 1024
        private const val STALLED_US = 20_000_000L
        private const val REPORT_INTERVAL_US = 5_000_000L
        private const val MAX_AAC_FRAME = 0x1FFF
        private const val MAX_LINE = 4096
        private const val MAX_HEADERS = 64
        private const val MAX_BODY = 64 * 1024
        private const val UDP_PORT_BASE = 20_000
        private const val UDP_PORT_SPAN = 10_000
        private const val UDP_PORT_TRIES = 32
        private val TRACK = Regex("/trackID=(\\d+)/?$")

        fun normalizePath(path: String): String = "/" + path.trim().trim('/')

        fun parseTarget(url: String): Target {
            var u = url.trim().substringBefore('?')
            val match = TRACK.find(u)
            val track = match?.groupValues?.get(1)?.toIntOrNull()
            if (match != null) u = u.removeRange(match.range)
            val base = u.trimEnd('/')
            val path = if (u.contains("://")) {
                val rest = u.substringAfter("://")
                if (rest.contains('/')) rest.substringAfter('/') else ""
            } else {
                u
            }
            return Target(normalizePath(path), track, base)
        }

        /** The first choice in a Transport header this server can do, or null. */
        fun parseTransport(header: String, track: Int): WantedTransport? {
            for (choice in header.split(',')) {
                val parts = choice.trim().split(';').map { it.trim() }
                val spec = parts.firstOrNull()?.uppercase() ?: continue
                if (parts.any { it.equals("multicast", ignoreCase = true) }) continue
                when (spec) {
                    "RTP/AVP/TCP" -> {
                        val channels = range(parts, "interleaved") ?: (2 * track to 2 * track + 1)
                        if (channels.first in 0..255 && channels.second in 0..255) return WantedTransport(true, channels.first, channels.second)
                    }
                    "RTP/AVP", "RTP/AVP/UDP" -> {
                        val ports = range(parts, "client_port") ?: continue
                        if (ports.first in 1..65_535 && ports.second in 1..65_535) return WantedTransport(false, ports.first, ports.second)
                    }
                }
            }
            return null
        }

        /** `name=5000-5001` (or `name=5000`, the second one following) among a transport's parameters. */
        private fun range(parts: List<String>, name: String): Pair<Int, Int>? {
            val value = parts.firstOrNull { it.startsWith("$name=", ignoreCase = true) }?.substringAfter('=') ?: return null
            val first = value.substringBefore('-').trim().toIntOrNull() ?: return null
            val second = if (value.contains('-')) value.substringAfter('-').trim().toIntOrNull() ?: return null else first + 1
            return first to second
        }

        /**
         * Reads the next request. Data a viewer sends on the same connection in between (its receiver reports, framed
         * with `$`) is skipped. Null at the end of the connection.
         */
        @Throws(IOException::class)
        fun readRequest(input: InputStream): RtspRequest? {
            while (true) {
                val first = input.read()
                if (first < 0) return null
                if (first == '$'.code) {
                    input.read()
                    val high = input.read()
                    val low = input.read()
                    if (low < 0) return null
                    skip(input, (high shl 8) or low)
                    continue
                }
                if (first == '\r'.code || first == '\n'.code) continue
                val line = readLine(input, first) ?: return null
                val parts = line.split(' ').filter { it.isNotEmpty() }
                if (parts.size < 3 || !parts[2].startsWith("RTSP/")) throw IOException("not an RTSP request")
                val headers = HashMap<String, String>()
                while (true) {
                    val h = readLine(input, -1) ?: return null
                    if (h.isEmpty()) break
                    if (headers.size >= MAX_HEADERS) throw IOException("too many headers")
                    val colon = h.indexOf(':')
                    if (colon > 0) headers[h.substring(0, colon).trim().lowercase()] = h.substring(colon + 1).trim()
                }
                val length = headers["content-length"]?.toIntOrNull() ?: 0
                if (length < 0 || length > MAX_BODY) throw IOException("body too large")
                skip(input, length)
                return RtspRequest(parts[0].uppercase(), parts[1], headers)
            }
        }

        private fun readLine(input: InputStream, first: Int): String? {
            val line = StringBuilder()
            if (first >= 0) line.append(first.toChar())
            while (true) {
                val b = input.read()
                if (b < 0) return null
                if (b == '\n'.code) break
                if (b != '\r'.code) line.append(b.toChar())
                if (line.length > MAX_LINE) throw IOException("line too long")
            }
            return line.toString()
        }

        private fun skip(input: InputStream, count: Int) {
            var left = count
            while (left > 0) {
                if (input.read() < 0) throw IOException("connection closed")
                left--
            }
        }
    }
}
