package com.kevin.legion.service.cascade

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
 * Cartesia Sonic as the cloud voice ([CartesiaTts]): it speaks while it can, Gemini on Standard
 * speaks the clip it could not and the rest of the conversation, and the per-reply line says so.
 * Fake transports on both sides; invented text and an invented key only. Robolectric for `org.json`
 * and the settings.
 */
@RunWith(RobolectricTestRunner::class)
class CartesiaTtsTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val key = "sk_car_invented_test_key"

    /** Cartesia's side: answers each request with [answer], or with two bytes of audio. */
    private class FakeCartesia(
        val answer: suspend (JSONObject, (ByteArray) -> Unit) -> StreamOutcome = { _, onAudio ->
            onAudio(byteArrayOf(CARTESIA_BYTE, 0))
            StreamOutcome.Ok
        },
    ) : CartesiaTransport {
        val bodies: MutableList<JSONObject> = Collections.synchronizedList(mutableListOf())
        val keys: MutableList<String> = Collections.synchronizedList(mutableListOf())
        override suspend fun stream(key: String, body: JSONObject, onAudio: (ByteArray) -> Unit): StreamOutcome {
            bodies.add(body)
            keys.add(key)
            return answer(body, onAudio)
        }
    }

    /** Gemini's side: every clip is two bytes that say Gemini spoke it. */
    private class FakeGemini : GeminiStreamTransport {
        val texts: MutableList<String> = Collections.synchronizedList(mutableListOf())
        override suspend fun stream(model: String, body: JSONObject, onEvent: (JSONObject) -> Unit): StreamOutcome {
            texts.add(
                body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0)
                    .getString("text"),
            )
            onEvent(CloudTtsModelTest.audio(byteArrayOf(CloudTtsModelTest.STANDARD_BYTE, 0)))
            return StreamOutcome.Ok
        }
    }

    private fun cartesia(
        transport: CartesiaTransport,
        gemini: FakeGemini = FakeGemini(),
        log: (String) -> Unit = {},
        keepLines: Set<String> = emptySet(),
        kept: MutableMap<String, ByteArray> = ConcurrentHashMap(),
        startGaveWay: String? = null,
        usage: (CallUsage) -> Unit = {},
    ) = CartesiaTts(
        transport = transport,
        key = key,
        voice = CartesiaWire.VOICE,
        gemini = GeminiTts(gemini, scope, keepLines = emptySet(), kept = ConcurrentHashMap()),
        scope = scope,
        log = log,
        usage = usage,
        keepLines = keepLines,
        kept = kept,
        firstAudioDeadlineMs = 300L,
        startGaveWay = startGaveWay,
        prewarm = false,
    )

    private suspend fun collect(clip: SpeechClip): ByteArray = withTimeout(5_000) {
        val out = java.io.ByteArrayOutputStream()
        for (f in clip.frames) out.write(f)
        out.toByteArray()
    }

    @Before
    fun clean() = GeminiTts.forgetRefusedVoiceForTest()

    @After
    fun after() = GeminiTts.forgetRefusedVoiceForTest()

    @Test
    fun `Cartesia speaks a clip, with his key, the voice and raw 24 kHz PCM`() = runBlocking<Unit> {
        val fake = FakeCartesia()
        val gemini = FakeGemini()
        val used = Collections.synchronizedList(mutableListOf<CallUsage>())
        val tts = cartesia(fake, gemini, usage = { used.add(it) })
        val clip = tts.speak("Invented line for the test.")
        assertArrayEquals(byteArrayOf(CARTESIA_BYTE, 0), collect(clip))
        assertTrue(clip.outcome() is TtsOutcome.Done)
        assertTrue("Gemini spoke nothing", gemini.texts.isEmpty())
        assertEquals(key, fake.keys.single())
        val body = fake.bodies.single()
        assertEquals(CartesiaWire.MODEL, body.getString("model_id"))
        assertEquals("Invented line for the test.", body.getString("transcript"))
        assertEquals(CartesiaWire.VOICE, body.getJSONObject("voice").getString("id"))
        val format = body.getJSONObject("output_format")
        assertEquals("raw", format.getString("container"))
        assertEquals("pcm_s16le", format.getString("encoding"))
        assertEquals(24_000, format.getInt("sample_rate"))
        assertEquals(CartesiaWire.MODEL, tts.speakingModel)
        assertEquals("none", tts.fallback)
        assertEquals("Invented line for the test.".length, used.single().chars)
    }

    @Test
    fun `a refused key hands the clip and the rest of the conversation to Gemini`() = runBlocking<Unit> {
        val fake = FakeCartesia { _, _ -> StreamOutcome.HttpError(401, "invented") }
        val gemini = FakeGemini()
        val logs = Collections.synchronizedList(mutableListOf<String>())
        val tts = cartesia(fake, gemini, log = { logs.add(it) })
        assertArrayEquals(
            byteArrayOf(CloudTtsModelTest.STANDARD_BYTE, 0),
            collect(tts.speak("Invented first.")),
        )
        assertArrayEquals(
            byteArrayOf(CloudTtsModelTest.STANDARD_BYTE, 0),
            collect(tts.speak("Invented second.")),
        )
        assertEquals("Cartesia was asked once, then left alone", 1, fake.bodies.size)
        assertEquals(listOf("Invented first.", "Invented second."), gemini.texts.toList())
        assertEquals("model_cartesia_http_401", tts.fallback)
        assertEquals(CloudSpeechWire.TTS_MODEL, tts.speakingModel)
        assertTrue(logs.any { it.startsWith("tts_model_fallback") && it.contains("reason=cartesia_http_401") })
    }

    @Test
    fun `no audio in time is a fallback too`() = runBlocking<Unit> {
        val fake = FakeCartesia { _, _ -> awaitCancellation() }
        val gemini = FakeGemini()
        val tts = cartesia(fake, gemini)
        assertArrayEquals(
            byteArrayOf(CloudTtsModelTest.STANDARD_BYTE, 0),
            collect(tts.speak("Invented slow line.")),
        )
        assertEquals("model_cartesia_network_first_audio_timeout", tts.fallback)
    }

    @Test
    fun `with no key Gemini speaks from the first word`() = runBlocking<Unit> {
        val fake = FakeCartesia()
        val gemini = FakeGemini()
        val tts = cartesia(fake, gemini, startGaveWay = "no_key")
        collect(tts.speak("Invented line."))
        assertTrue("Cartesia never asked", fake.bodies.isEmpty())
        assertEquals("model_cartesia_no_key", tts.fallback)
    }

    @Test
    fun `a clip that is not plain English is Gemini's, and only that clip`() = runBlocking<Unit> {
        val fake = FakeCartesia()
        val gemini = FakeGemini()
        val tts = cartesia(fake, gemini)
        assertArrayEquals(
            byteArrayOf(CloudTtsModelTest.STANDARD_BYTE, 0),
            collect(tts.speak("Buenos días, invented.")),
        )
        assertArrayEquals(byteArrayOf(CARTESIA_BYTE, 0), collect(tts.speak("Invented English.")))
        assertEquals("none", tts.fallback)
        assertFalse(CartesiaWire.speaks("你好"))
        assertTrue(CartesiaWire.speaks("Plain words, 12 of them!"))
    }

    @Test
    fun `a kept line is rendered once and played from memory after`() = runBlocking<Unit> {
        val fake = FakeCartesia()
        val line = "Invented kept line."
        val kept = ConcurrentHashMap<String, ByteArray>()
        val tts = cartesia(fake, keepLines = setOf(line), kept = kept)
        assertEquals(1, tts.warm(listOf(line)))
        withTimeout(5_000) { while (!tts.inHand(line)) kotlinx.coroutines.delay(10) }
        val clip = tts.speak(line)
        assertArrayEquals(byteArrayOf(CARTESIA_BYTE, 0), collect(clip))
        assertTrue(clip.fromMemory)
        assertEquals("rendered once", 1, fake.bodies.size)
        assertTrue(kept.keys.single().startsWith("cartesia|${CartesiaWire.MODEL}|"))
    }

    @Test
    fun `an odd byte waits for the next chunk`() = runBlocking<Unit> {
        val fake = FakeCartesia { _, onAudio ->
            onAudio(byteArrayOf(1, 2, 3))
            onAudio(byteArrayOf(4))
            StreamOutcome.Ok
        }
        val clip = cartesia(fake).speak("Invented line.")
        val frames = mutableListOf<ByteArray>()
        withTimeout(5_000) { for (f in clip.frames) frames.add(f) }
        assertTrue(frames.all { it.size % 2 == 0 })
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), frames.reduce { a, b -> a + b })
    }

    @Test
    fun `the settings choice, the key test and the timing label`() = runBlocking<Unit> {
        assertEquals(CloudTtsModel.CARTESIA, CloudTtsModel.parse(" Cartesia "))
        assertEquals(CloudTtsModel.STANDARD, CloudTtsModel.CARTESIA.gemini)
        assertEquals(CloudTtsModel.LIGHTER, CloudTtsModel.LIGHTER.gemini)

        val context = ApplicationProvider.getApplicationContext<Context>()
        VoiceEngineSettings.setCartesiaKey(context, key)
        VoiceEngineSettings.setCloudModel(context, CloudTtsModel.STANDARD)
        assertEquals("the key is not used unless Cartesia is picked", "", VoiceEngineSettings.cartesiaKeyFor(context))
        VoiceEngineSettings.setCloudModel(context, CloudTtsModel.CARTESIA)
        assertEquals(key, VoiceEngineSettings.cartesiaKeyFor(context))
        VoiceEngineSettings.setCartesiaKey(context, "")
        assertFalse(VoiceEngineSettings.hasCartesiaKey(context))
        assertEquals(CartesiaWire.VOICE, VoiceEngineSettings.cartesiaVoice(context))

        var t = 0L
        val ok = VoiceEngineSettings.testCartesia(key, CartesiaWire.VOICE, FakeCartesia(), now = { t += 40; t })
        assertTrue(ok is VoiceEngineSettings.CartesiaTest.Spoke)
        val refused = VoiceEngineSettings.testCartesia(
            key,
            CartesiaWire.VOICE,
            FakeCartesia { _, _ -> StreamOutcome.HttpError(401, "invented") },
        )
        assertEquals(VoiceEngineSettings.CartesiaTest.Failed("http_401"), refused)
        assertEquals(
            VoiceEngineSettings.CartesiaTest.Failed("bad_key"),
            VoiceEngineSettings.testCartesia("has spaces", CartesiaWire.VOICE, FakeCartesia()),
        )

        val cloud = CloudSpeech.create(
            scope,
            FakeGemini(),
            model = CloudTtsModel.CARTESIA,
            cartesiaKey = key,
            cartesia = FakeCartesia(),
        )
        assertEquals("cartesia", timingVoice(cloud))
        val noKey = CloudSpeech.create(scope, FakeGemini(), model = CloudTtsModel.CARTESIA, cartesia = FakeCartesia())
        assertEquals("model_cartesia_no_key", noKey.tts.fallback)
        assertEquals(SpeechBackend.Kind.CLOUD.token, timingVoice(noKey))
    }

    companion object {
        const val CARTESIA_BYTE: Byte = 7
    }
}
