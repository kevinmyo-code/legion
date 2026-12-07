package com.kevin.legion.service.turn

import com.kevin.legion.service.turn.EndOfTurnPolicy.Action
import com.kevin.legion.service.turn.EndOfTurnPolicy.Reason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The extend-only end-of-turn rule (Kevin, 2026-10-27), window by window. */
class EndOfTurnPolicyTest {
    private val speech = 0.9f
    private val quiet = 0.05f
    private val windowMs = EndOfTurnPolicy.WINDOW_MS

    private fun speaking(smart: Boolean = true): EndOfTurnPolicy {
        val p = EndOfTurnPolicy(smart)
        repeat(20) { p.onWindow(speech) }
        assertTrue(p.inActivity)
        return p
    }

    /** Feeds [ms] of silence, collecting actions with the silence at which each came. */
    private fun silence(p: EndOfTurnPolicy, ms: Int): List<Pair<Int, Action>> {
        val out = mutableListOf<Pair<Int, Action>>()
        var t = 0
        while (t < ms) {
            p.onWindow(quiet).forEach { out += (p.currentSilenceMs.takeIf { it > 0 } ?: (t + windowMs)) to it }
            t += windowMs
        }
        return out
    }

    private fun actions(p: EndOfTurnPolicy, ms: Int) = silence(p, ms).map { it.second }

    @Test
    fun `speech starts after the 200 ms confirm, not before`() {
        val p = EndOfTurnPolicy(true)
        val got = (1..7).map { p.onWindow(speech) }
        assertTrue(got.take(6).all { it.isEmpty() })
        assertEquals(Action.StartActivity(7), got[6].single())
    }

    @Test
    fun `a blip shorter than the confirm never starts a turn`() {
        val p = EndOfTurnPolicy(true)
        repeat(4) { assertTrue(p.onWindow(speech).isEmpty()) }
        assertTrue(p.onWindow(quiet).isEmpty())
        assertFalse(p.inActivity)
    }

    @Test
    fun `one check starts at the 192 ms gate`() {
        val p = speaking()
        val checks = actions(p, 300).filterIsInstance<Action.RequestCheck>()
        assertEquals(1, checks.size)
        assertEquals(EndOfTurnPolicy.GATE_MS, checks.single().silenceMs)
    }

    @Test
    fun `no verdict before 700 ms ends the turn at the base`() {
        val p = speaking()
        val end = actions(p, 800).filterIsInstance<Action.EndActivity>().single()
        assertEquals(Reason.BASE, end.reason)
        assertEquals(704, end.silenceMs)
    }

    @Test
    fun `a done verdict before the base still waits for the base`() {
        val p = speaking()
        val check = actions(p, 320).filterIsInstance<Action.RequestCheck>().single()
        assertTrue(p.onCheckResult(check.checkId, 0.9f).isEmpty())
        val end = actions(p, 500).filterIsInstance<Action.EndActivity>().single()
        assertEquals(Reason.BASE, end.reason)
        assertEquals(704, end.silenceMs)
    }

    @Test
    fun `not done before the base holds, re-checks one at a time, ends on the first done`() {
        val p = speaking()
        val first = actions(p, 400).filterIsInstance<Action.RequestCheck>().single()
        val second = p.onCheckResult(first.checkId, 0.2f).single() as Action.RequestCheck
        // Past the base: no end while held, and no new check while one is in flight.
        val during = actions(p, 600)
        assertTrue(during.none { it is Action.EndActivity || it is Action.RequestCheck })
        val third = p.onCheckResult(second.checkId, 0.3f).single() as Action.RequestCheck
        actions(p, 200)
        val end = p.onCheckResult(third.checkId, 0.8f).single() as Action.EndActivity
        assertEquals(Reason.EXTENDED, end.reason)
        assertEquals(listOf(0.2f, 0.3f, 0.8f), end.scores.map { it.score })
        assertTrue(end.silenceMs > EndOfTurnPolicy.BASE_MS)
    }

