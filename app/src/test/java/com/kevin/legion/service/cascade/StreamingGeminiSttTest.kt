package com.kevin.legion.service.cascade

import com.kevin.legion.service.cascade.FakeLiveWire.Companion.COMPLETE
import com.kevin.legion.service.cascade.FakeLiveWire.Companion.SETUP_COMPLETE
import com.kevin.legion.service.cascade.FakeLiveWire.Companion.final
import com.kevin.legion.service.cascade.FakeLiveWire.Companion.interim
import com.kevin.legion.service.cascade.FakeLiveWire.Companion.isAudio
import com.kevin.legion.service.cascade.FakeLiveWire.Companion.isEnd
import com.kevin.legion.service.cascade.FakeLiveWire.Companion.isSetup
import com.kevin.legion.service.cascade.FakeLiveWire.Companion.segment
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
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
import java.util.concurrent.atomic.AtomicBoolean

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
        /** A batch request that hung was cancelled under it. */
        val batchCancelled: AtomicBoolean,
    ) {
        fun streamLines() = synchronized(logs) { logs.filter { it.startsWith("stt_stream ") } }
        fun line() = streamLines().single()
    }

    private fun TestScope.rig(
        key: String = KEY,
        batchWords: String = BATCH_WORDS,
        batchHangs: Boolean = false,
        onSend: FakeLiveWire.(JSONObject) -> Unit = {},
    ): Rig {
        val clock = { testScheduler.currentTime }
        val batchAt = Collections.synchronizedList(mutableListOf<Long>())
        val batchCancelled = AtomicBoolean(false)
        val gemini = FakeGemini { _, _, onEvent ->
            batchAt.add(testScheduler.currentTime)
            if (batchHangs) {
                try {
                    awaitCancellation()
                } finally {
                    batchCancelled.set(true)
                }
            }
            onEvent(textEv(batchWords))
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
        return Rig(stt, wire, gemini, logs, usages, metered, batchAt, batchCancelled)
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
        assertTrue(line, line.contains("setup=vocabulary "))
        assertTrue("a socket that set up closes with the handshake", r.wire.closed && !r.wire.cancelled)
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
        // An upgrade that never answered is cancelled, not closed: a close would wait on it forever.
        assertTrue(r.wire.cancelled)
    }

    @Test
    fun `a quota error falls back and only counts, and a second in a row turns streaming off`() = runTest {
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
        assertTrue("a busy service is not a refusal", r.logs.none { it.startsWith("stt_stream_off ") })
        val next = r.stt.begin() as StreamingGeminiStt.Utterance
        assertTrue(next.streaming)
        runCurrent()
        say(next, *speech())
        next.end()
        assertEquals(BATCH_WORDS, (next.result(30_000) as SttResult.Text).text)
        assertTrue(r.logs.contains("stt_stream_off reason=server_error_quota off_s=3600"))
        assertFalse((r.stt.begin() as StreamingGeminiStt.Utterance).streaming)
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
    fun `the running guess follows his words until the end signal, then stops`() = runTest {
        var audio = 0
        val r = rig {
            if (isSetup(it)) server(SETUP_COMPLETE)
            if (isAudio(it)) {
                when (++audio) {
                    1 -> server(interim("Remind"))
                    2 -> server(segment("Remind me"))
                    3 -> server(interim(" to call"))
                }
            }
            if (isEnd(it)) {
                server(interim("Something else"))
                // Final segments are appended: the end's final carries only the words after "Remind me".
                server(final(" to call."))
            }
        }
        val u = r.stt.begin() as StreamingGeminiStt.Utterance
        runCurrent()
        say(u, *speech())
        assertEquals("Remind me to call", u.guess?.text)
        u.end()
        assertEquals("Remind me to call.", (u.result(30_000) as SttResult.Text).text)
        // After the end signal the guess is frozen: a draft never starts on an after-the-end interim.
        assertEquals("Remind me to call", u.guess?.text)
        assertTrue(r.logs.none { it.contains("Remind") })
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
    fun `the key rides on the URL as the docs show and never reaches a log line`() = runTest {
        val r = rig { if (isSetup(it)) drop(403) }
        val u = r.stt.begin()
        runCurrent()
        say(u, *speech())
        u.end()
        u.result(30_000)
        assertEquals(LiveSttWire.url(KEY), r.wire.url)
        assertTrue(r.wire.headers.isEmpty())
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
    fun `a socket lost with no answer only counts, and two in a row turn streaming off`() = runTest {
        val r = rig { if (isSetup(it)) drop() }
        repeat(2) {
            val u = r.stt.begin() as StreamingGeminiStt.Utterance
            assertTrue("the first loss alone leaves streaming on", u.streaming)
            runCurrent()
            say(u, *speech())
            u.end()
            u.result(30_000)
        }
        assertFalse((r.stt.begin() as StreamingGeminiStt.Utterance).streaming)
        val off = r.logs.filter { it.startsWith("stt_stream_off ") }
        assertEquals(listOf("stt_stream_off reason=socket_closed off_s=3600"), off)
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

    // --- the breaker: a misbehaving service costs little and turns itself off ---------------------

    /** One utterance of [chunks], fed as the mic does and ended; with the virtual time of its end. */
    private fun TestScope.turn(r: Rig, chunks: Array<ByteArray> = speech()): Pair<SttUtterance, Long> {
        val u = r.stt.begin()
        runCurrent()
        say(u, *chunks)
        val endAt = testScheduler.currentTime
        u.end()
        return u to endAt
    }

    @Test
    fun `two final timeouts in a row turn streaming off, and the second waits only the short wait`() = runTest {
        val r = rig { if (isSetup(it)) server(SETUP_COMPLETE) }
        val (u1, end1) = turn(r)
        assertEquals(BATCH_WORDS, (u1.result(30_000) as SttResult.Text).text)
        assertEquals(end1 + LiveSttWire.FINAL_TIMEOUT_MS, r.batchAt.last())
        val (u2, end2) = turn(r)
        assertEquals(BATCH_WORDS, (u2.result(30_000) as SttResult.Text).text)
        assertEquals(end2 + LiveSttWire.PROMPT_FINAL_MS, r.batchAt.last())
        assertTrue(r.logs.contains("stt_stream_off reason=final_timeout off_s=3600"))
        assertFalse((r.stt.begin() as StreamingGeminiStt.Utterance).streaming)
    }

    @Test
    fun `quiet audio neither counts nor resets the run`() = runTest {
        val r = rig { if (isSetup(it)) server(SETUP_COMPLETE) }
        turn(r).first.result(30_000)
        turn(r, arrayOf(quiet(), quiet(), quiet())).first.result(30_000)
        assertTrue("one fault, then quiet: still on", r.logs.none { it.startsWith("stt_stream_off ") })
        turn(r).first.result(30_000)
        assertTrue(r.logs.contains("stt_stream_off reason=final_timeout off_s=3600"))
    }

    @Test
    fun `a prompt final resets the run, and a third fault within the hour still turns it off`() = runTest {
        var answer = false
        val r = rig {
            if (isSetup(it)) server(SETUP_COMPLETE)
            if (isEnd(it) && answer) server(final("Invented words."))
        }
        for (good in listOf(false, true, false, true)) {
            answer = good
            turn(r).first.result(30_000)
        }
        assertTrue("faults, never two in a row: still on", r.logs.none { it.startsWith("stt_stream_off ") })
        answer = false
        turn(r).first.result(30_000)
        assertTrue(r.logs.contains("stt_stream_off reason=final_timeout off_s=3600"))
    }

    @Test
    fun `a setup refused as a bad request, plain too, falls back at once and turns streaming off`() = runTest {
        val r = rig { if (isSetup(it)) drop(1007) }
        val (u, endAt) = turn(r)
        val res = async { u.result(30_000) }
        runCurrent()
        assertEquals("batch at once, no wait", listOf(endAt), r.batchAt.toList())
        assertEquals("once with the vocabulary, once without", 2, r.wire.connects)
        assertEquals(BATCH_WORDS, (res.await() as SttResult.Text).text)
        assertTrue(r.line(), r.line().contains("reason=server_error_bad_request"))
        assertTrue(r.logs.contains("stt_stream_off reason=server_error_bad_request off_s=3600"))
        assertFalse((r.stt.begin() as StreamingGeminiStt.Utterance).streaming)
    }

    @Test
    fun `a server's own close before setup is a fault - no plain retry, batch at once, still streaming`() = runTest {
        // 1011: the server's internal error. A busy server is not a refusal of the vocabulary.
        val r = rig { if (isSetup(it)) drop(1011) }
        val (u, endAt) = turn(r)
        val res = async { u.result(30_000) }
        runCurrent()
        assertEquals("batch at once, no wait", listOf(endAt), r.batchAt.toList())
        assertEquals("no plain retry", 1, r.wire.connects)
        assertEquals(BATCH_WORDS, (res.await() as SttResult.Text).text)
        assertTrue(r.line(), r.line().contains("reason=socket_closed"))
        assertTrue(r.line(), r.line().contains("setup=na"))
        assertTrue(r.logs.none { it.startsWith("stt_stream_off ") || it.startsWith("stt_stream_plain ") })
        assertTrue((r.stt.begin() as StreamingGeminiStt.Utterance).streaming)
    }

    @Test
    fun `a busy answer to the setup is a fault, and two in a row turn streaming off`() = runTest {
        val r = rig { if (isSetup(it)) drop(503) }
        turn(r).first.result(30_000)
        assertEquals("no plain retry", 1, r.wire.connects)
        assertTrue(r.logs.none { it.startsWith("stt_stream_off ") })
        turn(r).first.result(30_000)
        assertTrue(r.logs.contains("stt_stream_off reason=server_error_unavailable off_s=3600"))
    }

    @Test
    fun `a turn too short or all quiet does not count a dead socket against the stream`() = runTest {
        // No network: every socket closes unanswered.
        val r = rig { if (isSetup(it)) drop() }
        repeat(2) { turn(r, arrayOf(loud())).first.result(30_000) }
        repeat(2) { turn(r, arrayOf(quiet(), quiet(), quiet())).first.result(30_000) }
        assertTrue(r.logs.none { it.startsWith("stt_stream_off ") })
        assertTrue((r.stt.begin() as StreamingGeminiStt.Utterance).streaming)
    }

    @Test
    fun `a policy close after setup is an auth refusal and turns streaming off at once`() = runTest {
        val r = rig {
            if (isSetup(it)) server(SETUP_COMPLETE)
            if (isAudio(it)) drop(1008)
        }
        turn(r).first.result(30_000)
        assertTrue(r.line(), r.line().contains("reason=server_error_auth"))
        assertTrue(r.logs.contains("stt_stream_off reason=server_error_auth off_s=3600"))
    }

    @Test
    fun `an auth refusal on an utterance too short to send still turns streaming off`() = runTest {
        val r = rig { if (isSetup(it)) drop(401) }
        val (u, _) = turn(r, arrayOf(loud()))
        assertEquals("", (u.result(30_000) as SttResult.Text).text)
        assertTrue(r.logs.contains("stt_stream_off reason=server_error_auth off_s=3600"))
    }

    @Test
    fun `a slow final is kept but counts, and shortens the next wait`() = runTest {
        val r = rig { if (isSetup(it)) server(SETUP_COMPLETE) }
        val (u1, _) = turn(r)
        val res = async { u1.result(30_000) }
        advanceTimeBy(LiveSttWire.PROMPT_FINAL_MS + 100)
        r.wire.server(final("Invented words."))
        assertEquals("Invented words.", (res.await() as SttResult.Text).text)
        assertTrue(r.line(), r.line().contains("fallback=0 reason=slow_final"))
        val (u2, end2) = turn(r)
        u2.result(30_000)
        assertEquals(end2 + LiveSttWire.PROMPT_FINAL_MS, r.batchAt.single())
        assertTrue(r.logs.contains("stt_stream_off reason=final_timeout off_s=3600"))
    }

    // --- words the audio's voice cannot carry ----------------------------------------------------

    @Test
    fun `a final with more words than its voice carries is heard again whole, and that answer stands`() = runTest {
        // The batch path, told the audio may hold no voice, hears none: the invented words never reach
        // the turn, and a held barge-in reading this result is not cut.
        val r = rig(batchWords = "<none>") {
            if (isSetup(it)) server(SETUP_COMPLETE)
            if (isEnd(it)) server(final("Set a timer for five minutes now please."))
        }
        val (u, endAt) = turn(r)
        val res = u.result(30_000) as SttResult.Text
        assertEquals("", res.text)
        assertEquals(listOf(endAt), r.batchAt.toList())
        assertEquals(speech().sumOf { it.size }, batchAudioBytes(r))
        assertTrue(r.line(), r.line().contains("fallback=1 reason=second_opinion"))
        assertTrue(r.logs.none { it.contains("timer") })
        assertTrue("the stream's text is not the turn's", r.metered.isEmpty())
    }

    @Test
    fun `one word on a cough's burst of voice is heard again whole`() = runTest {
        val r = rig(batchWords = "<none>") {
            if (isSetup(it)) server(SETUP_COMPLETE)
            if (isEnd(it)) server(final("Stop."))
        }
        val cough = arrayOf(quiet(), quiet(), loud())
        assertTrue(SttGuard.voicedMs(cough.reduce { a, b -> a + b }) in 1 until SttGuard.SECOND_OPINION_FLOOR_MS)
        val (u, _) = turn(r, cough)
        assertEquals("", (u.result(30_000) as SttResult.Text).text)
        assertTrue(r.line(), r.line().contains("reason=second_opinion"))
    }

    @Test
    fun `final segments that carry their own spaces are joined as sent, runs made one space`() = runTest {
        val r = rig {
            if (isSetup(it)) server(SETUP_COMPLETE)
            if (isEnd(it)) {
                server(segment("Invented "))
                server(segment(" spoken"))
                server(final(" words."))
            }
        }
        assertEquals("Invented spoken words.", (turn(r).first.result(30_000) as SttResult.Text).text)
    }

    @Test
    fun `a word split across two segments stays whole`() = runTest {
        val r = rig {
            if (isSetup(it)) server(SETUP_COMPLETE)
            if (isEnd(it)) {
                server(segment("Inven"))
                server(final("ted words."))
            }
        }
        assertEquals("Invented words.", (turn(r).first.result(30_000) as SttResult.Text).text)
    }

    // --- the edges the first review found untested --------------------------------------------------

    @Test
    fun `an end before setupComplete sends start, the held audio and end once setup comes`() = runTest {
        val r = rig { if (isEnd(it)) server(final("Invented words.")) }
        val (u, _) = turn(r)
        val res = async { u.result(30_000) }
        advanceTimeBy(500)
        runCurrent()
        assertEquals(listOf("setup"), r.wire.kinds())
        r.wire.server(SETUP_COMPLETE)
        assertEquals("Invented words.", (res.await() as SttResult.Text).text)
        assertEquals(listOf("setup", "activityStart", "audio", "audio", "audio", "activityEnd"), r.wire.kinds())
        assertTrue(r.gemini.calls.isEmpty())
        // Sent after the end of turn: the line says it did not stream.
        assertTrue(r.line(), r.line().contains("sent_before_end_pct=0 "))
    }

    @Test
    fun `a socket that dies after the end signal falls back to batch at once`() = runTest {
        val r = rig {
            if (isSetup(it)) server(SETUP_COMPLETE)
            if (isEnd(it)) drop()
        }
        val (u, endAt) = turn(r)
        val res = async { u.result(30_000) }
        runCurrent()
        assertEquals(listOf(endAt), r.batchAt.toList())
        assertEquals(BATCH_WORDS, (res.await() as SttResult.Text).text)
        assertTrue(r.line(), r.line().contains("reason=socket_closed"))
        assertTrue(r.wire.kinds().contains("activityEnd"))
    }

    @Test
    fun `a cancel during the batch fallback cancels the batch request and writes one line`() = runTest {
        val r = rig(batchHangs = true) {
            if (isSetup(it)) server(SETUP_COMPLETE)
            if (isAudio(it)) drop()
        }
        val (u, _) = turn(r)
        runCurrent()
        assertEquals("the batch request is out", 1, r.batchAt.size)
        u.cancel()
        runCurrent()
        assertEquals(SttResult.Failed("cancelled"), u.result(1_000))
        assertTrue(r.batchCancelled.get())
        assertTrue(r.line(), r.line().contains("fallback=1 reason=socket_closed"))
    }

    @Test
    fun `a result timeout says timeout on the line, not cancelled`() = runTest {
        val r = rig()
        val (u, _) = turn(r)
        assertEquals(SttResult.Failed("timeout"), u.result(1_000))
        runCurrent()
        assertTrue(r.line(), r.line().contains("reason=timeout"))
        assertTrue(r.gemini.calls.isEmpty())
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
