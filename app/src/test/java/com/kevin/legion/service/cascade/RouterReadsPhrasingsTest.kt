package com.kevin.legion.service.cascade

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.time.LocalDate
import java.time.LocalTime

/**
 * Every sentence in `shared/router-reads/phrasings.txt` through [RouterReads.pick]: the read it runs,
 * or none. The engine's test runs the same file through its own router (`test_router_reads_phrasings.py`),
 * so the two copies cannot drift apart silently. Invented words only; Robolectric only for `org.json`.
 */
@RunWith(RobolectricTestRunner::class)
class RouterReadsPhrasingsTest {

    private class Row(val line: Int, val said: String, val expected: String, val flags: Map<String, String>)

    private fun file(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val candidate = File(dir, PATH)
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("$PATH not found above ${System.getProperty("user.dir")}")
    }

    private val lines by lazy { file().readLines() }

    private val today: LocalDate by lazy {
        LocalDate.parse(lines.first { it.startsWith(TODAY) }.removePrefix(TODAY).trim().substringBefore(' '))
    }

    /** The companion's name every row is said to (`AssistantIdentity.name` on the phone). */
    private val companion: String by lazy { lines.first { it.startsWith(COMPANION) }.removePrefix(COMPANION).trim() }

    private val rows: List<Row> by lazy {
        lines.withIndex().filter { (_, l) -> l.isNotBlank() && !l.trimStart().startsWith("#") }.map { (i, l) ->
            val cols = l.split("|").map { it.trim() }
            Row(i + 1, cols[0], cols[1], cols.drop(2).associate { it.substringBefore('=') to it.substringAfter('=') })
        }
    }

    /** What [pick] reads for [row], in the file's own words. */
    private fun read(row: Row): String {
        val previous = row.flags["prev"]?.split(",")?.filter { it.isNotEmpty() }.orEmpty()
        val at = row.flags["at"]?.let(LocalTime::parse) ?: LocalTime.NOON
        val r = RouterReads.pick(row.said, today, previous, at, companion)
        val from = r?.args?.optString("from")
        val to = r?.args?.optString("to")
        return when {
            r == null -> "none"
            r.args.optString("action") != RouterReads.CALENDAR -> listOfNotNull(r.rule, r.slot).joinToString(" ")
            from == to -> "${r.rule} $from"
            else -> "${r.rule} $from..$to"
        }
    }

    @Test
    fun `every sentence runs exactly the read the file says, or none`() {
        val wrong = rows.mapNotNull { row ->
            val got = read(row)
            if (got == row.expected) null else "line ${row.line}: \"${row.said}\" wants ${row.expected}, got $got"
        }
        assertEquals(wrong.joinToString("\n"), 0, wrong.size)
    }

    @Test
    fun `the file is whole - enough rows, reads and nones, and known flags only`() {
        assertTrue(rows.size >= MIN_ROWS)
        assertTrue(rows.count { it.expected == "none" } > rows.size / 2)
        val rules = rows.map { it.expected.substringBefore(' ') }.toSet()
        assertEquals(RULES, rules)
        assertTrue(rows.all { it.flags.keys.all { k -> k in setOf("prev", "at", "engine") } })
    }

    companion object {
        private const val PATH = "shared/router-reads/phrasings.txt"
        private const val TODAY = "# today:"
        private const val COMPANION = "# companion:"
        private const val MIN_ROWS = 200

        /** Every rule the file names; `test_router_reads_phrasings.py` keeps the same set. */
        val RULES = setOf(
            "none", "day", "window", "due", "follow_up", "todo", "reminders", "groceries", "list", "brief",
            "memories", "recall", "last_bought", "budget_names", "balance", "left", "spend", "budget",
        )
    }
}