    @Test
    fun `a held turn ends at the cap`() {
        val p = speaking()
        val first = actions(p, 400).filterIsInstance<Action.RequestCheck>().single()
        var id = (p.onCheckResult(first.checkId, 0.1f).single() as Action.RequestCheck).checkId
        var end: Action.EndActivity? = null
        var n = 0
        while (end == null && n < 200) {
            n++
            end = p.onWindow(quiet).filterIsInstance<Action.EndActivity>().firstOrNull()
            if (end == null && n % 10 == 0) {
                id = (p.onCheckResult(id, 0.1f).single() as Action.RequestCheck).checkId
            }
        }
        assertEquals(Reason.CAP, end!!.reason)
        assertTrue(end.silenceMs >= EndOfTurnPolicy.CAP_MS)
    }

    @Test
    fun `a first verdict after the base is too late to extend`() {
        val p = speaking()
        val got = actions(p, 800)
        val check = got.filterIsInstance<Action.RequestCheck>().single()
        assertEquals(Reason.BASE, got.filterIsInstance<Action.EndActivity>().single().reason)
        assertTrue(p.onCheckResult(check.checkId, 0.1f).isEmpty())
        assertFalse(p.inActivity)
    }

    @Test
    fun `speech resuming cancels a pending check and a hold`() {
        val p = speaking()
        val check = actions(p, 400).filterIsInstance<Action.RequestCheck>().single()
        val next = p.onCheckResult(check.checkId, 0.1f).single() as Action.RequestCheck
        assertTrue(p.onWindow(speech).single() is Action.SpeechResumed)
        assertTrue(p.onCheckResult(next.checkId, 0.9f).isEmpty())
        // A fresh silence starts over: gate check again, base end at 704.
        val got = actions(p, 800)
        assertEquals(1, got.filterIsInstance<Action.RequestCheck>().size)
        assertEquals(Reason.BASE, got.filterIsInstance<Action.EndActivity>().single().reason)
    }

    @Test
    fun `quiet but not silent windows do not resume speech`() {
        val p = speaking()
        actions(p, 300)
        assertTrue(p.onWindow(0.4f).none { it is Action.SpeechResumed })
    }

    @Test
    fun `without smart turn it is silence only, reason fallback`() {
        val p = speaking(smart = false)
        val got = actions(p, 800)
        assertTrue(got.none { it is Action.RequestCheck })
        assertEquals(Reason.FALLBACK, got.filterIsInstance<Action.EndActivity>().single().reason)
    }

    @Test
    fun `a check that throws while held ends the turn on silence`() {
        val p = speaking()
        val check = actions(p, 400).filterIsInstance<Action.RequestCheck>().single()
        val next = p.onCheckResult(check.checkId, 0.1f).single() as Action.RequestCheck
        actions(p, 500)
        val end = p.onCheckFailed(next.checkId).single() as Action.EndActivity
        assertEquals(Reason.FALLBACK, end.reason)
    }

    @Test
    fun `barge-in starts the activity at once`() {
        val p = EndOfTurnPolicy(true)
        assertEquals(Action.StartActivity(0), p.forceStart())
        assertTrue(p.inActivity)
    }

    /**
     * A25, 2026-10-27, "call the bank and ...": Smart Turn held the first pause to 1,760 ms (16 checks
     * at ~0.007), Kevin went on, and the second silence ended at the base after a late 0.578. The
     * turn WAS extended, so the end line must say so, with 704 as the final silence.
     */
    @Test
    fun `a turn held once and then ended at the base reports extended`() {
        val p = speaking()
        var id = actions(p, 192).filterIsInstance<Action.RequestCheck>().single().checkId
        var n = 0
        while (n < 49) { // to ~1,760 ms of silence, answering "not done" every 3 windows
            n++
            p.onWindow(quiet)
            if (n % 3 == 0) id = (p.onCheckResult(id, 0.007f).single() as Action.RequestCheck).checkId
        }
        assertTrue(p.onWindow(speech).single() is Action.SpeechResumed)
        val second = actions(p, 192).filterIsInstance<Action.RequestCheck>().single()
        val third = p.onCheckResult(second.checkId, 0.099f).single() as Action.RequestCheck
        assertTrue(p.onCheckResult(third.checkId, 0.578f).isEmpty())
        val end = actions(p, 600).filterIsInstance<Action.EndActivity>().single()
        assertEquals(Reason.EXTENDED, end.reason)
        assertEquals(704, end.silenceMs)
        assertTrue(end.longestSilenceMs >= 1_700)
    }

    @Test
    fun `a turn never held ends as base with its own silence as the longest`() {
        val p = speaking()
        val end = actions(p, 800).filterIsInstance<Action.EndActivity>().single()
        assertEquals(Reason.BASE, end.reason)
        assertEquals(704, end.longestSilenceMs)
    }

