package com.kevin.legion.service.cascade

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** A suspected barge-in: what is held, what a cut replays, and which words play the reply on. */
class BargeHoldTest {

    private class Utt(val name: String)

    @Test
    fun `a fire with no utterance open holds the start it makes, and its end waits for the decision`() {
        val hold = BargeHold<Utt>()
        val u = Utt("cough")
        assertTrue(hold.hold(null))
        assertTrue(hold.held)
        assertTrue(hold.attach(u))
        assertTrue(hold.holds(u))
        var ends = 0
        assertTrue(hold.ended(u) { ends++ })
        assertEquals("the end is kept, not run", 0, ends)
        val r = hold.release()!!
        assertSame(u, r.utt)
        assertTrue("its start waited, so a cut must run it", r.startHeld)
        r.end!!.invoke()
        assertEquals(1, ends)
        assertFalse(hold.held)
        assertNull("released once", hold.release())
    }

    @Test
    fun `an utterance already open when the gate fired is held, its start already ran`() {
        val hold = BargeHold<Utt>()
        val open = Utt("began before the reply")
        assertTrue(hold.hold(open))
        assertTrue(hold.holds(open))
        val r = hold.release()!!
        assertSame(open, r.utt)
        assertFalse(r.startHeld)
        assertNull("no end came", r.end)
    }

    @Test
    fun `a start after the fire replaces an utterance taken as open, and only one start is held`() {
        val hold = BargeHold<Utt>()
        val stale = Utt("stale")
        val fresh = Utt("fresh")
        hold.hold(stale)
        assertTrue(hold.attach(fresh))
        assertFalse(hold.holds(stale))
        assertTrue(hold.holds(fresh))
        assertFalse("a second start is not held", hold.attach(Utt("later")))
    }

    @Test
    fun `nothing is held without a fire, and a fire while one is held is refused`() {
        val hold = BargeHold<Utt>()
        val u = Utt("his")
        assertFalse(hold.attach(u))
        assertFalse(hold.holds(u))
        var ends = 0
        assertFalse("an unheld end runs as it always did", hold.ended(u) { ends++ })
        assertNull(hold.release())
        assertTrue(hold.hold(null))
        assertFalse(hold.hold(null))
        assertFalse("another utterance's end is not this hold's", hold.ended(Utt("other")) { ends++ })
        assertEquals(0, ends)
    }

    private fun text(s: String, voicedMs: Long? = 400) = SttResult.Text(s, "en", 1_200, 300, voicedMs)

    @Test
    fun `only a transcript with nothing in it plays the reply on`() {
        // Nothing said: the reply resumes.
        assertTrue("blank", BargeHold.nothingSaid(text(""), stop = false, drop = null))
        assertTrue("spaces", BargeHold.nothingSaid(text("   "), stop = false, drop = null))
        assertTrue("noise", BargeHold.nothingSaid(text("Mm."), stop = false, drop = SttGuard.NOISE))
        assertTrue("cancelled under it", BargeHold.nothingSaid(SttResult.Failed(BargeHold.CANCELLED), false, null))
        // Anything of his: the reply is cut as before.
        assertFalse("words", BargeHold.nothingSaid(text("wait, what time?"), stop = false, drop = null))
        assertFalse("a language the guard will not take", BargeHold.nothingSaid(text("hola"), false, "not_english"))
        val stop = BargeHold.nothingSaid(text("Stop."), stop = true, drop = SttGuard.NOISE)
        assertFalse("a voiced stop over a noise drop", stop)
        assertFalse("a transcriber timeout", BargeHold.nothingSaid(SttResult.Failed("timeout"), false, null))
        assertFalse("an engine out of reach", BargeHold.nothingSaid(SttResult.Failed("unreachable"), false, null))
    }
}
