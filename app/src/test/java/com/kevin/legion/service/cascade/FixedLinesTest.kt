package com.kevin.legion.service.cascade

import com.kevin.legion.ai.ALFRED
import com.kevin.legion.service.Farewells
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The cloud voice's fixed lines have one list (#521 T2a): `assets/fixed_clips/lines.json`. The
 * render script reads it; here the phone's own lists are pinned to it, in its order (the logs name a
 * backchannel or wait line by its index), the manifest's slot, kind and tod are its own, and every
 * line is linted. Robolectric only for `org.json`.
 */
@RunWith(RobolectricTestRunner::class)
class FixedLinesTest {
    private val dir = listOf("src/main/assets/${BundledLines.DIR}", "app/src/main/assets/${BundledLines.DIR}")
        .map(::File).first { it.isDirectory }
    private val rows = JSONObject(File(dir, "lines.json").readText()).getJSONArray("lines")
        .let { a -> (0 until a.length()).map { a.getJSONObject(it) } }

    private fun slot(name: String) = textsWhere("slot", name)

    private fun textsWhere(key: String, value: String) =
        rows.filter { it.getString(key) == value }.map { it.getString("text") }

    @Test
    fun `the phone's lists are the file's, in its order`() {
        assertEquals(Backchannel.LINES, slot("ack"))
        assertEquals(WaitFillers.LINES, slot("wait"))
        assertEquals(WaitLinePools.LONG, slot("long"))
        assertEquals(WaitLinePools.KIND.values.flatten(), slot("kind"))
        assertEquals(WaitLinePools.TOD.values.flatten(), slot("tod"))
        // Each kind and time-of-day line is filed under its own pool's name.
        for ((kind, lines) in WaitLinePools.KIND) assertEquals(lines, textsWhere("kind", kind))
        for ((tod, lines) in WaitLinePools.TOD) assertEquals(lines, textsWhere("tod", tod))
        // The logs' index of a wait line is its place here.
        assertEquals(slot("wait") + slot("long") + slot("kind") + slot("tod"), WaitLinePools.ALL)
        assertEquals(Farewells.SPOKEN, slot("farewell"))
        assertEquals(listOf(ScriptedLines.MISSED), slot("missed"))
        assertEquals(listOf(ScriptedLines.VOICE_LOST), slot("voice_lost"))
        assertEquals("a slot nothing plays", SLOTS, rows.map { it.getString("slot") }.toSet())
        assertEquals("a line listed twice", rows.size, rows.map { it.getString("text") }.distinct().size)
    }

    @Test
    fun `every line names its kind and time of day, and the manifest says the same`() {
        val byText = rows.associateBy { it.getString("text") }
        for (r in rows) {
            for (key in listOf("kind", "tod")) assertTrue("$r $key", TOKEN.matches(r.getString(key)))
        }
        val clips = JSONObject(File(dir, "manifest.json").readText()).getJSONArray("clips")
        for (i in 0 until clips.length()) {
            val c = clips.getJSONObject(i)
            val row = checkNotNull(byText[c.getString("line")]) { "${c.getString("file")} is not a line of the file" }
            for (key in listOf("slot", "kind", "tod")) {
                assertEquals(c.getString("file"), row.getString(key), c.getString(key))
            }
        }
    }

    @Test
    fun `the file is not empty and every line passes the lint`() {
        assertTrue(rows.size >= Backchannel.LINES.size + WaitFillers.LINES.size)
        for (r in rows) {
            val text = r.getString("text")
            assertEquals(text, emptyList<String>(), lint(text))
        }
    }

