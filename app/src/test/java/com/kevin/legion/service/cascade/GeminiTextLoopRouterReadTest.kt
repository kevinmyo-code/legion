package com.kevin.legion.service.cascade

import com.kevin.legion.ai.AgentResult
import com.kevin.legion.service.PurchaseToolbox
import com.kevin.legion.service.ReadThroughLedger
import com.kevin.legion.service.ReadThroughWriteGuard
import com.kevin.legion.service.TextToolExecutor
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDate
import java.util.Collections

/**
 * [GeminiTextLoop.answer] with a read code ran ahead of round 1 ([RouterReads]): what the model is
 * sent, how many rounds the turn takes, and what a failed or refused read costs. Invented content only.
 * Robolectric only for `org.json`.
 */
@RunWith(RobolectricTestRunner::class)
class GeminiTextLoopRouterReadTest {

    private val decls = JSONArray()
        .put(JSONObject().put("name", "day").put("description", "invented"))
        .put(JSONObject().put("name", "get_weather").put("description", "invented"))
    private val prefix = CascadePrefix("model-x", "Invented instruction.", decls)
    private val asked = JSONArray().put(
        JSONObject().put("role", "user")
            .put("parts", JSONArray().put(JSONObject().put("text", "What's on my calendar tomorrow?"))),
    )
    private val read = RouterRead(
        "day", "day", JSONObject().put("action", "read_calendar").put("from", "2026-12-04").put("to", "2026-12-04"),
    )

    private fun ev(part: JSONObject) = JSONObject().put(
        "candidates",
        JSONArray().put(
            JSONObject().put("content", JSONObject().put("role", "model").put("parts", JSONArray().put(part))),
        ),
    )
    private fun text(t: String) = ev(JSONObject().put("text", t))
    private fun call(n: String, args: JSONObject = JSONObject()) = ev(
        JSONObject()
            .put("functionCall", JSONObject().put("name", n).put("args", args))
            .put("thoughtSignature", "sig"),
    )

    private class Scripted(vararg steps: Pair<StreamOutcome, List<JSONObject>>) : GeminiStreamTransport {
        val bodies = Collections.synchronizedList(mutableListOf<JSONObject>())
        private val queue = ArrayDeque(steps.toList())
        override suspend fun stream(model: String, body: JSONObject, onEvent: (JSONObject) -> Unit): StreamOutcome {
            bodies.add(JSONObject(body.toString()))
            val (outcome, events) = queue.removeFirst()
            events.forEach(onEvent)
            return outcome
        }
    }

    private fun ok(vararg e: JSONObject) = StreamOutcome.Ok to e.toList()

    private fun loop(t: GeminiStreamTransport) = GeminiTextLoop(
        transport = t,
        cache = null,
        classify = { AgentResult.Failed },
        isMutating = { _, _ -> false },
        isReadThrough = CascadeRules::isReadThrough,
    )

    private class Ran(private val answer: (String) -> JSONObject) : TextToolExecutor {
        val calls = mutableListOf<Pair<String, JSONObject>>()
        override suspend fun run(name: String, args: JSONObject, readThrough: Boolean): JSONObject {
            calls += name to args
            return answer(name)
        }
    }

    private class Heard : GeminiTextLoop.Listener {
        val routerReads = mutableListOf<RouterRead>()
        val unseeded = mutableListOf<RouterRead>()
        val dropped = mutableListOf<RouterRead>()
        val roundCalls = mutableListOf<List<String>>()
        val starting = mutableListOf<List<String>>()
        val results = mutableListOf<String>()
        val readThrough = mutableListOf<String>()
        val text = StringBuilder()

