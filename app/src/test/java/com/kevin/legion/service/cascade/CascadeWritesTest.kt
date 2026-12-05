@file:Suppress("MaxLineLength") // invented JSON results read best on one line

package com.kevin.legion.service.cascade

import com.kevin.legion.service.LiveToolbox
import com.kevin.legion.service.tools.day.ChecklistAdds
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        writeCalled = ActOnce.acts(name, args), bargeIn = bargeIn,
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
            // Review r3 (d): the engine router asked only to read is no action, though no read list names it.
            "ask_engine" to call("question" to "invented"),
            "ask_engine" to call("question" to "invented", "intent" to "ask"),
        )
        for ((name, args) in reads) {
            for (bargeIn in listOf(true, false)) {
                assertEquals("$name $args", CascadeRules.NewSpeech.MERGE, newSpeech(name, args, bargeIn))
            }
        }
    }

    @Test
    fun `a router asked to record claims its turn as a write does`() {
        for ((name, args) in listOf(
            "ask_engine" to call("question" to "invented", "intent" to "record"),
            "ask" to call("domain" to "ask_fleet", "question" to "invented", "intent" to "record"),
        )) {
            assertEquals("$name $args", CascadeRules.NewSpeech.INTERRUPT, newSpeech(name, args, bargeIn = true))
            assertEquals("$name $args", CascadeRules.NewSpeech.NONE, newSpeech(name, args, bargeIn = false))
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
        assertEquals(ActOnce.Outcome.DONE, ActOnce.outcome("control_music", next, ok))
        assertEquals(ActOnce.Outcome.DONE, ActOnce.outcome("clock", call("action" to "timer_start"), ok))
        assertEquals("not done, not recorded", ActOnce.Outcome.NOTHING, ActOnce.outcome("control_music", next, failed))
        val read = call("action" to "read_calendar", "from" to "today")
        assertEquals("a read is never an action done", ActOnce.Outcome.NOTHING, ActOnce.outcome("day", read, ok))
        val add = call("action" to "add", "list" to "invented", "text" to "invented")
        assertEquals(ActOnce.Outcome.DONE, ActOnce.outcome("manage_checklist", add, ok))
        assertEquals("(Interrupted. Already done and confirmed: control_music.)", cutRecord("control_music", next, ok))
        // A router's write says so; a goal set again says nothing changed.
        val record = call("domain" to "ask_body", "question" to "invented", "intent" to "record")
        assertEquals(ActOnce.Outcome.DONE, ActOnce.outcome("ask", record, result(true, "changed" to true)))
        val goal = call("aspect" to "body", "statement" to "invented")
        assertEquals(ActOnce.Outcome.DONE, ActOnce.outcome("set_goal", goal, ok))
        assertEquals(ActOnce.Outcome.NOTHING, ActOnce.outcome("set_goal", goal, result(true, "changed" to false)))
    }

    // Review r1 of 1b82c541 (B1): "delete all the dead plants" then "...on the balcony" was recorded as
    // done when the delete only counted. A result that changed nothing yet is never "done"; its turn is
    // still claimed, so his next words are never merged with it.
    @Test
    fun `a call whose result changed nothing yet is claimed but never recorded as done`() {
        val count = result(true, "committed" to false, "matchedCount" to 4, "message" to "Nothing deleted yet.")
        val draft = result(true, "committed" to false, "draftToken" to "t1")
        val plants = call("action" to "delete_record", "aspectName" to "Plants", "recordTypeName" to "Plant")
        val rows = listOf(
            Triple("records", plants, count),
            Triple("records", call("action" to "create_aspect", "description" to "invented"), draft),
            Triple("records", call("action" to "update_aspect", "aspectName" to "Plants"), draft),
            Triple("records", call("action" to "aspect_clerk"), result(true, "message" to "Done: 2 rows.")),
            // A router asked to record whose answer says nothing changed (one asked only to read claims nothing).
            Triple("ask_engine", call("question" to "invented", "intent" to "record"), result(true, "message" to "x")),
            Triple("browser", call("action" to "click"), result(false, "needs_confirmation" to true)),
            Triple("place_call", call("contact" to "invented"), result(false, "message" to "Say this back first.")),
            Triple("place", call("action" to "tag_place"), result(false, "needsConfirmation" to true)),
            Triple("clear_codes", call(), result(true, "needsConfirmation" to true)),
            Triple("email", call("action" to "draft"), result(true, "draft_id" to "d1", "sent" to false)),
            Triple("email", call("action" to "open"), result(true, "sent" to false)),
            Triple("claude_session", call("action" to "idea"), result(true, "saved" to false)),
            Triple("manage_checklist", call("action" to "add"), result(false, "needs_answer" to true)),
        )
        for ((name, args, response) in rows) {
            assertEquals("$name $args", ActOnce.Outcome.NOTHING, ActOnce.outcome(name, args, response))
            assertNull("$name $args: no done note", cutRecord(name, args, response))
            assertEquals("$name $args, barge-in on", CascadeRules.NewSpeech.INTERRUPT, newSpeech(name, args, true))
            assertEquals("$name $args, barge-in off", CascadeRules.NewSpeech.NONE, newSpeech(name, args, false))
        }
    }

    // Review r2 of 71a69328 (B1): "add milk, eggs and that to groceries" put two lines in and asked
    // about the third. The result asks him something, yet the lines went in: its turn is claimed, never
    // merged, and its record says done, so "I mean bread" before the reply is audible adds nothing again.
    @Test
    fun `a list add that put lines in and asks about one more is recorded as done`() {
        val add = call("action" to "add", "list" to "Groceries", "text" to "invented")
        val that = ChecklistAdds.NotAdded("that", ChecklistAdds.NAMES_NOTHING, asks = true)
        val milkAndEggs = listOf<ChecklistAdds.Outcome>(ChecklistAdds.Added("milk"), ChecklistAdds.Added("eggs"))
        val some = ChecklistAdds.result("Groceries", milkAndEggs + that)
        assertTrue(some.getBoolean("success"))
        assertEquals(2, some.getInt("added_count"))
        assertTrue(some.getBoolean("needs_answer"))
        assertEquals(ActOnce.Outcome.DONE, ActOnce.outcome("manage_checklist", add, some))
        val invented = result(true, "added_count" to 2, "needs_answer" to true)
        assertEquals(ActOnce.Outcome.DONE, ActOnce.outcome("manage_checklist", add, invented))
        // His next words while it ran: the turn is cut, never merged, and the cut turn carries the done note.
        assertEquals(CascadeRules.NewSpeech.INTERRUPT, newSpeech("manage_checklist", add, bargeIn = true))
        assertEquals(CascadeRules.NewSpeech.NONE, newSpeech("manage_checklist", add, bargeIn = false))
        val note = cutRecord("manage_checklist", add, some)
        assertEquals("(Interrupted. Already done and confirmed: manage_checklist.)", note)
    }

    // Review r1 of 1b82c541 (N1): a skip sent with no read-back, or a call that timed out, may have run.
    // The next model is told so, in words that neither claim it nor send it again unasked.
    @Test
    fun `a call sent with no word back is recorded as sent, not confirmed`() {
        val next = call("action" to "next")
        val unread = JSONObject().put("success", false).put("dispatched", true)
            .put("message", "I sent the skip, and the player reported nothing back, so I can't say whether it took.")
        val timedOut = JSONObject().put("success", false).put("message", "That took too long and timed out.")
            .put(ActOnce.TIMED_OUT, true)
        val add = call("action" to "add", "list" to "invented", "text" to "invented")
        for ((name, args, response) in listOf(
            Triple("control_music", next, unread),
            Triple("clock", call("action" to "timer_start"), timedOut),
            Triple("manage_checklist", add, timedOut),
        )) {
            assertEquals("$name $args", ActOnce.Outcome.SENT, ActOnce.outcome(name, args, response))
            val note = checkNotNull(cutRecord(name, args, response))
            assertEquals("(Interrupted. Sent, not confirmed: $name. ${ActOnce.SENT_RULE})", note)
            assertFalse(note, note.contains("done", ignoreCase = true))
            assertFalse(note, note.replace("not confirmed", "").contains("confirmed"))
        }
        // A read that timed out is nothing to record; a confirmed skip is done.
        val read = call("action" to "read_calendar", "from" to "today")
        assertEquals(ActOnce.Outcome.NOTHING, ActOnce.outcome("day", read, timedOut))
        // Review r2 of 71a69328: a router asked only to read sent nothing to repeat, so its timeout is
        // no "sent" note; the next model simply asks again. Asked to record, it may have written.
        for (engineRead in listOf(call("question" to "invented"), call("question" to "invented", "intent" to "ask"))) {
            assertEquals("$engineRead", ActOnce.Outcome.NOTHING, ActOnce.outcome("ask_engine", engineRead, timedOut))
            assertNull("$engineRead", cutRecord("ask_engine", engineRead, timedOut))
        }
        val engineWrite = call("question" to "invented", "intent" to "record")
        assertEquals(ActOnce.Outcome.SENT, ActOnce.outcome("ask_engine", engineWrite, timedOut))
        val fleetRead = call("domain" to "ask_fleet", "question" to "invented", "intent" to "ask")
        assertEquals(ActOnce.Outcome.NOTHING, ActOnce.outcome("ask", fleetRead, timedOut))
        val fleetWrite = call("domain" to "ask_fleet", "question" to "invented", "intent" to "record")
        assertEquals(ActOnce.Outcome.SENT, ActOnce.outcome("ask", fleetWrite, timedOut))
        val confirmed = JSONObject().put("success", true).put("dispatched", true)
        assertEquals(ActOnce.Outcome.DONE, ActOnce.outcome("control_music", next, confirmed))
        assertEquals(
            "(Interrupted. Already done and confirmed: clock. Sent, not confirmed: control_music. " +
                "${ActOnce.SENT_RULE})",
            ActOnce.cutNote(listOf("clock", "clock"), listOf("control_music")),
        )
        assertNull(ActOnce.cutNote(emptyList(), emptyList()))
    }

    private fun result(success: Boolean, vararg kv: Pair<String, Any>) =
        JSONObject().put("success", success).apply { kv.forEach { (k, v) -> put(k, v) } }

    /** The cut turn's note as the session's record makes it: the call's outcome, then [ActOnce.cutNote]. */
    private fun cutRecord(name: String, args: JSONObject, response: JSONObject): String? {
        val outcome = ActOnce.outcome(name, args, response)
        return ActOnce.cutNote(
            listOfNotNull(name.takeIf { outcome == ActOnce.Outcome.DONE }),
            listOfNotNull(name.takeIf { outcome == ActOnce.Outcome.SENT }),
        )
    }

    private companion object {
        /** Writes said as "That change went through.": no phrase fits them yet (reviewed 2026-11-19). */
        val GENERIC_WRITES = listOf<String>()
    }
}