    @Test
    fun `the lint catches each thing it is for`() {
        val bad = mapOf(
            "Alfred is on it." to "name",
            "Moose here." to "name",
            "Found it." to "outcome",
            "Got it." to "outcome",
            "All done." to "outcome",
            "Timer set." to "outcome",
            "That's sent." to "outcome",
            "Saved." to "outcome",
            "Added." to "outcome",
            "Updated." to "outcome",
            "Booked." to "outcome",
            "Paid." to "outcome",
            "Cancelled." to "outcome",
            "Fixed." to "outcome",
            "Ready." to "outcome",
            "All clear." to "outcome",
            "Nothing there." to "outcome",
            "Two secs, 2 more." to "digits",
            "<sigh> Still on it." to "tag",
            "[laughs] Okay." to "tag",
            "Yes, sir." to "register",
            "Of course, Mr Wayne." to "register",
            "Right away." to "register",
            "Very good." to "register",
            // CLAUDE.md sec 7, compulsion test (c): never his absence, a streak or his use of the app.
            "Been a while." to "absence",
            "Haven't heard from you." to "absence",
            "Back again, then." to "absence",
            "Welcome back." to "absence",
            "Missed you." to "absence",
            "Where have you been?" to "absence",
            "Long time no see." to "absence",
            "Three days running." to "absence",
            "Five days in a row." to "absence",
            "Keep the streak going." to "absence",
            "On the app again." to "absence",
            "Using the app late." to "absence",
            "Glued to your phone." to "absence",
            // Review r1: the evasions a plain list missed.
            "Back so soon." to "absence",
            "Twice today." to "absence",
            "Three times today." to "absence",
            "Can't stay away." to "absence",
            "Can’t stay away." to "absence",
            "It's been ages." to "absence",
        )
        for ((line, why) in bad) assertTrue("$line should fail for $why", lint(line).any { it.startsWith(why) })
        // Word boundaries: the plain acknowledgements pass, and a word inside a word is not the word.
        // Kevin, 12-04: a time-of-day line may remark on him or on the assistant. "Late one again." passes
        // the lint; its "again" is gated in code instead (WaitLinePools.AGAIN: only after a late night before).
        val fine = listOf(
            "Right.", "Alright.", "Mm.", "Settling in.", "Getting there.", "Mister.", "Sire.",
            "Late one again.", "Up late, then.", "Long day.", "Still waking up.", "Back in a moment.",
        )
        for (ok in fine) {
            assertEquals(ok, emptyList<String>(), lint(ok))
        }
    }

    @Test
    fun `every task line passes the lint too`() {
        // The tool lines play before any result, as the fixed lines do (ToolFillers).
        assertTrue(ToolFillers.ALL.size > ToolFillers.GENERIC.size)
        for (text in ToolFillers.ALL) assertEquals(text, emptyList<String>(), lint(text))
    }

    /** Why [raw] may not be a fixed line; empty when it may. A curly apostrophe reads as a straight one. */
    private fun lint(raw: String): List<String> = buildList {
        val text = raw.replace('’', '\'')
        if (NAMES.any { word(it).containsMatchIn(text) }) add("name")
        OUTCOME.find(text)?.let { add("outcome: ${it.value}") }
        if (text.any(Char::isDigit)) add("digits")
        if (TtsTags.hasTag(text) || text.any { it in "[]<>" }) add("tag")
        REGISTER.find(text)?.let { add("register: ${it.value}") }
        ABSENCE.find(text)?.let { add("absence: ${it.value}") }
    }

    private companion object {
        val SLOTS = setOf("ack", "wait", "long", "kind", "tod", "farewell", "missed", "voice_lost")
        val TOKEN = Regex("[a-z_]+")

        /** The companions' names: a fixed clip is said by whichever voice is on. */
        val NAMES = listOf(ALFRED.defaultName, "Moose", "Jarvis", "Legion")

        /** CLAUDE.md sec 7: a filler plays before anything happened, so it names no outcome. */
        val OUTCOME = Regex(
            """\b(found|got|done|sent|set|saved|added|updated|booked|paid|cancell?ed|fixed|ready|""" +
                """all clear|nothing there)\b""",
            RegexOption.IGNORE_CASE,
        )

        fun word(w: String) = Regex("""\b${Regex.escape(w)}\b""", RegexOption.IGNORE_CASE)

        /** The butler register the persona copy steers away from (ADR 0063). */
        val REGISTER = Regex("""\b(sir|mr|right away|very good)\b""", RegexOption.IGNORE_CASE)

        /**
         * CLAUDE.md sec 7, compulsion test (c): a line never references his absence, a streak or his
         * engagement with the app (Kevin, 12-04: a time-of-day line may remark on him, never this).
         * A tripwire, not a proof: a phrasing it has not seen gets through, so a person still reads every
         * new line. A bare "again" passes here; a line that says it is gated in code (WaitLinePools.AGAIN).
         */
        val ABSENCE = Regex(
            """\b(been a while|long time|haven't (heard|seen|talked|spoken)|back again|welcome back|you're back|""" +
                """missed (you|me)|where have you been|been (away|gone|quiet)|streak|in a row|days running|""" +
                """(the|this|your) (app|phone)|back so soon|(twice|three times|again) today|can'?t stay away|""" +
                """(been|it's been) ages|ages since)\b""",
            RegexOption.IGNORE_CASE,
        )
    }
}