        /** The router read's start and each tool result, in the order told. */
        val order = mutableListOf<String>()
        override fun onRouterReadStarting(read: RouterRead) {
            order += "starting:${read.name}"
        }
        override fun onReadThrough(source: String) {
            readThrough += source
        }
        override fun onRouterRead(read: RouterRead) {
            routerReads += read
        }
        override fun onRouterUnseed(read: RouterRead) {
            unseeded += read
        }
        override fun onRouterReadDropped(read: RouterRead) {
            dropped += read
        }
        override fun onToolCalls(names: List<String>) {
            roundCalls += names
        }
        override fun onToolsStarting(calls: List<Pair<String, JSONObject>>) {
            starting += calls.map { it.first }
        }
        override fun onToolResult(name: String, args: JSONObject, response: JSONObject, ms: Long, writeDone: Boolean) {
            results += name
            order += "result:$name"
        }
        override fun onText(delta: String) {
            text.append(delta)
        }
    }

    private val tomorrow = JSONObject().put("success", true)
        .put("events", JSONArray().put(JSONObject().put("title", "Invented dentist")))

    private fun contentsOf(body: JSONObject): JSONArray = body.getJSONArray("contents")

    @Test
    fun `a read that came back is the model's own first call, and the turn answers in one round`() = runBlocking {
        val t = Scripted(ok(text("You have the dentist tomorrow.")))
        val tools = Ran { tomorrow }
        val heard = Heard()
        val r = loop(t).answer(prefix, asked, tools, heard, routed = read)

        assertEquals("one model round", 1, t.bodies.size)
        assertEquals("You have the dentist tomorrow.", r.text)
        assertNull(r.failure)
        val sent = contentsOf(t.bodies[0])
        assertEquals(3, sent.length())
        // His turn goes out as it came (the agenda block, when there is one, rides in it unchanged).
        assertEquals(asked.getJSONObject(0).toString(), sent.getJSONObject(0).toString())
        val model = sent.getJSONObject(1)
        assertEquals("model", model.getString("role"))
        val part = model.getJSONArray("parts").getJSONObject(0)
        assertEquals("day", part.getJSONObject("functionCall").getString("name"))
        assertEquals("read_calendar", part.getJSONObject("functionCall").getJSONObject("args").getString("action"))
        assertEquals(RouterReads.SIGNATURE, part.getString("thoughtSignature"))
        assertFalse("the injected call carries no id", part.getJSONObject("functionCall").has("id"))
        val answer = sent.getJSONObject(2)
        assertEquals("user", answer.getString("role"))
        val fr = answer.getJSONArray("parts").getJSONObject(0).getJSONObject("functionResponse")
        assertEquals("day", fr.getString("name"))
        assertEquals(tomorrow.toString(), fr.getJSONObject("response").toString())

        // A call of this turn: run once through the turn's executor, counted, its result reported.
        assertEquals(listOf("day"), tools.calls.map { it.first })
        assertEquals(listOf("day"), r.toolsRan)
        assertEquals(listOf("day"), heard.results)
        assertEquals(listOf(read), heard.routerReads)
        // Not a round's call: its holding line is asked for once, as it starts, by the router's own hook.
        assertTrue(heard.roundCalls.isEmpty() && heard.starting.isEmpty())
        assertEquals(listOf("starting:day", "result:day"), heard.order)
        val o = r.router!!
        assertTrue(o.ok && o.seeded && !o.refused)
    }

    @Test
    fun `a wrong guess costs only the read - the model still calls what it needs`() = runBlocking {
        val t = Scripted(ok(call("get_weather")), ok(text("Rain, and the dentist.")))
        val tools = Ran { if (it == "day") tomorrow else JSONObject().put("success", true).put("forecast", "rain") }
        val r = loop(t).answer(prefix, asked, tools, Heard(), routed = read)

        assertEquals(2, t.bodies.size)
        assertEquals(listOf("day", "get_weather"), tools.calls.map { it.first })
        assertEquals(listOf("day", "get_weather"), r.toolsRan)
        assertTrue(
            RouterReads.line(RouterReads.Decision.Run(read), r.router, r.toolsRan).endsWith("model_called=get_weather"),
        )
    }