    // --- the cascade's "finished" end (Kevin, 2026-11-19, the web's rule) ---------------------------

    private fun cascadeSpeaking(early: Boolean = true): EndOfTurnPolicy {
        val p = EndOfTurnPolicy(true, finishedMs = EndOfTurnPolicy.FINISHED_MS, earlyEnd = early)
        repeat(20) { p.onWindow(speech) }
        return p
    }

    @Test
    fun `with the finished end on, a done verdict before 500 ms ends the turn at 500 ms`() {
        val p = cascadeSpeaking()
        val check = actions(p, 256).filterIsInstance<Action.RequestCheck>().single()
        // Done, but under the early threshold: the 500 ms rule.
        assertTrue(p.onCheckResult(check.checkId, 0.6f).isEmpty())
        val end = silence(p, 400).map { it.second }.filterIsInstance<Action.EndActivity>().single()
        assertEquals(Reason.FINISHED, end.reason)
        assertEquals(512, end.silenceMs)
    }

    @Test
    fun `a done verdict landing between 500 ms and the base ends the turn on the verdict`() {
        val p = cascadeSpeaking()
        val check = actions(p, 544).filterIsInstance<Action.RequestCheck>().single()
        val end = p.onCheckResult(check.checkId, 0.9f).single() as Action.EndActivity
        assertEquals(Reason.FINISHED, end.reason)
        assertEquals(544, end.silenceMs)
    }

    @Test
    fun `with the finished end on, no verdict or a not-done one still ends at the base or later`() {
        val none = cascadeSpeaking()
        assertEquals(704, actions(none, 800).filterIsInstance<Action.EndActivity>().single().silenceMs)
        // Not done, then done before the base: the hold is released and the turn ends at 500 ms.
        val held = cascadeSpeaking()
        val first = actions(held, 224).filterIsInstance<Action.RequestCheck>().single()
        val second = held.onCheckResult(first.checkId, 0.2f).single() as Action.RequestCheck
        assertTrue(actions(held, 160).none { it is Action.EndActivity })
        assertTrue(held.onCheckResult(second.checkId, 0.9f).isEmpty())
        val end = actions(held, 300).filterIsInstance<Action.EndActivity>().single()
        assertEquals(Reason.FINISHED, end.reason)
        assertEquals(512, end.silenceMs)
    }

    @Test
    fun `speech resuming clears a finished verdict`() {
        val p = cascadeSpeaking()
        val check = actions(p, 256).filterIsInstance<Action.RequestCheck>().single()
        p.onCheckResult(check.checkId, 0.9f)
        assertTrue(p.onWindow(speech).single() is Action.SpeechResumed)
        val end = actions(p, 800).filterIsInstance<Action.EndActivity>().single()
        assertEquals(Reason.BASE, end.reason)
    }

    // --- the early end: a clear "done" ends the turn at about 300 ms (2026-11-21) -------------------
    // On the score alone the guard against a mid-sentence pause is the score itself plus the structure:
    // the FIRST verdict of the silence. The lower bar with words agreeing is below (2026-12-07).

    /** Silence up to [arriveMs], the first check, its [score] landing there; what the result returned. */
    private fun firstVerdict(p: EndOfTurnPolicy, arriveMs: Int, score: Float): List<Action> {
        val check = actions(p, arriveMs).filterIsInstance<Action.RequestCheck>().single()
        assertEquals(EndOfTurnPolicy.GATE_MS, check.silenceMs)
        return p.onCheckResult(check.checkId, score)
    }

    @Test
    fun `a clear done landing before the early mark ends the turn at the first window past it`() {
        val p = cascadeSpeaking()
        assertTrue(firstVerdict(p, 288, 0.97f).isEmpty())
        val end = actions(p, 400).filterIsInstance<Action.EndActivity>().single()
        assertEquals(Reason.EARLY, end.reason)
        assertEquals(320, end.silenceMs)
    }

    @Test
    fun `a clear done landing after the early mark ends the turn on arrival`() {
        val p = cascadeSpeaking()
        val end = firstVerdict(p, 352, 0.97f).single() as Action.EndActivity
        assertEquals(Reason.EARLY, end.reason)
        assertEquals(352, end.silenceMs)
        assertEquals(0.97f, end.scores.last().score)
    }

