@file:Suppress("MaxLineLength") // invented JSON results read best on one line

package com.kevin.legion.service.cascade

import com.kevin.legion.service.LiveToolbox
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * [CascadeRules.isWrite]: the cascade judges a call by the tool it stands for (voice quick wins,
 * 2026-11-16). Before, an action tool's write (`day` complete_task) never counted as one, so an
 * interrupted turn's "already done" note could miss it. Robolectric only for the toolbox's statics.
 */
@RunWith(RobolectricTestRunner::class)
class CascadeWritesTest {

    private fun call(vararg kv: Pair<String, String>) = JSONObject().apply { kv.forEach { (k, v) -> put(k, v) } }

    @Test
    fun `an action tool's write counts as a write, its reads do not`() {
        assertTrue(CascadeRules.isWrite("day", call("action" to "complete_task", "title" to "invented")))
        assertFalse(CascadeRules.isWrite("day", call("action" to "read_calendar", "from" to "today")))
        assertFalse(CascadeRules.isWrite("day", call("action" to "get_sitrep")))
    }

    @Test
    fun `a base tool keeps its own verdict, and its added read action is a read`() {
        assertTrue(CascadeRules.isWrite("manage_item", call("action" to "add", "text" to "invented")))
        assertFalse(CascadeRules.isWrite("manage_item", call("action" to "read_list")))
        // 2026-11-19: a mixed tool's read action is no write (it was counted done before).
        assertFalse(CascadeRules.isWrite("manage_checklist", call("action" to "read", "list" to "invented")))
        assertTrue(CascadeRules.isWrite("manage_checklist", call("action" to "add", "list" to "invented")))
    }

    @Test
    fun `a router call is a write only when it asks to record`() {
        val ask = call("domain" to "ask_fleet", "question" to "invented", "intent" to "ask")
        assertFalse(CascadeRules.isWrite("ask", ask))
        val record = call("domain" to "ask_fleet", "question" to "invented", "intent" to "record")
        assertTrue(CascadeRules.isWrite("ask", record))
        assertFalse(CascadeRules.isWrite("look_up", call("domain" to "ask_money", "question" to "invented")))
        assertFalse(CascadeRules.isWrite("end_conversation", call()))
    }

    /**
     * 2026-11-19 (review F3): a row per tool and action the surface can call (every declaration as
     * written, before folding: the toolboxes `allDeclarations` leaves out too, and each router with
     * `intent: record`). Every write is PHRASED, GENERIC (listed below on purpose), SILENT (no change
     * he would call done: a read on a writing tool, a screen, a proposal) or a ROUTER (said only on
     * its result's `changed: true`). So a new write is a decision, never a false "done".
     */
    @Test
    fun `every tool and action the surface can call is classified for the done line`() {
        val all = LiveToolbox.sourceDeclarations()
        val rows = sortedMapOf<String, String>()
        for (i in 0 until all.length()) {
            val d = all.getJSONObject(i)
            val name = d.getString("name")
            val props = d.optJSONObject("parameters")?.optJSONObject("properties")
            val actions = props?.optJSONObject("action")?.optJSONArray("enum")
                ?.let { e -> (0 until e.length()).map { e.getString(it) } } ?: listOf("")
            for (action in actions) {
                val args = call("action" to action, "intent" to "record", "question" to "invented")
                if (!CascadeRules.isWrite(name, args)) continue
                val ok = JSONObject().put("success", true).put("vehicle", "x").put("title", "x").put("to", "x").put("list", "x")
                val f = ScriptedLines.writeFact(name, action, ok, ok = true)
                val row = if (action.isEmpty()) name else "$name/$action"
                rows[row] = when {
                    f.silent -> "SILENT"
                    !f.changed -> "ROUTER"
                    f.phrase != null -> "PHRASED"
                    else -> "GENERIC"
                }
            }
        }
        assertTrue("walked the whole surface (${rows.size} writes)", rows.size > 40)
        assertEquals(GENERIC_WRITES, rows.filterValues { it == "GENERIC" }.keys.toList())
        // The two reads the review found spoken as changes, and a router.
        assertEquals("SILENT", rows["claude_session/check"])
        assertEquals("SILENT", rows["app_update/check"])
        assertEquals("ROUTER", rows["ask_fleet"])
        assertEquals("ROUTER", rows["ask_engine"])
        // The adapter's car (manage_vehicle adapter, surfaced as car adapter_in) is a declared action now.
        assertEquals("PHRASED", rows["manage_vehicle/adapter"])
    }

