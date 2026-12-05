package com.kevin.legion.service.cascade

import com.kevin.legion.service.cascade.FakeLiveWire.Companion.COMPLETE
import com.kevin.legion.service.cascade.FakeLiveWire.Companion.SETUP_COMPLETE
import com.kevin.legion.service.cascade.FakeLiveWire.Companion.final
import com.kevin.legion.service.cascade.FakeLiveWire.Companion.interim
import com.kevin.legion.service.cascade.FakeLiveWire.Companion.isAudio
import com.kevin.legion.service.cascade.FakeLiveWire.Companion.isEnd
import com.kevin.legion.service.cascade.FakeLiveWire.Companion.isSetup
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.decodeBase64
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/**
 * [StreamingGeminiStt] against an in-memory Live socket ([FakeLiveWire]) and a fake Gemini behind the
 * batch fallback ([FakeGemini]), on virtual time. Invented speech and words only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StreamingGeminiSttTest {

    private data class Rig(
        val stt: StreamingGeminiStt,
        val wire: FakeLiveWire,
        val gemini: FakeGemini,
        val logs: MutableList<String>,
        val usages: MutableList<CallUsage>,
        val metered: MutableList<String>,
        /** The virtual time each batch request reached Gemini. */
        val batchAt: MutableList<Long>,
    ) {
        fun streamLines() = synchronized(logs) { logs.filter { it.startsWith("stt_stream ") } }
        fun line() = streamLines().single()
    }

    private fun TestScope.rig(key: String = KEY, onSend: FakeLiveWire.(JSONObject) -> Unit = {}): Rig {
        val clock = { testScheduler.currentTime }
        val batchAt = Collections.synchronizedList(mutableListOf<Long>())
        val gemini = FakeGemini { _, _, onEvent ->
            batchAt.add(testScheduler.currentTime)
            onEvent(textEv(BATCH_WORDS))
            StreamOutcome.Ok
        }
        val wire = FakeLiveWire(clock, onSend)
        val logs = Collections.synchronizedList(mutableListOf<String>())
        val usages = Collections.synchronizedList(mutableListOf<CallUsage>())
        val metered = Collections.synchronizedList(mutableListOf<String>())
        val batch = GeminiStt(gemini, backgroundScope, now = clock)
        val stt = StreamingGeminiStt(
            wire,
            backgroundScope,
            batch,
            key = { key },
            log = { logs.add(it) },
            usage = { usages.add(it) },
            meter = { model, _ -> metered.add(model) },
            now = clock,
        )
        return Rig(stt, wire, gemini, logs, usages, metered, batchAt)
    }

    /** Feeds [chunks] as the mic does, 100 ms apart, letting the utterance act on each. */
    private fun TestScope.say(u: SttUtterance, vararg chunks: ByteArray) {
        for (c in chunks) {
            u.audio(c, 0, c.size)
            runCurrent()
            advanceTimeBy(CHUNK_MS)
            runCurrent()
        }
    }

    private fun speech() = arrayOf(quiet(), loud(), loud())

    // --- the three the brief requires ------------------------------------------------------------

    @Test
    fun `frames leave on audio before end and the final is the transcript`() = runTest {
        val r = rig {
            if (isSetup(it)) server(SETUP_COMPLETE)
            if (isEnd(it)) server(final("Invented words."))
        }
        val u = r.stt.begin()
        runCurrent()
        say(u, *speech())
        // Before end(): every frame is already on the socket.
        assertEquals(3, r.wire.audioCount())
        advanceTimeBy(700)
        val endAt = testScheduler.currentTime
        u.end()
        val res = u.result(10_000) as SttResult.Text
        assertEquals("Invented words.", res.text)
        assertEquals(listOf("setup", "activityStart", "audio", "audio", "audio", "activityEnd"), r.wire.kinds())
        assertTrue(r.wire.audioTimes().all { it < endAt })
        assertTrue("no batch request", r.gemini.calls.isEmpty())
        val line = r.line()
        assertTrue(line, line.contains("sent_before_end_pct=100 "))
        assertTrue(line, line.contains("fallback=0 reason=-"))
        assertTrue(line, line.contains("first_sent_ms=-1000 "))
        assertEquals(listOf(LiveSttWire.MODEL), r.metered.toList())
        val stream = r.usages.single()
        assertEquals(LiveSttWire.MODEL, stream.model)
        assertFalse(stream.discarded)
        assertEquals(300L, stream.audioMs)
    }

    @Test
    fun `no final by the deadline falls back to batch with the whole clip at 2500 ms`() = runTest {
        val r = rig { if (isSetup(it)) server(SETUP_COMPLETE) }
        val u = r.stt.begin()
        runCurrent()
        val clip = speech()
        say(u, *clip)
        val endAt = testScheduler.currentTime
        u.end()
        val res = async { u.result(30_000) }
        advanceTimeBy(LiveSttWire.FINAL_TIMEOUT_MS - 1)
        runCurrent()
        assertTrue("no batch before the deadline", r.batchAt.isEmpty())
        advanceTimeBy(2)
        runCurrent()
        assertEquals(BATCH_WORDS, (res.await() as SttResult.Text).text)
        assertEquals(listOf(endAt + LiveSttWire.FINAL_TIMEOUT_MS), r.batchAt.toList())
        assertEquals(clip.sumOf { it.size }, batchAudioBytes(r))
        assertTrue(r.line(), r.line().contains("fallback=1 reason=final_timeout"))
        assertTrue(r.metered.isEmpty())
        assertTrue(r.usages.single { it.model == LiveSttWire.MODEL }.failed)
    }

    @Test
    fun `a socket that fails falls back to batch at once on end`() = runTest {
        val r = rig {
            if (isSetup(it)) server(SETUP_COMPLETE)
            if (isAudio(it)) drop()
        }
        val u = r.stt.begin()
        runCurrent()
        val clip = speech()
        say(u, *clip)
        assertEquals("nothing more is sent on a dead socket", 1, r.wire.audioCount())
        val endAt = testScheduler.currentTime
        u.end()
        val res = async { u.result(30_000) }
        runCurrent()
        assertEquals(listOf(endAt), r.batchAt.toList())
        assertEquals(BATCH_WORDS, (res.await() as SttResult.Text).text)
        assertEquals(clip.sumOf { it.size }, batchAudioBytes(r))
        assertTrue(r.line(), r.line().contains("fallback=1 reason=socket_closed"))
        assertFalse(r.wire.kinds().contains("activityEnd"))
        assertTrue(r.metered.isEmpty())
    }

    // --- the other ways an utterance ends ---------------------------------------------------------

    @Test
    fun `setup that never comes is setup_timeout then batch`() = runTest {
        val r = rig()
        val u = r.stt.begin()
        runCurrent()
        say(u, *speech())
        u.end()
        assertEquals(BATCH_WORDS, (u.result(30_000) as SttResult.Text).text)
        assertTrue(r.line(), r.line().contains("reason=setup_timeout"))
        assertTrue(r.metered.isEmpty())
    }

    @Test
    fun `a quota error falls back and turns streaming off for the conversation`() = runTest {
        val r = rig {
            if (isSetup(it)) server(SETUP_COMPLETE)
            if (isAudio(it)) server("""{"error":{"code":429,"message":"invented"}}""")
        }
        val u = r.stt.begin() as StreamingGeminiStt.Utterance
        assertTrue(u.streaming)
        runCurrent()
        say(u, *speech())
        u.end()
        assertEquals(BATCH_WORDS, (u.result(30_000) as SttResult.Text).text)
        assertTrue(r.line(), r.line().contains("reason=server_error_quota"))
        assertTrue(r.logs.contains("stt_stream_off reason=server_error_quota"))
        val next = r.stt.begin() as StreamingGeminiStt.Utterance
        assertFalse(next.streaming)
        say(next, *speech())
        next.end()
        assertEquals(BATCH_WORDS, (next.result(30_000) as SttResult.Text).text)
        assertEquals("no second socket", 1, r.wire.connects)
        assertTrue(r.metered.isEmpty())
    }

    @Test
    fun `a blocked transcript is the batch path's refusal and batch never runs`() = runTest {
        val r = rig {
            if (isSetup(it)) server(SETUP_COMPLETE)
            if (isEnd(it)) server("""{"promptFeedback":{"blockReason":"SAFETY"}}""")
        }
        val u = r.stt.begin()
        runCurrent()
        say(u, *speech())
        u.end()
        assertEquals(SttResult.Failed("blocked"), u.result(30_000))
        assertTrue(r.gemini.calls.isEmpty())
        assertTrue(r.metered.isEmpty())
    }

    @Test
    fun `interim words and no final is no_final_after_interim then batch`() = runTest {
        val r = rig {
            if (isSetup(it)) server(SETUP_COMPLETE)
            if (isEnd(it)) server(interim("Half heard"))
        }
        val u = r.stt.begin()
        runCurrent()
        say(u, *speech())
        u.end()
        assertEquals(BATCH_WORDS, (u.result(30_000) as SttResult.Text).text)
        assertTrue(r.line(), r.line().contains("reason=no_final_after_interim"))
        assertTrue(r.metered.isEmpty())
    }

    @Test
    fun `a pause the model hears before the end signal ends nothing`() = runTest {
        var audio = 0
        val r = rig {
            if (isSetup(it)) server(SETUP_COMPLETE)
            if (isAudio(it) && ++audio == 1) server(COMPLETE)
            if (isEnd(it)) server(final("After the pause."))
        }
        val u = r.stt.begin()
        runCurrent()
        say(u, *speech())
        u.end()
        assertEquals("After the pause.", (u.result(30_000) as SttResult.Text).text)
        assertTrue(r.gemini.calls.isEmpty())
    }

    @Test
    fun `a completion with no final after the end goes to batch`() = runTest {
        var audio = 0
        val r = rig {
            if (isSetup(it)) server(SETUP_COMPLETE)
            if (isAudio(it) && ++audio == 1) {
                server(interim("First"))
                server(final("First part."))
            }
            if (isEnd(it)) server(COMPLETE)
        }
        val u = r.stt.begin()
        runCurrent()
        say(u, *speech())
        u.end()
        assertEquals(BATCH_WORDS, (u.result(30_000) as SttResult.Text).text)
        assertTrue(r.line(), r.line().contains("reason=no_final_after_end"))
        assertTrue(r.metered.isEmpty())
    }

    @Test
    fun `interim text is never the transcript`() = runTest {
        val r = rig {
            if (isSetup(it)) server(SETUP_COMPLETE)
            if (isEnd(it)) {
                server(interim("Interim guess"))
                server(final("Final words."))
            }
        }
        val u = r.stt.begin()
        runCurrent()
        say(u, *speech())
        u.end()
        assertEquals("Final words.", (u.result(30_000) as SttResult.Text).text)
        assertTrue(r.logs.none { it.contains("Interim guess") || it.contains("Final words") })
        assertTrue(r.line(), r.line().contains("interim=1"))
    }

    @Test
    fun `under 200 ms is empty text with no end signal and no batch`() = runTest {
        val r = rig { if (isSetup(it)) server(SETUP_COMPLETE) }
        val u = r.stt.begin()
        runCurrent()
        say(u, loud())
        u.end()
        assertEquals("", (u.result(30_000) as SttResult.Text).text)
        assertFalse(r.wire.kinds().contains("activityEnd"))
        assertTrue(r.wire.closed)
        assertTrue(r.gemini.calls.isEmpty())
    }

    @Test
    fun `all quiet audio goes to batch at once`() = runTest {
        val r = rig { if (isSetup(it)) server(SETUP_COMPLETE) }
        val u = r.stt.begin()
        runCurrent()
        say(u, quiet(), quiet(), quiet())
        val endAt = testScheduler.currentTime
        u.end()
        val res = async { u.result(30_000) }
        runCurrent()
        assertEquals(listOf(endAt), r.batchAt.toList())
        res.await()
        assertTrue(r.line(), r.line().contains("reason=quiet"))
        assertFalse(r.wire.kinds().contains("activityEnd"))
        assertTrue(r.metered.isEmpty())
    }

    @Test
    fun `cancel closes the socket with no end signal and reports the sent audio as discarded`() = runTest {
        val r = rig { if (isSetup(it)) server(SETUP_COMPLETE) }
        val u = r.stt.begin()
        runCurrent()
        say(u, *speech())
        u.cancel()
        runCurrent()
        assertEquals(SttResult.Failed("cancelled"), u.result(1_000))
        assertTrue(r.wire.closed)
        assertFalse(r.wire.kinds().contains("activityEnd"))
        val stream = r.usages.single()
        assertTrue(stream.discarded)
        assertEquals(300L, stream.audioMs)
        assertTrue(r.metered.isEmpty())
        assertEquals(1, r.streamLines().size)
    }

    @Test
    fun `the key goes in a header and never in the URL or a log line`() = runTest {
        val r = rig { if (isSetup(it)) drop(403) }
        val u = r.stt.begin()
        runCurrent()
        say(u, *speech())
        u.end()
        u.result(30_000)
        assertEquals(LiveSttWire.URL, r.wire.url)
        assertTrue(r.wire.headers.contains("x-goog-api-key" to KEY))
        assertTrue(r.line(), r.line().contains("reason=server_error_auth"))
        assertTrue(r.logs.none { it.contains(KEY) })
    }

    @Test
    fun `no key opens no socket and goes to batch`() = runTest {
        val r = rig(key = "")
        val u = r.stt.begin() as StreamingGeminiStt.Utterance
        assertFalse(u.streaming)
        say(u, *speech())
        u.end()
        assertEquals(BATCH_WORDS, (u.result(30_000) as SttResult.Text).text)
        assertEquals(0, r.wire.connects)
    }

    @Test
    fun `result called twice gives the same answer`() = runTest {
        val r = rig {
            if (isSetup(it)) server(SETUP_COMPLETE)
            if (isEnd(it)) server(final("Twice asked."))
        }
        val u = r.stt.begin()
        runCurrent()
        say(u, *speech())
        u.end()
        val first = u.result(30_000)
        assertEquals(first, u.result(30_000))
        assertEquals(1, r.streamLines().size)
    }

    @Test
    fun `three socket failures in a row turn streaming off`() = runTest {
        val r = rig { if (isSetup(it)) drop() }
        repeat(3) {
            val u = r.stt.begin() as StreamingGeminiStt.Utterance
            assertTrue(u.streaming)
            runCurrent()
            say(u, *speech())
            u.end()
            u.result(30_000)
        }
        assertFalse((r.stt.begin() as StreamingGeminiStt.Utterance).streaming)
        assertEquals(1, r.logs.count { it.startsWith("stt_stream_off ") })
    }

    @Test
    fun `a completion with no words ever heard goes to batch at once, not at the deadline`() = runTest {
        val r = rig {
            if (isSetup(it)) server(SETUP_COMPLETE)
            if (isEnd(it)) server(COMPLETE)
        }
        val u = r.stt.begin()
        runCurrent()
        say(u, *speech())
        val endAt = testScheduler.currentTime
        u.end()
        val res = async { u.result(30_000) }
        runCurrent()
        assertEquals(listOf(endAt), r.batchAt.toList())
        assertEquals(BATCH_WORDS, (res.await() as SttResult.Text).text)
        assertTrue(r.line(), r.line().contains("reason=no_words_heard"))
        assertTrue(r.metered.isEmpty())
    }

    // --- helpers ----------------------------------------------------------------------------------

    /** The PCM bytes inside the one batch request's inline WAV. */
    private fun batchAudioBytes(r: Rig): Int {
        val body = r.gemini.calls.single().second
        val data = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0)
            .getJSONObject("inlineData").getString("data")
        return data.decodeBase64()!!.size - WAV_HEADER
    }

    private fun textEv(t: String) = JSONObject().put(
        "candidates",
        JSONArray().put(
            JSONObject().put("content", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", t)))),
        ),
    )

    private companion object {
        const val KEY = "INVENTED-KEY-0042"
        const val BATCH_WORDS = "Batch words."
        const val CHUNK_MS = 100L
        const val CHUNK_BYTES = 3_200
        const val WAV_HEADER = 44

        fun quiet() = ByteArray(CHUNK_BYTES)

        /** A loud square wave: well above any quiet floor ([SttGuard.voicedMs]). */
        fun loud() = ByteArray(CHUNK_BYTES).also { b ->
            for (i in 0 until CHUNK_BYTES / 2) {
                val v = if ((i / 8) % 2 == 0) 8_000 else -8_000
                b[2 * i] = (v and 0xff).toByte()
                b[2 * i + 1] = (v shr 8).toByte()
            }
        }
    }
}
