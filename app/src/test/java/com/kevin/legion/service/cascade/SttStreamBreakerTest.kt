package com.kevin.legion.service.cascade

import com.kevin.legion.service.cascade.FakeLiveWire.Companion.SETUP_COMPLETE
import com.kevin.legion.service.cascade.FakeLiveWire.Companion.final
import com.kevin.legion.service.cascade.FakeLiveWire.Companion.isEnd
import com.kevin.legion.service.cascade.FakeLiveWire.Companion.isSetup
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/**
 * The streaming breaker across conversations ([SttStreamBreaker]): each conversation is its own
 * [StreamingGeminiStt], as in production, and they share one breaker. Invented speech and words only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SttStreamBreakerTest {

    /** One conversation's transcriber, with the virtual time each of its batch requests started. */
    private class Convo(val stt: StreamingGeminiStt, val batchAt: MutableList<Long>)

    private val logs: MutableList<String> = Collections.synchronizedList(mutableListOf())

    private fun TestScope.convo(breaker: SttStreamBreaker, wire: FakeLiveWire, batchHangs: Boolean = false): Convo {
        val clock = { testScheduler.currentTime }
        val batchAt = Collections.synchronizedList(mutableListOf<Long>())
        val gemini = FakeGemini { _, _, onEvent ->
            batchAt.add(testScheduler.currentTime)
            if (batchHangs) awaitCancellation()
            onEvent(textEv(BATCH_WORDS))
            StreamOutcome.Ok
        }
        val batch = GeminiStt(gemini, backgroundScope, now = clock)
        val stt = StreamingGeminiStt(
            wire,
            backgroundScope,
            batch,
            key = { "INVENTED-KEY-0042" },
            log = { logs.add(it) },
            breaker = breaker,
            now = clock,
        )
        return Convo(stt, batchAt)
    }

    /** One utterance of [chunks] fed as the mic does and ended; with the virtual time of its end. */
    private fun TestScope.turn(c: Convo, chunks: Array<ByteArray> = speech()): Pair<SttUtterance, Long> {
        val u = c.stt.begin()
        runCurrent()
        feed(u, chunks)
        val endAt = testScheduler.currentTime
        u.end()
        return u to endAt
    }

    private fun TestScope.feed(u: SttUtterance, chunks: Array<ByteArray>) {
        for (chunk in chunks) {
            u.audio(chunk, 0, chunk.size)
            runCurrent()
            advanceTimeBy(CHUNK_MS)
            runCurrent()
        }
    }

    private fun offLines() = synchronized(logs) { logs.filter { it.startsWith("stt_stream_off ") } }

    private fun lines() = synchronized(logs) { logs.filter { it.startsWith("stt_stream ") } }

    /** A service that takes the setup and never sends a final. */
    private fun TestScope.hungWire() = FakeLiveWire({ testScheduler.currentTime }) {
        if (isSetup(it)) server(SETUP_COMPLETE)
    }

    @Test
    fun `a hung service costs one full wait, one short wait, then nothing in later conversations`() = runTest {
        val breaker = SttStreamBreaker()
        val wire = hungWire()
        // One turn per conversation, each its own transcriber.
        val first = convo(breaker, wire)
        val (u1, end1) = turn(first)
        assertEquals(BATCH_WORDS, (u1.result(30_000) as SttResult.Text).text)
        assertEquals(listOf(end1 + LiveSttWire.FINAL_TIMEOUT_MS), first.batchAt.toList())
        val second = convo(breaker, wire)
        val (u2, end2) = turn(second)
        u2.result(30_000)
        // The last conversation faulted: the short wait.
        assertEquals(listOf(end2 + LiveSttWire.PROMPT_FINAL_MS), second.batchAt.toList())
        assertEquals(listOf("stt_stream_off reason=final_timeout off_s=3600"), offLines())
        val connects = wire.connects
        val third = convo(breaker, wire)
        val (u3, end3) = turn(third)
        assertFalse((u3 as StreamingGeminiStt.Utterance).streaming)
        u3.result(30_000)
        assertEquals("no wait at all", listOf(end3), third.batchAt.toList())
        assertEquals("no socket", connects, wire.connects)
        val skip = logs.single { it.startsWith("stt_stream_skip ") }
        assertTrue(skip, skip.startsWith("stt_stream_skip id=1 reason=final_timeout retry_in_s="))
        assertTrue(skip, skip.substringAfter("retry_in_s=").toLong() in 3_590L..3_600L)
        assertTrue(lines().last(), lines().last().contains("fallback=1 reason=stream_off"))
    }

    @Test
    fun `an hour later one utterance probes on the short wait, and a fault turns it off for twice as long`() =
        runTest {
            val breaker = SttStreamBreaker()
            val wire = hungWire()
            repeat(2) { turn(convo(breaker, wire)).first.result(30_000) }
            assertEquals(1, offLines().size)
            advanceTimeBy(SttStreamBreaker.OFF_MS)
            val probe = convo(breaker, wire)
            val (u, endAt) = turn(probe)
            assertTrue((u as StreamingGeminiStt.Utterance).streaming)
            u.result(30_000)
            assertEquals(listOf(endAt + LiveSttWire.PROMPT_FINAL_MS), probe.batchAt.toList())
            assertEquals("stt_stream_off reason=final_timeout off_s=7200", offLines().last())
            assertFalse((convo(breaker, wire).stt.begin() as StreamingGeminiStt.Utterance).streaming)
        }

    @Test
    fun `a prompt final clears the run, so the next conversation waits the full wait again`() = runTest {
        val breaker = SttStreamBreaker()
        var answer = false
        val wire = FakeLiveWire({ testScheduler.currentTime }) {
            if (isSetup(it)) server(SETUP_COMPLETE)
            if (isEnd(it) && answer) server(final("Invented words."))
        }
        turn(convo(breaker, wire)).first.result(30_000)
        assertTrue(breaker.shortWait())
        answer = true
        assertEquals("Invented words.", (turn(convo(breaker, wire)).first.result(30_000) as SttResult.Text).text)
        assertFalse(breaker.shortWait())
        answer = false
        val last = convo(breaker, wire)
        val (u, endAt) = turn(last)
        u.result(30_000)
        assertEquals(listOf(endAt + LiveSttWire.FINAL_TIMEOUT_MS), last.batchAt.toList())
        assertTrue("two faults, not in a row: still on", offLines().isEmpty())
    }

    @Test
    fun `a prompt final clears a trip and its doubling`() {
        val b = SttStreamBreaker()
        b.settle("final_timeout", 0)
        val off = b.settle("final_timeout", 1)
        assertEquals(SttStreamBreaker.OFF_MS, off!!.forMs)
        assertNull("one prompt final, say from an utterance already open", b.settle(null, 2))
        assertNull(b.off(3))
        assertFalse(b.shortWait())
        val hour = SttStreamBreaker.OFF_MS
        b.settle("server_error_auth", hour * 2)
        assertEquals("the next trip is not doubled", hour, b.off(hour * 2 + 1)!!.forMs)
    }

    @Test
    fun `a busy service is a fault, not a refusal - one 429 or 503 leaves streaming on, a second in a row does not`() {
        val b = SttStreamBreaker()
        assertNull(b.settle("server_error_quota", 0))
        assertNull("still streaming after one busy answer", b.off(1))
        assertTrue("the next wait is the short one", b.shortWait())
        val off = b.settle("server_error_unavailable", 2)
        assertEquals("server_error_unavailable", off?.reason)
        val key = SttStreamBreaker().settle("server_error_auth", 0)
        assertEquals("a key refusal still trips at once", "server_error_auth", key?.reason)
    }

    @Test
    fun `switching streaming off and on clears a pause, its run and its doubling`() {
        val b = SttStreamBreaker()
        b.settle("final_timeout", 0)
        b.settle("final_timeout", 1)
        assertTrue(b.off(2) != null)
        b.reset()
        assertNull(b.off(3))
        assertFalse(b.shortWait())
        b.settle("server_error_auth", 4)
        assertEquals("the trip after a reset is not doubled", SttStreamBreaker.OFF_MS, b.off(5)!!.forMs)
    }

    @Test
    fun `a pause is said in words with the time on the phone's clock it is tried again`() {
        val b = SttStreamBreaker()
        val zone = java.time.ZoneOffset.UTC
        // Monotonic 5 s in; the phone's clock reads 14:00:00 UTC.
        val wall = java.time.Instant.parse("2026-12-05T14:00:00Z").toEpochMilli()
        fun said(breaker: SttStreamBreaker, now: Long, wallNow: Long) =
            breaker.pausedWords(now, wallNow, zone, hour24 = true)
        assertNull(said(b, 5_000, wall))
        b.settle("final_timeout", 5_000)
        b.settle("final_timeout", 5_000)
        assertEquals("Paused after slow answers, trying again at 15:00", said(b, 5_000, wall))
        // Half an hour later on both clocks: the same hour back on.
        val half = SttStreamBreaker.OFF_MS / 2
        assertEquals("Paused after slow answers, trying again at 15:00", said(b, 5_000 + half, wall + half))
        val key = SttStreamBreaker()
        key.settle("server_error_auth", 0)
        assertEquals("Paused after a refused key, trying again at 15:00", said(key, 0, wall))
        assertEquals(
            "a phone on the 12-hour clock reads it that way",
            "Paused after a refused key, trying again at 3:00 PM",
            key.pausedWords(0, wall, zone, hour24 = false),
        )
        assertNull("over once the hour is up", said(b, 5_000 + SttStreamBreaker.OFF_MS, wall))
    }

    @Test
    fun `a clock that runs backwards ends the off time rather than stretching it`() {
        val b = SttStreamBreaker()
        b.settle("server_error_auth", 10_000)
        assertEquals("server_error_auth", b.off(10_001)?.reason)
        assertNull(b.off(9_999))
    }

    @Test
    fun `the trip lands before the batch call, so an overlapping utterance does not wait too`() = runTest {
        val breaker = SttStreamBreaker()
        breaker.settle("final_timeout", testScheduler.currentTime)
        val wire = hungWire()
        val hanging = convo(breaker, wire, batchHangs = true)
        val other = convo(breaker, FakeLiveWire({ testScheduler.currentTime }) {
            if (isSetup(it)) server(SETUP_COMPLETE)
        })
        // The other conversation's utterance is already open and streaming.
        val open = other.stt.begin()
        runCurrent()
        assertTrue((open as StreamingGeminiStt.Utterance).streaming)
        val (u, endAt) = turn(hanging)
        val res = async { u.result(60_000) }
        advanceTimeBy(LiveSttWire.PROMPT_FINAL_MS + 1)
        runCurrent()
        // The batch call is out and has not answered, and the trip has already landed.
        assertEquals(listOf(endAt + LiveSttWire.PROMPT_FINAL_MS), hanging.batchAt.toList())
        assertFalse(res.isCompleted)
        assertEquals(listOf("stt_stream_off reason=final_timeout off_s=3600"), offLines())
        assertFalse((other.stt.begin() as StreamingGeminiStt.Utterance).streaming)
        feed(open, speech())
        val openEnd = testScheduler.currentTime
        open.end()
        assertEquals(BATCH_WORDS, (open.result(30_000) as SttResult.Text).text)
        assertEquals("no wait on a service already known to fail", listOf(openEnd), other.batchAt.toList())
        res.cancel()
    }

    @Test
    fun `a noisy room neither counts nor resets, and the line counts it`() = runTest {
        val breaker = SttStreamBreaker()
        var noisy = true
        val wire = FakeLiveWire({ testScheduler.currentTime }) {
            if (isSetup(it)) server(SETUP_COMPLETE)
            // Eight words on 200 ms of voice: the batch path hears the audio again.
            if (isEnd(it) && noisy) server(final("Set a timer for five minutes now please."))
        }
        repeat(3) { turn(convo(breaker, wire)).first.result(30_000) }
        assertTrue(offLines().isEmpty())
        assertFalse(breaker.shortWait())
        assertTrue(lines().last(), lines().last().contains("reason=second_opinion"))
        assertTrue(lines().last(), lines().last().endsWith(" noise=3"))
        noisy = false
        turn(convo(breaker, wire)).first.result(30_000)
        noisy = true
        turn(convo(breaker, wire)).first.result(30_000)
        noisy = false
        turn(convo(breaker, wire)).first.result(30_000)
        assertEquals("noise between two faults does not reset the run", 1, offLines().size)
    }

    @Test
    fun `a setup refused with the vocabulary goes again plain once, and plain is kept for an hour`() = runTest {
        val breaker = SttStreamBreaker()
        val wire = FakeLiveWire({ testScheduler.currentTime }) {
            if (isSetup(it)) {
                server(if (vocabulary(it)) """{"error":{"code":400,"message":"invented"}}""" else SETUP_COMPLETE)
            }
            if (isEnd(it)) server(final("Invented words."))
        }
        val first = convo(breaker, wire)
        assertEquals("Invented words.", (turn(first).first.result(30_000) as SttResult.Text).text)
        assertTrue("no batch call", first.batchAt.isEmpty())
        assertEquals(listOf(true, false), setups(wire).map { vocabulary(it) })
        assertTrue(logs.contains("stt_stream_plain id=1 for_s=3600"))
        assertTrue(lines().last(), lines().last().contains("fallback=0 reason=- batch_ms=na setup=plain "))
        assertTrue(offLines().isEmpty())
        turn(convo(breaker, wire)).first.result(30_000)
        // The next conversation sends the plain setup first.
        assertEquals(listOf(true, false, false), setups(wire).map { vocabulary(it) })
        advanceTimeBy(SttStreamBreaker.OFF_MS)
        turn(convo(breaker, wire)).first.result(30_000)
        assertEquals("an hour on, the vocabulary is tried again", true, setups(wire).map { vocabulary(it) }[3])
    }

    private fun setups(wire: FakeLiveWire): List<JSONObject> =
        synchronized(wire.sent) { wire.sent.map { it.second }.filter { isSetup(it) } }

    private fun vocabulary(setup: JSONObject): Boolean =
        setup.getJSONObject("setup").getJSONObject("inputAudioTranscription").has("customVocabulary")

    private fun textEv(t: String) = JSONObject().put(
        "candidates",
        JSONArray().put(
            JSONObject().put("content", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", t)))),
        ),
    )

    private companion object {
        const val BATCH_WORDS = "Batch words."
        const val CHUNK_MS = 100L
        const val CHUNK_BYTES = 3_200

        fun speech() = arrayOf(ByteArray(CHUNK_BYTES), loud(), loud())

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
