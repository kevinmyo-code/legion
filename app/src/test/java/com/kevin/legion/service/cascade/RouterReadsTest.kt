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
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * Which words run which read ahead of the model ([RouterReads]), ported from the engine's
 * `router_reads.py`, and the limits ADR 0097 puts on any such read. Invented words only.
 * Robolectric only for `org.json`.
 */
@RunWith(RobolectricTestRunner::class)
class RouterReadsTest {

    /** A Thursday. */
    private val today = LocalDate.of(2026, 12, 3)

    private fun pick(words: String, previous: List<String> = emptyList()) = RouterReads.pick(words, today, previous)

    private fun calendar(words: String, previous: List<String> = emptyList()): Pair<String, String>? {
        val r = pick(words, previous) ?: return null
        assertEquals("day", r.name)
        assertEquals("read_calendar", r.args.getString("action"))
        return r.args.getString("from") to r.args.getString("to")
    }

    // ---- the words (every phrasing is in shared/router-reads/phrasings.txt; these are the rule's edges) ----

    @Test
    fun `a whole known question with one day it resolves reads that day`() {
        assertEquals("2026-12-04" to "2026-12-04", calendar("What's on my calendar tomorrow?"))
        assertEquals("2026-12-03" to "2026-12-03", calendar("what's on my calendar"))
        assertEquals("2026-12-04" to "2026-12-04", calendar("What’s due tomorrow?"))
        assertEquals("2026-12-04" to "2026-12-04", calendar("What do I have Friday?"))
        assertEquals("2026-12-03" to "2026-12-09", calendar("what's due this week"))
        val rules = listOf("what do I have today", "what's due", "any events this week").map { pick(it)!!.rule }
        assertEquals(listOf("day", "due", "window"), rules)
    }

    @Test
    fun `any word left over after the day reads nothing (B1)`() {
        for (words in listOf(
            "what do I have the day after tomorrow", "what do I have in two days", "what did I have Monday",
            "what do I have Friday the eleventh", "what's on my calendar on Christmas", "what's due after Thanksgiving",
            "what's on my calendar tomorrow and text Mia about it", "what's on my calendar today please",
        )) {
            assertNull(words, pick(words))
        }
    }

    @Test
    fun `a list or due question that is not whole reads nothing at all (B2)`() {
        for (words in listOf(
            "what's on my todo list today", "what's on my work to-do list",
            "what's on my to-do list, cross off laundry",
            "what homework is due", "what's due in physics",
        )) {
            assertNull(words, pick(words))
        }
    }

    @Test
    fun `another domain's question never reads the calendar (B3)`() {
        for (words in listOf(
            "what's due on my credit card", "what's due on the Civic", "what do I have in the pantry",
            "what do I have in my checking account", "what do I have left in my budget", "what do I have for dinner",
        )) {
            assertNull(words, pick(words))
        }
    }

    @Test
    fun `today's weekday, and tonight or tomorrow in the small hours, are not exact - no read`() {
        assertNull(pick("what do I have Thursday"))
        assertEquals("2026-12-04" to "2026-12-04", calendar("what do I have Friday"))
        assertNull(RouterReads.pick("what do I have tomorrow", today, emptyList(), LocalTime.of(1, 30)))
        assertNull(RouterReads.pick("what do I have tonight", today, emptyList(), LocalTime.of(4, 59)))
        assertTrue(RouterReads.pick("what do I have tomorrow", today, emptyList(), LocalTime.of(5, 0)) != null)
    }