    @Test
    fun `the early threshold is inclusive at 0_95 and 0_94 keeps the 500 ms rule`() {
        // Drive logs: clear turns scored 0.97-0.98; the two he talked past scored 0.94.
        assertEquals(0.95f, EndOfTurnPolicy.EARLY_THRESHOLD)
        val at = cascadeSpeaking()
        val early = firstVerdict(at, 352, 0.95f).single() as Action.EndActivity
        assertEquals(Reason.EARLY, early.reason)
        val under = cascadeSpeaking()
        assertTrue(firstVerdict(under, 352, 0.94f).isEmpty())
        val end = actions(under, 400).filterIsInstance<Action.EndActivity>().single()
        assertEquals(Reason.FINISHED, end.reason)
        assertEquals(512, end.silenceMs)
    }

    @Test
    fun `a high score after a not-done in the same silence never ends early`() {
        val held = cascadeSpeaking()
        val second = firstVerdict(held, 224, 0.2f).single() as Action.RequestCheck
        actions(held, 64)
        assertTrue(held.onCheckResult(second.checkId, 0.99f).isEmpty())
        val end = actions(held, 400).filterIsInstance<Action.EndActivity>().single()
        assertEquals(Reason.FINISHED, end.reason)
        assertEquals(512, end.silenceMs)
    }

    @Test
    fun `speech resuming between a clear done and the early mark cancels the early end`() {
        val p = cascadeSpeaking()
        assertTrue(firstVerdict(p, 288, 0.95f).isEmpty())
        assertTrue(p.onWindow(speech).single() is Action.SpeechResumed)
        val end = actions(p, 800).filterIsInstance<Action.EndActivity>().single()
        assertEquals(Reason.BASE, end.reason)
        assertEquals(704, end.silenceMs)
    }

    @Test
    fun `a slow phone whose clear done lands after 500 ms behaves as today`() {
        val p = cascadeSpeaking()
        val end = firstVerdict(p, 544, 0.95f).single() as Action.EndActivity
        assertEquals(Reason.FINISHED, end.reason)
        assertEquals(544, end.silenceMs)
    }

    @Test
    fun `without the finished end a clear done still waits for the base`() {
        val live = speaking()
        assertTrue(firstVerdict(live, 288, 0.99f).isEmpty())
        val end = actions(live, 500).filterIsInstance<Action.EndActivity>().single()
        assertEquals(Reason.BASE, end.reason)
        assertEquals(704, end.silenceMs)
        // The laptop plan: its service ends turns, the phone's end is only the cap.
        val cap = EndOfTurnPolicy(true, baseMs = EndOfTurnPolicy.CAP_MS, finishedMs = EndOfTurnPolicy.CAP_MS)
        repeat(20) { cap.onWindow(speech) }
        assertTrue(firstVerdict(cap, 288, 0.99f).isEmpty())
        assertTrue(actions(cap, 2_000).none { it is Action.EndActivity })
    }

    @Test
    fun `with the early end switched off a clear done keeps the 500 ms rule`() {
        val off = cascadeSpeaking(early = false)
        assertTrue(firstVerdict(off, 288, 0.99f).isEmpty())
        val end = actions(off, 400).filterIsInstance<Action.EndActivity>().single()
        assertEquals(Reason.FINISHED, end.reason)
        assertEquals(512, end.silenceMs)
    }

    // --- a short start waits (12-04): 0.2-0.4 s of speech scored 0.94, then he went on ----------------

    /** The cascade, speech confirmed with [windows] windows of it in all (the onset is 7). */
    private fun cascadeSaid(windows: Int, answerDue: Boolean = false): EndOfTurnPolicy {
        val p = EndOfTurnPolicy(
            true, finishedMs = EndOfTurnPolicy.FINISHED_MS, earlyEnd = true, answerExpected = { answerDue },
        )
        repeat(windows) { p.onWindow(speech) }
        assertTrue(p.inActivity)
        return p
    }

    @Test
    fun `both fragment shapes from the log, an unclear done on 0_2 and 0_4 s of speech, wait`() {
        for (windows in listOf(7, 12)) {
            val p = cascadeSaid(windows)
            assertTrue(firstVerdict(p, 288, 0.94f).isEmpty())
            assertTrue(actions(p, 1_400).none { it is Action.EndActivity })
            val end = actions(p, 600).filterIsInstance<Action.EndActivity>().single()
            assertEquals(Reason.SHORT, end.reason)
            // The first 32 ms window at or past the mark.
            assertEquals(1_824, end.silenceMs)
        }
    }