    @Test
    fun `a read that failed is not put in the turn nor counted - the model decides, as without one`() = runBlocking {
        for (failed in listOf<(String) -> JSONObject>(
            { JSONObject().put("success", false).put("message", "Could not read the calendar.") },
            { error("invented crash") },
        )) {
            val t = Scripted(ok(text("I couldn't read your calendar.")))
            val heard = Heard()
            val r = loop(t).answer(prefix, asked, Ran(failed), heard, routed = read)
            val sent = contentsOf(t.bodies[0]).toString()
            assertEquals("round 1 is sent exactly as without a read", asked.toString(), sent)
            val o = r.router!!
            assertFalse(o.ok || o.seeded)
            // Not one of the turn's calls: the session's count, the date fix and round 1's hold are as without it.
            assertTrue(r.toolsRan.isEmpty())
            assertTrue(heard.routerReads.isEmpty())
            assertEquals(listOf(read), heard.dropped)
        }
    }

    // ---- a search of his words that found nothing: never "no record" in the model's first round ----

    private val day = LocalDate.of(2026, 12, 3)

    /** The read [words] pick, with the field its result counts its finds in. */
    private fun searched(words: String) = RouterReads.pick(words, day)!!

    @Test
    fun `a search that found nothing is not put in the turn - the model searches cleaner words itself`() =
        runBlocking {
            val routed = searched("when did I last buy milk though")
            val milk = JSONObject().put("action", "last_bought").put("item", "milk")
            val found = JSONObject().put("success", true).put("message", "You logged \"milk\" on Nov 30 (Mia).")
                .put(PurchaseToolbox.MATCHES, 1)
            val noRecord = "I have no record of buying milk though."
            for (miss in listOf(
                // The search needs every word, so the word too many finds no purchase.
                JSONObject().put("success", true).put("message", noRecord).put(PurchaseToolbox.MATCHES, 0),
                // A result that says nothing of what it found is not taken as a find.
                JSONObject().put("success", true).put("message", noRecord),
            )) {
                var first = true
                val tools = Ran {
                    if (first) {
                        first = false
                        miss
                    } else {
                        found
                    }
                }
                val t = Scripted(ok(call("money", milk)), ok(text("You last bought milk on Nov 30.")))
                val heard = Heard()
                val r = loop(t).answer(prefix, asked, tools, heard, routed = routed)

                assertEquals("round 1 is sent as without a read", asked.toString(), contentsOf(t.bodies[0]).toString())
                // The model's own call runs, once, with its own words: not refused, not taken for the code's.
                assertEquals(listOf("milk though", "milk"), tools.calls.map { it.second.getString("item") })
                assertEquals(listOf("money"), r.toolsRan)
                assertEquals("You last bought milk on Nov 30.", r.text)
                assertTrue(heard.routerReads.isEmpty())
                assertEquals(listOf(routed), heard.dropped)
                val o = r.router!!
                assertTrue(o.ok && !o.seeded)
                assertTrue(
                    RouterReads.line(RouterReads.Decision.Run(routed), o, r.toolsRan).endsWith("model_called=money"),
                )
            }
        }

    @Test
    fun `a recall that found nothing is not put in the turn either, and one that found a memory is`() =
        runBlocking {
            val routed = searched("what do you remember about Mia's birthday")
            for (count in listOf(0, 1)) {
                val recalled = JSONObject().put("success", true).put("count", count)
                val t = Scripted(ok(text("Her birthday is in May.")))
                val r = loop(t).answer(prefix, asked, Ran { recalled }, Heard(), routed = routed)
                assertEquals(count == 1, r.router!!.seeded)
                assertEquals(if (count == 1) 3 else 1, contentsOf(t.bodies[0]).length())
            }
        }

    @Test
    fun `a search that found something is the model's first call, and the turn answers in one round`() =
        runBlocking {
            val routed = searched("when did I last buy half and half")
            val found = JSONObject().put("success", true)
                .put("message", "You logged \"half and half\" on Nov 30 (Mia).").put(PurchaseToolbox.MATCHES, 1)
            val t = Scripted(ok(text("You last bought half and half on Nov 30.")))
            val heard = Heard()
            val r = loop(t).answer(prefix, asked, Ran { found }, heard, routed = routed)
            assertEquals("one model round", 1, t.bodies.size)
            val fr = contentsOf(t.bodies[0]).getJSONObject(2).getJSONArray("parts").getJSONObject(0)
                .getJSONObject("functionResponse")
            assertEquals(found.toString(), fr.getJSONObject("response").toString())
            assertTrue(r.router!!.seeded)
            assertEquals(listOf(routed), heard.routerReads)
            assertTrue(heard.dropped.isEmpty())
        }

