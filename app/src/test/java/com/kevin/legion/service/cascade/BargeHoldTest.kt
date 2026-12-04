package com.kevin.legion.service.cascade

import com.kevin.legion.service.WakePhrases
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A suspected barge-in, driven as the session drives it: the fire, his utterance's start and end, his
 * words, a tap. The stop words and the guard are the real ones, so every transcript here is one the
 * phone could hear (review r1 H2).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BargeHoldTest {

    private class Utt(val name: String)

    /** The session as the hold sees it, recording what it did in order. */
    private class Session(scope: CoroutineScope) : BargeHold.Port<Utt> {
        val did = mutableListOf<String>()
        private val heard = mutableMapOf<Utt, CompletableDeferred<SttResult?>>()
        val hold = BargeHold(scope, this)

        override suspend fun words(u: Utt): SttResult? = heard.getOrPut(u) { CompletableDeferred() }.await()
        override fun stopWords(words: String) = WakePhrases.isSleepPhrase(words, "Alfred")
        override fun verdict(stt: SttResult.Text) = SttGuard.verdict(stt.text, stt.voicedMs)
        override fun playOn(u: Utt) {
            did += "play_on ${u.name}"
        }
        override fun cut(reason: String) = interrupt(reason)

        /** [CascadeSession.interrupt]'s part in a hold: the cut, then his held turn replayed. */
        fun interrupt(source: String) {
            val h = hold.release()
            did += "cut $source"
            h?.replay { did += "start" }
        }

        /** The gate fired over a finished reply and the fire started [u]. */
        fun fire(u: Utt) {
            assertTrue(hold.hold(null))
            assertTrue(hold.attach(u))
        }

        /** [u]'s end of turn reached the session; true when the hold took it. */
        fun end(u: Utt) = hold.ended(u) { did += "end ${u.name}" }

        fun say(u: Utt, stt: SttResult?) {
            heard.getOrPut(u) { CompletableDeferred() }.complete(stt)
        }
    }

    private fun TestScope.session() = Session(backgroundScope)

    /** A transcript as the phone measures it: [voicedMs] of voice above the clip's own floor. */
    private fun text(s: String, voicedMs: Long = 400) = SttResult.Text(s, "en", 1_200, 300, voicedMs)

    @Test
    fun `a cough says nothing, so the reply plays on and none of his turn runs`() = runTest {
        val s = session()
        val cough = Utt("cough")
        s.fire(cough)
        assertTrue(s.end(cough))
        s.say(cough, text("Mm.", voicedMs = 20))
        runCurrent()
        assertEquals(listOf("play_on cough"), s.did)
        assertFalse(s.hold.held)
        // Nothing is left to cut: a later tap is an ordinary one.
        s.interrupt("tap")
        assertEquals(listOf("play_on cough", "cut tap"), s.did)
    }

    @Test
    fun `his words cut the reply, then his turn starts and ends in that order`() = runTest {
        val s = session()
        val u = Utt("question")
        s.fire(u)
        s.end(u)
        s.say(u, text("wait, what time is it?"))
        runCurrent()
        assertEquals(listOf("cut ${BargeHold.WORDS}", "start", "end question"), s.did)
    }

    @Test
    fun `a quiet one-word stop the noise drop catches still cuts`() = runTest {
        val quiet = text("Stop.", voicedMs = 20)
        // The precondition the review found: the guard alone would call this noise and play on.
        assertEquals(SttGuard.Verdict.Drop(SttGuard.NOISE), SttGuard.verdict(quiet.text, quiet.voicedMs))
        val s = session()
        val u = Utt("stop")
        s.fire(u)
        s.end(u)
        s.say(u, quiet)
        runCurrent()
        assertEquals(listOf("cut ${BargeHold.WORDS}", "start", "end stop"), s.did)
    }

    @Test
    fun `a tap while held cuts it and starts his turn, and his end later runs as it always did`() = runTest {
        val s = session()
        val u = Utt("his")
        s.fire(u)
        s.interrupt("tap")
        assertEquals(listOf("cut tap", "start"), s.did)
        assertFalse("not held any more: the caller runs this end itself", s.end(u))
    }

    @Test
    fun `a tap while his words are on their way wins, and the late words decide nothing`() = runTest {
        val s = session()
        val u = Utt("raced")
        s.fire(u)
        s.end(u)
        runCurrent()
        s.interrupt("tap")
        assertEquals("cut, his start, then his end, once", listOf("cut tap", "start", "end raced"), s.did)
        s.say(u, text(""))
        runCurrent()
        assertEquals(listOf("cut tap", "start", "end raced"), s.did)
    }

    @Test
    fun `after playing on, a second fire holds again and his words cut`() = runTest {
        val s = session()
        val cough = Utt("cough")
        s.fire(cough)
        s.end(cough)
        s.say(cough, text("", voicedMs = 0))
        runCurrent()
        val real = Utt("real")
        s.fire(real)
        s.end(real)
        s.say(real, text("no, the other one"))
        runCurrent()
        assertEquals(listOf("play_on cough", "cut ${BargeHold.WORDS}", "start", "end real"), s.did)
    }

    @Test
    fun `a hold with no utterance of his within a second cuts`() = runTest {
        val s = session()
        assertTrue(s.hold.hold(null))
        advanceTimeBy(CascadeTimings.BARGE_ATTACH_MS - 1)
        runCurrent()
        assertTrue(s.did.isEmpty())
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf("cut ${BargeHold.NO_UTTERANCE}"), s.did)
        assertFalse(s.hold.held)
    }

    @Test
    fun `a hold with no decision by the utterance cap cuts, and an open utterance counts as his`() = runTest {
        val s = session()
        assertTrue("his speech began before the reply", s.hold.hold(Utt("open")))
        advanceTimeBy(CascadeTimings.UTTERANCE_CAP_MS - 1)
        runCurrent()
        assertTrue(s.did.isEmpty())
        advanceTimeBy(2)
        runCurrent()
        assertEquals("its start already ran", listOf("cut ${BargeHold.NO_DECISION}"), s.did)
    }

    @Test
    fun `an earlier hold's watchdog never cuts a later one`() = runTest {
        val s = session()
        val cough = Utt("cough")
        s.fire(cough)
        s.end(cough)
        s.say(cough, text(""))
        runCurrent()
        // A second hold soon after, its start not made yet when the first one's deadline passes.
        advanceTimeBy(CascadeTimings.BARGE_ATTACH_MS / 2)
        assertTrue(s.hold.hold(null))
        advanceTimeBy(CascadeTimings.BARGE_ATTACH_MS / 2 + 100)
        runCurrent()
        assertEquals(listOf("play_on cough"), s.did)
        val next = Utt("next")
        assertTrue(s.hold.attach(next))
        assertTrue(s.hold.holds(next))
    }

    @Test
    fun `a start after the fire replaces an utterance taken as open, and only one start is held`() = runTest {
        val s = session()
        val stale = Utt("stale")
        val fresh = Utt("fresh")
        s.hold.hold(stale)
        assertTrue(s.hold.attach(fresh))
        assertFalse(s.hold.holds(stale))
        assertTrue(s.hold.holds(fresh))
        assertFalse("a second start is not held", s.hold.attach(Utt("later")))
        assertFalse("a fire while one is held is refused", s.hold.hold(null))
    }

    @Test
    fun `nothing is held without a fire`() = runTest {
        val s = session()
        val u = Utt("his")
        assertFalse(s.hold.attach(u))
        assertFalse(s.end(u))
        assertEquals(null, s.hold.release())
    }

    @Test
    fun `what plays the reply on, from transcripts the phone can hear`() {
        fun nothing(stt: SttResult) = BargeHold.nothingSaid(
            stt,
            { WakePhrases.isSleepPhrase(it, "Alfred") },
            { SttGuard.verdict(it.text, it.voicedMs) },
        )
        // Nothing said: the reply plays on.
        assertTrue("blank", nothing(text("", voicedMs = 0)))
        assertTrue("spaces", nothing(text("   ", voicedMs = 0)))
        assertTrue("one quiet word", nothing(text("Mm.", voicedMs = 20)))
        assertTrue("cancelled under it", nothing(SttResult.Failed(BargeHold.CANCELLED)))
        // Anything of his: the reply is cut.
        assertFalse("words", nothing(text("wait, what time?")))
        assertFalse("a quiet one-word stop", nothing(text("Stop.", voicedMs = 20)))
        assertFalse("a voiced stop", nothing(text("Stop.", voicedMs = 300)))
        assertFalse("a quiet goodbye", nothing(text("Bye.", voicedMs = 10)))
        assertFalse("two quiet words are words", nothing(text("hang on", voicedMs = 20)))
        assertFalse("a language the guard will not take", nothing(text("hola, que tal")))
        assertFalse("a transcriber timeout", nothing(SttResult.Failed("timeout")))
        assertFalse("an engine out of reach", nothing(SttResult.Failed("unreachable")))
    }
}
