package com.kevin.legion.service

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #558: the one ledger behind ADR 0090's one-turn carry, driven by what every door does to it. */
class ReadThroughLedgerTest {

    private val ledger = ReadThroughLedger()

    @Test
    fun `a clean ledger lets every turn write`() {
        assertTrue(ledger.mayWrite(ledger.current(), askedByPersonWords = false))
    }

    @Test
    fun `a read refuses writes in its own turn and in the turn after, then no more`() {
        ledger.readOutside()
        assertFalse(ledger.mayWrite(0, false))
        ledger.answered(0)
        assertFalse("the carry", ledger.mayWrite(1, false))
        assertTrue(ledger.carriedInto(1))
        ledger.answered(1)
        assertTrue("one turn only", ledger.mayWrite(2, false))
    }

    @Test
    fun `a turn that is not answered has no successor, so its carry stands`() {
        ledger.readOutside()
        // A failed or cut-off turn never calls answered: the retry is still the same number.
        assertFalse(ledger.mayWrite(0, false))
        ledger.answered(0)
        assertFalse(ledger.mayWrite(1, false))
    }

    @Test
    fun `two doors overlapping in one turn advance the number once`() {
        // Typed starts at 0; a spoken turn starts at 0 too, reads, and is answered first.
        ledger.readOutside()
        ledger.answered(0)
        ledger.answered(0)
        assertEquals(1L, ledger.current())
        assertFalse("the read is still one turn back", ledger.mayWrite(ledger.current(), false))
    }

    @Test
    fun `a change his own words asked for, refused in the turn's own read, lifts the carry`() {
        ledger.readOutside()
        assertFalse(ledger.mayWrite(0, askedByPersonWords = true))
        ledger.answered(0)
        assertTrue(ledger.mayWrite(1, false))
        assertFalse(ledger.carriedInto(1))
    }

    @Test
    fun `a refusal his words did not ask for never lifts`() {
        ledger.readOutside()
        assertFalse(ledger.mayWrite(0, askedByPersonWords = false))
        ledger.answered(0)
        assertFalse(ledger.mayWrite(1, false))
    }

    @Test
    fun `a carry-only refusal never lifts, even when his words asked`() {
        ledger.readOutside()
        ledger.answered(0)
        assertFalse(ledger.mayWrite(1, askedByPersonWords = true))
        // Turn 1 read nothing itself, so nothing was lifted and turn 1 left no carry of its own.
        ledger.answered(1)
        assertTrue(ledger.mayWrite(2, false))
    }

    @Test
    fun `a read after the lift in the same turn takes the lift back`() {
        ledger.readOutside()
        assertFalse(ledger.mayWrite(0, askedByPersonWords = true))
        ledger.readOutside()
        ledger.answered(0)
        assertFalse(ledger.mayWrite(1, false))
    }

    @Test
    fun `a read in a later overlapping turn refuses an earlier one`() {
        ledger.answered(0)
        ledger.readOutside()
        assertFalse(ledger.mayWrite(0, false))
    }

    // --- through the guard, as every door's runTool calls it --------------------------------------

    private fun check(name: String, args: JSONObject = JSONObject(), marked: Boolean = false, words: String = "ok") =
        ReadThroughWriteGuard.check(name, args, marked, words, ledger.current(), ledger)

    @Test
    fun `a read-through tool that also acts does not refuse itself, and marks the turn after`() {
        assertNull(check("browser", JSONObject().put("action", "open")))
        assertNotNull(check("log_meal"))
    }

    @Test
    fun `a read tool is never refused and a refused write is not recorded as a read`() {
        ledger.readOutside()
        assertNull(check("clock"))
        assertNotNull(check("log_meal"))
    }

    @Test
    fun `noteRead records a web page behind a tool but not a tool's own name or the carry marker`() {
        ReadThroughWriteGuard.noteRead(GeminiLiveSession.READ_THROUGH_CARRY, ledger)
        ReadThroughWriteGuard.noteRead("ask_mail", ledger)
        assertNull(check("log_meal"))
        ReadThroughWriteGuard.noteRead(GeminiLiveSession.READ_THROUGH_FLEET_WEB, ledger)
        assertNotNull(check("log_meal"))
    }

    @Test
    fun `unasked words say nothing was changed and offer nothing`() {
        ledger.readOutside()
        val unasked = check("log_meal", words = "what is the weather")!!.optString("message")
        assertTrue(unasked.contains("did not ask for this change"))
        assertFalse(unasked.contains("ask again"))
        val asked = check("log_meal", words = "log lunch")!!.optString("message")
        assertTrue(asked.contains("ask again"))
    }
}
