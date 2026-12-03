package com.kevin.legion.service.cascade

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Speech resumed over a first half whose transcript is not in yet (board card voice-half-sentence).
 * A timeline in milliseconds on a fake clock (the session's own clock is `System.currentTimeMillis`,
 * ms, not ns) replays the three events in time order and says what the session would do with the
 * first half's words.
 */
class FirstHalfHoldTest {
    private sealed class Ev(val atMs: Long) {
        class TurnEnd(at: Long, val utt: Any) : Ev(at)
        class Speech(at: Long) : Ev(at)
        class Text(at: Long, val utt: Any) : Ev(at)
    }

    /** What happened to each utterance's words: true = carried into the next turn, false = answered alone. */
    private fun replay(vararg events: Ev): Map<Any, Boolean> {
        val hold = FirstHalfHold()
        val out = LinkedHashMap<Any, Boolean>()
        for (e in events.sortedBy { it.atMs }) {
            when (e) {
                is Ev.TurnEnd -> hold.turnEnded(e.utt)
                is Ev.Speech -> hold.speechStarted()
                is Ev.Text -> out[e.utt] = hold.textIn(e.utt)
            }
        }
        return out
    }

    @Test
    fun `a pause then speech before the transcript lands carries the first half`() {
        val first = Any()
        // Turn ends at 0, he resumes 600 ms later (a 0.5 s pause already ended it), words land at 900.
        val r = replay(Ev.TurnEnd(0, first), Ev.Speech(600), Ev.Text(900, first))
        assertTrue("the base answered this half on its own", r[first] == true)
    }

    @Test
    fun `speech after the transcript landed is not this rule's`() {
        val first = Any()
        val r = replay(Ev.TurnEnd(0, first), Ev.Text(400, first), Ev.Speech(600))
        assertFalse("a turn with words is newSpeech's (merge or barge-in)", r[first] == true)
    }

    @Test
    fun `no resumed speech means the turn is answered as before`() {
        val first = Any()
        assertFalse(replay(Ev.TurnEnd(0, first), Ev.Text(900, first))[first] == true)
    }

    @Test
    fun `a second half that also ended before the first half's words still carries both`() {
        val a = Any()
        val b = Any()
        val c = Any()
        // a ends 0; speech 600 (b); b ends 1500 before a's words (2000); speech 1800 (c); words 2000, 2600.
        val r = replay(
            Ev.TurnEnd(0, a), Ev.Speech(600), Ev.TurnEnd(1_500, b), Ev.Speech(1_800),
            Ev.Text(2_000, a), Ev.Text(2_600, b), Ev.TurnEnd(3_000, c), Ev.Text(3_400, c),
        )
        assertEquals(true, r[a])
        assertEquals(true, r[b])
        assertEquals("the last half is answered", false, r[c])
    }

    @Test
    fun `a turn that ended without words leaves nothing to hold the next one`() {
        val hold = FirstHalfHold()
        val a = Any()
        hold.turnEnded(a)
        hold.end(a)
        assertFalse(hold.speechStarted())
        val b = Any()
        hold.turnEnded(b)
        assertFalse(hold.textIn(b))
    }
}
