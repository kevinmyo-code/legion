package com.kevin.legion.service.cascade

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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
                // Each round is a fresh process: the last round's refusal is not remembered here.
                GeminiTts.forgetRefusedVoiceForTest()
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
    fun `Settings' voice test speaks on the model picked, and never falls back to Standard`() = runBlocking<Unit> {
        val voice = "en-gb-invented"
        val fine = FakeGemini()
        assertTrue(VoiceEngineSettings.testVoice(voice, fine, CloudTtsModel.LIGHTER))
        assertEquals(listOf(lite), fine.calls.map { it.model })
        assertTrue(VoiceEngineSettings.testVoice(voice, fine))
        assertEquals(listOf(lite, standard), fine.calls.map { it.model })

        val refusing = FakeGemini { c -> if (c.model == lite) StreamOutcome.HttpError(404, "not found") else null }
        assertFalse(VoiceEngineSettings.testVoice(voice, refusing, CloudTtsModel.LIGHTER))
        assertEquals(listOf(lite), refusing.calls.map { it.model })
        // A refusal a conversation remembered does not move the test off the model it is testing.
        GeminiTts(refusing, scope, voice = voice, model = CloudTtsModel.LIGHTER).speak("Invented.").also { collect(it) }
        assertFalse(VoiceEngineSettings.testVoice(voice, refusing, CloudTtsModel.LIGHTER))
        assertEquals(listOf(lite, lite, standard, lite), refusing.calls.map { it.model })
    }

    @Test
    fun `a refused lighter model is remembered, and the next conversations skip it, saying so once each`() =
        runBlocking<Unit> {
            val fake = FakeGemini { c -> if (c.model == lite) StreamOutcome.HttpError(404, "not found") else null }
            val logs = Collections.synchronizedList(mutableListOf<String>())
            var clock = 1_000_000L
            fun conversation(voice: String = CloudSpeechWire.VOICE) = GeminiTts(
                fake, scope, log = { logs.add(it) }, now = { clock }, voice = voice, model = CloudTtsModel.LIGHTER,
            )
            collect(conversation().speak("Invented first."))
            assertEquals(listOf(lite, standard), fake.calls.map { it.model })

            logs.clear()
            val next = conversation()
            assertEquals("model_http_404", next.fallback)
            assertEquals(standard, next.speakingModel)
            assertArrayEquals(byteArrayOf(STANDARD_BYTE, 0), collect(next.speak("Invented second.")))
            assertEquals("one refused round trip, not one a conversation", 1, fake.calls.count { it.model == lite })
            assertEquals(
                listOf("tts_model_skip model=$lite to=$standard reason=http_404"),
                logs.filter { it.startsWith("tts_model") },
            )

            // The hours past, or another voice, and the lighter model is asked again.
            clock += 7L * 60 * 60 * 1000
            collect(conversation().speak("Invented third."))
            assertEquals(2, fake.calls.count { it.model == lite })
            collect(conversation(voice = "Puck").speak("Invented fourth."))
            assertEquals(3, fake.calls.count { it.model == lite })
        }

    @Test
    fun `a request both models refuse never parks the lighter model, one only it refuses does`() =
        runBlocking<Unit> {
            val badRequest = StreamOutcome.HttpError(400, "Request contains an invalid argument.")
            val both = FakeGemini { badRequest }
            val logs = Collections.synchronizedList(mutableListOf<String>())
            val refusedByBoth = GeminiTts(both, scope, log = { logs.add(it) }, model = CloudTtsModel.LIGHTER)
            val clip = refusedByBoth.speak("Invented bad request.")
            collect(clip)
            assertTrue(clip.outcome() is TtsOutcome.Failed)
            val asked = both.calls.map { it.model }.take(2)
            assertEquals("Standard was asked the same clip", listOf(lite, standard), asked)
            assertEquals(
                listOf("tts_model_fallback from=$lite to=$standard reason=http_400"),
                logs.filter { it.startsWith("tts_model") },
            )
            val afterBoth = GeminiTts(both, scope, model = CloudTtsModel.LIGHTER)
            assertEquals("none", afterBoth.fallback)
            assertEquals(lite, afterBoth.speakingModel)

            val liteOnly = FakeGemini { c -> if (c.model == lite) badRequest else null }
            collect(GeminiTts(liteOnly, scope, model = CloudTtsModel.LIGHTER).speak("Invented fine request."))
            val afterLite = GeminiTts(liteOnly, scope, model = CloudTtsModel.LIGHTER)
            assertEquals("model_http_400", afterLite.fallback)
            assertEquals(standard, afterLite.speakingModel)
        }

    @Test
    fun `a clip in a language it lacks is never remembered as a refusal`() = runBlocking<Unit> {
        val fake = FakeGemini()
        collect(GeminiTts(fake, scope, model = CloudTtsModel.LIGHTER).speak("မင်္ဂလာပါ။"))
        val next = GeminiTts(fake, scope, model = CloudTtsModel.LIGHTER)
        assertEquals("none", next.fallback)
        collect(next.speak("Invented English."))
        assertEquals(listOf(standard, lite), fake.calls.map { it.model })
    }

    @Test
    fun `after a refusal, warm-up never re-renders or overwrites Standard's kept lines`() = runBlocking<Unit> {
        val a = "Invented kept one."
        val b = "Invented kept two."
        val fresh = "Invented kept three."
        fun key(text: String) = BundledLines.cloudKey(
            standard, CloudSpeechWire.VOICE, CloudSpeechWire.OUTPUT_RATE, text, 0, CloudSpeechWire.STYLE,
        )
        val kept = ConcurrentHashMap<String, ByteArray>().apply {
            put(key(a), byteArrayOf(9, 9))
            put(key(b), byteArrayOf(8, 8))
        }
        val fake = FakeGemini { c -> if (c.model == lite) StreamOutcome.HttpError(404, "not found") else null }
        val tts = GeminiTts(fake, scope, keepLines = setOf(a, b, fresh), kept = kept, model = CloudTtsModel.LIGHTER)
        assertEquals("all three are due on the lighter model", 3, tts.warm(listOf(a, b, fresh)))
        withTimeout(5_000) { while (kept[key(fresh)] == null) delay(10) }
        delay(100)
        assertEquals(1, fake.calls.count { it.model == lite })
        assertEquals(listOf(fresh), fake.calls.filter { it.model == standard }.map { it.text })
        assertArrayEquals(byteArrayOf(9, 9), kept[key(a)])
        assertArrayEquals(byteArrayOf(8, 8), kept[key(b)])
        assertEquals(0, tts.warm(listOf(a, b, fresh)))
    }

    @Test
    fun `a fallback a warm-up met is no turn's, and a turn's own move to Standard is flagged on its readout`() =
        runBlocking<Unit> {
            // Turn-timing review r2 and tts-lite r3: both fallbacks are logged once a conversation, so the
            // warm-up's must say warm=1 or the next turn wears it; the model move had no flag at all.
            val line = "Invented kept."
            val voiceLogs = Collections.synchronizedList(mutableListOf<String>())
            val refusedVoice = FakeGemini { c ->
                StreamOutcome.HttpError(400, "No matching speaker voice found for name: ${c.voice}")
                    .takeIf { c.voice == "en-xx-invented" }
            }
            val voiceKept = ConcurrentHashMap<String, ByteArray>()
            val warmer = GeminiTts(
                refusedVoice, scope, log = { voiceLogs.add(it) }, keepLines = setOf(line),
                kept = voiceKept, voice = "en-xx-invented",
            )
            assertEquals(1, warmer.warm(listOf(line)))
            withTimeout(5_000) { while (voiceLogs.none { it.startsWith("tts_voice_fallback") }) delay(10) }
            val voiceLine = voiceLogs.single { it.startsWith("tts_voice_fallback") }
            assertTrue(voiceLine, voiceLine.endsWith(" warm=1"))
            assertEquals(null, TurnMark.ofSpeechLine(voiceLine))
            withTimeout(5_000) { while (voiceKept.isEmpty()) delay(10) }
            delay(100)

            GeminiTts.forgetRefusedVoiceForTest()
            val logs = Collections.synchronizedList(mutableListOf<String>())
            val refusedLite = FakeGemini { c ->
                if (c.model == lite) StreamOutcome.HttpError(404, "not found") else null
            }
            val liteKept = ConcurrentHashMap<String, ByteArray>()
            val warmLite = GeminiTts(
                refusedLite, scope, log = { logs.add(it) }, keepLines = setOf(line), kept = liteKept,
                model = CloudTtsModel.LIGHTER,
            )
            assertEquals(1, warmLite.warm(listOf(line)))
            withTimeout(5_000) { while (logs.none { it.startsWith("tts_model_fallback") }) delay(10) }
            val warmLine = logs.single { it.startsWith("tts_model_fallback") }
            assertEquals("tts_model_fallback from=$lite to=$standard reason=http_404 warm=1", warmLine)
            assertEquals(null, TurnMark.ofSpeechLine(warmLine))

            // The warm-up done (Standard spoke it, and so parked the lighter model), then a fresh process,
            // so the lighter model is asked again and refused in a turn.
            withTimeout(5_000) { while (liteKept.isEmpty()) delay(10) }
            delay(100)
            GeminiTts.forgetRefusedVoiceForTest()
            logs.clear()
            val spoken = GeminiTts(refusedLite, scope, log = { logs.add(it) }, model = CloudTtsModel.LIGHTER)
            collect(spoken.speak("Invented first."))
            val turnLine = logs.single { it.startsWith("tts_model_fallback") }
            assertEquals(TurnMark.FellBack("voice_model"), TurnMark.ofSpeechLine(turnLine))
        }

    /**
     * Repro for the test above: its read of the warm-up's log lines, with one line forced to land
     * mid-read. The warm-up's lines wait for warm() to log first, so the read starts on that line.
     */
    @Test
    fun `a line the warm-up logs while its log is read never breaks the read`() = runBlocking<Unit> {
        val line = "Invented kept."
        val lines = Collections.synchronizedList(mutableListOf<String>())
        val warmSaid = CountDownLatch(1)
        val reading = CountDownLatch(1)
        val wroteMidRead = CountDownLatch(1)
        val refusedVoice = FakeGemini { c ->
            StreamOutcome.HttpError(400, "No matching speaker voice found for name: ${c.voice}")
                .takeIf { c.voice == "en-xx-invented" }
        }
        val log: (String) -> Unit = { l ->
            if (!l.startsWith("tts_warm")) warmSaid.await(5, TimeUnit.SECONDS)
            if (l.startsWith("tts_cloud")) reading.await(5, TimeUnit.SECONDS)
            lines.add(l)
            if (l.startsWith("tts_cloud")) wroteMidRead.countDown()
        }
        val kept = ConcurrentHashMap<String, ByteArray>()
        val warmer = GeminiTts(
            refusedVoice, scope, log = log, keepLines = setOf(line), kept = kept, voice = "en-xx-invented",
        )
        assertEquals(1, warmer.warm(listOf(line)))
        warmSaid.countDown()
        fun fellBackPausingOnce(l: String): Boolean {
            if (reading.count > 0L) {
                reading.countDown()
                wroteMidRead.await(5, TimeUnit.SECONDS)
            }
            return l.startsWith("tts_voice_fallback")
        }
        val read = runCatching { lines.none(::fellBackPausingOnce) }
        withTimeout(5_000) { while (kept.isEmpty()) delay(10) }
        read.getOrThrow()
        assertEquals("the warm-up never logged during the read", 0L, wroteMidRead.count)
        assertTrue(lines.any { it.startsWith("tts_voice_fallback") })
    }

    @Test
    fun `a kept line says it came from memory, a fresh render does not`() = runBlocking<Unit> {
        val line = "Invented kept."
        val kept = ConcurrentHashMap<String, ByteArray>()
        val tts = GeminiTts(FakeGemini(), scope, keepLines = setOf(line), kept = kept)
        val first = tts.speak(line)
        collect(first)
        assertFalse(first.fromMemory)
        val again = tts.speak(line)
        collect(again)
        assertTrue(again.fromMemory)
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
            sentAtMs = 3_460, byteAtMs = 4_100, chars = 31, fromMemory = false, filler = true,
        )
        assertEquals(
            "tts_first_audio model=gemini-3.8-flash-lite-tts fallback=model_http_400+voice text_ms=2400 sent_ms=2460 " +
                "byte_ms=3100 played_ms=3150 voice_ms=640 chars=31 from_memory=0 filler=1",
            marks.line(playedAtMs = 4_150),
        )
        val bare = TtsFirstAudio(1_000, standard, "none", null, null, 1_500, 0, fromMemory = true, filler = false)
            .line(null)
        assertEquals(
            "tts_first_audio model=gemini-3.8-flash-tts fallback=none text_ms=none sent_ms=none byte_ms=500 " +
                "played_ms=none voice_ms=none chars=0 from_memory=1 filler=0",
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
