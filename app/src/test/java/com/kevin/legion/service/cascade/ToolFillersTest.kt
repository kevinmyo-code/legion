@file:Suppress("MaxLineLength") // test fixtures and assertions read best on one line

package com.kevin.legion.service.cascade

import com.kevin.legion.service.LiveToolbox
import com.kevin.legion.testutil.MainSource
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** [ToolFillers]: the holding line says which tool started, never an outcome. Robolectric for org.json and the surface. */
@RunWith(RobolectricTestRunner::class)
class ToolFillersTest {
    private fun call(name: String, vararg kv: Pair<String, String>, write: Boolean = false) =
        ToolFillers.Call(name, JSONObject().apply { kv.forEach { (k, v) -> put(k, v) } }, write)

    @Test
    fun `every tool the model can call has a line or is deliberately silent`() {
        val decls = CascadeRules.declarations(LiveToolbox.declarations())
        val names = (0 until decls.length()).map { decls.getJSONObject(it).getString("name") }
        assertTrue(names.size > 10)
        val mapped = ToolFillers.LINES.keys.map { it.substringBefore(':') }.toSet()
        for (n in names) {
            // Against the explicit lists, never the fallback: a new tool must be a decision.
            assertTrue("$n has no line and is not listed generic or silent", n in mapped || n in ToolFillers.GENERIC_TOOLS || n in ToolFillers.SILENT)
            if (n in ToolFillers.SILENT) assertNull(n, ToolFillers.keyOf(n, JSONObject()))
        }
        assertTrue(ToolFillers.GENERIC_TOOLS.none { it in mapped })
        // The specialists and the reads with a network hop have their own words, not the generic ones.
        for (n in listOf("ask", "look_up", "day", "ask_engine")) {
            if (n in names) assertTrue(n, n in ToolFillers.LINES)
        }
        println("TOOL_FILLER_NAMES ${names.sorted().joinToString(",")}")
    }

    /**
     * Every tool the engine may run on its own side, by the name its `working` event carries: the
     * `tools: engine:` list of every agent spec (every `.yaml` under `server/agents/specs/`, the
     * generalist and each specialist). Read from the engine's files, so a tool added there fails here
     * until it is mapped.
     */
    private fun engineToolNames(): Set<String> {
        var dir: java.io.File? = java.io.File("").absoluteFile
        var specs: java.io.File? = null
        while (dir != null && specs == null) {
            specs = java.io.File(dir, "server/agents/specs").takeIf { it.isDirectory }
            dir = dir.parentFile
        }
        val files = checkNotNull(specs) { "server/agents/specs not found" }
            .listFiles { f -> f.name.endsWith(".yaml") }!!
        assertTrue(files.any { it.name == "generalist.yaml" })
        return files.flatMap { f ->
            val lines = f.readLines()
            val start = lines.indexOfFirst { it == "tools:" }
            val engine = lines.drop(start + 1).dropWhile { it.trim() != "engine:" }.drop(1)
            engine.takeWhile { it.isBlank() || it.trimStart().startsWith("-") || it.trimStart().startsWith("#") }
                .filter { it.trimStart().startsWith("- ") }
                .map { it.trim().removePrefix("- ").trim() }
        }.toSet()
    }

    @Test
    fun `every tool the engine can run has its own lines, or is listed generic or silent`() {
        val names = engineToolNames()
        // The generalist alone carries over ninety: a parse that found a handful is a broken parse.
        assertTrue(names.size.toString(), names.size > 80)
        val ticket = listOf("list_events", "read_records", "web_search", "safe_to_spend", "next_service")
        assertTrue(names.containsAll(ticket))
        for (n in names) {
            val decided = n in ToolFillers.LINES || n in ToolFillers.GENERIC_TOOLS || n in ToolFillers.SILENT
            assertTrue("$n has no line and is not listed generic or silent", decided)
        }
        // The ticket's five (#521): each has its own words now, not "Working on it."
        for (n in ticket) {
            val plan = ToolFillers.plan(listOf(ToolFillers.Call(n, JSONObject(), false, "local")))!!
            assertEquals(n, ToolFillers.LINES[n], plan.lines)
        }
        val generic = names.count { it in ToolFillers.GENERIC_TOOLS }
        println("ENGINE_TOOL_FILLERS mapped=${names.count { it in ToolFillers.LINES }} generic=$generic")
    }

    @Test
    fun `each tool has three or four lines`() {
        for ((key, lines) in ToolFillers.LINES) {
            assertTrue("$key: ${lines.size}", lines.size in 3..4)
            assertEquals(key, lines.size, lines.distinct().size)
        }
    }

    @Test
    fun `an engine tool is said at its start only when the engine calls it slow`() {
        fun plan(name: String, kind: String) =
            ToolFillers.plan(listOf(ToolFillers.Call(name, JSONObject(), kind == ToolFillers.KIND_WRITE, kind)))!!
        assertTrue(plan("web_search", ToolFillers.KIND_SLOW).slow)
        // Local reads and writes: late, and only while still running (the phone's FAST_DELAY_MS rule).
        assertFalse(plan("list_events", "local").slow)
        assertFalse(plan("add_event", ToolFillers.KIND_WRITE).slow)
        assertEquals(ToolFillers.GENERIC, plan("add_event", ToolFillers.KIND_WRITE).lines)
        assertFalse(plan("day", "local").slow)
    }

