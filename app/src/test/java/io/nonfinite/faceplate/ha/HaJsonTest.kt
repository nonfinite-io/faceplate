package io.nonfinite.faceplate.ha

import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HaJsonTest {
    @Test
    fun `tts request names the engine and the text, options only when set`() {
        val plain = HaJson.parseObject(HaJson.ttsRequest("tts.google_en_com", "Door is open", "", ""))
        assertEquals("tts.google_en_com", plain["engine_id"]!!.jsonPrimitive.content)
        assertEquals("Door is open", plain["message"]!!.jsonPrimitive.content)
        assertFalse(plain.containsKey("language"))
        assertFalse(plain.containsKey("options"))
        val full = HaJson.parseObject(HaJson.ttsRequest("tts.google_cloud", "Hi", "en-US", "en-US-Neural2-F"))
        assertEquals("en-US", full["language"]!!.jsonPrimitive.content)
        assertEquals("en-US-Neural2-F", full["options"]!!.jsonObject["voice"]!!.jsonPrimitive.content)
    }

    @Test
    fun `the audio path comes from the reply, not Home Assistant's idea of its URL`() {
        val body = """{"url": "https://outside.example/api/tts_proxy/abc.mp3", "path": "/api/tts_proxy/abc.mp3"}"""
        assertEquals("/api/tts_proxy/abc.mp3", HaJson.ttsPath(body))
        assertTrue(runCatching { HaJson.ttsPath("""{"error": "nope"}""") }.isFailure)
    }

    @Test
    fun `websocket url follows the scheme`() {
        assertEquals("ws://ha:8123/api/websocket", HaJson.websocketUrl("http://ha:8123"))
        assertEquals("ws://ha:8123/api/websocket", HaJson.websocketUrl("http://ha:8123/"))
        assertEquals("wss://ha.example.com/api/websocket", HaJson.websocketUrl("https://ha.example.com"))
    }

    @Test
    fun `websocket messages`() {
        assertEquals("auth_required", HaJson.messageType("""{"type":"auth_required","ha_version":"2026.11.3"}"""))
        assertEquals(7, HaJson.messageId("""{"id":7,"type":"result","success":true,"result":null}"""))
        assertNull(HaJson.messageType("not json"))
        val auth = HaJson.parseObject(HaJson.authMessage("tok"))
        assertEquals("auth", auth["type"]!!.jsonPrimitive.content)
        assertEquals("tok", auth["access_token"]!!.jsonPrimitive.content)
        assertEquals("tts/engine/list", HaJson.parseObject(HaJson.listEnginesMessage(1))["type"]!!.jsonPrimitive.content)
        assertEquals("Invalid access token", HaJson.errorMessage("""{"type":"auth_invalid","message":"Invalid access token"}"""))
    }

    @Test
    fun `engine list keeps entity ids, names legacy providers and drops deprecated ones`() {
        // As Home Assistant 2026.11 answers with Home Assistant Cloud and Google Translate set up.
        val msg = """{"id":1,"type":"result","success":true,"result":{"providers":[
            {"engine_id":"tts.home_assistant_cloud","supported_languages":["en-US","de-DE"]},
            {"engine_id":"tts.google_translate_en_com","supported_languages":["en","en-us"]},
            {"engine_id":"google_translate","name":"Google Translate","supported_languages":["en"],"deprecated":true},
            {"engine_id":"picotts","name":"Pico TTS","supported_languages":["en-US"]}]}}"""
        val engines = HaJson.engines(msg)
        assertEquals(listOf("tts.home_assistant_cloud", "tts.google_translate_en_com", "picotts"), engines.map { it.engineId })
        assertEquals("tts.home_assistant_cloud", engines[0].name) // no name from Home Assistant: filled in later
        assertEquals("Pico TTS", engines[2].name)
        assertEquals(listOf("en-US", "de-DE"), engines[0].languages)
        assertTrue(runCatching { HaJson.engines("""{"id":1,"type":"result","success":false,"error":{"code":"unknown_command","message":"no"}}""") }.isFailure)
    }

    @Test
    fun `friendly names and labels`() {
        assertEquals("Google en com", HaJson.labelFor("tts.google_en_com"))
        assertEquals("Google Translate", HaJson.friendlyName("""{"entity_id":"tts.x","state":"x","attributes":{"friendly_name":"Google Translate"}}"""))
        assertNull(HaJson.friendlyName("""{"attributes":{}}"""))
        assertEquals(HaInfo("2026.11.3", "Home"), HaJson.info("""{"version":"2026.11.3","location_name":"Home","components":[]}"""))
    }
}
