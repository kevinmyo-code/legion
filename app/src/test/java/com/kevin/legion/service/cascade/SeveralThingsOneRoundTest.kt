@file:Suppress("MaxLineLength") // invented model events read best on one line

package com.kevin.legion.service.cascade

import com.kevin.legion.ai.AgentResult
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
 * "Add A, B and C to my grocery list" on the phone loop (12-04): one call with every line, run in
 * round 1; code says what went in and what did not; round 2's text alone is not spoken. What is heard
 * is asserted, for every line in, some in, and none in. The executor stands in for the list with the
 * real result builder ([ChecklistAdds]); a line it cannot store is one it refuses. Robolectric only
 * for `org.json`.
 */
@RunWith(RobolectricTestRunner::class)
class SeveralThingsOneRoundTest {

    private class Scripted(vararg steps: List<JSONObject>) : GeminiStreamTransport {
        val posts = mutableListOf<JSONObject>()
        private val queue = ArrayDeque(steps.toList())
        override suspend fun stream(model: String, body: JSONObject, onEvent: (JSONObject) -> Unit): StreamOutcome {
            posts.add(body)
            queue.removeFirst().forEach(onEvent)
            return StreamOutcome.Ok
        }
    }

    private fun parts(vararg p: JSONObject): JSONObject {
        val content = JSONObject().put("role", "model").put("parts", JSONArray(p.toList()))
        return JSONObject().put("candidates", JSONArray().put(JSONObject().put("content", content)))
    }

    private fun addCall(vararg items: String) = parts(
        JSONObject().put(
            "functionCall",
            JSONObject().put("name", "manage_checklist")
                .put(
                    "args",
                    JSONObject().put("action", "add").put("list", "Groceries").put("items", JSONArray(items.toList())),
                ),
        ),
    )

    private fun text(t: String) = parts(JSONObject().put("text", t))

    /** The list: refuses any line in [refuse], adds the rest. */
    private fun list(refuse: Set<String>) = TextToolExecutor { _, args, _ ->
        val outcomes = ChecklistAdds.lines(args).map {
            when {
                ChecklistAdds.namesNothing(it) -> ChecklistAdds.NotAdded(it, ChecklistAdds.NAMES_NOTHING, asks = true)
                it in refuse -> ChecklistAdds.NotAdded(it, ChecklistAdds.NOT_SAVED)
                else -> ChecklistAdds.Added(it)
            }
        }
        ChecklistAdds.result("Groceries", outcomes)
    }

    private fun turn(t: Scripted, refuse: Set<String> = emptySet()) = runBlocking {
        GeminiTextLoop(
            transport = t, cache = null, classify = { AgentResult.Failed },
            isMutating = CascadeRules::isWrite, isReadThrough = { _, _ -> false },
            writeFact = ScriptedLines::factOf,
        ).answer(
            CascadePrefix("model-x", "Invented instruction.", JSONArray()),
            JSONArray().put(
                JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", "invented"))),
            ),
            list(refuse),
            object : GeminiTextLoop.Listener {},
        )
    }

    @Test
    fun `every line in - one call, two rounds, code names them all`() {
        val t = Scripted(listOf(addCall("chicken wings", "peanut butter", "eggs")), listOf(text("Added all three.")))
        val r = turn(t)
        assertNull(r.failure)
        assertEquals(2, t.posts.size)
        assertEquals("Done: added chicken wings, peanut butter and eggs to Groceries.", r.text)
        assertEquals(listOf("manage_checklist"), r.toolsRan)
    }

    @Test
    fun `some lines in - code says what went in and what did not`() {
        val t = Scripted(listOf(addCall("chicken wings", "peanut butter", "eggs")), listOf(text("Added everything.")))
        val r = turn(t, refuse = setOf("peanut butter"))
        assertNull(r.failure)
        assertEquals("Done: added chicken wings and eggs to Groceries. Peanut butter didn't go in.", r.text)
        assertFalse(r.text, r.text.contains("Added everything"))
    }

    @Test
    fun `a line that names nothing - code says what went in, that one was not clear, and the question is kept`() {
        // 12-04 review, N2: "It didn't go in." named nothing he said, and round 2's question was dropped.
        val t = Scripted(listOf(addCall("chicken wings", "it", "eggs")), listOf(text("What was the other thing?")))
        val r = turn(t)
        assertNull(r.failure)
        val done = "Done: added chicken wings and eggs to Groceries. One thing wasn't clear, so it didn't go in."
        assertTrue(r.text, r.text.startsWith(done))
        assertTrue(r.text, r.text.contains("What was the other thing?"))
        assertFalse(r.text, r.text.contains("It didn't go in"))
    }

    @Test
    fun `no line in - no code line, and nothing claims they went in`() {
        val t = Scripted(
            listOf(addCall("chicken wings", "eggs")),
            listOf(text("Added them. ")),
            listOf(text("Neither went in.")),
        )
        val r = turn(t, refuse = setOf("chicken wings", "eggs"))
        assertFalse(r.text, r.text.contains("Done:"))
        assertFalse(r.text, r.text.contains("Added them"))
        assertTrue(r.writesDone.isEmpty())
    }
}