    @Test
    fun `a short start that goes on after 1_4 s of silence stays one turn`() {
        val p = cascadeSaid(7)
        assertTrue(firstVerdict(p, 288, 0.94f).isEmpty())
        assertTrue(actions(p, 1_150).none { it is Action.EndActivity })
        assertTrue(p.onWindow(speech).single() is Action.SpeechResumed)
        assertTrue(p.inActivity)
    }

    @Test
    fun `a barge-in stop with an unclear done ends as fast as before`() {
        // r1 F3: "stop" over his reply waited 1.8 s; a barge-in is never a short start's first half.
        val p = EndOfTurnPolicy(true, finishedMs = EndOfTurnPolicy.FINISHED_MS, earlyEnd = true)
        assertEquals(Action.StartActivity(0), p.forceStart())
        repeat(12) { p.onWindow(speech) }
        assertTrue(firstVerdict(p, 288, 0.94f).isEmpty())
        val end = actions(p, 400).filterIsInstance<Action.EndActivity>().single()
        assertEquals(Reason.FINISHED, end.reason)
        assertEquals(512, end.silenceMs)
    }

    @Test
    fun `a short yes while Alfred waits for an answer ends as fast as before`() {
        // r1 F3: his question or a confirm is pending when he starts, so the short start does not wait.
        val p = cascadeSaid(7, answerDue = true)
        assertTrue(firstVerdict(p, 288, 0.94f).isEmpty())
        val end = actions(p, 400).filterIsInstance<Action.EndActivity>().single()
        assertEquals(Reason.FINISHED, end.reason)
        assertEquals(512, end.silenceMs)
    }

    @Test
    fun `not done then done on a short start waits, unless an answer was due`() {
        for (answerDue in listOf(false, true)) {
            val p = cascadeSaid(7, answerDue)
            val again = firstVerdict(p, 288, 0.3f).filterIsInstance<Action.RequestCheck>().single()
            assertTrue(p.onCheckResult(again.checkId, 0.99f).isEmpty())
            val end = actions(p, 1_700).filterIsInstance<Action.EndActivity>().single()
            assertEquals(if (answerDue) Reason.FINISHED else Reason.SHORT, end.reason)
            assertEquals(if (answerDue) 512 else 1_824, end.silenceMs)
        }
    }

    @Test
    fun `a short reply scored clear still ends early`() {
        val p = cascadeSaid(7)
        val end = firstVerdict(p, 352, 0.98f).single() as Action.EndActivity
        assertEquals(Reason.EARLY, end.reason)
    }

    @Test
    fun `past the short start an unclear done keeps the 500 ms rule`() {
        val p = cascadeSaid(7 + EndOfTurnPolicy.SHORT_SPEECH_MS / windowMs)
        assertTrue(firstVerdict(p, 288, 0.94f).isEmpty())
        val end = actions(p, 400).filterIsInstance<Action.EndActivity>().single()
        assertEquals(Reason.FINISHED, end.reason)
        assertEquals(512, end.silenceMs)
    }

    @Test
    fun `smart turn failing leaves silence only, never an early end`() {
        val p = cascadeSpeaking()
        val check = actions(p, 288).filterIsInstance<Action.RequestCheck>().single()
        assertTrue(p.onCheckFailed(check.checkId).isEmpty())
        val end = actions(p, 500).filterIsInstance<Action.EndActivity>().single()
        assertEquals(Reason.FALLBACK, end.reason)
        assertEquals(704, end.silenceMs)
    }

    // --- the lower bar when his words agree (Kevin 2026-12-07, "drop the 95% bar to around 80%") --------

    /** The cascade with early end on, [windows] windows of speech, words reading [finished]; counts asks. */
    private class Worded(windows: Int, var finished: Boolean) {
        var asked = 0
        val p = EndOfTurnPolicy(
            true, finishedMs = EndOfTurnPolicy.FINISHED_MS, earlyEnd = true,
            wordsFinished = { asked++; finished },
        )

        init {
            repeat(windows) { p.onWindow(0.9f) }
        }
    }

