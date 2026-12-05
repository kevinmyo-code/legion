@file:Suppress("MaxLineLength") // invented JSON and wire frames read best on one line

package com.kevin.legion.service.cascade

import com.kevin.legion.ai.AgentResult
import com.kevin.legion.service.TextFailure
import com.kevin.legion.service.TextToolExecutor
import com.kevin.legion.service.tools.day.ChecklistAdds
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

/**
 * Issue 554 (CLAUDE.md section 7, ADR 0031): after a write came back failed and no later write of
 * the same kind succeeded, a model sentence that claims the outcome is not spoken. The failure
 * shape is a take where `manage_item add` returned "Nothing was added: add what?" and the next
 * words were "<Thing> is in for Thursday." Invented content only; Robolectric only for `org.json`.
 */
@RunWith(RobolectricTestRunner::class)
class UndoneClaimFilterTest {

    private val prefix = CascadePrefix("model-x", "Invented instruction.", JSONArray())
    private val contents = JSONArray().put(
        JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", "invented"))),
    )

    private fun parts(vararg p: JSONObject) = JSONObject().put(
        "candidates",
        JSONArray().put(
            JSONObject().put("content", JSONObject().put("role", "model").put("parts", JSONArray(p.toList()))),
        ),
    )
    private fun text(t: String) = parts(JSONObject().put("text", t))
    private fun call(item: String?) = JSONObject().put(
        "functionCall",
        JSONObject().put("name", "manage_item").put(
            "args",
            JSONObject().put("action", "add").apply { if (item != null) put("item", item) },
        ),
    )
    private fun add(item: String?) = parts(call(item))
    private fun merge(rs: List<JSONObject>) = parts(
        *rs.flatMap { r ->
            val ps = r.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
            (0 until ps.length()).map { ps.getJSONObject(it) }
        }.toTypedArray(),
    )

    private class Scripted(vararg steps: List<JSONObject>) : GeminiStreamTransport {
        private val queue = ArrayDeque(steps.toList())
        override suspend fun stream(model: String, body: JSONObject, onEvent: (JSONObject) -> Unit): StreamOutcome {
            queue.removeFirst().forEach(onEvent)
            return StreamOutcome.Ok
        }
    }

    /**
     * Like the live add: no item is a failure that asks "add what?". An item with "bad" in it fails
     * the FIRST time only (a retry goes through).
     */
    private var badCalls = 0
    private val tools = TextToolExecutor { _, args, _ ->
        val item = args.optString("item")
        when {
            item.isBlank() -> JSONObject().put("success", false).put("needs_answer", true)
                .put("message", "Nothing was added: add what?")
            item.contains("bad", ignoreCase = true) && badCalls++ == 0 ->
                JSONObject().put("success", false).put("message", "Nothing was added: it did not save.")
            else -> JSONObject().put("success", true).put("item", item).put("list", "Groceries")
        }
    }

    private class Heard : GeminiTextLoop.Listener {
        val model = StringBuilder()
        override fun onText(delta: String) {
            model.append(delta)
        }
    }

    private fun run(vararg steps: List<JSONObject>) = runWith(tools, *steps)

    private fun runWith(
        executor: TextToolExecutor,
        vararg steps: List<JSONObject>,
    ): Pair<GeminiTextLoop.Result, String> = runBlocking {
        val heard = Heard()
        val loop = GeminiTextLoop(
            transport = Scripted(*steps), cache = null, classify = { AgentResult.Failed },
            isMutating = { _, _ -> true }, isReadThrough = { _, _ -> false },
        )
        loop.answer(prefix, contents, executor, heard) to heard.model.toString().trim()
    }

    @Test
    fun `1 a claim after a failed add is not spoken and the turn ends on the failure line`() {
        val (r, model) = run(listOf(add(null)), listOf(text("Dinner with Sam is in for Thursday at three thirty.")))
        assertEquals("", model)
        assertEquals(1, r.undoneDropped)
        assertEquals(TextFailure.NO_TEXT, r.failure)
        assertTrue(r.failureWords!!.contains("Nothing was changed"))
    }

    @Test
    fun `2 other outcome words are dropped too, a question and a refusal are kept`() {
        val (r, model) = run(
            listOf(add(null)),
            listOf(
                text("I've added it to your calendar. Nothing was added, sorry. What should I put on it? All booked."),
            ),
        )
        assertEquals("Nothing was added, sorry. What should I put on it?", model)
        assertEquals(2, r.undoneDropped)
        assertNull(r.failure)
    }

    @Test
    fun `3 a sentence that claims nothing is kept`() {
        val (r, model) = run(listOf(add(null)), listOf(text("It will rain later.")))
        assertEquals("It will rain later.", model)
        assertEquals(0, r.undoneDropped)
    }

    @Test
    fun `4 a retry of the same item clears the failure, so the claim stands`() {
        val (r, model) = run(
            listOf(add(null)), listOf(add("dinner with Sam")), listOf(text("It is on your list.")),
        )
        assertEquals("It is on your list.", model)
        assertEquals(0, r.undoneDropped)
    }

    @Test
    fun `7 a success for another item does not clear a failed one, and the fallback names the failure`() {
        val (r, model) = run(
            listOf(parts(call("bad thing"), call("good thing"))),
            listOf(text("Both are in.")),
        )
        assertEquals("", model)
        assertEquals(1, r.undoneDropped)
        assertEquals(TextFailure.NO_TEXT, r.failure)
        assertEquals("That didn't go through: bad thing.", r.failureWords)
    }

    @Test
    fun `8 a retry of the failed item, spelled differently, clears it`() {
        val (r, model) = run(
            listOf(add("bad thing")), listOf(add("  Bad   THING ")), listOf(text("It is on your list.")),
        )
        assertEquals("It is on your list.", model)
        assertEquals(0, r.undoneDropped)
    }

