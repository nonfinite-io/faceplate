package io.nonfinite.faceplate.stream

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * The login of the camera stream, as RTSP and HTTP ask for it: Digest (the password never crosses the network) and
 * Basic (what some recorders only know). The same user name and password serve both.
 */
class StreamAuth(private val user: String, private val password: String, private val random: SecureRandom = SecureRandom()) {
    /** A fresh server nonce for one connection. */
    fun newNonce(): String = hex(ByteArray(16).also { random.nextBytes(it) })

    /** The `WWW-Authenticate` header values for a 401 answer. */
    fun challenges(nonce: String): List<String> = listOf(
        "Digest realm=\"$REALM\", nonce=\"$nonce\", algorithm=MD5",
        "Basic realm=\"$REALM\"",
    )

    /**
     * Whether an `Authorization` header logs in. [method] is the request's method (DESCRIBE, GET…); the address the
     * digest was computed over is taken from the header, as servers do, since proxies and players rewrite it.
     */
    fun accepts(authorization: String?, method: String, nonce: String): Boolean {
        val header = authorization?.trim() ?: return false
        if (user.isEmpty() || password.isEmpty()) return false
        return when {
            header.startsWith("Basic ", ignoreCase = true) -> basic(header.substring(6).trim())
            header.startsWith("Digest ", ignoreCase = true) -> digest(parseParams(header.substring(7)), method, nonce)
            else -> false
        }
    }

    private fun basic(encoded: String): Boolean {
        val decoded = runCatching { String(Base64.getDecoder().decode(encoded), Charsets.UTF_8) }.getOrNull() ?: return false
        val colon = decoded.indexOf(':')
        if (colon < 0) return false
        // Both compared in full, whatever the first says: no hint which of the two was wrong.
        val userOk = same(decoded.substring(0, colon), user)
        val passwordOk = same(decoded.substring(colon + 1), password)
        return userOk && passwordOk
    }

    private fun digest(p: Map<String, String>, method: String, nonce: String): Boolean {
        val response = p["response"] ?: return false
        val uri = p["uri"] ?: return false
        if (p["nonce"] != nonce) return false
        val userOk = same(p["username"].orEmpty(), user)
        val ha1 = md5("$user:$REALM:$password")
        val ha2 = md5("$method:$uri")
        val qop = p["qop"]
        val expected = if (qop == null) md5("$ha1:$nonce:$ha2") else md5("$ha1:$nonce:${p["nc"].orEmpty()}:${p["cnonce"].orEmpty()}:$qop:$ha2")
        return same(response.lowercase(), expected) && userOk
    }

    companion object {
        const val REALM = "Faceplate"

        fun md5(text: String): String = hex(MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8)))

        fun hex(bytes: ByteArray): String {
            val digits = "0123456789abcdef"
            val out = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                val v = b.toInt() and 0xFF
                out.append(digits[v ushr 4]).append(digits[v and 0x0F])
            }
            return out.toString()
        }

        /** Compares without stopping at the first difference. */
        fun same(a: String, b: String): Boolean = MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

        /** `key="value", key=value, …` of a Digest header; keys in lower case. */
        fun parseParams(text: String): Map<String, String> {
            val out = HashMap<String, String>()
            var i = 0
            val n = text.length
            while (i < n) {
                while (i < n && (text[i] == ',' || text[i].isWhitespace())) i++
                val keyStart = i
                while (i < n && text[i] != '=' && text[i] != ',') i++
                if (i >= n || text[i] != '=') continue
                val key = text.substring(keyStart, i).trim().lowercase()
                i++
                val value = StringBuilder()
                if (i < n && text[i] == '"') {
                    i++
                    while (i < n && text[i] != '"') {
                        if (text[i] == '\\' && i + 1 < n) i++
                        value.append(text[i])
                        i++
                    }
                    i++
                } else {
                    while (i < n && text[i] != ',') {
                        value.append(text[i])
                        i++
                    }
                }
                if (key.isNotEmpty()) out[key] = value.toString().trim()
            }
            return out
        }
    }
}

/**
 * Slows down password guessing: after a few wrong logins from one address, that address is turned away for a while.
 * Shared by the RTSP and the HTTP side.
 */
class LoginThrottle(private val maxFailures: Int = 10, private val windowMs: Long = 300_000L, private val now: () -> Long = System::currentTimeMillis) {
    private class Entry(var failures: Int, var firstMs: Long)

    private val entries = HashMap<String, Entry>()

    @Synchronized
    fun blocked(address: String): Boolean {
        val e = entries[address] ?: return false
        if (now() - e.firstMs > windowMs) {
            entries.remove(address)
            return false
        }
        return e.failures >= maxFailures
    }

    @Synchronized
    fun failed(address: String) {
        val t = now()
        if (entries.size > MAX_ENTRIES) entries.entries.removeAll { t - it.value.firstMs > windowMs }
        val e = entries[address]
        if (e == null || t - e.firstMs > windowMs) entries[address] = Entry(1, t) else e.failures++
    }

    @Synchronized
    fun succeeded(address: String) {
        entries.remove(address)
    }

    private companion object {
        const val MAX_ENTRIES = 256
    }
}