    @Test
    fun `the lower bar is 0_80 and the score-alone bar stays 0_95`() {
        assertEquals(0.80f, EndOfTurnPolicy.EARLY_THRESHOLD_WORDS)
        assertEquals(0.95f, EndOfTurnPolicy.EARLY_THRESHOLD)
    }

    @Test
    fun `a 0_85 done with finished words past the short start ends early on the lower bar`() {
        val w = Worded(20, finished = true)
        assertTrue(firstVerdict(w.p, 288, 0.85f).isEmpty())
        val end = actions(w.p, 100).filterIsInstance<Action.EndActivity>().single()
        assertEquals(Reason.EARLY, end.reason)
        assertEquals(320, end.silenceMs)
        assertEquals(EndOfTurnPolicy.EARLY_THRESHOLD_WORDS, end.earlyBar)
        assertEquals(1, w.asked)
    }

    @Test
    fun `the same 0_85 with words that do not read finished keeps the 500 ms rule`() {
        val w = Worded(20, finished = false)
        assertTrue(firstVerdict(w.p, 288, 0.85f).isEmpty())
        val end = actions(w.p, 400).filterIsInstance<Action.EndActivity>().single()
        assertEquals(Reason.FINISHED, end.reason)
        assertEquals(512, end.silenceMs)
        assertEquals(null, end.earlyBar)
    }

    @Test
    fun `the 0_94 fragments of 12-04 still wait, whatever the words say`() {
        // 0.2-0.4 s of speech: under the short-start floor the lower bar never applies.
        for (windows in listOf(7, 12)) {
            val w = Worded(windows, finished = true)
            assertTrue(firstVerdict(w.p, 288, 0.94f).isEmpty())
            assertTrue(actions(w.p, 1_400).none { it is Action.EndActivity })
            val end = actions(w.p, 600).filterIsInstance<Action.EndActivity>().single()
            assertEquals(Reason.SHORT, end.reason)
            assertEquals(0, w.asked)
        }
    }

    @Test
    fun `under 0_80 the words are not asked and the 500 ms rule holds`() {
        val w = Worded(20, finished = true)
        assertTrue(firstVerdict(w.p, 288, 0.79f).isEmpty())
        val end = actions(w.p, 400).filterIsInstance<Action.EndActivity>().single()
        assertEquals(Reason.FINISHED, end.reason)
        assertEquals(0, w.asked)
    }

    @Test
    fun `a score-alone clear done says 0_95 and never asks the words`() {
        val w = Worded(20, finished = false)
        assertTrue(firstVerdict(w.p, 288, 0.97f).isEmpty())
        val end = actions(w.p, 100).filterIsInstance<Action.EndActivity>().single()
        assertEquals(Reason.EARLY, end.reason)
        assertEquals(EndOfTurnPolicy.EARLY_THRESHOLD, end.earlyBar)
        assertEquals(0, w.asked)
    }

    @Test
    fun `done after not done never takes the lower bar`() {
        val w = Worded(20, finished = true)
        val again = firstVerdict(w.p, 288, 0.3f).filterIsInstance<Action.RequestCheck>().single()
        assertTrue(w.p.onCheckResult(again.checkId, 0.85f).isEmpty())
        val end = actions(w.p, 400).filterIsInstance<Action.EndActivity>().single()
        assertEquals(Reason.FINISHED, end.reason)
        assertEquals(512, end.silenceMs)
        assertEquals(0, w.asked)
    }

    @Test
    fun `speech resuming after a lower-bar done cancels the early end`() {
        val w = Worded(20, finished = true)
        assertTrue(firstVerdict(w.p, 288, 0.85f).isEmpty())
        assertTrue(w.p.onWindow(speech).single() is Action.SpeechResumed)
        val end = actions(w.p, 800).filterIsInstance<Action.EndActivity>().single()
        assertEquals(Reason.BASE, end.reason)
        assertEquals(null, end.earlyBar)
    }

    @Test
    fun `with the early end switched off the words change nothing`() {
        val p = EndOfTurnPolicy(
            true, finishedMs = EndOfTurnPolicy.FINISHED_MS, earlyEnd = false, wordsFinished = { true },
        )
        repeat(20) { p.onWindow(speech) }
        assertTrue(firstVerdict(p, 288, 0.85f).isEmpty())
        val end = actions(p, 400).filterIsInstance<Action.EndActivity>().single()
        assertEquals(Reason.FINISHED, end.reason)
        assertEquals(512, end.silenceMs)
    }
}