    @Test
    fun `9 text in the same round as the failing call is not spoken either`() {
        val (r, model) = run(
            listOf(merge(listOf(text("Dinner with Sam is in for Thursday."), add(null)))),
            listOf(text("What should I add?")),
        )
        assertEquals("What should I add?", model)
        assertEquals(1, r.undoneDropped)
    }

    @Test
    fun `10 same round text before a write that went through is spoken`() {
        val (r, model) = run(
            listOf(merge(listOf(text("I've added it."), add("dinner with Sam")))),
            listOf(text("Anything else?")),
        )
        assertTrue(model, model.startsWith("I've added it."))
        assertEquals(0, r.undoneDropped)
    }

    @Test
    fun `11 with no claim in the reply the text is passed byte for byte`() {
        val said = "It will rain later.\nBring a coat.  Stay dry"
        val (r, model) = run(listOf(add(null)), listOf(text(said)))
        assertEquals(said, model)
        assertEquals(0, r.undoneDropped)
    }

    @Test
    fun `12 a claim is told apart from a question, a denial and a quoted read`() {
        val claims = listOf(
            "Dinner with Sam is in for Thursday.", "You're good.", "All sorted.", "Added.", "Got it, it's on for six.",
            "All set.", "It's set.", "Reminder set.", "Set for six.", "Sam's in.", "Your alarm is set for six.",
        )
        for (s in claims) assertTrue(s, UndoneClaimFilter.claims(s))
        val others = listOf(
            "Is it on your calendar?", "It is not on your calendar.", "Sorry, it didn't save.",
            "Your calendar shows dinner on Friday.", "Your set is ready.", "Padded.",
            "Is Sam in?", "Is it all set?", "Sam is not in.", "Sorry, it was not set for six.",
        )
        for (s in others) assertFalse(s, UndoneClaimFilter.claims(s))
    }

    @Test
    fun `5 with no failed write the same sentence is spoken`() {
        val (r, model) = run(listOf(text("Dinner with Sam is in for Thursday.")))
        assertEquals("Dinner with Sam is in for Thursday.", model)
        assertEquals(0, r.undoneDropped)
    }

    @Test
    fun `6 the failed result tells the model in words that nothing was done`() = runBlocking<Unit> {
        var seen: JSONObject? = null
        val loop = GeminiTextLoop(
            transport = Scripted(listOf(add(null)), listOf(text("Sorry."))), cache = null,
            classify = { AgentResult.Failed },
            isMutating = { _, _ -> true }, isReadThrough = { _, _ -> false },
        )
        loop.answer(
            prefix, contents, tools,
            object : GeminiTextLoop.Listener {
                override fun onToolResult(
                    name: String,
                    args: JSONObject,
                    response: JSONObject,
                    ms: Long,
                    writeDone: Boolean,
                ) {
                    seen = response
                }
            },
        )
        assertTrue(seen!!.getString("not_done").contains("Do not say"))
    }

    @Test
    fun `13 a write with no result is not described as failed, it could not be confirmed`() {
        val silent = TextToolExecutor { _, _, _ -> JSONObject().put("message", "no word back") }
        val (r, model) = runWith(
            silent,
            listOf(parts(call("dinner with Sam"), call("good thing"))),
            listOf(text("Dinner with Sam is in for Thursday.")),
        )
        assertEquals("", model)
        assertEquals(TextFailure.NO_TEXT, r.failure)
        assertEquals("I couldn't confirm that went through: dinner with Sam, good thing.", r.failureWords)
    }

    @Test
    fun `15 a line not understood holds no claim about the line that went in, and the rest stay held`() {
        val w = UndoneWrites()
        val add = JSONObject().put("action", "add").put("list", "Groceries")
            .put("items", JSONArray(listOf("milk", "it")))
        w.record("manage_checklist", add, done = true, missed = ChecklistAdds.Missed(emptyList(), listOf("it")))
        assertTrue(w.blocking)
        val f = UndoneClaimFilter(w)
        val said = f.feed("Milk is on your list. Both are in. What did you mean by it?") + f.flush()
        assertTrue(said, said.contains("Milk is on your list."))
        assertFalse("nothing names what this claims", said.contains("Both are in."))
        assertTrue(said, said.contains("What did you mean by it?"))
        assertEquals(1, f.dropped)
    }

    @Test
    fun `16 a claim naming an item that failed is held even beside one that went in`() {
        val w = UndoneWrites()
        w.record("manage_item", JSONObject().put("action", "add").put("item", "bad thing"), done = false)
        w.record("manage_item", JSONObject().put("action", "add").put("item", "good thing"), done = true)
        val f = UndoneClaimFilter(w)
        val said = f.feed("Good thing is in. Good thing and bad thing are in.") + f.flush()
        assertTrue(said, said.contains("Good thing is in."))
        assertFalse(said, said.contains("bad thing are in"))
        assertEquals(1, f.dropped)
    }

    @Test
    fun `14 a failed item and an unconfirmed item are each said as what they are`() {
        val w = UndoneWrites()
        w.record("manage_item", JSONObject().put("action", "add").put("item", "bad thing"), done = false)
        val slow = JSONObject().put("action", "add").put("item", "slow thing")
        w.record("manage_item", slow, done = false, confirmed = false)
        assertEquals(
            "That didn't go through: bad thing. I couldn't confirm that went through: slow thing.",
            w.notDoneWords(),
        )
        w.record("manage_item", JSONObject().put("action", "add").put("item", "Slow Thing"), done = true)
        assertEquals("That didn't go through: bad thing.", w.notDoneWords())
    }
}
