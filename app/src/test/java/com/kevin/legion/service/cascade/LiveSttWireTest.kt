@file:Suppress("MaxLineLength") // invented wire frames read best on one line

package com.kevin.legion.service.cascade

import okio.ByteString.Companion.decodeBase64
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [LiveSttWire], ported from the engine's `server/tests/test_engine_voice_live_stt.py`. Invented frames only. */
class LiveSttWireTest {

    @Test
    fun `the setup names the model and asks for input transcription with activity detection off`() {
        val setup = LiveSttWire.setup().getJSONObject("setup")
        assertEquals("models/gemini-3.5-transcribe-live", setup.getString("model"))
        assertEquals("TEXT", setup.getJSONObject("generationConfig").getJSONArray("responseModalities").getString(0))
        val detection = setup.getJSONObject("realtimeInputConfig").getJSONObject("automaticActivityDetection")
        assertTrue(detection.getBoolean("disabled"))
        val t = setup.getJSONObject("inputAudioTranscription")
        assertEquals("en-US", t.getJSONArray("languageCodes").getString(0))
        assertEquals(LiveSttWire.VOCABULARY.size, t.getJSONArray("customVocabulary").length())
        assertFalse("no instruction: the guide lists none for transcription", setup.has("systemInstruction"))
    }

    @Test
    fun `the vocabulary is the fixed domain words without the shape note and without names`() {
        assertEquals(
            listOf(
                "OBD", "OBD adapter", "dongle", "trouble codes", "clear the codes", "check engine light", "coolant",
                "odometer", "oil change", "recall", "to-do list", "reminder", "calendar", "timer", "navigate",
            ),
            LiveSttWire.VOCABULARY,
        )
    }

    @Test
    fun `an empty vocabulary and no language codes are left out of the setup`() {
        val setup = LiveSttWire.setup(emptyList(), emptyList()).getJSONObject("setup")
        assertEquals(0, setup.getJSONObject("inputAudioTranscription").length())
    }

    @Test
    fun `activity start and end and audio are realtime input messages`() {
        assertTrue(LiveSttWire.activityStart().getJSONObject("realtimeInput").has("activityStart"))
        assertTrue(LiveSttWire.activityEnd().getJSONObject("realtimeInput").has("activityEnd"))
        val pcm = ByteArray(10) { it.toByte() }
        val audio = LiveSttWire.audio(pcm, 2, 4).getJSONObject("realtimeInput").getJSONObject("audio")
        assertEquals("audio/pcm;rate=16000", audio.getString("mimeType"))
        assertArrayEquals(byteArrayOf(2, 3, 4, 5), audio.getString("data").decodeBase64()!!.toByteArray())
    }

    @Test
    fun `server messages parse into what the transcriber needs`() {
        assertEquals(LiveSttWire.Msg.SetupComplete, LiveSttWire.parse("""{"setupComplete":{}}"""))
        assertEquals(
            LiveSttWire.Msg.Content("half", null, false, null),
            LiveSttWire.parse("""{"serverContent":{"interimInputTranscription":{"text":"half"}}}"""),
        )
        assertEquals(
            LiveSttWire.Msg.Content(null, "Whole words.", true, null),
            LiveSttWire.parse(
                """{"serverContent":{"inputTranscription":{"text":"Whole words."},"turnComplete":true}}""",
            ),
        )
        val generation =
            LiveSttWire.parse("""{"serverContent":{"generationComplete":true}}""") as LiveSttWire.Msg.Content
        assertTrue(generation.complete)
        val usageOnly = LiveSttWire.parse("""{"usageMetadata":{"promptTokenCount":10}}""") as LiveSttWire.Msg.Content
        assertNull(usageOnly.final)
        assertFalse(usageOnly.complete)
        assertEquals(10, usageOnly.usage!!.getInt("promptTokenCount"))
        assertNull(LiveSttWire.parse("not json"))
        assertNull(LiveSttWire.parse("""{"somethingElse":{}}"""))
    }

    @Test
    fun `a blocked message in either place parses as blocked`() {
        assertEquals(LiveSttWire.Msg.Blocked, LiveSttWire.parse("""{"promptFeedback":{"blockReason":"SAFETY"}}"""))
        assertEquals(
            LiveSttWire.Msg.Blocked,
            LiveSttWire.parse(
                """{"serverContent":{"promptFeedback":{"blockReason":"OTHER"},"inputTranscription":{"text":"x"}}}""",
            ),
        )
    }

    @Test
    fun `each upstream error code maps to its category and never to the code itself`() {
        val cases = mapOf(
            "429" to "quota", "RESOURCE_EXHAUSTED" to "quota",
            "401" to "auth", "PERMISSION_DENIED" to "auth",
            "400" to "bad_request", "NOT_FOUND" to "bad_request",
            "503" to "unavailable", "INTERNAL" to "unavailable",
            "418" to "other", "" to "other",
        )
        for ((code, cat) in cases) assertEquals(code, cat, LiveSttWire.category(code))
        assertEquals(
            LiveSttWire.Msg.Error("server_error_quota"),
            LiveSttWire.parse("""{"error":{"code":429,"message":"invented upstream words"}}"""),
        )
    }

    @Test
    fun `running totals read as the last`() {
        val u = listOf(usage(10, 0), usage(20, 2), usage(30, 5))
        assertEquals(Triple(30, 5, "last"), LiveSttWire.usageTotal(u))
        assertEquals(Triple(7, 3, "last"), LiveSttWire.usageTotal(listOf(usage(7, 3))))
    }

    @Test
    fun `falling counts are summed`() {
        assertEquals(Triple(30, 5, "sum"), LiveSttWire.usageTotal(listOf(usage(20, 2), usage(10, 3))))
    }

    @Test
    fun `the output count falls back to responseTokenCount`() {
        val u = JSONObject().put("promptTokenCount", 40).put("responseTokenCount", 6)
        assertEquals(Triple(40, 6, "last"), LiveSttWire.usageTotal(listOf(u)))
    }

    @Test
    fun `no usage is none`() {
        assertEquals(Triple(0, 0, "none"), LiveSttWire.usageTotal(emptyList()))
    }

    @Test
    fun `a close code is a token, and no answer at all is none`() {
        assertEquals(null, LiveSttWire.closeToken(-1))
        assertEquals(null, LiveSttWire.closeToken(1006))
        assertEquals("server_error_auth", LiveSttWire.closeToken(403))
        assertEquals("server_error_unavailable", LiveSttWire.closeToken(503))
        assertEquals("server_error_bad_request", LiveSttWire.closeToken(1007))
        assertEquals("server_error_auth", LiveSttWire.closeToken(1008))
        assertEquals(LiveSttWire.SOCKET_CLOSED, LiveSttWire.closeToken(1011))
    }

    @Test
    fun `the key rides on the URL, encoded`() {
        assertEquals("${LiveSttWire.URL}?key=invented%2Bkey%2F1", LiveSttWire.url("invented+key/1"))
    }

    private fun usage(prompt: Int, out: Int) =
        JSONObject().put("promptTokenCount", prompt).put("candidatesTokenCount", out)
}
