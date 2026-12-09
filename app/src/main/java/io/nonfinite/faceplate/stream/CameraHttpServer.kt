package io.nonfinite.faceplate.stream

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger

/** A camera picture as JPEG; [number] changes with every new picture. */
class Picture(val number: Long, val jpeg: ByteArray)

/** One HTTP request to the camera's web side. Header names are in lower case. */
class HttpRequest(val method: String, val path: String, val headers: Map<String, String>, val body: ByteArray, val remoteAddress: String, val localAddress: String)

class HttpResponse(val code: Int, val reason: String, val contentType: String, val body: ByteArray, val headers: List<Pair<String, String>> = emptyList())

/**
 * The camera's pictures over plain HTTP, for recorders that want a still picture or an MJPEG stream instead of (or next
 * to) RTSP: `/snapshot.jpg` and `/mjpeg`, behind the same login as the stream (Digest or Basic).
 *
 * [extra] gets every request first and may answer it itself (with its own way of logging in); null passes it on.
 */
class CameraHttpServer(
    private val port: Int,
    private val auth: StreamAuth,
    private val throttle: LoginThrottle,
    /** The newest picture, or null while the camera has none. */
    private val picture: () -> Picture?,
    private val log: (String) -> Unit = {},
    private val extra: ((HttpRequest) -> HttpResponse?)? = null,
) {
    private val random = SecureRandom()
    private val secret = StreamAuth.hex(ByteArray(16).also { random.nextBytes(it) })
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var running = false
    private val connections = AtomicInteger()
    private val mjpegViewers = AtomicInteger()

    val localPort: Int get() = serverSocket?.localPort ?: port

    @Throws(IOException::class)
    fun start() {
        if (running) return
        val s = ServerSocket()
        s.reuseAddress = true
        s.bind(InetSocketAddress(port))
        serverSocket = s
        running = true
        Thread({ acceptLoop(s) }, "camera-http-accept").apply { isDaemon = true }.start()
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    private fun acceptLoop(server: ServerSocket) {
        while (running) {
            val socket = try {
                server.accept()
            } catch (e: IOException) {
                break
            }
            if (connections.get() >= MAX_CONNECTIONS) {
                runCatching { socket.close() }
                continue
            }
            connections.incrementAndGet()
            Thread({
                try {
                    socket.soTimeout = TIMEOUT_MS
                    serve(socket)
                } catch (e: IOException) {
                    // the other side went away
                } catch (e: Exception) {
                    log("request failed: $e") // a stray exception in a thread would take the whole app down
                } finally {
                    runCatching { socket.close() }
                    connections.decrementAndGet()
                }
            }, "camera-http").apply { isDaemon = true }.start()
        }
    }

    private fun serve(socket: Socket) {
        val remote = socket.inetAddress?.hostAddress.orEmpty()
        val out = BufferedOutputStream(socket.getOutputStream(), 32 * 1024)
        if (throttle.blocked(remote)) {
            write(out, text(429, "Too Many Requests", "Too many wrong logins. Try again in a few minutes."))
            return
        }
        val local = socket.localAddress?.hostAddress?.substringBefore('%').orEmpty()
        val request = readRequest(BufferedInputStream(socket.getInputStream()), remote, local) ?: return
        extra?.invoke(request)?.let {
            write(out, it)
            return
        }
        if (request.method != "GET") {
            write(out, text(405, "Method Not Allowed", "Only GET."))
            return
        }
        val route = request.path.substringBefore('?').trimEnd('/').lowercase()
        val mjpeg = route in MJPEG_PATHS
        if (!mjpeg && route !in SNAPSHOT_PATHS) {
            write(out, text(404, "Not Found", "Not found."))
            return
        }
        if (!loggedIn(request)) {
            if (request.headers.containsKey("authorization")) {
                throttle.failed(remote)
                log("wrong login from $remote")
                Thread.sleep(FAILED_LOGIN_DELAY_MS)
            }
            val nonce = newNonce()
            write(out, HttpResponse(401, "Unauthorized", "text/plain", "Login needed.".toByteArray(), auth.challenges(nonce).map { "WWW-Authenticate" to it }))
            return
        }
        throttle.succeeded(remote)
        if (mjpeg) streamMjpeg(out) else {
            val p = picture()
            if (p == null) write(out, text(503, "Service Unavailable", "The camera has no picture yet.")) else write(out, HttpResponse(200, "OK", "image/jpeg", p.jpeg))
        }
    }

    private fun loggedIn(request: HttpRequest): Boolean {
        val header = request.headers["authorization"] ?: return false
        if (header.startsWith("Digest ", ignoreCase = true)) {
            val nonce = StreamAuth.parseParams(header.substring(7))["nonce"] ?: return false
            return validNonce(nonce) && auth.accepts(header, request.method, nonce)
        }
        return auth.accepts(header, request.method, "")
    }

    /**
     * A nonce that says when it was made and proves this server made it, so no list of handed-out nonces is needed:
     * recorders fetch every picture over a new connection.
     */
    private fun newNonce(nowMs: Long = System.currentTimeMillis()): String {
        val time = nowMs.toString(16)
        return "$time-${StreamAuth.md5("$time:$secret")}"
    }

    private fun validNonce(nonce: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val time = nonce.substringBefore('-')
        val made = time.toLongOrNull(16) ?: return false
        return StreamAuth.same(nonce, "$time-${StreamAuth.md5("$time:$secret")}") && nowMs - made in 0..NONCE_LIFETIME_MS
    }

    private fun streamMjpeg(out: OutputStream) {
        if (mjpegViewers.incrementAndGet() > MAX_MJPEG_VIEWERS) {
            mjpegViewers.decrementAndGet()
            write(out, text(503, "Service Unavailable", "Too many viewers."))
            return
        }
        try {
            out.write(
                ("HTTP/1.1 200 OK\r\nServer: faceplate\r\nConnection: close\r\nCache-Control: no-store\r\n" +
                    "Content-Type: multipart/x-mixed-replace; boundary=$BOUNDARY\r\n\r\n").toByteArray()
            )
            var last = -1L
            var waited = 0L
            while (running) {
                val p = picture()
                if (p == null || p.number == last) {
                    if (waited > NO_PICTURE_LIMIT_MS) return
                    Thread.sleep(MJPEG_POLL_MS)
                    waited += MJPEG_POLL_MS
                    continue
                }
                waited = 0
                last = p.number
                out.write("--$BOUNDARY\r\nContent-Type: image/jpeg\r\nContent-Length: ${p.jpeg.size}\r\n\r\n".toByteArray())
                out.write(p.jpeg)
                out.write("\r\n".toByteArray())
                out.flush()
            }
        } catch (e: InterruptedException) {
            // shutting down
        } finally {
            mjpegViewers.decrementAndGet()
        }
    }

    private fun text(code: Int, reason: String, message: String) = HttpResponse(code, reason, "text/plain; charset=utf-8", message.toByteArray(Charsets.UTF_8))

    private fun write(out: OutputStream, r: HttpResponse) {
        val head = buildString {
            append("HTTP/1.1 ${r.code} ${r.reason}\r\n")
            append("Server: faceplate\r\n")
            append("Connection: close\r\n")
            append("Cache-Control: no-store\r\n")
            append("Content-Type: ${r.contentType}\r\n")
            append("Content-Length: ${r.body.size}\r\n")
            for ((name, value) in r.headers) append("$name: $value\r\n")
            append("\r\n")
        }
        out.write(head.toByteArray(Charsets.UTF_8))
        out.write(r.body)
        out.flush()
    }

    companion object {
        val SNAPSHOT_PATHS = setOf("/snapshot.jpg", "/snapshot", "/image.jpg")
        val MJPEG_PATHS = setOf("/mjpeg", "/video.mjpg", "/stream.mjpg")
        private const val BOUNDARY = "faceplateframe"
        private const val MAX_CONNECTIONS = 12
        private const val MAX_MJPEG_VIEWERS = 3
        private const val TIMEOUT_MS = 15_000
        private const val FAILED_LOGIN_DELAY_MS = 500L
        private const val NONCE_LIFETIME_MS = 300_000L
        private const val MJPEG_POLL_MS = 50L
        private const val NO_PICTURE_LIMIT_MS = 10_000L
        private const val MAX_LINE = 8192
        private const val MAX_HEADERS = 64
        private const val MAX_BODY = 256 * 1024

        /** Reads one request, or null when the connection ends first or it isn't HTTP. */
        @Throws(IOException::class)
        fun readRequest(input: InputStream, remoteAddress: String = "", localAddress: String = ""): HttpRequest? {
            val line = readLine(input) ?: return null
            val parts = line.split(' ').filter { it.isNotEmpty() }
            if (parts.size < 3 || !parts[2].startsWith("HTTP/")) return null
            val headers = HashMap<String, String>()
            while (true) {
                val h = readLine(input) ?: return null
                if (h.isEmpty()) break
                if (headers.size >= MAX_HEADERS) throw IOException("too many headers")
                val colon = h.indexOf(':')
                if (colon > 0) headers[h.substring(0, colon).trim().lowercase()] = h.substring(colon + 1).trim()
            }
            val length = headers["content-length"]?.toIntOrNull() ?: 0
            if (length < 0 || length > MAX_BODY) throw IOException("body too large")
            val body = ByteArray(length)
            var read = 0
            while (read < length) {
                val n = input.read(body, read, length - read)
                if (n < 0) return null
                read += n
            }
            return HttpRequest(parts[0].uppercase(), parts[1], headers, body, remoteAddress, localAddress)
        }

        private fun readLine(input: InputStream): String? {
            val line = StringBuilder()
            while (true) {
                val b = input.read()
                if (b < 0) return null
                if (b == '\n'.code) break
                if (b != '\r'.code) line.append(b.toChar())
                if (line.length > MAX_LINE) throw IOException("line too long")
            }
            return line.toString()
        }
    }
}