    @Test
    fun `a phone tool is never said at its start, so an instant one is never said at all`() {
        // 12-04: "what time is it" (day get_current_time, 3 to 6 ms) was told "Checking your day." because
        // `day` was slow by name. A phone tool's line waits FAST_DELAY_MS and plays only if it still runs.
        for (c in listOf(
            call("day", "action" to "get_current_time"),
            call("day", "action" to "read_calendar"),
            call("look_up", "domain" to "ask_mail"),
            call("ask", "domain" to "ask_fleet"),
        )) {
            val p = ToolFillers.plan(listOf(c))!!
            assertFalse(c.name, p.slow)
            fun due(running: Boolean) =
                ToolFillers.stillDue(p.slow, sameTurn = true, toolsRunning = running, answerStarted = false, false)
            assertFalse(c.name, due(running = false))
            assertTrue(c.name, due(running = true))
        }
    }

    @Test
    fun `the line names the domain or action that started`() {
        assertEquals("ask:ask_fleet", ToolFillers.plan(listOf(call("ask", "domain" to "ask_fleet")))!!.key)
        assertEquals("look_up:ask_mail", ToolFillers.plan(listOf(call("look_up", "domain" to "ask_mail")))!!.key)
        assertEquals("day:read_calendar", ToolFillers.plan(listOf(call("day", "action" to "read_calendar")))!!.key)
        assertEquals("ask", ToolFillers.plan(listOf(call("ask", "domain" to "ask_new_thing")))!!.key)
        assertEquals(ToolFillers.GENERIC, ToolFillers.plan(listOf(call("control_music", "action" to "play")))!!.lines)
        assertNull(ToolFillers.plan(listOf(call("end_conversation"))))
    }

    @Test
    fun `an engine-slow read is said at once and wins over a local call in the same round, a write never is`() {
        val slow = ToolFillers.Call("web_search", JSONObject(), write = false, kind = ToolFillers.KIND_SLOW)
        val p = ToolFillers.plan(listOf(call("phone", "action" to "volume"), slow))!!
        assertEquals("web_search", p.key)
        assertTrue(p.slow)
        assertFalse(ToolFillers.plan(listOf(call("car", "action" to "set_odometer", write = true)))!!.slow)
        assertFalse(ToolFillers.plan(listOf(call("day", "action" to "complete_task", write = true)))!!.slow)
        assertFalse(ToolFillers.plan(listOf(call("records")))!!.slow)
        // 12-04 review, finding 1: a 300 to 900 ms call never named itself at 700.
        assertEquals(300L, ToolFillers.FAST_DELAY_MS)
    }

    @Test
    fun `never the same line twice running`() {
        val lines = ToolFillers.LINES.getValue("ask:ask_fleet")
        var last: String? = null
        repeat(10) { i ->
            val next = ToolFillers.pick(lines, last, i)
            assertNotEquals(last, next)
            last = next
        }
        assertEquals("only", ToolFillers.pick(listOf("only"), "only", 3))
    }

    @Test
    fun `no line claims an outcome, each is short and kept in memory`() {
        val outcome = Regex("""(?i)\b(done|set|sent|saved|added|cleared|booked|found|fine|ok|ready)\b""")
        assertTrue("the check itself works", outcome.containsMatchIn("Timer set."))
        for (line in ToolFillers.ALL) {
            assertFalse(line, outcome.containsMatchIn(line))
            assertTrue(line, line.split(' ').size <= 6 && line.length <= 36)
            assertTrue(line, line in ScriptedLines.KEEP)
        }
    }

    @Test
    fun `a tool line not in memory yet is fetched while a generic line in memory is said, never silence`() {
        val plan = ToolFillers.plan(listOf(ToolFillers.Call("day", JSONObject().put("action", "read_calendar"), false)))!!
        val own = plan.lines
        // After a voice change: only the generic lines (warmed at open) are in memory.
        val cold = ToolFillers.choose(plan, null, 0) { it in ToolFillers.GENERIC }
        assertTrue(cold.say in ToolFillers.GENERIC)
        assertTrue(cold.fetch in own)
        // Next time the tool's own line is in memory: it is said, nothing fetched.
        val warm = ToolFillers.choose(plan, null, 0) { true }
        assertTrue(warm.say in own)
        assertNull(warm.fetch)
        // Nothing in memory at all: nothing said, the own line fetched.
        val none = ToolFillers.choose(plan, null, 0) { false }
        assertNull(none.say)
        assertTrue(none.fetch in own)
    }

    @Test
    fun `the session says the chosen line, generic or own, and fetches the own one`() {
        val s = MainSource.read(MainSource.CASCADE_SESSION)
        val body = s.substring(s.indexOf("private fun sayToolFiller("), s.indexOf("private fun newSpeaker("))
        assertTrue(body.contains("ToolFillers.choose("))
        assertTrue(body.contains("choice.fetch?.let { tts?.warm("))
        assertTrue(body.contains("reply.filler(line, unheard)"))
        // #521 T1: the bench's task line, with the turn's first tool and the said line's key.
        assertTrue(body.contains("\"filler kind=task at_ms="))
        assertTrue(body.contains("facts?.toolFields() ?: TurnFacts.NO_TOOL"))
        assertTrue(body.contains("line_key="))
    }
}
