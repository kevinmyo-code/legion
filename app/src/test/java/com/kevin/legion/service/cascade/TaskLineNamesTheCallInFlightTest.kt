package com.kevin.legion.service.cascade

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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
 * 12-04 review, B1: the line said while a round's calls work names the call running at that moment,
 * never one the rules refused or one already done. A round with a write runs its calls one at a time
 * ([RoundCalls]); each call is in [CallsInFlight] from the moment its guards let it run until it
 * returns, as the session's tool runner keeps it, and the line is asked for at every millisecond of
 * the round, as the session's loop asks [FillerTiming.taskStep]. Virtual time; made-up calls.
 * Robolectric for org.json.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class TaskLineNamesTheCallInFlightTest {

    /** One call of a round and how long it runs before it returns (a refusal returns at once). */
    private class Timed(val call: ToolFillers.Call, val ms: Long)

    private fun timed(name: String, args: JSONObject, ms: Long) =
        Timed(ToolFillers.Call(name, args, CascadeRules.isWrite(name, args)), ms)

    private val refusedSend = timed("email", JSONObject().put("action", "send").put("draft_id", "d1"), ms = 2)
    private val slowChange = timed(
        "ask_engine", JSONObject().put("question", "move the dentist to Friday").put("intent", "record"), ms = 2_000,
    )
    private val fastAdd = timed(
        "manage_checklist",
        JSONObject().put("action", "add").put("list", "Groceries").put("items", JSONArray(listOf("milk", "eggs"))),
        ms = 10,
    )
    private val slowRead = timed(
        "day", JSONObject().put("action", "read_calendar").put("from", "today").put("to", "today"), ms = 2_000,
    )

    /** What the task line would say at each millisecond of [round] (null: nothing nameable), and the steps. */
    private class Heard(val lines: Map<Long, List<String>?>, val steps: Map<Long, FillerTiming.Step>)

    private fun TestScope.playRound(round: List<Timed>, untilMs: Long): Heard {
        val flight = CallsInFlight()
        val byCall = round.associateBy { it.call }
        val t0 = currentTime
        launch {
            RoundCalls.run(round.map { it.call }, { it.write }) { call ->
                val id = flight.start(call, currentTime - t0)
                try {
                    delay(byCall.getValue(call).ms)
                } finally {
                    flight.end(id)
                }
            }
        }
        runCurrent()
        val lines = mutableMapOf<Long, List<String>?>()
        val steps = mutableMapOf<Long, FillerTiming.Step>()
        for (t in 0..untilMs) {
            val now = flight.now(currentTime - t0)
            lines[t] = now.plan?.lines
            steps[t] = FillerTiming.taskStep(
                FillerTiming.TaskNow(
                    nowMs = t, startAtMs = 0, slow = false, waited = t > 0, sameTurn = true,
                    toolsRunning = now.running, answerStarted = false, played = false,
                    lastFillerEndAtMs = -1_000, holdingSaid = 0, linePlaying = false, nameable = now.plan != null,
                ),
            )
            advanceTimeBy(1)
            runCurrent()
        }
        return Heard(lines, steps)
    }

    private fun planOf(t: Timed): List<String> = ToolFillers.plan(listOf(t.call))!!.lines

    @Test
    fun `a refused send then a slow change - the change is named, the send never`() = runTest {
        assertEquals(listOf("Sending the email."), planOf(refusedSend))
        val heard = playRound(listOf(refusedSend, slowChange), untilMs = 2_100)
        assertTrue(heard.lines.values.none { it?.contains("Sending the email.") == true })
        // The change started when the refusal returned, at 2 ms: it is named once it has itself run 300 ms.
        assertNull(heard.lines[301])
        assertEquals(FillerTiming.Step.WAIT, heard.steps[301])
        assertEquals(planOf(slowChange), heard.lines[302])
        assertEquals(FillerTiming.Step.SAY, heard.steps[302])
        // Once it has returned, nothing is named and the line is dropped.
        assertNull(heard.lines[2_050])
        assertEquals(FillerTiming.Step.DROP, heard.steps[2_050])
    }

    @Test
    fun `a fast add then a slow read - the read is named, the add never`() = runTest {
        val adding = planOf(fastAdd)
        assertEquals(listOf("Adding two to your grocery list."), adding)
        val heard = playRound(listOf(fastAdd, slowRead), untilMs = 2_100)
        assertTrue(heard.lines.values.none { it == adding })
        assertNull(heard.lines[309])
        assertEquals(planOf(slowRead), heard.lines[310])
        assertEquals(FillerTiming.Step.SAY, heard.steps[310])
    }

    @Test
    fun `a call that starts just before the line is asked and is refused just after is never named`() = runTest {
        val slowishAdd = Timed(fastAdd.call, ms = 299)
        val heard = playRound(listOf(slowishAdd, refusedSend), untilMs = 400)
        // At 300 the send is the only call running, 1 ms old: wait, never name it.
        assertEquals(FillerTiming.Step.WAIT, heard.steps[300])
        assertTrue(heard.lines.toString(), heard.lines.values.all { it == null })
        assertFalse(heard.steps.values.any { it == FillerTiming.Step.SAY })
    }

    @Test
    fun `a slow engine call that ended before the line was asked is never named, even on the first ask`() {
        // The session's line is the set's own plan, never the round's (review F1): nothing runs, nothing named.
        val flight = CallsInFlight()
        val slow = ToolFillers.Call("web_search", JSONObject(), write = false, kind = ToolFillers.KIND_SLOW)
        flight.start(slow, atMs = 0)
        flight.endEngine("web_search")
        val now = flight.now(5)
        assertNull(now.plan)
        fun ask(waited: Boolean) = FillerTiming.taskStep(
            FillerTiming.TaskNow(
                nowMs = 5, startAtMs = 0, slow = true, waited = waited, sameTurn = true,
                toolsRunning = now.running, answerStarted = false, played = false,
                lastFillerEndAtMs = -1_000, holdingSaid = 0, linePlaying = false, nameable = now.plan != null,
            ),
        )
        assertEquals(FillerTiming.Step.WAIT, ask(waited = false))
        assertEquals(FillerTiming.Step.DROP, ask(waited = true))
    }

    @Test
    fun `a queued line is still true only while a call it names runs`() {
        val flight = CallsInFlight()
        val key = ToolFillers.plan(listOf(slowRead.call))!!.key
        val id = flight.start(slowRead.call, atMs = 0)
        assertTrue(flight.runs(key))
        assertFalse(flight.runs(ToolFillers.plan(listOf(refusedSend.call))!!.key))
        flight.end(id)
        assertFalse("ended: the line it built no longer plays", flight.runs(key))
    }

    @Test
    fun `a slow engine call is named as it starts, and a finished one is gone`() {
        val flight = CallsInFlight()
        val slow = ToolFillers.Call("web_search", JSONObject(), write = false, kind = ToolFillers.KIND_SLOW)
        flight.start(slow, atMs = 1_000)
        assertEquals(ToolFillers.plan(listOf(slow))!!.lines, flight.now(1_000).plan?.lines)
        flight.endEngine("web_search")
        assertFalse(flight.now(1_001).running)
        assertNull(flight.now(1_001).plan)
    }
}