    @Test
    fun `after a failed read the model's own call is the turn's one call`() = runBlocking {
        var first = true
        val tools = Ran {
            if (first) {
                first = false
                JSONObject().put("success", false).put("message", "Could not read the calendar.")
            } else {
                tomorrow
            }
        }
        val t = Scripted(ok(call("day")), ok(text("You have the dentist tomorrow.")))
        val r = loop(t).answer(prefix, asked, tools, Heard(), routed = read)
        assertEquals(listOf("day"), r.toolsRan)
        assertEquals(2, tools.calls.size)
        assertTrue(RouterReads.line(RouterReads.Decision.Run(read), r.router, r.toolsRan).endsWith("model_called=day"))
    }

    @Test
    fun `an empty read is handed over as it came, so the model says empty, not unreadable`() = runBlocking {
        val empty = JSONObject().put("success", true).put("events", JSONArray())
            .put("message", "Nothing on the calendar for that day.")
        val t = Scripted(ok(text("Nothing tomorrow.")))
        val r = loop(t).answer(prefix, asked, Ran { empty }, Heard(), routed = read)
        val fr = contentsOf(t.bodies[0]).getJSONObject(2).getJSONArray("parts").getJSONObject(0)
            .getJSONObject("functionResponse")
        assertEquals(empty.toString(), fr.getJSONObject("response").toString())
        assertTrue(r.router!!.seeded)
    }

    @Test
    fun `a request Google refuses with the read in it is asked again without it`() = runBlocking {
        val t = Scripted(
            StreamOutcome.HttpError(400, "Function call is missing a thought_signature") to emptyList(),
            ok(text("You have the dentist tomorrow.")),
        )
        val heard = Heard()
        val r = loop(t).answer(prefix, asked, Ran { tomorrow }, heard, routed = read)
        assertEquals(2, t.bodies.size)
        assertEquals(3, contentsOf(t.bodies[0]).length())
        assertEquals(asked.toString(), contentsOf(t.bodies[1]).toString())
        assertNull(r.failure)
        assertEquals("You have the dentist tomorrow.", r.text)
        val o = r.router!!
        assertTrue(o.refused && !o.seeded)
        // Counted while it was in the turn, uncounted when it was taken out: the turn is as without it.
        assertEquals(listOf(read), heard.routerReads)
        assertEquals(listOf(read), heard.unseeded)
        assertTrue(r.toolsRan.isEmpty())
    }

    @Test
    fun `without a read the turn is sent as it always was`() = runBlocking {
        val t = Scripted(ok(text("Hello.")))
        val r = loop(t).answer(prefix, asked, Ran { tomorrow }, Heard())
        assertEquals(asked.toString(), contentsOf(t.bodies[0]).toString())
        assertNull(r.router)
        assertTrue(r.toolsRan.isEmpty())
    }

    // ---- the brief: outside text, so the read marks the turn exactly as the model's own call would ----

    private val brief = RouterRead("brief", "day", JSONObject().put("action", "get_sitrep"))
    private val addMilk = JSONObject().put("action", "add").put("list", "Groceries").put("text", "invented milk")

    /** The phone's executor in small: the one write guard every door runs, on [ledger], then the tool. */
    private class Guarded(private val ledger: ReadThroughLedger, private val heard: String) : TextToolExecutor {
        val turn = ledger.current()
        val ran = mutableListOf<String>()
        val refused = mutableListOf<String>()
        override suspend fun run(name: String, args: JSONObject, readThrough: Boolean): JSONObject {
            ReadThroughWriteGuard.check(name, args, readThrough, heard, turn, ledger)?.let {
                refused += name
                return it
            }
            ran += name
            return JSONObject().put("success", true).put("text", "Invented brief, with invented news.")
        }
    }

