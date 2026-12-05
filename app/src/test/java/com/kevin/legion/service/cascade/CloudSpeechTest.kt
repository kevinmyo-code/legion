@file:Suppress("MaxLineLength", "ReturnCount", "EmptyFunctionBlock") // test fixtures: invented JSON and wire frames read best on one line

package com.kevin.legion.service.cascade

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * The cloud fallback's speech ([GeminiStt], [GeminiTts], [CloudSpeech], [CloudSpeechWire]) against a
 * fake Gemini transport. Invented speech and text only. Robolectric only for `org.json`.
 */
@RunWith(RobolectricTestRunner::class)
class CloudSpeechTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun textEv(t: String) = JSONObject().put(
        "candidates",
        JSONArray().put(JSONObject().put("content", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", t))))),
    )

    private fun audioEv(vararg chunks: ByteArray) = JSONObject().put(
        "candidates",
        JSONArray().put(
            JSONObject().put(
                "content",
                JSONObject().put(
                    "parts",
                    JSONArray().apply {
                        chunks.forEach { put(JSONObject().put("inlineData", JSONObject().put("mimeType", "audio/L16;codec=pcm;rate=24000").put("data", it.toByteString().base64()))) }
                    },
                ),
            ),
        ),
    )

    private fun usageEv(prompt: Int, out: Int) =
        JSONObject().put("usageMetadata", JSONObject().put("promptTokenCount", prompt).put("candidatesTokenCount", out))

    private fun pcm(ms: Int) = ByteArray(ms * 32) { (it % 7).toByte() }

    private suspend fun collect(clip: SpeechClip): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for (f in clip.frames) out.write(f)
        return out.toByteArray()
    }

    // --- request shapes -------------------------------------------------------------------------

    @Test
    fun `the transcription request carries the utterance as an inline WAV and an instruction to only transcribe`() {
        val audio = pcm(500)
        val body = CloudSpeechWire.transcribe(audio)
        val part = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getJSONObject("inlineData")
        assertEquals("audio/wav", part.getString("mimeType"))
        val wav = part.getString("data").decodeBase64()!!.toByteArray()
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals(44 + audio.size, wav.size)
        assertEquals(44, CloudSpeechWire.wavHeaderLength(wav))
        // 16 kHz in the header, little-endian.
        assertEquals(16_000, (wav[24].toInt() and 0xff) or ((wav[25].toInt() and 0xff) shl 8) or ((wav[26].toInt() and 0xff) shl 16))
        assertArrayEquals(audio, wav.copyOfRange(44, wav.size))
        val instruction = body.getJSONObject("systemInstruction").getJSONArray("parts").getJSONObject(0).getString("text")
        assertTrue(instruction.contains("never answer"))
        // Never tools or a cache on a transcription: nothing can run from it.
        assertFalse(body.has("tools"))
        assertFalse(body.has("cachedContent"))
    }

    @Test
    fun `the voice request asks for audio in Alfred's default voice, in the 3_8 shape`() {
        assertEquals("en-gb-advisor-3", CloudSpeechWire.VOICE)
        assertEquals("Puck", CloudSpeechWire.FALLBACK_VOICE)
        val now = CloudSpeechWire.speak("Invented line.")
        val cfg = now.getJSONObject("generationConfig")
        assertEquals("AUDIO", cfg.getJSONArray("responseModalities").getString(0))
        assertEquals("en-gb-advisor-3", cfg.getJSONObject("speechConfig").getJSONObject("voiceConfig").getString("voice"))
        assertEquals("Invented line.", now.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text"))
    }

    @Test
    fun `every clip carries the one fixed style beside its text, never in it, and never a name`() {
        val part = CloudSpeechWire.speak("Invented line.")
            .getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0)
        assertEquals("Invented line.", part.getString("text"))
        assertEquals(CloudSpeechWire.STYLE, part.getJSONObject("speechMetadata").getString("style"))
        // The assistant's name is swappable (CLAUDE.md section 1): the style names no one.
        for (name in listOf("Alfred", "Moose", "LEGION")) {
            assertFalse(CloudSpeechWire.STYLE.contains(name, ignoreCase = true))
        }
        assertFalse(CloudSpeechWire.speak("Invented line.", style = null).toString().contains("speechMetadata"))
    }

    @Test
    fun `a 400 on a styled clip sends it again without, and once that speaks no clip sends it`() = runBlocking<Unit> {
        GeminiTts.forgetRefusedVoiceForTest()
        val styled = Collections.synchronizedList(mutableListOf<Boolean>())
        val fake = FakeGemini { _, body, on ->
            val part = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0)
            val hasStyle = part.has("speechMetadata")
            styled.add(hasStyle)
            if (hasStyle) {
                // Google's generic refusal names no field: the retry is what tells.
                StreamOutcome.HttpError(400, INVALID_ARGUMENT)
            } else {
                on(audioEv(byteArrayOf(1, 2)))
                StreamOutcome.Ok
            }
        }
        val logs = Collections.synchronizedList(mutableListOf<String>())
        val tts = GeminiTts(fake, scope, log = { logs.add(it) })
        assertArrayEquals(byteArrayOf(1, 2), collect(tts.speak("Invented first.")))
        assertArrayEquals(byteArrayOf(1, 2), collect(tts.speak("Invented second.")))
        assertEquals(listOf(true, false, false), styled)
        assertEquals(1, logs.count { it == "tts_style_off" })
        GeminiTts.forgetRefusedVoiceForTest()
    }

    @Test
    fun `a 400 the clip gets without the style too fails it, and the style stays on`() = runBlocking<Unit> {
        GeminiTts.forgetRefusedVoiceForTest()
        assertTrue(GeminiTts.mayBeStyle(StreamOutcome.HttpError(400, INVALID_ARGUMENT)))
        assertTrue(GeminiTts.mayBeStyle(StreamOutcome.HttpError(400, EMPTY_TEXT)))
        assertFalse(GeminiTts.mayBeStyle(StreamOutcome.HttpError(400, UNKNOWN_VOICE)))
        assertFalse(GeminiTts.mayBeStyle(StreamOutcome.HttpError(500, INVALID_ARGUMENT)))
        val styled = Collections.synchronizedList(mutableListOf<Boolean>())
        val fake = FakeGemini { _, body, _ ->
            val part = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0)
            styled.add(part.has("speechMetadata"))
            StreamOutcome.HttpError(400, EMPTY_TEXT)
        }
        val logs = Collections.synchronizedList(mutableListOf<String>())
        val tts = GeminiTts(fake, scope, log = { logs.add(it) })
        val clip = tts.speak("Invented.")
        collect(clip)
        assertEquals(TtsOutcome.Failed("http_400"), clip.outcome())
        assertEquals(listOf(true, false), styled)
        // Not the style's fault: the next clip still asks for it.
        collect(tts.speak("Invented again."))
        assertEquals(listOf(true, false, true, false), styled)
        assertFalse(logs.contains("tts_style_off"))
        GeminiTts.forgetRefusedVoiceForTest()
    }

    /** Each request's voice and whether it carried the style, in order. */
    private fun sent(fake: FakeGemini): List<Pair<String, Boolean>> = fake.calls.map { (_, body) ->
        val part = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0)
        val voice = body.getJSONObject("generationConfig").getJSONObject("speechConfig")
            .getJSONObject("voiceConfig").getString("voice")
        voice to part.has("speechMetadata")
    }

    @Test
    fun `a styled 400, then the voice refused unstyled, still goes to Puck, and the style stays on`() =
        runBlocking<Unit> {
            GeminiTts.forgetRefusedVoiceForTest()
            val fake = FakeGemini { _, body, on ->
                val styled = body.toString().contains("speechMetadata")
                val v = body.getJSONObject("generationConfig").getJSONObject("speechConfig")
                    .getJSONObject("voiceConfig").getString("voice")
                when {
                    v == "en-xx-invented" && styled -> StreamOutcome.HttpError(400, INVALID_ARGUMENT)
                    v == "en-xx-invented" -> StreamOutcome.HttpError(400, UNKNOWN_VOICE)
                    else -> {
                        on(audioEv(byteArrayOf(7, 8)))
                        StreamOutcome.Ok
                    }
                }
            }
            val logs = Collections.synchronizedList(mutableListOf<String>())
            val tts = GeminiTts(fake, scope, log = { logs.add(it) }, voice = "en-xx-invented")
            assertArrayEquals(byteArrayOf(7, 8), collect(tts.speak("Invented first.")))
            // The 400 was the voice's: Puck is asked styled, and the style is not turned off.
            assertEquals(listOf("en-xx-invented" to true, "en-xx-invented" to false, "Puck" to true), sent(fake))
            assertEquals(1, logs.count { it.startsWith("tts_voice_fallback") })
            assertFalse(logs.contains("tts_style_off"))
            collect(tts.speak("Invented second."))
            assertEquals("Puck" to true, sent(fake).last())
            GeminiTts.forgetRefusedVoiceForTest()
        }

    @Test
    fun `the voice refused, then Puck's styled 400, speaks Puck unstyled and turns the style off`() =
        runBlocking<Unit> {
            GeminiTts.forgetRefusedVoiceForTest()
            val fake = FakeGemini { _, body, on ->
                val styled = body.toString().contains("speechMetadata")
                val v = body.getJSONObject("generationConfig").getJSONObject("speechConfig")
                    .getJSONObject("voiceConfig").getString("voice")
                when {
                    v == "en-xx-invented" -> StreamOutcome.HttpError(400, UNKNOWN_VOICE)
                    styled -> StreamOutcome.HttpError(400, INVALID_ARGUMENT)
                    else -> {
                        on(audioEv(byteArrayOf(7, 8)))
                        StreamOutcome.Ok
                    }
                }
            }
            val logs = Collections.synchronizedList(mutableListOf<String>())
            val tts = GeminiTts(fake, scope, log = { logs.add(it) }, voice = "en-xx-invented")
            assertArrayEquals(byteArrayOf(7, 8), collect(tts.speak("Invented first.")))
            assertEquals(listOf("en-xx-invented" to true, "Puck" to true, "Puck" to false), sent(fake))
            assertEquals(1, logs.count { it == "tts_style_off" })
            collect(tts.speak("Invented second."))
            assertEquals("Puck" to false, sent(fake).last())
            GeminiTts.forgetRefusedVoiceForTest()
        }

    @Test
    fun `a styled and an unstyled render of a kept line never share an entry, and the APK clip stands in`() =
        runBlocking<Unit> {
            GeminiTts.forgetRefusedVoiceForTest()
            val fake = FakeGemini { _, body, on ->
                on(audioEv(if (body.toString().contains("speechMetadata")) byteArrayOf(1, 1) else byteArrayOf(2, 2)))
                StreamOutcome.Ok
            }
            fun key(style: String?) = BundledLines.cloudKey(
                CloudSpeechWire.TTS_MODEL, CloudSpeechWire.VOICE, CloudSpeechWire.OUTPUT_RATE, "Mm.", 0, style,
            )
            val before = "cloud|${CloudSpeechWire.TTS_MODEL}|${CloudSpeechWire.VOICE}|24000|Mm."
            assertEquals("no style: the key as before styles", before, key(null))
            assertFalse(key(null) == key(CloudSpeechWire.STYLE))
            // An unstyled render of his own, from before the style: never played for a styled clip.
            val kept = ConcurrentHashMap<String, ByteArray>().apply { put(key(null), byteArrayOf(2, 2)) }
            val tts = GeminiTts(fake, scope, keepLines = setOf("Mm."), kept = kept, bundled = { null })
            assertFalse(tts.inHand("Mm."))
            assertArrayEquals(byteArrayOf(1, 1), collect(tts.speak("Mm.")))
            assertArrayEquals(byteArrayOf(1, 1), kept[key(CloudSpeechWire.STYLE)])
            assertArrayEquals("the unstyled entry is untouched", byteArrayOf(2, 2), kept[key(null)])
            // A fresh install: the APK's clip (rendered unstyled) answers until the styled one is rendered.
            val shipped = byteArrayOf(3, 3)
            val fresh = GeminiTts(
                fake, scope, keepLines = setOf("Mm."), kept = ConcurrentHashMap(),
                bundled = { k -> shipped.takeIf { k == key(null) } },
            )
            val asked = fake.calls.size
            assertTrue(fresh.inHand("Mm."))
            assertArrayEquals(shipped, collect(fresh.speak("Mm.")))
            assertEquals("played from the APK, not asked", asked, fake.calls.size)
            // Nor warmed: the shipped line is not re-rendered styled until the clips are.
            assertEquals(0, fresh.warm(listOf("Mm.")))
            assertEquals(asked, fake.calls.size)
            GeminiTts.forgetRefusedVoiceForTest()
        }

    @Test
    fun `a transcript loses wrapping quotes and whitespace, nothing else`() {
        assertEquals("add oat milk", CloudSpeechWire.cleanTranscript("  \"add oat milk\"\n"))
        assertEquals("it's fine", CloudSpeechWire.cleanTranscript("it's fine"))
        assertEquals("", CloudSpeechWire.cleanTranscript("   "))
    }

    // --- speech-to-text -------------------------------------------------------------------------

    @Test
    fun `an utterance is transcribed once, when the phone ends the turn`() = runBlocking<Unit> {
        val logs = Collections.synchronizedList(mutableListOf<String>())
        val metered = Collections.synchronizedList(mutableListOf<String>())
        val fake = FakeGemini { _, _, on ->
            on(textEv("What is the capital "))
            on(textEv("of Testland?"))
            on(usageEv(800, 9))
            StreamOutcome.Ok
        }
        val stt = GeminiStt(fake, scope, meter = { m, _ -> metered.add(m) }, log = { logs.add(it) })
        assertFalse(stt.endsTurns)
        val u = stt.begin()
        u.audio(pcm(300), 0, 300 * 32)
        u.audio(pcm(300), 0, 300 * 32)
        assertEquals("nothing is sent before the end", 0, fake.calls.size)
        u.end()
        val r = u.result(2_000) as SttResult.Text
        assertEquals("What is the capital of Testland?", r.text)
        assertEquals(600L, r.audioMs)
        assertEquals(1, fake.calls.size)
        assertEquals(CloudSpeechWire.STT_MODEL, fake.calls[0].first)
        val sent = fake.calls[0].second.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0)
            .getJSONObject("inlineData").getString("data").decodeBase64()!!.toByteArray()
        assertEquals(44 + 600 * 32, sent.size)
        assertEquals(listOf(CloudSpeechWire.STT_MODEL), metered)
        assertTrue(logs.single().startsWith("stt_cloud_ms="))
        assertTrue(logs.single().contains("prompt=800 out=9"))
    }

    @Test
    fun `a blip too short to be words is not paid for`() = runBlocking<Unit> {
        val fake = FakeGemini { _, _, _ -> error("must not be called") }
        val u = GeminiStt(fake, scope).begin()
        u.audio(pcm(100), 0, 100 * 32)
        u.end()
        assertEquals("", (u.result(1_000) as SttResult.Text).text)
        assertEquals(0, fake.calls.size)
    }

    @Test
    fun `a refused or unreachable transcription is a failure with a token, never an exception`() = runBlocking<Unit> {
        val refused = GeminiStt(FakeGemini { _, _, _ -> StreamOutcome.HttpError(500, "invented") }, scope).begin()
        refused.audio(pcm(400), 0, 400 * 32)
        refused.end()
        assertEquals(SttResult.Failed("http_500"), refused.result(1_000))
        val offline = GeminiStt(FakeGemini { _, _, _ -> StreamOutcome.Network("UnknownHostException") }, scope).begin()
        offline.audio(pcm(400), 0, 400 * 32)
        offline.end()
        assertEquals(SttResult.Failed("network_UnknownHostException"), offline.result(1_000))
    }

    @Test
    fun `a dropped or server-failed request is tried once more, a refused one is not`() = runBlocking<Unit> {
        var sttCalls = 0
        val flaky = FakeGemini { _, _, on ->
            if (sttCalls++ == 0) {
                StreamOutcome.Network("SocketTimeoutException")
            } else {
                on(textEv("Invented words."))
                StreamOutcome.Ok
            }
        }
        val u = GeminiStt(flaky, scope).begin()
        u.audio(pcm(400), 0, 400 * 32)
        u.end()
        assertEquals("Invented words.", (u.result(2_000) as SttResult.Text).text)
        assertEquals(2, flaky.calls.size)

        val refused = FakeGemini { _, _, _ -> StreamOutcome.HttpError(403, "invented") }
        val r = GeminiStt(refused, scope).begin()
        r.audio(pcm(400), 0, 400 * 32)
        r.end()
        assertEquals(SttResult.Failed("http_403"), r.result(2_000))
        assertEquals("a 4xx would fail again: no retry", 1, refused.calls.size)

        var ttsCalls = 0
        val flakyVoice = FakeGemini { _, _, on ->
            if (ttsCalls++ == 0) {
                StreamOutcome.HttpError(503, "invented")
            } else {
                on(audioEv(byteArrayOf(5, 6)))
                StreamOutcome.Ok
            }
        }
        assertArrayEquals(byteArrayOf(5, 6), collect(GeminiTts(flakyVoice, scope).speak("Invented.")))
        assertEquals(2, flakyVoice.calls.size)
    }

    @Test
    fun `a slow transcription times out, and its request is cancelled`() = runBlocking<Unit> {
        val cancelled = CompletableDeferred<Unit>()
        val fake = FakeGemini { _, _, _ ->
            try {
                awaitCancellation()
            } finally {
                cancelled.complete(Unit)
            }
        }
        val u = GeminiStt(fake, scope).begin()
        u.audio(pcm(400), 0, 400 * 32)
        u.end()
        assertEquals(SttResult.Failed("timeout"), u.result(150))
        withTimeout(2_000) { cancelled.await() }
    }

    @Test
    fun `transcription is pinned to English and carries the vocabulary line when there is one`() {
        val plain = CloudSpeechWire.transcribe(pcm(300)).getJSONObject("systemInstruction").getJSONArray("parts")
            .getJSONObject(0).getString("text")
        assertTrue(plain.contains("English"))
        assertFalse(plain.contains("in the language they speak"))
        assertFalse(plain.contains("Words he often says"))
        val hint = SttGuard.hint()
        val withHint = CloudSpeechWire.transcribe(pcm(300), hint).getJSONObject("systemInstruction")
            .getJSONArray("parts").getJSONObject(0).getString("text")
        assertTrue(withHint.endsWith(hint))
    }

    @Test
    fun `a request that hangs is abandoned and the same audio asked again once, on a fresh call`() = runBlocking<Unit> {
        var n = 0
        val fake = FakeGemini { _, _, onEvent ->
            if (n++ == 0) awaitCancellation()
            onEvent(textEv("Clear the codes on the invented truck."))
            onEvent(usageEv(80, 9))
            StreamOutcome.Ok
        }
        val logs = Collections.synchronizedList(mutableListOf<String>())
        val stt = GeminiStt(fake, scope, log = { logs.add(it) }, attemptTimeoutMs = { 200L })
        val r = withTimeout(3_000) { stt.transcribe(pcm(400)) }
        assertEquals("Clear the codes on the invented truck.", (r as SttResult.Text).text)
        assertEquals(2, fake.calls.size)
        // The same audio both times.
        assertEquals(fake.calls[0].second.toString(), fake.calls[1].second.toString())
        assertTrue(logs.any { it.startsWith("stt_cloud_retry after=hung_200") })
    }

    @Test
    fun `a slow request gets an identical second one beside it, and the first answer back is the transcript`() = runBlocking<Unit> {
        var n = 0
        val fake = FakeGemini { _, _, onEvent ->
            if (n++ == 0) awaitCancellation()
            onEvent(textEv("Invented hedged words."))
            StreamOutcome.Ok
        }
        val logs = Collections.synchronizedList(mutableListOf<String>())
        val stt = GeminiStt(fake, scope, log = { logs.add(it) }, attemptTimeoutMs = { 5_000L }, hedgeAfterMs = { 100L })
        val t0 = System.currentTimeMillis()
        val r = withTimeout(3_000) { stt.transcribe(pcm(400)) }
        assertEquals("Invented hedged words.", (r as SttResult.Text).text)
        assertTrue("took ${System.currentTimeMillis() - t0} ms", System.currentTimeMillis() - t0 < 2_000)
        assertEquals(2, fake.calls.size)
        assertEquals(fake.calls[0].second.toString(), fake.calls[1].second.toString())
        assertTrue(logs.any { it == "stt_cloud_hedge after_ms=100" })
        assertTrue(logs.any { it == "stt_cloud_hedge_won second" })
    }

    @Test
    fun `a speculative draft is not hedged, a slow first request is waited for`() = runBlocking<Unit> {
        val fake = FakeGemini { _, _, onEvent ->
            delay(300)
            onEvent(textEv("Invented draft words."))
            StreamOutcome.Ok
        }
        val stt = GeminiStt(fake, scope, attemptTimeoutMs = { 5_000L }, hedgeAfterMs = { 50L })
        val r = withTimeout(3_000) { stt.transcribe(pcm(400), hedged = false) }
        assertEquals("Invented draft words.", (r as SttResult.Text).text)
        assertEquals(1, fake.calls.size)
    }

    @Test
    fun `two hung requests end as a timeout well inside the final deadline`() = runBlocking<Unit> {
        val fake = FakeGemini { _, _, _ -> awaitCancellation() }
        val stt = GeminiStt(fake, scope, attemptTimeoutMs = { 150L })
        val t0 = System.currentTimeMillis()
        assertEquals(SttResult.Failed("timeout"), withTimeout(3_000) { stt.transcribe(pcm(400)) })
        assertTrue(System.currentTimeMillis() - t0 < 1_500)
        assertEquals(2, fake.calls.size)
        assertTrue(2 * GeminiStt.ATTEMPT_CAP_MS < CascadeTimings.CLOUD_STT_FINAL_TIMEOUT_MS)
    }

    @Test
    fun `a longer utterance gets a longer transcription deadline, capped`() {
        assertEquals(3_500L, GeminiStt.attemptTimeoutFor(1_000))
        assertEquals(3_500L, GeminiStt.attemptTimeoutFor(4_000))
        assertEquals(4_000L, GeminiStt.attemptTimeoutFor(4_001))
        assertEquals(4_000L, GeminiStt.attemptTimeoutFor(5_000))
        assertEquals(4_500L, GeminiStt.attemptTimeoutFor(6_000))
        assertEquals(7_500L, GeminiStt.attemptTimeoutFor(12_000))
        assertEquals(8_000L, GeminiStt.attemptTimeoutFor(28_000))
    }

    @Test
    fun `a hung request on the real transport is abandoned at the attempt timeout and asked again`() = runBlocking<Unit> {
        // A local socket that accepts and never answers: OkHttp blocks in execute(), as on a hung call.
        val server = java.net.ServerSocket(0)
        val accepted = AtomicInteger(0)
        val held = Collections.synchronizedList(mutableListOf<java.net.Socket>())
        val acceptor = Thread {
            runCatching { while (true) { held.add(server.accept()); accepted.incrementAndGet() } }
        }.apply { isDaemon = true; start() }
        try {
            val transport = OkHttpGemini(key = { "invented-key" }, api = "http://127.0.0.1:${server.localPort}/v1beta")
            val stt = GeminiStt(transport, scope, attemptTimeoutMs = { 400L })
            val t0 = System.currentTimeMillis()
            assertEquals(SttResult.Failed("timeout"), withTimeout(5_000) { stt.transcribe(pcm(400)) })
            assertTrue("took ${System.currentTimeMillis() - t0} ms", System.currentTimeMillis() - t0 < 2_500)
            withTimeout(2_000) { while (accepted.get() < 2) delay(20) }
            assertEquals("a fresh call for the retry", 2, accepted.get())
        } finally {
            server.close()
            held.forEach { runCatching { it.close() } }
            acceptor.interrupt()
        }
    }

    @Test
    fun `a reply's clip never waits behind warm-up fetches`() = runBlocking<Unit> {
        val release = CompletableDeferred<Unit>()
        val fake = FakeGemini { _, body, onEvent ->
            val text = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text")
            if (text.startsWith("Warm")) release.await()
            onEvent(audioEv(byteArrayOf(7, 7)))
            StreamOutcome.Ok
        }
        val lines = (1..40).map { "Warm line $it." }.toSet()
        val tts = GeminiTts(fake, scope, keepLines = lines, kept = ConcurrentHashMap(), voice = "Puck")
        assertEquals(40, tts.warm(lines))
        // Warming again sends nothing new while the first are in flight.
        assertEquals(0, tts.warm(lines))
        val reply = tts.speak("Invented answer.")
        assertArrayEquals(byteArrayOf(7, 7), withTimeout(1_500) { collect(reply) })
        release.complete(Unit)
    }

    @Test
    fun `a clip sent in the refused voice is retried in Puck even when another clip flipped first`() = runBlocking<Unit> {
        GeminiTts.forgetRefusedVoiceForTest()
        val gate = CompletableDeferred<Unit>()
        val fake = FakeGemini { _, body, onEvent ->
            val v = body.getJSONObject("generationConfig").getJSONObject("speechConfig").getJSONObject("voiceConfig").optString("voice")
            if (v == "en-xx-invented") {
                gate.await()
                StreamOutcome.HttpError(400, UNKNOWN_VOICE)
            } else {
                onEvent(audioEv(byteArrayOf(3, 4)))
                StreamOutcome.Ok
            }
        }
        val tts = GeminiTts(fake, scope, voice = "en-xx-invented")
        val a = tts.speak("Invented one.")
        val b = tts.speak("Invented two.")
        gate.complete(Unit)
        assertArrayEquals(byteArrayOf(3, 4), withTimeout(2_000) { collect(a) })
        assertArrayEquals(byteArrayOf(3, 4), withTimeout(2_000) { collect(b) })
        // A later conversation starts in Puck: the refused voice is not asked again for a while.
        val later = FakeGemini { _, body, onEvent ->
            val v = body.getJSONObject("generationConfig").getJSONObject("speechConfig").getJSONObject("voiceConfig").optString("voice")
            assertEquals("Puck", v)
            onEvent(audioEv(byteArrayOf(5)))
            StreamOutcome.Ok
        }
        collect(GeminiTts(later, scope, voice = "en-xx-invented").speak("Invented three."))
        GeminiTts.forgetRefusedVoiceForTest()
    }

    @Test
    fun `a voice Google refuses by name falls back to Puck, never silence, and its clips are keyed by voice`() = runBlocking<Unit> {
        GeminiTts.forgetRefusedVoiceForTest()
        val voices = Collections.synchronizedList(mutableListOf<String>())
        val fake = FakeGemini { _, body, onEvent ->
            val vc = body.getJSONObject("generationConfig").getJSONObject("speechConfig").getJSONObject("voiceConfig")
            val v = vc.optString("voice")
            voices.add(v)
            if (v == "en-xx-other") {
                StreamOutcome.HttpError(400, UNKNOWN_VOICE)
            } else {
                onEvent(audioEv(byteArrayOf(1, 2)))
                StreamOutcome.Ok
            }
        }
        val kept = ConcurrentHashMap<String, ByteArray>()
        val logs = Collections.synchronizedList(mutableListOf<String>())
        val tts = GeminiTts(fake, scope, log = { logs.add(it) }, keepLines = setOf("Listening."), kept = kept, voice = "en-xx-other")
        assertArrayEquals(byteArrayOf(1, 2), collect(tts.speak("Listening.")))
        assertEquals("Puck", voices.last())
        // The kept clip is filed under the voice that spoke it.
        assertTrue(kept.keys.single().contains("|Puck|"))
        assertTrue(tts.performsTags)
        // A second line goes straight to Puck; the fallback is logged once.
        collect(tts.speak("Invented second line."))
        assertEquals(1, logs.count { it.startsWith("tts_voice_fallback") })
        GeminiTts.forgetRefusedVoiceForTest()
    }

    @Test
    fun `a voice id is kept only if Google speaks a test line in it`() = runBlocking<Unit> {
        val fake = FakeGemini { _, body, onEvent ->
            val v = body.getJSONObject("generationConfig").getJSONObject("speechConfig").getJSONObject("voiceConfig")
                .optString("voice")
            if (v == "en-gb-invented") {
                onEvent(audioEv(byteArrayOf(1, 2)))
                StreamOutcome.Ok
            } else {
                StreamOutcome.HttpError(400, UNKNOWN_VOICE)
            }
        }
        assertTrue(VoiceEngineSettings.testVoice("en-gb-invented", fake))
        assertFalse("a bad id fails, never falls back to Puck", VoiceEngineSettings.testVoice("en-gb-nope", fake))
        assertFalse("nothing odd is sent", VoiceEngineSettings.testVoice("a b; c", fake))
    }

    @Test
    fun `closing the cloud voice ends a pending transcription at once`() = runBlocking<Unit> {
        val fake = FakeGemini { _, _, _ -> awaitCancellation() }
        val cloud = CloudSpeech.create(scope, fake)
        val u = cloud.stt.begin()
        u.audio(pcm(400), 0, 400 * 32)
        u.end()
        delay(50)
        cloud.close("test")
        val r = withTimeout(1_000) { u.result(10_000) }
        assertTrue("got $r", r is SttResult.Failed)
    }

    // --- text-to-speech -------------------------------------------------------------------------

    @Test
    fun `a clip plays its streamed audio in order, whole samples only`() = runBlocking<Unit> {
        val logs = Collections.synchronizedList(mutableListOf<String>())
        val fake = FakeGemini { _, _, on ->
            on(audioEv(byteArrayOf(1, 2, 3)))
            on(audioEv(byteArrayOf(4, 5), byteArrayOf(6)))
            on(usageEv(12, 100))
            StreamOutcome.Ok
        }
        val tts = GeminiTts(fake, scope, log = { logs.add(it) })
        assertEquals(24_000, tts.sampleRate)
        assertFalse(tts.streamsText)
        val clip = tts.speak("Invented line.")
        val frames = mutableListOf<ByteArray>()
        for (f in clip.frames) frames.add(f)
        assertTrue("every frame is whole samples", frames.all { it.size % 2 == 0 })
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6), frames.fold(ByteArray(0)) { a, b -> a + b })
        assertTrue(clip.outcome() is TtsOutcome.Done)
        assertEquals(CloudSpeechWire.TTS_MODEL, fake.calls.single().first)
        assertTrue(logs.single().startsWith("tts_cloud first_ms="))
    }

    @Test
    fun `a WAV header at the start of a clip is never played`() = runBlocking<Unit> {
        val body = byteArrayOf(9, 8, 7, 6)
        val fake = FakeGemini { _, _, on ->
            on(audioEv(CloudSpeechWire.wav(body, 24_000)))
            StreamOutcome.Ok
        }
        assertArrayEquals(body, collect(GeminiTts(fake, scope).speak("Invented.")))
    }

    @Test
    fun `only Google's two voice refusals move a clip to Puck, any other 400 fails it with no memory`() = runBlocking<Unit> {
        for (refusal in listOf(UNKNOWN_VOICE, EMPTY_VOICE)) {
            GeminiTts.forgetRefusedVoiceForTest()
            val voices = Collections.synchronizedList(mutableListOf<String>())
            val fake = FakeGemini { _, body, on ->
                val v = body.getJSONObject("generationConfig").getJSONObject("speechConfig").getJSONObject("voiceConfig").getString("voice")
                voices.add(v)
                if (v == "Puck") {
                    on(audioEv(byteArrayOf(1, 2)))
                    StreamOutcome.Ok
                } else {
                    StreamOutcome.HttpError(400, refusal)
                }
            }
            assertArrayEquals(refusal, byteArrayOf(1, 2), collect(GeminiTts(fake, scope, voice = "en-xx-invented").speak("Invented.")))
            assertEquals(refusal, listOf("en-xx-invented", "Puck"), voices)
        }
        GeminiTts.forgetRefusedVoiceForTest()
        val voices = Collections.synchronizedList(mutableListOf<String>())
        val other = FakeGemini { _, body, _ ->
            voices.add(body.getJSONObject("generationConfig").getJSONObject("speechConfig").getJSONObject("voiceConfig").getString("voice"))
            StreamOutcome.HttpError(400, EMPTY_TEXT)
        }
        val clip = GeminiTts(other, scope, voice = "en-xx-invented").speak("Invented.")
        collect(clip)
        assertEquals(TtsOutcome.Failed("http_400"), clip.outcome())
        // No Puck; the one second try is the same voice without the style.
        assertEquals(listOf("en-xx-invented", "en-xx-invented"), voices)
        // Nothing remembered: the next conversation asks in his voice again.
        val next = FakeGemini { _, body, on ->
            assertEquals("en-xx-invented", body.getJSONObject("generationConfig").getJSONObject("speechConfig").getJSONObject("voiceConfig").getString("voice"))
            on(audioEv(byteArrayOf(5)))
            StreamOutcome.Ok
        }
        collect(GeminiTts(next, scope, voice = "en-xx-invented").speak("Invented again."))
    }

    @Test
    fun `a clip with no audio by the first-audio deadline is asked again once, then fails, never hangs`() = runBlocking<Unit> {
        val tries = AtomicInteger(0)
        val hangsOnce = FakeGemini { _, _, on ->
            if (tries.incrementAndGet() == 1) awaitCancellation()
            on(audioEv(byteArrayOf(9, 9)))
            StreamOutcome.Ok
        }
        val clip = GeminiTts(hangsOnce, scope, firstAudioDeadlineMs = 200).speak("Invented.")
        assertArrayEquals(byteArrayOf(9, 9), withTimeout(1_500) { collect(clip) })
        assertEquals(2, tries.get())
        val always = AtomicInteger(0)
        val hangs = FakeGemini { _, _, _ ->
            always.incrementAndGet()
            awaitCancellation()
        }
        val dead = GeminiTts(hangs, scope, firstAudioDeadlineMs = 200).speak("Invented.")
        val outcome = withTimeout(1_500) { dead.outcome() }
        assertEquals(TtsOutcome.Failed("network_first_audio_timeout"), outcome)
        assertEquals("one retry, no more", 2, always.get())
        // The reply's own wait is longer than both tries, so the retry is never cut short.
        assertTrue(CascadeTimings.CLOUD_TTS_FIRST_AUDIO_TIMEOUT_MS > 2 * GeminiTts.FIRST_AUDIO_MS)
    }

    @Test
    fun `an error or a silent answer fails the clip with a token`() = runBlocking<Unit> {
        val err = GeminiTts(FakeGemini { _, _, _ -> StreamOutcome.HttpError(503, "invented") }, scope).speak("Invented.")
        assertEquals(0, collect(err).size)
        assertEquals(TtsOutcome.Failed("http_503"), err.outcome())
        val silent = GeminiTts(FakeGemini { _, _, _ -> StreamOutcome.Ok }, scope).speak("Invented.")
        collect(silent)
        assertEquals(TtsOutcome.Failed("no_audio"), silent.outcome())
    }

    @Test
    fun `cancelling a clip stops its request`() = runBlocking<Unit> {
        val cancelled = CompletableDeferred<Unit>()
        val fake = FakeGemini { _, _, on ->
            on(audioEv(byteArrayOf(1, 2)))
            try {
                awaitCancellation()
            } finally {
                cancelled.complete(Unit)
            }
        }
        val clip = GeminiTts(fake, scope).speak("Invented.")
        withTimeout(1_000) { clip.frames.receive() }
        clip.cancel()
        assertEquals(TtsOutcome.Cancelled, clip.outcome())
        withTimeout(1_000) { cancelled.await() }
    }

    @Test
    fun `at most two clips are asked for at once`() = runBlocking<Unit> {
        val inFlight = AtomicInteger(0)
        val most = AtomicInteger(0)
        val fake = FakeGemini { _, _, on ->
            most.accumulateAndGet(inFlight.incrementAndGet(), ::maxOf)
            delay(60)
            on(audioEv(byteArrayOf(1, 2)))
            inFlight.decrementAndGet()
            StreamOutcome.Ok
        }
        val tts = GeminiTts(fake, scope)
        val clips = (1..4).map { tts.speak("Sentence $it.") }
        clips.forEach { collect(it) }
        assertEquals(2, most.get())
        assertEquals(4, fake.calls.size)
    }

    @Test
    fun `a scripted line is paid for once, then played from memory`() = runBlocking<Unit> {
        val kept = ConcurrentHashMap<String, ByteArray>()
        val fake = FakeGemini { _, _, on ->
            on(audioEv(byteArrayOf(3, 4, 5, 6)))
            StreamOutcome.Ok
        }
        val tts = GeminiTts(fake, scope, keepLines = setOf("Listening."), kept = kept)
        assertArrayEquals(byteArrayOf(3, 4, 5, 6), collect(tts.speak("Listening.")))
        assertArrayEquals(byteArrayOf(3, 4, 5, 6), collect(tts.speak("Listening.")))
        assertEquals(1, fake.calls.size)
        // A reply sentence is never kept.
        collect(tts.speak("Invented reply."))
        collect(tts.speak("Invented reply."))
        assertEquals(3, fake.calls.size)
    }

    @Test
    fun `warming fetches a kept line once, so its first use is already in hand`() = runBlocking<Unit> {
        val kept = ConcurrentHashMap<String, ByteArray>()
        val fake = FakeGemini { _, _, on ->
            on(audioEv(byteArrayOf(7, 8)))
            StreamOutcome.Ok
        }
        val tts = GeminiTts(fake, scope, keepLines = setOf("Hold on."), kept = kept)
        assertFalse(tts.inHand("Hold on."))
        // Only kept lines are warmed; a line outside the set and a blank one cost nothing.
        assertEquals(1, tts.warm(listOf("Hold on.", "Hold on.", "Invented reply.", " ")))
        withTimeout(2_000) { while (!tts.inHand("Hold on.")) delay(5) }
        assertEquals(1, fake.calls.size)
        assertEquals("already kept: nothing more to fetch", 0, tts.warm(listOf("Hold on.")))
        assertArrayEquals(byteArrayOf(7, 8), collect(tts.speak("Hold on.")))
        assertEquals(1, fake.calls.size)
        assertFalse("a reply sentence is never in hand", tts.inHand("Invented reply."))
    }

    @Test
    fun `a reply speaks through the cloud voice in order, first sentence alone, rest together`() = runBlocking<Unit> {
        val restAsked = CompletableDeferred<Unit>()
        val fake = FakeGemini { _, body, on ->
            val text = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text")
            // The first sentence answers only after the rest is asked and answered: play order must still hold.
            if (text.startsWith("Two")) restAsked.complete(Unit)
            if (text.startsWith("One")) {
                withTimeout(1_000) { restAsked.await() }
                delay(80)
            }
            on(audioEv(text.toByteArray()))
            StreamOutcome.Ok
        }
        val played = Collections.synchronizedList(mutableListOf<String>())
        val speaker = ReplySpeaker(
            tts = GeminiTts(fake, scope),
            scope = scope,
            play = { pcm -> played.add(String(pcm)); true },
            firstFrameTimeoutMs = CascadeTimings.CLOUD_TTS_FIRST_AUDIO_TIMEOUT_MS,
            onFirstAudio = { _, _ -> },
            onClipStarted = {},
            normalise = { it },
        )
        speaker.text("One sentence here. Two sen")
        speaker.text("tences now. Three.")
        speaker.finishText()
        assertEquals(ReplySpeaker.Outcome.Played, withTimeout(3_000) { speaker.await() })
        val asked = fake.calls.map { (_, b) ->
            b.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text")
        }
        // Two clips are fetched at once (two permits), so the order they reach the transport is not
        // fixed; only what each one asked for is. CI caught the two the other way round (2026-12-04).
        assertEquals(listOf("One sentence here.", "Two sentences now. Three."), asked.sorted())
        // The fake echoes the text as audio; an odd trailing byte waits for a next chunk that never comes.
        assertEquals(listOf("One sentence here.", "Two sentences now. Three"), played.map { it.trim() })
    }

    // --- the seam ---------------------------------------------------------------------------------

    @Test
    fun `the cloud backend has no end of turn of its own and its own deadlines`() {
        val cloud = CloudSpeech.create(scope, FakeGemini { _, _, _ -> StreamOutcome.Ok })
        assertEquals(SpeechBackend.Kind.CLOUD, cloud.kind)
        assertFalse(cloud.stt.endsTurns)
        assertEquals(CascadeTimings.CLOUD_STT_FINAL_TIMEOUT_MS, cloud.sttFinalTimeoutMs)
        assertEquals(CascadeTimings.CLOUD_TTS_FIRST_AUDIO_TIMEOUT_MS, cloud.ttsFirstAudioTimeoutMs)
        assertTrue(cloud.sttFinalTimeoutMs > CascadeTimings.STT_FINAL_TIMEOUT_MS)
    }

    @Test
    fun `with streaming off the mic feeds the batch transcriber itself`() {
        val cloud = CloudSpeech.create(scope, okGemini(), streaming = false)
        assertTrue(cloud.stt === cloud.batch)
        assertEquals(17_000L, cloud.sttFinalTimeoutMs)
    }

    @Test
    fun `with streaming on the mic feeds the streaming transcriber, with room for its final wait`() {
        val wire = FakeLiveWire(System::currentTimeMillis)
        val cloud = CloudSpeech.create(scope, okGemini(), streaming = true, connector = wire)
        assertTrue(cloud.stt is StreamingGeminiStt)
        assertTrue(cloud.stt !== cloud.batch)
        assertEquals(19_500L, cloud.sttFinalTimeoutMs)
    }

    @Test
    fun `closing the cloud voice closes an open transcription socket`() = runBlocking<Unit> {
        val wire = FakeLiveWire(System::currentTimeMillis) {
            if (FakeLiveWire.isSetup(it)) server(FakeLiveWire.SETUP_COMPLETE)
        }
        val cloud = CloudSpeech.create(scope, okGemini(), streaming = true, connector = wire, key = { "invented-key" })
        val u = cloud.stt.begin()
        u.audio(pcm(100), 0, 100 * 32)
        withTimeout(2_000) { while (wire.connects == 0 || wire.closed) delay(10) }
        cloud.close("test")
        withTimeout(2_000) { while (!wire.closed) delay(10) }
        assertTrue(withTimeout(1_000) { u.result(10_000) } is SttResult.Failed)
    }

    private fun okGemini() = FakeGemini { _, _, _ -> StreamOutcome.Ok }

    @Test
    fun `an utterance counts as streamed only when it goes over a socket`() {
        val wire = FakeLiveWire(System::currentTimeMillis)
        val gemini = okGemini()
        val streaming = CloudSpeech.create(scope, gemini, streaming = true, connector = wire, key = { "invented-key" })
        val live = TurnUtterance(streaming.stt.begin(), streaming, keepAudio = true)
        assertTrue(live.streamed)
        // No key: the utterance holds its audio for the batch path, and cloud drafts may run.
        val noKey = CloudSpeech.create(scope, gemini, streaming = true, connector = wire, key = { "" })
        assertFalse(TurnUtterance(noKey.stt.begin(), noKey, keepAudio = true).streamed)
        val batch = CloudSpeech.create(scope, gemini, streaming = false)
        assertFalse(TurnUtterance(batch.stt.begin(), batch, keepAudio = true).streamed)
        live.cancel()
    }

    @Test
    fun `a laptop utterance keeps its audio for the cloud, capped, and a cloud one keeps none`() {
        val sent = mutableListOf<Int>()
        val inner = object : SttUtterance {
            override val id = 1
            override fun audio(pcm: ByteArray, offset: Int, length: Int) { sent.add(length) }
            override fun end() {}
            override fun cancel() {}
            override suspend fun result(timeoutMs: Long): SttResult = SttResult.Failed("dropped_1006")
        }
        val backend = object : SpeechBackend {
            override val kind = SpeechBackend.Kind.LAPTOP
            override val stt get() = error("unused")
            override val tts get() = error("unused")
            override val sttFinalTimeoutMs = 1L
            override val ttsFirstAudioTimeoutMs = 1L
            override fun close(reason: String) {}
        }
        val kept = TurnUtterance(inner, backend, keepAudio = true, capBytes = 10)
        kept.audio(byteArrayOf(1, 2, 3, 4, 5, 6), 0, 6)
        kept.audio(byteArrayOf(7, 8, 9, 10, 11, 12), 2, 4)
        assertEquals(listOf(6, 4), sent)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 9, 10, 11, 12), kept.keptAudio())
        kept.audio(byteArrayOf(13, 14), 0, 2)
        assertEquals("capped", 10, kept.keptAudio()!!.size)
        assertEquals(1, kept.id)
        assertNull(TurnUtterance(inner, backend, keepAudio = false).keptAudio())
    }

    private companion object {
        // Google's 400 bodies, measured 2026-11-18 (the voice name here is invented).
        const val UNKNOWN_VOICE = "No matching speaker voice found for name: en-xx-invented and language: "
        const val EMPTY_VOICE = "Received empty voice name."
        const val EMPTY_TEXT = "Input string cannot be empty."

        /** Google's generic 400, which names no field. */
        const val INVALID_ARGUMENT = "Request contains an invalid argument."
    }
}
