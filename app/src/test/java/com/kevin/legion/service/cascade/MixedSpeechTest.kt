package com.kevin.legion.service.cascade

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.kevin.legion.testutil.MainSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The laptop mixed with the cloud ([MixedSpeech], [LaptopParts]): each part comes from the side
 * picked, a failure of either part is the mix's, and closing the mix closes both. A laptop
 * connection that never opens and a cloud backend of fakes; Robolectric for the settings.
 */
@RunWith(RobolectricTestRunner::class)
class MixedSpeechTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val cloudStt = object : SpeechToText {
        override val endsTurns = false
        override fun begin(onServiceEnd: () -> Unit): SttUtterance = error("unused")
    }

    private val cloudTts = object : TextToSpeech {
        override val sampleRate = 24_000
        override val streamsText = true
        override fun speak(text: String): SpeechClip = error("unused")
        override fun openStream(): StreamingSpeechClip = error("unused")
    }

    private class FakeCloud(
        override val stt: SpeechToText,
        override val tts: TextToSpeech,
    ) : SpeechBackend {
        override val kind = SpeechBackend.Kind.CLOUD
        override val sttFinalTimeoutMs = CLOUD_STT_MS
        override val ttsFirstAudioTimeoutMs = CLOUD_TTS_MS
        var closed: String? = null
        override fun close(reason: String) {
            closed = reason
        }
    }

    private fun laptop(): LaptopSpeech = LaptopSpeech(
        LaptopVoiceConnection(
            { _, _, _ -> error("never opened") },
            LaptopVoiceConfig("http://127.0.0.1:8765", "invented-token"),
            "legion-phone/test",
            scope,
            voice = null,
        ),
    )

    @Test
    fun `laptop hears and the cloud speaks`() {
        val l = laptop()
        val c = FakeCloud(cloudStt, cloudTts)
        val m = MixedSpeech(l, c, laptopHears = true)
        assertSame(l.connection, m.stt)
        assertSame(cloudTts, m.tts)
        assertEquals(SpeechBackend.Kind.LAPTOP, m.hears)
        assertEquals(SpeechBackend.Kind.CLOUD, m.speaks)
        assertEquals(l.sttFinalTimeoutMs, m.sttFinalTimeoutMs)
        assertEquals(CLOUD_TTS_MS, m.ttsFirstAudioTimeoutMs)
        assertEquals("hears=laptop speaks=cloud", m.token)
    }

    @Test
    fun `Gemini hears and the laptop speaks`() {
        val l = laptop()
        val c = FakeCloud(cloudStt, cloudTts)
        val m = MixedSpeech(l, c, laptopHears = false)
        assertSame(cloudStt, m.stt)
        assertSame(l.connection, m.tts)
        assertEquals(SpeechBackend.Kind.CLOUD, m.hears)
        assertEquals(SpeechBackend.Kind.LAPTOP, m.speaks)
        assertEquals(CLOUD_STT_MS, m.sttFinalTimeoutMs)
        assertEquals(l.ttsFirstAudioTimeoutMs, m.ttsFirstAudioTimeoutMs)
        assertEquals("hears=cloud speaks=laptop", m.token)
    }

    @Test
    fun `the mix is laptop by kind, so a failure of either part moves the conversation to the cloud`() {
        val m = MixedSpeech(laptop(), FakeCloud(cloudStt, cloudTts), laptopHears = true)
        assertEquals(SpeechBackend.Kind.LAPTOP, m.kind)
    }

    @Test
    fun `a part's failure is the mix's, and nothing else is`() {
        val l = laptop()
        val c = FakeCloud(cloudStt, cloudTts)
        val m = MixedSpeech(l, c, laptopHears = true)
        assertTrue(m.holds(m))
        assertTrue(m.holds(l))
        assertTrue(m.holds(c))
        assertFalse(m.holds(laptop()))
        assertTrue(l.holds(l))
        assertFalse(l.holds(m))
    }

    @Test
    fun `closing the mix closes both parts`() {
        val c = FakeCloud(cloudStt, cloudTts)
        MixedSpeech(laptop(), c, laptopHears = false).close("bye")
        assertEquals("bye", c.closed)
    }

    @Test
    fun `a whole backend hears and speaks as its kind`() {
        val c = FakeCloud(cloudStt, cloudTts)
        assertEquals(SpeechBackend.Kind.CLOUD, c.hears)
        assertEquals(SpeechBackend.Kind.CLOUD, c.speaks)
        val l = laptop()
        assertEquals(SpeechBackend.Kind.LAPTOP, l.hears)
        assertEquals(SpeechBackend.Kind.LAPTOP, l.speaks)
    }

    @Test
    fun `the timing screen names who speaks`() {
        val l = laptop()
        val c = FakeCloud(cloudStt, cloudTts)
        assertEquals("cloud", timingVoice(MixedSpeech(l, c, laptopHears = true)))
        assertEquals("laptop", timingVoice(MixedSpeech(l, c, laptopHears = false)))
    }

    @Test
    fun `the setting reads both until a mix is picked, and keeps the pick`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(LaptopParts.BOTH, VoiceEngineSettings.laptopParts(ctx))
        VoiceEngineSettings.setLaptopParts(ctx, LaptopParts.HEARS)
        assertEquals(LaptopParts.HEARS, VoiceEngineSettings.laptopParts(ctx))
        VoiceEngineSettings.setLaptopParts(ctx, LaptopParts.SPEAKS)
        assertEquals(LaptopParts.SPEAKS, VoiceEngineSettings.laptopParts(ctx))
    }

    @Test
    fun `an unknown or missing id reads as both`() {
        assertEquals(LaptopParts.BOTH, LaptopParts.parse(null))
        assertEquals(LaptopParts.BOTH, LaptopParts.parse("sideways"))
        assertEquals(LaptopParts.HEARS, LaptopParts.parse(" Hears "))
    }

    @Test
    fun `the session mixes the laptop it opened, and charges a part's drop to the mix`() {
        val s = MainSource.read(MainSource.CASCADE_SESSION)
        assertTrue(s.contains("laptop.speech?.let { return mixed(it) to probeMs }"))
        assertTrue(s.contains("val failed = if (current.holds(dropped)) current else dropped"))
        assertTrue(s.contains("MixedSpeech(laptop, cloud, laptopHears = parts == LaptopParts.HEARS)"))
    }

    private companion object {
        const val CLOUD_STT_MS = 4_321L
        const val CLOUD_TTS_MS = 1_234L
    }
}