    @Test
    fun `and tomorrow reads the calendar only after a turn whose one call was the calendar read`() {
        assertEquals("2026-12-04" to "2026-12-04", calendar("And tomorrow?", listOf("read_calendar")))
        assertEquals("follow_up", pick("what about friday", listOf("read_calendar"))!!.rule)
        assertNull(pick("And tomorrow?"))
        assertNull(pick("And tomorrow?", listOf("manage_checklist")))
        assertNull(pick("And tomorrow?", listOf("read_calendar", "get_current_time")))
        assertNull(pick("And tomorrow?", listOf("read_calendar", "read_calendar")))
        assertNull(pick("And the day after?", listOf("read_calendar")))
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
        val reads = examples.map { pick(it)!! } + pick("and tomorrow", listOf("read_calendar"))!!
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

    private val noon = today.atTime(12, 0)
    private val offered = setOf("day", "manage_checklist", "manage_item")
    private fun gate(
        on: Boolean = true,
        asked: Boolean = false,
        drafted: Boolean = false,
        tools: Set<String> = offered,
        promptDay: LocalDate = today,
        agenda: Boolean = false,
    ) = RouterReads.Gate(on, asked, drafted, tools, promptDay, agenda)

    private fun decide(words: String, gate: RouterReads.Gate, now: LocalDateTime = noon) =
        RouterReads.decide(words, now, emptyList(), gate)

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
    fun `the read's today is his turn's clock, and none runs when the prompt's day is another (N3)`() {
        val friday = LocalDate.of(2026, 12, 4).atTime(9, 0)
        val read = (decide("what's on my calendar tomorrow", gate(promptDay = friday.toLocalDate()), friday)
            as RouterReads.Decision.Run).read
        assertEquals("2026-12-05", read.args.getString("from"))
        // Past midnight, the prompt still says yesterday: the date fix would move the read, so none runs.
        val pastMidnight = LocalDate.of(2026, 12, 4).atTime(0, 20)
        assertEquals(RouterReads.Decision.Skip("clock"), decide("what's on my calendar today", gate(), pastMidnight))
    }

    @Test
    fun `today's agenda block in the turn takes the place of today's calendar read, and only that one (N4)`() {
        val withBlock = gate(agenda = true)
        assertEquals(RouterReads.Decision.Skip("agenda"), decide("what's on my calendar today", withBlock))
        assertEquals(RouterReads.Decision.Skip("agenda"), decide("what's due", withBlock))
        assertTrue(decide("what's on my calendar tomorrow", withBlock) is RouterReads.Decision.Run)
        assertTrue(decide("what's due this week", withBlock) is RouterReads.Decision.Run)
        assertTrue(decide("what's on my to-do list", withBlock) is RouterReads.Decision.Run)
        assertTrue(decide("what's on my calendar today", gate()) is RouterReads.Decision.Run)
    }

    private val calendarCall = JSONObject().put("action", "read_calendar").put("from", "2026-12-04")
    private val tools = TextToolExecutor { _, _, _ -> JSONObject().put("success", true) }

    @Test
    fun `his last turn's one calendar call arms and tomorrow, and a refused seed latches the router off`() =
        runBlocking {
            val turns = RouterTurns()
            val ran = turns.watch(tools)
            assertTrue(turns.decide("What's on my calendar tomorrow?", noon, gate()) is RouterReads.Decision.Run)
            ran.run("day", calendarCall, false)
            assertTrue(turns.decide("And tomorrow?", noon, gate()) is RouterReads.Decision.Run)
            // That turn ran nothing: "and tomorrow?" after it is not a calendar follow-up.
            assertEquals(RouterReads.Decision.Skip("no_rule"), turns.decide("And tomorrow?", noon, gate()))
            // Two calendar calls are two windows: which one "tomorrow" follows is not plain.
            ran.run("day", calendarCall, false)
            ran.run("day", calendarCall, false)
            assertEquals(RouterReads.Decision.Skip("no_rule"), turns.decide("And tomorrow?", noon, gate()))
            val read = pick("what's on my calendar tomorrow")!!
            turns.settled(RouterReads.Outcome(read, 9, ok = true, seeded = true))
            turns.settled(RouterReads.Outcome(read, 9, ok = true, seeded = false, refused = true))
            val latched = turns.decide("What's on my calendar tomorrow?", noon, gate())
            assertEquals(RouterReads.Decision.Skip("latched"), latched)
        }

    @Test
    fun `a turn not his, or not decided here, arms no follow-up (N7)`() = runBlocking {
        val turns = RouterTurns()
        val ran = turns.watch(tools)
        turns.decide("What's on my calendar tomorrow?", noon, gate())
        ran.run("day", calendarCall, false)
        // A proactive line or check-in on the phone loop, which read the calendar itself.
        turns.elsewhere()
        ran.run("day", calendarCall, false)
        assertEquals(RouterReads.Decision.Skip("no_rule"), turns.decide("And tomorrow?", noon, gate()))
        // An engine turn in between: its calls are not seen here.
        ran.run("day", calendarCall, false)
        turns.elsewhere()
        assertEquals(RouterReads.Decision.Skip("no_rule"), turns.decide("And tomorrow?", noon, gate()))
    }

    @Test
    fun `a read not put in the turn is not his turn's call, the model's own calendar call is (N1)`() = runBlocking {
        val turns = RouterTurns()
        val ran = turns.watch(tools)
        val read = pick("what's on my calendar tomorrow")!!
        turns.decide("what's on my calendar tomorrow", noon, gate())
        ran.run(read.name, read.args, false)
        turns.settled(RouterReads.Outcome(read, 9, ok = false, seeded = false))
        assertEquals(RouterReads.Decision.Skip("no_rule"), turns.decide("And tomorrow?", noon, gate()))
        // Failed again, and the model then read the calendar itself: that one call arms the follow-up.
        ran.run(read.name, read.args, false)
        ran.run("day", calendarCall, false)
        turns.settled(RouterReads.Outcome(read, 9, ok = false, seeded = false))
        assertTrue(turns.decide("And tomorrow?", noon, gate()) is RouterReads.Decision.Run)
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
        // Not seeded: the read is not in the turn's calls, so every one of them is the model's.
        val failed = RouterReads.Outcome(read, 72, ok = false, seeded = false)
        assertTrue(RouterReads.line(run, failed, listOf("day")).endsWith("model_called=day"))
        val skipped = RouterReads.line(RouterReads.Decision.Skip("no_rule"), null, emptyList())
        assertEquals("router_read rule=none why=no_rule", skipped)
    }
}
