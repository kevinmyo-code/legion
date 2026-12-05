package com.kevin.legion.service.cascade

import com.kevin.legion.ai.AgentResult
import com.kevin.legion.service.TextToolExecutor
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The `llm_round` line (phone voice plan U0): which parts a round streamed, in order, and when its
 * calls started. Invented content only. Robolectric only for `org.json`.
 */
@RunWith(RobolectricTestRunner::class)
class RoundTraceTest {

    private fun ev(vararg parts: JSONObject, grounding: Boolean = false): JSONObject {
        val content = JSONObject().put("role", "model").put("parts", JSONArray(parts.toList()))
        val cand = JSONObject().put("content", content)
        if (grounding) cand.put("groundingMetadata", JSONObject().put("webSearchQueries", JSONArray().put("q")))
        return JSONObject().put("candidates", JSONArray().put(cand))
    }

    private fun text(t: String) = JSONObject().put("text", t)
    private fun call(n: String) =
        JSONObject().put("functionCall", JSONObject().put("name", n).put("args", JSONObject()))

    @Test
    fun `a streamed round names each part's kind in order, server-side tool parts and grounding included`() {
        val t = StreamedTurn()
        val search = JSONObject().put("toolType", "GOOGLE_SEARCH")
        t.onEvent(ev(JSONObject().put("toolCall", search).put("thoughtSignature", "s")))
        t.onEvent(ev(JSONObject().put("toolResponse", JSONObject())))
        t.onEvent(ev(text("thinking").put("thought", true)))
        t.onEvent(ev(text("One "), grounding = true))
        t.onEvent(ev(text("two."), grounding = true))
        t.onEvent(ev(call("day")))
        assertEquals("toolCall,toolResponse,thought,grounding,text*2,call", RoundTrace.runs(t.kinds))
    }

    @Test
    fun `no parts at all reads as none`() {
        assertEquals("none", RoundTrace.runs(emptyList()))
    }

    private class Steps(vararg rounds: List<JSONObject>) : GeminiStreamTransport {
        private val queue = ArrayDeque(rounds.toList())
        override suspend fun stream(model: String, body: JSONObject, onEvent: (JSONObject) -> Unit): StreamOutcome {
            queue.removeFirst().forEach(onEvent)
            return StreamOutcome.Ok
        }
    }

    @Test
    fun `the loop reports a tool round at its calls' start and a text round at its end`() = runBlocking {
        var clock = 0L
        val loop = GeminiTextLoop(
            transport = Steps(listOf(ev(call("get_weather"))), listOf(ev(text("Sunny.")))),
            cache = null,
            classify = { AgentResult.Failed },
            isMutating = { _, _ -> false },
            isReadThrough = { _, _ -> false },
            now = { clock += 10; clock },
        )
        val traces = mutableListOf<RoundTrace>()
        val prefix = CascadePrefix("model-x", "Invented.", JSONArray().put(JSONObject().put("name", "get_weather")))
        val contents = JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(text("weather?"))))
        loop.answer(
            prefix, contents, TextToolExecutor { _, _, _ -> JSONObject().put("success", true) },
            object : GeminiTextLoop.Listener {
                override fun onRound(trace: RoundTrace) {
                    traces += trace
                }
            },
        )
        assertEquals(listOf(1, 2), traces.map { it.round })
        assertEquals("call", RoundTrace.runs(traces[0].parts))
        assertTrue("a tool round says when its calls started", traces[0].dispatchMs >= traces[0].endMs)
        assertTrue(traces[0].firstEventMs in 0..traces[0].endMs)
        assertEquals("text", RoundTrace.runs(traces[1].parts))
        assertEquals(-1L, traces[1].dispatchMs)
        assertTrue(traces[1].line().startsWith("llm_round round=2 parts=text first_event_ms="))
    }
}
