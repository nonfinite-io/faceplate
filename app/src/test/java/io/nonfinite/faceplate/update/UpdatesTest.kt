package io.nonfinite.faceplate.update

import android.content.pm.PackageInstaller
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatesTest {
    private val sha = "ab".repeat(32)
    private val url = "http://192.168.1.10:8123/api/faceplate/latest.json"

    @Test
    fun `the manifest comes from the faceplate integration unless set otherwise`() {
        assertEquals(url, Updates.manifestUrl("", "http://192.168.1.10:8123"))
        assertEquals(url, Updates.manifestUrl("  ", "http://192.168.1.10:8123/"))
        assertEquals("http://nas/kiosk.json", Updates.manifestUrl(" http://nas/kiosk.json ", "http://192.168.1.10:8123"))
        assertEquals("", Updates.manifestUrl("", ""))
    }

    @Test
    fun `only Home Assistant itself gets the access token`() {
        val ha = "http://192.168.1.10:8123"
        assertTrue(Updates.onHomeAssistant(url, ha))
        assertTrue(Updates.onHomeAssistant("http://192.168.1.10:8123/api/faceplate/faceplate-1.2.3.apk", "$ha/"))
        assertFalse(Updates.onHomeAssistant("http://192.168.1.10/api/faceplate/latest.json", ha))
        assertFalse(Updates.onHomeAssistant("https://192.168.1.10:8123/api/faceplate/latest.json", ha))
        assertFalse(Updates.onHomeAssistant("http://nas/kiosk.json", ha))
        assertFalse(Updates.onHomeAssistant(url, ""))
        assertFalse(Updates.onHomeAssistant("nonsense", ha))
        // Without a token Home Assistant's API isn't asked at all; a plain file on it or elsewhere still is.
        assertTrue(Updates.needsLogin(url, ha))
        assertFalse(Updates.needsLogin("$ha/local/kiosk/latest.json", ha))
        assertFalse(Updates.needsLogin("http://nas/api/kiosk.json", ha))
    }

    @Test
    fun `a manifest names the version, the apk beside it and its checksum`() {
        val m = Updates.parseManifest("""{"version":"v1.2.3","apk":"faceplate-1.2.3.apk","sha256":"${sha.uppercase()}","notes":" Fixes. ","extra":1}""", url)
        assertEquals("1.2.3", m.version)
        assertEquals("http://192.168.1.10:8123/api/faceplate/faceplate-1.2.3.apk", m.apkUrl)
        assertEquals(sha, m.sha256)
        assertEquals("Fixes.", m.notes)
        // No apk: the conventional file name. A full URL is kept. null notes are no notes.
        assertEquals("http://192.168.1.10:8123/api/faceplate/faceplate-0.2.0.apk", Updates.parseManifest("""{"version":"0.2.0","sha256":"$sha","notes":null}""", url).apkUrl)
        assertEquals("", Updates.parseManifest("""{"version":"0.2.0","sha256":"$sha","notes":null}""", url).notes)
        assertEquals("http://nas/k.apk", Updates.parseManifest("""{"version":"0.2.0","apk":"http://nas/k.apk","sha256":"$sha"}""", url).apkUrl)
    }

    @Test
    fun `a manifest without a version, a checksum or an http address is refused`() {
        assertThrows(IllegalArgumentException::class.java) { Updates.parseManifest("""{"version":"latest","sha256":"$sha"}""", url) }
        assertThrows(IllegalArgumentException::class.java) { Updates.parseManifest("""{"version":"1.2.3"}""", url) }
        assertThrows(IllegalArgumentException::class.java) { Updates.parseManifest("""{"version":"1.2.3","sha256":"$sha","apk":"file:///sdcard/x.apk"}""", url) }
        assertThrows(Exception::class.java) { Updates.parseManifest("<html>404</html>", url) }
    }

    @Test
    fun `versions compare like the build's version code`() {
        assertEquals(10203, Updates.versionCode("1.2.3"))
        assertEquals(101, Updates.versionCode("v0.1.1"))
        assertNull(Updates.versionCode("1.2"))
        assertNull(Updates.versionCode("1.2.x"))
        assertNull(Updates.versionCode("1.100.0"))
        assertNull(Updates.versionCode("1.-2.0"))
        assertTrue(Updates.isNewer("0.1.2", "0.1.1"))
        assertTrue(Updates.isNewer("0.2.0", "0.1.9"))
        assertTrue(Updates.isNewer("1.0.0", "0.99.99"))
        assertFalse(Updates.isNewer("0.1.1", "0.1.1"))
        assertFalse(Updates.isNewer("0.1.0", "0.1.1"))
        assertFalse(Updates.isNewer("nonsense", "0.1.1"))
    }

    @Test
    fun `the state knows when an update is available`() {
        val m = UpdateManifest("0.1.2", "http://ha/x.apk", sha, "")
        assertTrue(UpdateState(installed = "0.1.1", latest = m).available)
        assertFalse(UpdateState(installed = "0.1.2", latest = m).available)
        assertFalse(UpdateState(installed = "0.1.1").available)
    }

    @Test
    fun `a signing key mismatch is explained`() {
        val text = Updates.failureText(PackageInstaller.STATUS_FAILURE_CONFLICT, "INSTALL_FAILED_UPDATE_INCOMPATIBLE: Package io.nonfinite.faceplate signatures do not match")
        assertTrue(text, text.contains("different key"))
        assertTrue(Updates.failureText(PackageInstaller.STATUS_FAILURE_ABORTED, "").contains("cancelled"))
        assertEquals("Android refused the update: boom.", Updates.failureText(PackageInstaller.STATUS_FAILURE, "boom"))
        assertEquals("Android refused the update.", Updates.failureText(PackageInstaller.STATUS_FAILURE, ""))
    }
}
