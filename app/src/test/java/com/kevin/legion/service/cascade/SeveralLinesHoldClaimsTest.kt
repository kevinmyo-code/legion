package com.kevin.legion.service.cascade

import com.kevin.legion.service.tools.day.ChecklistAdds
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 12-04 review, N3: a several-line add that went in only in part leaves the lines that did not go in
 * standing as failures, so a later sentence claiming an outcome is not spoken; a later add of the same
 * line that goes in lifts it. Recorded as the turn records every write ([TurnState.noteWrite]), from
 * the real result builder ([ChecklistAdds]). Made-up lines; Robolectric for org.json.
 */
@RunWith(RobolectricTestRunner::class)
class SeveralLinesHoldClaimsTest {
    private fun several(vararg items: String) =
        JSONObject().put("action", "add").put("list", "Groceries").put("items", JSONArray(items.toList()))

    private fun one(text: String) = JSONObject().put("action", "add").put("list", "Groceries").put("text", text)

    private fun result(added: List<String>, missed: List<ChecklistAdds.NotAdded>) =
        ChecklistAdds.result("Groceries", added.map { ChecklistAdds.Added(it) } + missed)

    private fun spoken(state: TurnState, text: String): String {
        val filter = UndoneClaimFilter(state.undone)
        return filter.feed(text) + filter.flush() + filter.settle()
    }

    @Test
    fun `a line that did not go in holds a claim back, and adding it later lifts the hold`() {
        val state = TurnState()
        val notSaved = ChecklistAdds.NotAdded("peanut butter", ChecklistAdds.NOT_SAVED)
        val partial = result(listOf("milk", "eggs"), listOf(notSaved))
        assertTrue(state.noteWrite("manage_checklist", several("milk", "peanut butter", "eggs"), partial, true))
        assertTrue(state.undone.blocking)
        assertEquals("", spoken(state, "Peanut butter is on the list."))
        assertEquals("That didn't go through: peanut butter.", state.undone.notDoneWords())
        // The same line, added later in the turn, goes in: nothing stands.
        val later = result(listOf("peanut butter"), emptyList())
        assertTrue(state.noteWrite("manage_checklist", one("peanut butter"), later, true))
        assertFalse(state.undone.blocking)
        assertEquals("Peanut butter is on the list.", spoken(state, "Peanut butter is on the list."))
    }

    @Test
    fun `a line that named nothing holds claims under no name, whatever went in beside it`() {
        val state = TurnState()
        val unclear = ChecklistAdds.NotAdded("it", ChecklistAdds.NAMES_NOTHING, asks = true)
        // The line that went in comes after the one not understood: it must not lift the hold.
        state.noteWrite("manage_checklist", several("it", "milk"), result(listOf("milk"), listOf(unclear)), true)
        assertTrue(state.undone.blocking)
        assertEquals("That didn't go through.", state.undone.notDoneWords())
        assertEquals("", spoken(state, "Milk is on the list."))
        // A later add that names its line and goes in answers the question: the hold is lifted.
        state.noteWrite("manage_checklist", one("eggs"), result(listOf("eggs"), emptyList()), true)
        assertFalse(state.undone.blocking)
    }

    // Review r1 B1: a claim that names a line that went in is still dropped while another failure
    // stands. Kept, each of these says more than went in; a rare dropped true claim is the stated cost.

    @Test
    fun `a claim naming the line that went in and the one not understood is not spoken`() {
        val state = TurnState()
        val unclear = ChecklistAdds.NotAdded("it", ChecklistAdds.NAMES_NOTHING, asks = true)
        state.noteWrite("manage_checklist", several("milk", "it"), result(listOf("milk"), listOf(unclear)), true)
        assertEquals("", spoken(state, "Added milk and it to your list."))
    }

    @Test
    fun `a claim naming the line that went in and part of one that did not is not spoken`() {
        val state = TurnState()
        val notSaved = ChecklistAdds.NotAdded("organic eggs", ChecklistAdds.NOT_SAVED)
        val partial = result(listOf("milk"), listOf(notSaved))
        state.noteWrite("manage_checklist", several("milk", "organic eggs"), partial, true)
        assertEquals("", spoken(state, "Added milk and eggs."))
    }

    @Test
    fun `a claim naming the line that went in and a reminder that failed is not spoken`() {
        val state = TurnState()
        state.noteWrite("manage_checklist", one("milk"), result(listOf("milk"), emptyList()), true)
        val reminder = JSONObject().put("action", "set").put("text", "call the dentist")
        state.noteWrite("set_reminder", reminder, JSONObject().put("success", false), true)
        assertEquals("", spoken(state, "Milk's on your list and I've set your reminder."))
    }

    @Test
    fun `a claim naming the line that went in and everything else is not spoken`() {
        val state = TurnState()
        val notSaved = ChecklistAdds.NotAdded("peanut butter", ChecklistAdds.NOT_SAVED)
        val partial = result(listOf("milk"), listOf(notSaved))
        state.noteWrite("manage_checklist", several("milk", "peanut butter"), partial, true)
        assertEquals("", spoken(state, "Milk and everything else is on your list."))
    }

    @Test
    fun `an add where nothing went in holds every line it named`() {
        val state = TurnState()
        val none = result(
            emptyList(),
            listOf("rope", "tent").map { ChecklistAdds.NotAdded(it, ChecklistAdds.NOT_SAVED) },
        )
        assertFalse(state.noteWrite("manage_checklist", several("rope", "tent"), none, true))
        state.noteWrite("manage_checklist", one("rope"), result(listOf("rope"), emptyList()), true)
        // Rope went in later; tent still has not.
        assertTrue(state.undone.blocking)
        assertEquals("That didn't go through: tent.", state.undone.notDoneWords())
    }
}
