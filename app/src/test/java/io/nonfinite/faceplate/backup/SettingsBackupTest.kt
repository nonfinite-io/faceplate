package io.nonfinite.faceplate.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class SettingsBackupTest {
    private val stored: Map<String, Any?> = mapOf(
        "startUrl" to "http://ha:8123/kitchen",
        "mqttPort" to 1883,
        "kioskMode" to true,
        "tabletTtsRate" to 1.0f,
        "lightChangeThresholdStops" to 1.5f,
        "haToken" to "secret-token",
        "mqttPassword" to "secret-password",
        "settingsPin" to "1234",
        "streamPassword" to "secret-stream",
        "odd" to setOf("a"),
        "nothing" to null,
    )

    @Test
    fun `a backup comes back as it went in, without the secrets`() {
        val text = SettingsBackup.encode(stored, "kitchen", "Kitchen tablet", "0.4.0", automatic = false)
        listOf("secret", "1234", "haToken", "mqttPassword", "settingsPin", "streamPassword").forEach { assertFalse(it, text.contains(it)) }
        assertEquals(
            mapOf<String, Any>(
                "startUrl" to "http://ha:8123/kitchen",
                "mqttPort" to 1883,
                "kioskMode" to true,
                "tabletTtsRate" to 1.0f,
                "lightChangeThresholdStops" to 1.5f,
            ),
            SettingsBackup.decode(text),
        )
    }

    @Test
    fun `each value keeps its type`() {
        val back = SettingsBackup.decode(SettingsBackup.encode(stored, "kitchen", "", "0.4.0", automatic = true))
        assertTrue(back["tabletTtsRate"] is Float) // 1.0 must not come back as the Int 1
        assertTrue(back["mqttPort"] is Int)
        assertTrue(back["kioskMode"] is Boolean)
        assertTrue(back["startUrl"] is String)
    }

    @Test
    fun `secrets and wrong types in a file are ignored`() {
        val text = """{"app":"faceplate","format":1,"settings":{
            "strings":{"haToken":"x","mqttPassword":"y","settingsPin":"1","startUrl":"http://ha","mqttHost":5},
            "ints":{"mqttPort":"1883","screenBrightnessPct":40,"soundThresholdDb":1.5,"x":null},
            "booleans":{"kioskMode":"true","mqttEnabled":false,"motionDetection":1},
            "floats":{"tabletTtsRate":2,"tabletTtsPitch":"high"},
            "sets":{"a":["b"]}}}"""
        assertEquals(
            mapOf<String, Any>("startUrl" to "http://ha", "screenBrightnessPct" to 40, "mqttEnabled" to false, "tabletTtsRate" to 2.0f),
            SettingsBackup.decode(text),
        )
    }

    @Test
    fun `what is not a backup is refused`() {
        listOf(
            "",
            "not json",
            "[1]",
            """{"app":"other","format":1,"settings":{}}""",
            """{"app":"faceplate","format":2,"settings":{}}""",
            """{"app":"faceplate","format":1}""",
        ).forEach { text -> assertThrows(text, IllegalArgumentException::class.java) { SettingsBackup.decode(text) } }
    }

    @Test
    fun `a backup from before the rename still restores`() {
        val back = SettingsBackup.decode("""{"app":"homekiosk","format":1,"settings":{"ints":{"screenBrightnessPct":40}}}""")
        assertEquals(40, back["screenBrightnessPct"])
    }

    @Test
    fun `the list from Home Assistant`() {
        val list = SettingsBackup.parseList(
            """{"backups":[
                {"device":"kitchen","name":"20261127-031500.json","created":"2026-11-27T03:15:00+00:00","device_name":"Kitchen tablet","app_version":"0.4.0","automatic":false},
                {"device":"hall","name":"20261126-120000-2.json","device_name":"","app_version":"","automatic":true},
                {"device":"../x","name":"20261126-120000.json"},
                {"device":"kitchen","name":"../../secrets.yaml"},
                "junk"]}"""
        )
        assertEquals(2, list.size)
        assertEquals(BackupInfo("kitchen", "20261127-031500.json", 1_795_749_300_000L, "Kitchen tablet", "0.4.0", false), list[0])
        assertEquals("/api/faceplate/backups/kitchen/20261127-031500.json", SettingsBackup.filePath(list[0]))
        assertEquals("/api/faceplate/backups/kitchen", SettingsBackup.savePath("kitchen"))
        val newYork = TimeZone.getTimeZone("America/New_York")
        assertEquals("26 Nov 2026, 22:15 · app 0.4.0", SettingsBackup.describe(list[0], "kitchen", newYork))
        assertEquals("26 Nov 2026, 22:15 · app 0.4.0 · from Kitchen tablet", SettingsBackup.describe(list[0], "new", newYork))
        assertEquals("26 Nov 2026, 07:00 · automatic · from hall", SettingsBackup.describe(list[1], "kitchen", newYork))
        assertThrows(IllegalArgumentException::class.java) { SettingsBackup.parseList("""{"message":"nope"}""") }
    }

    @Test
    fun `the answer to a saved backup`() {
        assertEquals("20261127-031500.json", SettingsBackup.savedName("""{"name":"20261127-031500.json"}"""))
        assertThrows(IllegalArgumentException::class.java) { SettingsBackup.savedName("""{"name":"../x"}""") }
        assertThrows(IllegalArgumentException::class.java) { SettingsBackup.savedName("<html>") }
    }

    @Test
    fun `the fingerprint follows the settings, not the secrets or the order`() {
        val a = SettingsBackup.fingerprint(stored)
        assertEquals(a, SettingsBackup.fingerprint(stored.entries.reversed().associate { it.key to it.value }))
        assertEquals(a, SettingsBackup.fingerprint(stored + ("haToken" to "another")))
        assertNotEquals(a, SettingsBackup.fingerprint(stored + ("mqttPort" to 1884)))
    }
}
