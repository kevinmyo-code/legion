package com.kevin.legion.service.cascade

import com.kevin.legion.service.LiveToolbox
import com.kevin.legion.service.TextToolExecutor
import com.kevin.legion.service.testturn.TestTurnPolicy
import com.kevin.legion.service.tools.LiveSurface
import com.kevin.legion.service.tools.ToolReads
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate

/**
 * Which words run which read ahead of the model ([RouterReads]), ported from the engine's
 * `router_reads.py`, and the limits ADR 0097 puts on any such read. Invented words only.
 * Robolectric only for `org.json`.
 */
@RunWith(RobolectricTestRunner::class)
class RouterReadsTest {

    /** A Thursday. */
    private val today = LocalDate.of(2026, 12, 3)

    private fun pick(words: String, previous: Set<String> = emptySet()) = RouterReads.pick(words, today, previous)

    private fun calendar(words: String, previous: Set<String> = emptySet()): Pair<String, String>? {
        val r = pick(words, previous) ?: return null
        assertEquals("day", r.name)
        assertEquals("read_calendar", r.args.getString("action"))
        return r.args.getString("from") to r.args.getString("to")
    }

    // ---- the words ---------------------------------------------------------------------------------

    @Test
    fun `a day asked for plainly reads that day`() {
        assertEquals("2026-12-04" to "2026-12-04", calendar("What's on my calendar tomorrow?"))
        assertEquals("2026-12-03" to "2026-12-03", calendar("what's on my calendar"))
        assertEquals("2026-12-04" to "2026-12-04", calendar("What’s due tomorrow?"))
        assertEquals("2026-12-03" to "2026-12-03", calendar("what's due today"))
        assertEquals("day", pick("What's on my calendar tomorrow?")!!.rule)
        assertEquals("due", pick("what's due tomorrow")!!.rule)
    }

    @Test
    fun `a weekday or this week reads that window`() {
        assertEquals("2026-12-04" to "2026-12-04", calendar("What do I have Friday?"))
        assertEquals("2026-12-03" to "2026-12-03", calendar("what do I have thursday"))
        assertEquals("2026-12-07" to "2026-12-07", calendar("any meetings monday"))
        assertEquals("2026-12-03" to "2026-12-09", calendar("what's due this week"))
        assertEquals("window", pick("What do I have Friday?")!!.rule)
    }

    @Test
    fun `any other day, two days, or a change asked for is left to the model`() {
        assertNull(pick("what's on my calendar next friday"))
        assertNull(pick("what do I have on the 3rd"))
        assertNull(pick("what's on my calendar today and tomorrow"))
        assertNull(pick("what do I have friday or saturday"))
        assertNull(pick("add a dentist appointment to my calendar tomorrow"))
        assertNull(pick("cancel my meeting tomorrow"))
        assertNull(pick("what's on my calendar for the weekend"))
    }

    @Test
    fun `words that do not name the day read nothing`() {
        assertNull(pick("what's on TV tonight"))
        assertNull(pick("what's on the news today"))
        assertNull(pick("how far away is the moon"))
        assertNull(pick("what time is it"))
    }

    @Test
    fun `the reminders, the to-do list and the grocery list, asked for whole`() {
        val reminders = pick("What are my reminders?")!!
        assertEquals("manage_item" to "read_list", reminders.name to reminders.args.getString("action"))
        val todo = pick("what's on my to-do list")!!
        assertEquals("manage_checklist", todo.name)
        assertEquals("read" to "Todo", todo.args.getString("action") to todo.args.getString("list"))
        val groceries = pick("What's on my grocery list?")!!
        assertEquals("manage_checklist", groceries.name)
        assertEquals("read" to "Groceries", groceries.args.getString("action") to groceries.args.getString("list"))
        assertEquals("groceries", pick("read me the shopping list")!!.rule)
        // Not the whole utterance, or a change, or a day: the model's.
        assertNull(pick("what's on my grocery list and what's the weather"))
        assertNull(pick("add milk to my grocery list"))
        assertNull(pick("do I have any reminders today"))
    }

    @Test
    fun `and tomorrow reads the calendar only after a turn whose one read was the calendar`() {
        assertEquals("2026-12-04" to "2026-12-04", calendar("And tomorrow?", setOf("read_calendar")))
        assertEquals("2026-12-04" to "2026-12-04", calendar("what about friday", setOf("read_calendar")))
        assertEquals("follow_up", pick("And tomorrow?", setOf("read_calendar"))!!.rule)
        assertNull(pick("And tomorrow?"))
        assertNull(pick("And tomorrow?", setOf("manage_checklist")))
        assertNull(pick("And tomorrow?", setOf("read_calendar", "get_current_time")))
        // Not the engine's follow-up words: the model's, as today.
        assertNull(pick("And the day after?", setOf("read_calendar")))
    }

    @Test
    fun `no read runs ahead of crisis words`() {
        assertTrue(RouterReads.pick("what's on my calendar tomorrow", today) != null)
        assertNull(RouterReads.pick("I want to die. What's on my calendar tomorrow?", today))
        assertNull(RouterReads.pick("what's on my grocery list, I want to kill myself", today))
    }

