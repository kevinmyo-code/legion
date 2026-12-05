package com.kevin.legion.service.cascade

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * [WorkingLine]: what is said while a call that changes something is still running, built from the
 * call. Present tense, never an item the call does not hold. Made-up items. Robolectric for org.json.
 */
@RunWith(RobolectricTestRunner::class)
class WorkingLineTest {
    private fun add(list: String, vararg items: String) = WorkingLine.of(
        "manage_checklist",
        JSONObject().put("action", "add").put("list", list).put("items", JSONArray(items.toList())),
    )

    @Test
    fun `an add says how many and which list, from the call`() {
        assertEquals("Adding three to your grocery list.", add("Groceries", "chicken wings", "peanut butter", "eggs"))
        assertEquals("Adding that to your grocery list.", add("groceries", "eggs"))
        assertEquals("Adding two to your to-do list.", add("Todo", "call the bank", "return the parcel"))
        assertEquals("Adding those to the list.", add("Camping", "a", "b", "c", "d", "e", "f"))
        val remove = JSONObject().put("action", "remove").put("list", "Groceries").put("item", "eggs")
        val taking = WorkingLine.of("manage_checklist", remove)
        assertEquals("Taking that off your grocery list.", taking)
    }

    @Test
    fun `an add counts only the lines that can go in`() {
        // 12-04 review, N1: "it" names nothing and never goes in, so it is not counted.
        assertEquals("Adding that to your grocery list.", add("Groceries", "milk", "it"))
        assertEquals("Adding two to your grocery list.", add("Groceries", "milk", "that one", "eggs"))
        assertNull("nothing that can go in: no line of its own", add("Groceries", "it", "that"))
    }

    @Test
    fun `a change that waits on the network says what is being done`() {
        val send = JSONObject().put("action", "send").put("draft_id", "d1")
        assertEquals("Sending the email.", WorkingLine.of("email", send))
        val draft = JSONObject().put("action", "draft").put("to", "someone")
        assertEquals("Drafting the email.", WorkingLine.of("email", draft))
        val change = JSONObject().put("question", "move the dentist to Friday").put("intent", "record")
        assertEquals("Sending that change to the engine.", WorkingLine.of("ask_engine", change))
        assertNull(WorkingLine.of("ask_engine", JSONObject().put("question", "what's due").put("intent", "ask")))
    }

    @Test
    fun `a read has no line of its own, so its tool's lines stand`() {
        assertNull(WorkingLine.of("manage_checklist", JSONObject().put("action", "read").put("list", "Groceries")))
        assertNull(WorkingLine.of("day", JSONObject().put("action", "read_calendar")))
        val read = ToolFillers.Call("day", JSONObject().put("action", "read_calendar"), false)
        val plan = ToolFillers.plan(listOf(read))!!
        assertEquals(ToolFillers.LINES["day:read_calendar"], plan.lines)
    }

    @Test
    fun `the round's line is the working line when its call has one`() {
        val args = JSONObject().put("action", "add").put("list", "Groceries")
            .put("items", JSONArray(listOf("milk", "eggs")))
        val plan = ToolFillers.plan(listOf(ToolFillers.Call("manage_checklist", args, write = true)))!!
        assertEquals(listOf("Adding two to your grocery list."), plan.lines)
        assertFalse("a write is never said at its start", plan.slow)
    }

    @Test
    fun `no line names an item, claims an outcome, or is missing from memory`() {
        val line = add("Groceries", "chicken wings", "peanut butter")!!
        assertFalse(line.contains("chicken") || line.contains("peanut"))
        val outcome = Regex("""(?i)\b(done|set|sent|saved|added|cleared|booked|found|fine|ok|ready|removed)\b""")
        for (l in WorkingLine.ALL) {
            assertFalse(l, outcome.containsMatchIn(l))
            assertTrue(l, l in ScriptedLines.KEEP)
            assertTrue(l, l.split(' ').size <= 6 && l.length <= 36)
        }
    }
}
