package com.kevin.legion.service.cascade

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * The cloud voice's model choice ([CloudTtsModel]): Standard by default, the lighter model when
 * picked, Standard again when the lighter one cannot speak, and never one model's kept audio in a
 * conversation on the other. A fake Gemini transport; invented text only. Robolectric for `org.json`
 * and the settings.
 */
@RunWith(RobolectricTestRunner::class)
class CloudTtsModelTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lite = CloudTtsModel.LIGHTER.wire
    private val standard = CloudSpeechWire.TTS_MODEL

    /** One request as Google got it: the model, the voice and whether the style rode along. */
    private data class Call(val model: String, val voice: String, val styled: Boolean, val text: String)

    /** Answers each request through [answer]; audio is the model's first byte, so a clip says who spoke it. */
    private class FakeGemini(val answer: (Call) -> StreamOutcome? = { null }) : GeminiStreamTransport {
        val calls: MutableList<Call> = Collections.synchronizedList(mutableListOf())
        override suspend fun stream(model: String, body: JSONObject, onEvent: (JSONObject) -> Unit): StreamOutcome {
            val part = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0)
            val voice = body.getJSONObject("generationConfig").getJSONObject("speechConfig")
                .getJSONObject("voiceConfig").getString("voice")
            val call = Call(model, voice, part.has("speechMetadata"), part.getString("text"))
            calls.add(call)
            answer(call)?.let { return it }
            onEvent(audio(byteArrayOf(if (model.contains("lite")) LITE_BYTE else STANDARD_BYTE, 0)))
            return StreamOutcome.Ok
        }
    }

    private suspend fun collect(clip: SpeechClip): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for (f in clip.frames) out.write(f)
        return out.toByteArray()
    }

    @Before
    fun clean() = GeminiTts.forgetRefusedVoiceForTest()

    @After
    fun after() = GeminiTts.forgetRefusedVoiceForTest()

    @Test
    fun `with nothing chosen the voice speaks on Standard, as before`() = runBlocking<Unit> {
        val fake = FakeGemini()
        val tts = CloudSpeech.create(scope, fake).tts
        collect(tts.speak("Invented line."))
        assertEquals(standard, fake.calls.single().model)
        assertEquals(standard, tts.speakingModel)
        assertEquals("none", tts.fallback)
        assertEquals(CloudTtsModel.STANDARD, CloudTtsModel.parse(null))
        assertEquals(CloudTtsModel.STANDARD, CloudTtsModel.parse("anything else"))
        assertEquals(CloudTtsModel.LIGHTER, CloudTtsModel.parse(" Lighter "))
    }

    @Test
    fun `the lighter model gets every request, in his voice with style and tags, metered under its name`() =
        runBlocking<Unit> {
            val fake = FakeGemini()
            val usage = Collections.synchronizedList(mutableListOf<CallUsage>())
            val metered = Collections.synchronizedList(mutableListOf<String>())
            val logs = Collections.synchronizedList(mutableListOf<String>())
            val tts = CloudSpeech.create(
                scope, fake, meter = { m, _ -> metered.add(m) }, log = { logs.add(it) }, usage = { usage.add(it) },
                model = CloudTtsModel.LIGHTER,
            ).tts
            collect(tts.speak("Well <chuckle> that is invented."))
            val call = fake.calls.single()
            assertEquals(lite, call.model)
            assertEquals(CloudSpeechWire.VOICE, call.voice)
            assertTrue(call.styled)
            assertTrue("the docs list the same tags for both models", tts.performsTags)
            assertTrue(call.text.contains("<chuckle>"))
            assertEquals(listOf(lite), usage.map { it.model })
            assertEquals(listOf(lite), metered)
            assertTrue(logs.single().endsWith("model=$lite"))
            assertEquals(lite, tts.speakingModel)
            assertEquals("none", tts.fallback)
        }

    @Test
    fun `a refused lighter model speaks the same clip on Standard in his voice, never Puck, and stays there`() =
        runBlocking<Unit> {
            for ((code, body, reason) in listOf(
                Triple(404, "models/gemini-3.8-flash-lite-tts is not found", "http_404"),
                Triple(400, "Request contains an invalid argument.", "http_400"),
                Triple(400, "No matching speaker voice found for name: en-gb-advisor-3", "voice_refused"),
            )) {
                val fake = FakeGemini { c -> if (c.model == lite) StreamOutcome.HttpError(code, body) else null }
                val usage = Collections.synchronizedList(mutableListOf<CallUsage>())
                val logs = Collections.synchronizedList(mutableListOf<String>())
                val tts = GeminiTts(
                    fake, scope, log = { logs.add(it) }, usage = { usage.add(it) }, model = CloudTtsModel.LIGHTER,
                )
                val first = tts.speak("Invented first.")
                assertArrayEquals(reason, byteArrayOf(STANDARD_BYTE, 0), collect(first))
                assertTrue(reason, first.outcome() is TtsOutcome.Done)
                collect(tts.speak("Invented second."))
                assertEquals(reason, listOf(lite, standard, standard), fake.calls.map { it.model })
                assertEquals(reason, setOf(CloudSpeechWire.VOICE), fake.calls.map { it.voice }.toSet())
                assertEquals(
                    reason,
                    listOf("tts_model_fallback from=$lite to=$standard reason=$reason"),
                    logs.filter { it.startsWith("tts_model_fallback") },
                )
                assertEquals(reason, "model_$reason", tts.fallback)
                assertEquals(reason, standard, tts.speakingModel)
                // The refused request is counted as failed under the model it went to.
                assertTrue(reason, usage.first().failed && usage.first().model == lite)
                assertEquals(reason, listOf(standard, standard), usage.drop(1).map { it.model })
            }
        }

    @Test
    fun `Settings' voice test never falls back to Standard`() = runBlocking<Unit> {
        val fake = FakeGemini { c -> if (c.model == lite) StreamOutcome.HttpError(404, "not found") else null }
        val clip = GeminiTts(fake, scope, model = CloudTtsModel.LIGHTER, allowFallback = false).speak("Invented.")
        collect(clip)
        assertEquals(TtsOutcome.Failed("http_404"), clip.outcome())
        assertEquals(listOf(lite), fake.calls.map { it.model })
    }

    @Test
    fun `a clip in a script the lighter model lacks moves the conversation to Standard`() = runBlocking<Unit> {
        val fake = FakeGemini()
        val logs = Collections.synchronizedList(mutableListOf<String>())
        val tts = GeminiTts(fake, scope, log = { logs.add(it) }, model = CloudTtsModel.LIGHTER)
        collect(tts.speak("Invented English."))
        collect(tts.speak("မင်္ဂလာပါ။"))
        collect(tts.speak("Invented English again."))
        assertEquals(listOf(lite, standard, standard), fake.calls.map { it.model })
        assertEquals("model_language", tts.fallback)
        assertEquals(1, logs.count { it == "tts_model_fallback from=$lite to=$standard reason=language" })
        assertTrue(CloudTtsModel.LIGHTER.lacks("สวัสดี"))
        assertFalse(CloudTtsModel.LIGHTER.lacks("Hola, 你好, apa khabar"))
        assertFalse(CloudTtsModel.STANDARD.lacks("မင်္ဂလာ"))
    }

    @Test
    fun `one model's kept audio and the APK's clips never play in a conversation on the other`() = runBlocking<Unit> {
        val line = "Mm."
        fun key(model: String, style: String? = CloudSpeechWire.STYLE) =
            BundledLines.cloudKey(model, CloudSpeechWire.VOICE, CloudSpeechWire.OUTPUT_RATE, line, 0, style)
        val kept = ConcurrentHashMap<String, ByteArray>().apply { put(key(standard), byteArrayOf(9, 9)) }
        val shipped = byteArrayOf(7, 7)
        val bundled: (String) -> ByteArray? = { k -> shipped.takeIf { k == key(standard, style = null) } }
        val fake = FakeGemini()

        val lighter = GeminiTts(
            fake, scope, keepLines = setOf(line), kept = kept, bundled = bundled, model = CloudTtsModel.LIGHTER,
        )
        assertFalse("Standard's render and the APK's clip are not the lighter model's", lighter.inHand(line))
        assertArrayEquals(byteArrayOf(LITE_BYTE, 0), collect(lighter.speak(line)))
        assertArrayEquals("filed under the lighter model", byteArrayOf(LITE_BYTE, 0), kept[key(lite)])
        assertArrayEquals("Standard's entry is untouched", byteArrayOf(9, 9), kept[key(standard)])

        // Back on Standard: its own render, never the lighter one's.
        val asked = fake.calls.size
        val std = GeminiTts(fake, scope, keepLines = setOf(line), kept = kept, bundled = bundled)
        assertArrayEquals(byteArrayOf(9, 9), collect(std.speak(line)))
        assertEquals(asked, fake.calls.size)

        // Warming on the lighter model fetches its own render even though Standard's is in hand.
        val fresh = ConcurrentHashMap<String, ByteArray>().apply { put(key(standard), byteArrayOf(9, 9)) }
        val warmer = GeminiTts(
            fake, scope, keepLines = setOf(line), kept = fresh, bundled = bundled, model = CloudTtsModel.LIGHTER,
        )
        assertEquals(1, warmer.warm(listOf(line)))
    }

    @Test
    fun `the adb door switches the model through the Settings setter and reads it back`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(CloudTtsModel.STANDARD, VoiceEngineSettings.cloudModel(ctx))
        val read = VoiceEngineSettings.cloudModelFromAdb(ctx, "status")
        assertEquals("standard", read["tts_model"])
        assertEquals(CloudTtsModel.STANDARD, VoiceEngineSettings.cloudModel(ctx))
        val set = VoiceEngineSettings.cloudModelFromAdb(ctx, "lighter")
        assertEquals(true, set["ok"])
        assertEquals("lighter", set["tts_model"])
        assertEquals("The cloud voice model is lighter from the next conversation.", set["words"])
        assertEquals(CloudTtsModel.LIGHTER, VoiceEngineSettings.cloudModel(ctx))
        VoiceEngineSettings.cloudModelFromAdb(ctx, " STANDARD ")
        assertEquals(CloudTtsModel.STANDARD, VoiceEngineSettings.cloudModel(ctx))
    }

    @Test
    fun `the per-reply line gives each mark from his end of turn, and none for what never came`() {
        val marks = TtsFirstAudio(
            eotAtMs = 1_000, model = lite, fallback = "model_http_400+voice", textAtMs = 3_400,
            sentAtMs = 3_460, byteAtMs = 4_100, chars = 31,
        )
        assertEquals(
            "tts_first_audio model=gemini-3.8-flash-lite-tts fallback=model_http_400+voice text_ms=2400 sent_ms=2460 " +
                "byte_ms=3100 played_ms=3150 voice_ms=640 chars=31",
            marks.line(playedAtMs = 4_150),
        )
        val bare = TtsFirstAudio(1_000, standard, "none", null, null, 1_500, 0).line(null)
        assertEquals(
            "tts_first_audio model=gemini-3.8-flash-tts fallback=none text_ms=none sent_ms=none byte_ms=500 " +
                "played_ms=none voice_ms=none chars=0",
            bare,
        )
    }

    companion object {
        const val LITE_BYTE: Byte = 3
        const val STANDARD_BYTE: Byte = 5

        fun audio(pcm: ByteArray): JSONObject = JSONObject().put(
            "candidates",
            JSONArray().put(
                JSONObject().put(
                    "content",
                    JSONObject().put(
                        "parts",
                        JSONArray().put(
                            JSONObject().put("inlineData", JSONObject().put("data", pcm.toByteString().base64())),
                        ),
                    ),
                ),
            ),
        )
    }
}