    private fun guardedLoop(t: GeminiStreamTransport) = GeminiTextLoop(
        transport = t,
        cache = null,
        classify = { AgentResult.Failed },
        isMutating = CascadeRules::isWrite,
        isReadThrough = CascadeRules::isReadThrough,
    )

    /** One turn: [routed] seeded (or none), then the model's [rounds]; what ran, what was refused, the mark. */
    private fun briefTurn(routed: RouterRead?, vararg rounds: Pair<StreamOutcome, List<JSONObject>>) = runBlocking {
        val ledger = ReadThroughLedger()
        // His words ask for no change: a write in this turn is the model's own, prompted by what it read.
        val tools = Guarded(ledger, "Give me my brief.")
        val heard = Heard()
        val r = guardedLoop(Scripted(*rounds)).answer(prefix, asked, tools, heard, routed = routed)
        ledger.answered(tools.turn)
        // His next turn: a write he names himself is still refused (the one-turn carry, ADR 0090).
        val carried = ReadThroughWriteGuard.check(
            "manage_checklist", addMilk, false, "Add milk to groceries.", ledger.current(), ledger,
        )
        listOf(tools.ran, tools.refused, r.readThrough, heard.readThrough, carried?.optBoolean("read_through"))
    }

    @Test
    fun `the brief code read marks the turn - a write after it is refused, this turn and the next (ADR 0090)`() {
        val seeded = briefTurn(
            brief,
            ok(call("manage_checklist", addMilk)),
            ok(text("Here is the brief.")),
        )
        assertEquals(listOf("day"), seeded[0])
        assertEquals(listOf("manage_checklist"), seeded[1])
        assertEquals(true, seeded[2])
        assertEquals(listOf("day"), seeded[3])
        assertEquals(true, seeded[4])
        // The same turn with the model calling the brief itself: the same marks, the same refusals.
        val modelCalled = briefTurn(
            null,
            ok(call("day", JSONObject().put("action", "get_sitrep"))),
            ok(call("manage_checklist", addMilk)),
            ok(text("Here is the brief.")),
        )
        assertEquals(modelCalled, seeded)
    }

    @Test
    fun `a calendar code read marks nothing - the write runs`() {
        val calendar = briefTurn(read, ok(call("manage_checklist", addMilk)), ok(text("Added.")))
        assertEquals(listOf("day", "manage_checklist"), calendar[0])
        assertEquals(emptyList<String>(), calendar[1])
        assertEquals(false, calendar[2])
        assertEquals(null, calendar[4])
    }

    // ---- money: the phone says the figure the read made, never the model ----

    @Test
    fun `a balance code read is said in its own words, and the model's figure after it is not`() = runBlocking {
        val balance = RouterRead(
            "balance", "look_up",
            JSONObject().put("domain", "ask_money").put("question", "What's my balance?").put("intent", "ask"),
        )
        val said = "Checking has \$1,195.55 available."
        val result = JSONObject().put("success", true).put("speak_verbatim", said).put("verbatim_from", "get_balance")
        val t = Scripted(ok(text("You have \$1,295.55 available. The card payment posts Friday.")))
        val heard = Heard()
        val r = loop(t).answer(prefix, asked, Ran { result }, heard, routed = balance)
        assertEquals("one model round", 1, t.bodies.size)
        assertTrue(r.verbatimSpoken)
        assertEquals(1, r.moneyDropped)
        assertTrue(r.text, r.text.startsWith(said))
        assertFalse(r.text, r.text.contains("1,295.55"))
        assertTrue(r.text, r.text.contains("The card payment posts Friday."))
        assertTrue(heard.text.startsWith(said))
        // The helper's holding line is asked for before it runs, as for the model's own call of it (N3).
        assertEquals(listOf("starting:look_up", "result:look_up"), heard.order)
    }
}