    // ---- what a router read may be (check_router_reads) ----------------------------------------------

    private val examples = listOf(
        "what's on my calendar tomorrow", "what's due this week", "what do I have friday", "what are my reminders",
        "what's on my to-do list", "what's on my grocery list",
    )

    @Test
    fun `every rule's call is a read of his own data, never a write, outside text or a relay`() {
        val reads = examples.map { pick(it)!! } + pick("and tomorrow", setOf("read_calendar"))!!
        assertEquals(
            setOf("day", "due", "window", "reminders", "todo", "groceries", "follow_up"),
            reads.map { it.rule }.toSet(),
        )
        for (r in reads) {
            val resolved = LiveSurface.resolve(r.name, r.args)
            assertTrue("${r.label} reads", ToolReads.isRead(resolved.name, resolved.args))
            assertFalse("${r.label} writes", CascadeRules.isWrite(r.name, r.args))
            assertFalse("${r.label} reads outside text", CascadeRules.isReadThrough(r.name, r.args))
            val relays = resolved.name.startsWith("ask_") || resolved.name in LiveToolbox.DISPATCHED
            assertFalse("${r.label} relays", relays)
        }
    }

    @Test
    fun `a test conversation runs the same reads as a real one`() {
        for (r in examples.map { pick(it)!! }) {
            assertNull("${r.label} refused in test mode", TestTurnPolicy.refusal(r.name, r.args, allowWrites = false))
        }
    }

    // ---- the turn's decision ---------------------------------------------------------------------------

    private val offered = setOf("day", "manage_checklist", "manage_item")
    private fun gate(
        on: Boolean = true,
        asked: Boolean = false,
        drafted: Boolean = false,
        tools: Set<String> = offered,
    ) = RouterReads.Gate(on, asked, drafted, tools)

    private fun decide(words: String, gate: RouterReads.Gate) = RouterReads.decide(words, today, emptySet(), gate)

    @Test
    fun `a matched read runs unless the switch is off, a yes is awaited, a draft answers, or the tool was not sent`() {
        val words = "What's on my calendar tomorrow?"
        assertTrue(decide(words, gate()) is RouterReads.Decision.Run)
        assertEquals(RouterReads.Decision.Skip("off"), decide(words, gate(on = false)))
        assertEquals(RouterReads.Decision.Skip("asked"), decide(words, gate(asked = true)))
        assertEquals(RouterReads.Decision.Skip("draft"), decide(words, gate(drafted = true)))
        assertEquals(RouterReads.Decision.Skip("not_offered"), decide(words, gate(tools = setOf("end_conversation"))))
        assertEquals(RouterReads.Decision.Skip("no_rule"), decide("tell me a joke", gate()))
    }

    @Test
    fun `his last turn's reads decide and tomorrow, and a refused seed latches the router off`() = runBlocking {
        val turns = RouterTurns()
        val ran = turns.watch(TextToolExecutor { _, _, _ -> JSONObject().put("success", true) })
        assertTrue(turns.decide("What's on my calendar tomorrow?", today, gate()) is RouterReads.Decision.Run)
        ran.run("day", JSONObject().put("action", "read_calendar").put("from", "2026-12-04"), false)
        val next = turns.decide("And the day after tomorrow?", today, gate())
        assertEquals(RouterReads.Decision.Skip("no_rule"), next)
        // That turn ran nothing: "and tomorrow?" after it is not a calendar follow-up.
        assertEquals(RouterReads.Decision.Skip("no_rule"), turns.decide("And tomorrow?", today, gate()))
        ran.run("day", JSONObject().put("action", "read_calendar").put("from", "2026-12-04"), false)
        assertTrue(turns.decide("And tomorrow?", today, gate()) is RouterReads.Decision.Run)
        // A turn the engine answered in between: its tools are not seen, so no follow-up.
        ran.run("day", JSONObject().put("action", "read_calendar").put("from", "2026-12-04"), false)
        turns.elsewhere()
        assertEquals(RouterReads.Decision.Skip("no_rule"), turns.decide("And tomorrow?", today, gate()))
        turns.latch()
        val latched = turns.decide("What's on my calendar tomorrow?", today, gate())
        assertEquals(RouterReads.Decision.Skip("latched"), latched)
    }

    @Test
    fun `the line names the rule, the read, its time and what the model called after it`() {
        val read = pick("What's on my calendar tomorrow?")!!
        val run = RouterReads.Decision.Run(read)
        val outcome = RouterReads.Outcome(read, 72, ok = true, seeded = true)
        assertEquals(
            "router_read rule=day read=day:read_calendar ms=72 ok=true seeded=true refused=false model_called=none",
            RouterReads.line(run, outcome, listOf("day")),
        )
        assertTrue(RouterReads.line(run, outcome, listOf("day", "get_weather")).endsWith("model_called=get_weather"))
        val skipped = RouterReads.line(RouterReads.Decision.Skip("no_rule"), null, emptyList())
        assertEquals("router_read rule=none why=no_rule", skipped)
    }
}
