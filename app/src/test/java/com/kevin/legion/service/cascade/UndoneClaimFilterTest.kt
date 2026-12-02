@file:Suppress("MaxLineLength") // invented JSON and wire frames read best on one line

package com.kevin.legion.service.cascade

import com.kevin.legion.ai.AgentResult
import com.kevin.legion.service.TextFailure
import com.kevin.legion.service.TextToolExecutor
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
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
    private fun add(item: String?) = parts(
        JSONObject().put(
            "functionCall",
            JSONObject().put("name", "manage_item").put(
                "args",
                JSONObject().put("action", "add").apply { if (item != null) put("item", item) },
            ),
        ),
    )

    private class Scripted(vararg steps: List<JSONObject>) : GeminiStreamTransport {
        private val queue = ArrayDeque(steps.toList())
        override suspend fun stream(model: String, body: JSONObject, onEvent: (JSONObject) -> Unit): StreamOutcome {
            queue.removeFirst().forEach(onEvent)
            return StreamOutcome.Ok
        }
    }

    /** Like the live add: no item is a failure that asks "add what?". */
    private val tools = TextToolExecutor { _, args, _ ->
        if (args.optString("item").isBlank()) {
            JSONObject().put("success", false).put("message", "Nothing was added: add what?").put("needs_answer", true)
        } else {
            JSONObject().put("success", true).put("item", args.optString("item")).put("list", "Groceries")
        }
    }

    private class Heard : GeminiTextLoop.Listener {
        val model = StringBuilder()
        override fun onText(delta: String) {
            model.append(delta)
        }
    }

    private fun run(vararg steps: List<JSONObject>): Pair<GeminiTextLoop.Result, String> = runBlocking {
        val heard = Heard()
        val loop = GeminiTextLoop(
            transport = Scripted(*steps), cache = null, classify = { AgentResult.Failed },
            isMutating = { _, _ -> true }, isReadThrough = { _, _ -> false },
            writeFact = ScriptedLines::factOf,
        )
        loop.answer(prefix, contents, tools, heard) to heard.model.toString().trim()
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
    fun `4 a retry that succeeded clears the failure, so the claim stands`() {
        val (r, model) = run(listOf(add(null)), listOf(add("dinner with Sam")), listOf(text("It is on your list.")))
        assertEquals(0, r.undoneDropped)
        assertTrue(r.codeLines > 0 || model.isNotEmpty())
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
}
