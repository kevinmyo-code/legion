package com.kevin.legion.service.cascade

import com.kevin.legion.service.LiveToolbox
import com.kevin.legion.service.PurchaseToolbox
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
            "what do I have for dinner",
        )) {
            assertNull(words, pick(words))
        }
        // Two of them are money questions, and read money.
        assertEquals("balance", pick("what do I have in my checking account")!!.rule)
        assertEquals("budget", pick("what do I have left in my budget")!!.rule)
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

    /** One sentence for every rule but the follow-up. */
    private val examples = listOf(
        "what's on my calendar tomorrow", "what's due this week", "what do I have friday", "what are my reminders",
        "what's on my to-do list", "what's on my grocery list", "what's on my packing list", "give me my daily brief",
        "what do you remember about me", "what do you remember about Mia", "when did I last buy milk",
        "what budgets do I have", "what's my balance", "what's left to spend this month",
        "how much did I spend last month", "how's my budget",
    )

    private val reads by lazy { examples.map { pick(it)!! } + pick("and tomorrow", listOf("read_calendar"))!! }

    @Test
    fun `every rule's call is a read of his own data, never a write, mail, web or news, or another relay`() {
        assertEquals(RouterReadsPhrasingsTest.RULES - "none", reads.map { it.rule }.toSet())
        for (r in reads) {
            val resolved = LiveSurface.resolve(r.name, r.args)
            assertTrue("${r.label} reads", ToolReads.isRead(resolved.name, resolved.args))
            assertFalse("${r.label} writes", CascadeRules.isWrite(r.name, r.args))
            val relays = resolved.name.startsWith("ask_")
            assertTrue("${r.label} asks to record", !relays || r.args.getString("intent") == "ask")
            assertFalse("${r.label} opens the vault", resolved.name == "show_vault_item")
            // The brief carries the web's news: its read marks the turn, as the model's own call of it does.
            assertEquals("${r.label} reads outside text", r.rule == "brief", CascadeRules.isReadThrough(r.name, r.args))
        }
        // The money helper alone: the car's refreshes a stored row, the body's can store a proposal.
        assertEquals(setOf("ask_money"), RouterReads.SPECIALISTS)
        val asked = reads.map { LiveSurface.resolve(it.name, it.args).name }.filter { it.startsWith("ask_") }.toSet()
        assertEquals(RouterReads.SPECIALISTS, asked)
        assertTrue(RouterReads.SPECIALISTS.none { it in LiveToolbox.EPISODIC_EXCLUDED_TOOLS })
    }

    @Test
    fun `a specialist is asked his own words, to read only`() {
        val balance = RouterReads.pick("What's my balance?", today)!!
        assertEquals("look_up", balance.name)
        assertEquals("ask_money", balance.args.getString("domain"))
        assertEquals("What's my balance?", balance.args.getString("question"))
        assertEquals("ask", balance.args.getString("intent"))
        assertEquals("look_up:ask_money", balance.label)
        // The car and body helpers are never asked ahead of the model.
        for (words in listOf("when's my next service", "are there any recalls on my car", "what's my workout today")) {
            assertNull(words, pick(words))
        }
    }

    @Test
    fun `a slot is the bare name he said, and anything more reads nothing`() {
        val list = pick("What's on my Packing list?")!!
        assertEquals("packing", list.args.getString("list"))
        assertEquals("milk", pick("when did I last buy the milk")!!.args.getString("item"))
        assertEquals("trip", pick("what do you remember about the trip")!!.args.getString("query"))
        for (words in listOf(
            "what's on my work to-do list", "what's on my packing and camping list", "what's on my Friday list",
            "when did I last buy milk at Costco", "when did I last buy something",
            "what do you remember about my passport", "what do you remember about my SSN",
            "what do you remember about our trip to Japan", "what do you remember about it",
            "when did we last buy milk again", "when did I last buy milk actually",
            "what do you remember about Mia now", "what do you remember about Mia and Kevin",
            "what's on my just packing list",
        )) {
            assertNull(words, pick(words))
        }
    }

    @Test
    fun `an item of more than one word reads nothing, and a search counts what it found`() {
        // Searched whole, a word the model would drop narrows the search to another purchase: "our coffee"
        // finds only an older "Our Family coffee", "new shoes" finds "New Balance shoes".
        for (words in listOf(
            "when did we last buy our coffee", "when did I last buy new shoes", "when did I last buy milk and eggs",
            "when did I last buy vitamins now", "when did I last buy just eggs", "when did I last buy half and half",
            "when did we last buy paper towels", "when did I last buy my vitamins", "when did I last buy t-shirts",
        )) {
            assertNull(words, pick(words))
        }
        for (item in listOf("milk", "eggs", "coffee")) {
            assertEquals(item, pick("when did I last buy $item")!!.args.getString("item"))
        }
        assertEquals(PurchaseToolbox.MATCHES, pick("when did I last buy coffee")!!.found)
        assertEquals("count", pick("what do you remember about Mia")!!.found)
        // Not a search: an empty list or an empty day is the answer, and is handed over as it came.
        for (words in listOf("what's on my packing list", "what's on my calendar today", "what do you remember")) {
            assertNull(words, pick(words)!!.found)
        }
    }

    @Test
    fun `a subject reads only when it is the one word a recall scores`() {
        for (subject in listOf(
            "her", "him", "his", "hers", "she", "he", "us", "we", "them", "they", "it", "Al", "Mia's", "passport",
            "SSN", "her garden", "her mom", "her though", "my morning routine", "Mia's birthday",
        )) {
            assertNull(subject, pick("what do you remember about $subject"))
        }
        assertEquals("mia", pick("what do you remember about Mia")!!.args.getString("query"))
        assertEquals("amy", pick("what do you remember about Amy")!!.args.getString("query"))
    }

    @Test
    fun `a search with nothing found, or no count, is not a find`() {
        val read = pick("when did I last buy milk")!!
        assertFalse(RouterReads.found(read, JSONObject().put("success", true).put(PurchaseToolbox.MATCHES, 0)))
        assertFalse(RouterReads.found(read, JSONObject().put("success", true)))
        assertTrue(RouterReads.found(read, JSONObject().put("success", true).put(PurchaseToolbox.MATCHES, 2)))
        val calendar = pick("what's on my calendar today")!!
        assertTrue(RouterReads.found(calendar, JSONObject().put("success", true).put("count", 0)))
    }

    @Test
    fun `a sentence that says the companion's name reads nothing, whatever the name is`() {
        val milk = "when did we last buy milk Jeeves"
        assertNull(RouterReads.pick(milk, today, companion = "Jeeves"))
        assertNull(RouterReads.pick("what do you remember about Mia, jeeves", today, companion = "Jeeves"))
        assertNull(RouterReads.pick("what's on my packing list Jeeves", today, companion = "Jeeves"))
        // The name is his setting, not a word list: the same words read under another name.
        assertNull(RouterReads.pick("when did we last buy sage", today, companion = "Sage"))
        assertEquals("sage", RouterReads.pick("when did we last buy sage", today, companion = "Jeeves")!!.slot)
        val decided = RouterReads.decide(milk, noon, emptyList(), gate(tools = setOf("money")), "Jeeves")
        assertEquals(RouterReads.Decision.Skip("no_rule"), decided)
    }

    /** The tools the phone loop sends a turn, as the model sees them (folded, with their action enums). */
    private val sent by lazy {
        val all = CascadeRules.declarations(LiveToolbox.declarations())
        (0 until all.length()).map { all.getJSONObject(it) }.associateBy { it.getString("name") }
    }

    @Test
    fun `every rule's call is one the phone loop's model is sent, with its action or domain`() {
        for (r in reads) {
            val decl = sent[r.name]
            assertTrue("${r.label} is not sent", decl != null)
            val props = decl!!.getJSONObject("parameters").getJSONObject("properties")
            val key = if (r.args.has("domain")) "domain" else "action"
            val enum = props.getJSONObject(key).getJSONArray("enum")
            val values = (0 until enum.length()).map { enum.getString(it) }
            assertTrue("${r.label} not in ${r.name}'s $key", r.args.getString(key) in values)
        }
    }

    @Test
    fun `a test conversation runs the same reads as a real one`() {
        for (r in reads) {
            assertNull("${r.label} refused in test mode", TestTurnPolicy.refusal(r.name, r.args, allowWrites = false))
        }
    }

    // ---- the turn's decision ---------------------------------------------------------------------------

    private val noon = today.atTime(12, 0)
    private val offered = setOf("day", "manage_checklist", "manage_item", "look_up")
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
    fun `a today ask the agenda block answered arms and tomorrow, as its calendar read would have`() =
        runBlocking {
            val turns = RouterTurns()
            val ran = turns.watch(tools)
            val block = gate(agenda = true)
            assertEquals(RouterReads.Decision.Skip("agenda"), turns.decide("what's on my calendar today", noon, block))
            // The model answered from the block and called nothing: "and tomorrow?" reads tomorrow.
            val next = turns.decide("And tomorrow?", noon, block) as RouterReads.Decision.Run
            assertEquals("follow_up", next.read.rule)
            assertEquals("2026-12-04", next.read.args.getString("from"))
            // Not when the model called something else in that turn, nor after a turn not his.
            turns.decide("what's on my calendar today", noon, block)
            ran.run("get_weather", JSONObject(), false)
            assertEquals(RouterReads.Decision.Skip("no_rule"), turns.decide("And tomorrow?", noon, block))
            turns.decide("what's on my calendar today", noon, block)
            turns.elsewhere()
            assertEquals(RouterReads.Decision.Skip("no_rule"), turns.decide("And tomorrow?", noon, block))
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