    @Test
    fun `a router's write is said only when its result says something changed`() {
        val scan = ScriptedLines.writeFact("ask_fleet", "", JSONObject().put("success", true).put("say", "Scanning."), ok = true)
        assertFalse(scan.said)
        val logged = ScriptedLines.writeFact("ask_body", "", JSONObject().put("success", true).put("changed", true), ok = true)
        assertTrue(logged.said)
        assertEquals(ScriptedLines.GENERIC_DONE, ScriptedLines.doneLine(listOf(scan, logged)))
    }

    /**
     * [CascadeRules.newSpeech] as the session asks it when he starts again: his turn running, nothing
     * of its reply audible, one call made, and the turn claimed by the rule the executor claims with.
     */
    private fun newSpeech(name: String, args: JSONObject, bargeIn: Boolean) = CascadeRules.newSpeech(
        turnRunning = true, replyAudible = false, pendingFromUser = true,
        toolsCalled = true, writeCalled = CascadeRules.acts(name, args), bargeIn = bargeIn,
    )

    // Review 12-05 (r3, finding 8): "Next." then "and turn it up" before the reply was audible skipped
    // twice. The model's own skip is no write, so its turn was merged with his next words and the merged
    // turn called it again (the first still ran: a call is never cut). A timer or an alarm the same.
    @Test
    fun `a turn whose model called an action that is no write is never merged with his next words`() {
        val actions = listOf(
            "control_music" to call("action" to "next"),
            "control_music" to call("action" to "pause"),
            "control_music" to call("action" to "volume_up"),
            "clock" to call("action" to "timer_start", "minutes" to "10"),
            "clock" to call("action" to "alarm_set", "time" to "07:00"),
        )
        for ((name, args) in actions) {
            assertFalse("$name $args is no write", CascadeRules.isWrite(name, args))
            assertEquals("$name $args, barge-in on", CascadeRules.NewSpeech.INTERRUPT, newSpeech(name, args, true))
            assertEquals("$name $args, barge-in off", CascadeRules.NewSpeech.NONE, newSpeech(name, args, false))
        }
    }

    @Test
    fun `a turn that only read still merges with his next words`() {
        val reads = listOf(
            "day" to call("action" to "read_calendar", "from" to "today"),
            "manage_checklist" to call("action" to "read", "list" to "invented"),
            "clock" to call("action" to "timer_left"),
            "look_up" to call("domain" to "ask_money", "question" to "invented"),
            "ask" to call("domain" to "ask_fleet", "question" to "invented", "intent" to "ask"),
        )
        for ((name, args) in reads) {
            for (bargeIn in listOf(true, false)) {
                assertEquals("$name $args", CascadeRules.NewSpeech.MERGE, newSpeech(name, args, bargeIn))
            }
        }
    }

    @Test
    fun `a turn that called a write is stopped or finishes as before`() {
        val add = call("action" to "add", "list" to "invented", "text" to "invented")
        assertEquals(CascadeRules.NewSpeech.INTERRUPT, newSpeech("manage_checklist", add, bargeIn = true))
        assertEquals(CascadeRules.NewSpeech.NONE, newSpeech("manage_checklist", add, bargeIn = false))
    }

    // The same finding: a turn cut while its skip ran must tell the next turn's model the skip is done
    // ("Already done and confirmed"), as a cut write's turn does, or that model skips again.
    @Test
    fun `a cut turn records an action that came back done, as it records a write`() {
        val ok = JSONObject().put("success", true)
        val failed = JSONObject().put("success", false).put("message", "Nothing is playing.")
        val next = call("action" to "next")
        assertTrue(CascadeRules.doneForRecord("control_music", next, ok, writeDone = false))
        assertTrue(CascadeRules.doneForRecord("clock", call("action" to "timer_start"), ok, writeDone = false))
        assertFalse("not done, not recorded", CascadeRules.doneForRecord("control_music", next, failed, false))
        val read = call("action" to "read_calendar", "from" to "today")
        assertFalse("a read is never an action done", CascadeRules.doneForRecord("day", read, ok, writeDone = false))
        val add = call("action" to "add", "list" to "invented", "text" to "invented")
        assertTrue(CascadeRules.doneForRecord("manage_checklist", add, ok, writeDone = true))
        assertFalse("as the loop counted it", CascadeRules.doneForRecord("manage_checklist", add, ok, false))
    }

    private companion object {
        /** Writes said as "That change went through.": no phrase fits them yet (reviewed 2026-11-19). */
        val GENERIC_WRITES = listOf<String>()
    }
}
