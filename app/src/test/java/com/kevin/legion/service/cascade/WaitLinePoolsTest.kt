package com.kevin.legion.service.cascade

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [WaitLinePools] (#521, Kevin's picks 12-04): which pool a wait line comes from. Made-up words and
 * hours; every pool's lines are pinned to `lines.json` by `FixedLinesTest`.
 */
class WaitLinePoolsTest {

    @Test
    fun `no wait line names a subject`() {
        // Review r2: a subject guessed from his words before a tool ran was wrong too often; only a
        // started tool's own task line names one (ToolFillers).
        val subject = Regex("""\b(calendar|schedule|week|car|truck|accounts?|numbers|money|bank|web|search)\b""")
        for (line in WaitLinePools.ALL) assertNull(line, subject.find(line.lowercase()))
    }

    @Test
    fun `a night runs from ten to five and is named by its evening`() {
        val dec3 = java.time.LocalDate.of(2026, 12, 3)
        assertEquals(dec3, WaitLinePools.nightOf(dec3.atTime(22, 0)))
        assertEquals(dec3, WaitLinePools.nightOf(dec3.plusDays(1).atTime(0, 30)))
        assertEquals(dec3, WaitLinePools.nightOf(dec3.plusDays(1).atTime(4, 59)))
        assertNull(WaitLinePools.nightOf(dec3.atTime(21, 59)))
        assertNull(WaitLinePools.nightOf(dec3.plusDays(1).atTime(5, 0)))
    }

    @Test
    fun `again only when he spoke late the night before`() {
        val dec3 = java.time.LocalDate.of(2026, 12, 3)
        val dec4 = dec3.plusDays(1)
        // Up late on the 3rd, and again after midnight on the night of the 4th.
        assertTrue(WaitLinePools.againTonight(dec4.plusDays(1).atTime(0, 30), listOf(dec3)))
        assertTrue(WaitLinePools.againTonight(dec4.atTime(23, 0), listOf(dec3, dec4)))
        // The same night, a night skipped, nothing on record, or not late at all: no "again".
        assertFalse(WaitLinePools.againTonight(dec4.atTime(1, 0), listOf(dec3)))
        assertFalse(WaitLinePools.againTonight(dec4.plusDays(1).atTime(23, 0), listOf(dec3)))
        assertFalse(WaitLinePools.againTonight(dec4.atTime(23, 0), emptyList()))
        assertFalse(WaitLinePools.againTonight(dec4.atTime(15, 0), listOf(dec3)))
        // The pool says "again" only when told.
        val late = { again: Boolean ->
            WaitLinePools.pools(0, tod = WaitLinePools.LATE, again = again)[0].lines
        }
        assertTrue(late(true).containsAll(WaitLinePools.AGAIN))
        assertTrue(late(false).none { it in WaitLinePools.AGAIN })
        assertTrue(late(false).isNotEmpty())
    }

    @Test
    fun `no wait line echoes one already said this turn`() = runBlocking {
        assertTrue(WaitFillers.nearDuplicate("Bear with me.", "Bear with me a second."))
        assertTrue(WaitFillers.nearDuplicate("Checking your calendar.", "Still checking."))
        assertTrue(WaitFillers.nearDuplicate("Give me a moment.", "One moment more."))
        assertFalse(WaitFillers.nearDuplicate("Hold on.", "Just thinking."))
        assertFalse(WaitFillers.nearDuplicate("Mm.", "Still on it."))
        val said = setOf("Mm.", "Checking your calendar.", "Bear with me.")
        repeat(20) { index ->
            val c = WaitFillers.choose(RecentLines(1), said, index, { _, _ -> true }) { _, _ -> 800L }!!
            assertTrue(c.line, said.none { WaitFillers.nearDuplicate(it, c.line) })
        }
        // Nothing else left: an echo beats silence.
        val only = listOf("Bear with me a second.")
        assertEquals(
            only.single(),
            WaitFillers.choose(RecentLines(1), said, 0, { _, _ -> true }, lines = only) { _, _ -> 800L }!!.line,
        )
    }

    @Test
    fun `the hour picks the time of day on the phone's clock`() {
        assertEquals(WaitLinePools.LATE, WaitLinePools.period(4))
        assertEquals(WaitLinePools.MORNING, WaitLinePools.period(5))
        assertEquals(WaitLinePools.MORNING, WaitLinePools.period(11))
        assertEquals(WaitLinePools.AFTERNOON, WaitLinePools.period(12))
        assertEquals(WaitLinePools.EVENING, WaitLinePools.period(17))
        assertEquals(WaitLinePools.LATE, WaitLinePools.period(22))
        assertEquals(WaitLinePools.LATE, WaitLinePools.period(0))
    }

    @Test
    fun `a time-of-day line at most one waiting turn in three, never on a quick reply or with the switch off`() {
        val words = "what's the weather like tomorrow"
        assertTrue(WaitLinePools.todDue(on = true, words = words, sinceLast = WaitLinePools.TOD_EVERY))
        assertTrue(WaitLinePools.todDue(on = true, words = words, sinceLast = 2))
        assertFalse("never two running", WaitLinePools.todDue(on = true, words = words, sinceLast = 0))
        assertFalse(WaitLinePools.todDue(on = true, words = words, sinceLast = 1))
        assertFalse("off in Settings", WaitLinePools.todDue(on = false, words = words, sinceLast = 9))
        assertFalse("a quick reply", WaitLinePools.todDue(on = true, words = "yes please", sinceLast = 9))
        // Fourteen waiting turns: no two running, and at most one in three.
        var since = WaitLinePools.TOD_EVERY
        val got = (0 until 14).map {
            val due = WaitLinePools.todDue(true, words, since)
            since = if (due) 0 else since + 1
            due
        }
        assertTrue(got.zipWithNext().none { (a, b) -> a && b })
        assertEquals(5, got.count { it })
    }

    @Test
    fun `the first wait line tries time of day, then neutral, and later ones long and neutral`() {
        val first = WaitLinePools.pools(0, tod = WaitLinePools.LATE, again = true)
        assertEquals(listOf(WaitLinePools.Pool.TOD, WaitLinePools.Pool.NEUTRAL), first.map { it.pool })
        assertEquals(WaitLinePools.TOD.getValue(WaitLinePools.LATE), first[0].lines)
        val noTod = WaitLinePools.pools(0, tod = null, again = false)
        assertEquals(listOf(WaitLinePools.Pool.NEUTRAL), noTod.map { it.pool })
        val later = WaitLinePools.pools(1, tod = WaitLinePools.LATE, again = true)
        assertEquals(listOf(WaitLinePools.Pool.LATER), later.map { it.pool })
        assertEquals(WaitLinePools.LONG + WaitFillers.LINES, later[0].lines)
        assertTrue(first[0].flavour && !first[1].flavour && !later[0].flavour)
    }

    @Test
    fun `a one-take line is chosen from its only take, and a pool with nothing in hand falls through`() = runBlocking {
        val tod = WaitLinePools.TOD.getValue(WaitLinePools.MORNING)
        // Only take 0 shipped for a time-of-day line.
        val inHand = { line: String, take: Int -> take == 0 && line in tod }
        val chosen = WaitFillers.choose(RecentLines(1), emptySet(), 3, inHand, lines = tod) { _, _ -> 900L }!!
        assertTrue(chosen.line in tod)
        assertEquals(0, chosen.take)
        // A voice without the shipped clips (the laptop's) has none: the session moves on to neutral.
        assertNull(WaitFillers.choose(RecentLines(1), emptySet(), 0, { _, _ -> false }, lines = tod) { _, _ -> 900L })
    }

    @Test
    fun `over forty waiting turns every neutral and long-wait line is heard`() = runBlocking {
        val recent = RecentLines(WaitFillers.ROTATION)
        val heard = mutableSetOf<String>()
        var index = 0
        repeat(40) { turn ->
            val said = mutableSetOf<String>()
            repeat(1 + turn % 3) { n ->
                val pool = WaitLinePools.pools(n, tod = null, again = false).single()
                val c = WaitFillers.choose(recent, said, index++, { _, _ -> true }, lines = pool.lines) { _, _ ->
                    800L
                }!!
                said += c.line
                recent.add(c.line)
                heard += c.line
            }
        }
        assertEquals((WaitFillers.LINES + WaitLinePools.LONG).toSet(), heard)
    }

    @Test
    fun `every wait line is in the log index list once, and none is the dropped apology`() {
        assertEquals(WaitLinePools.ALL.size, WaitLinePools.ALL.toSet().size)
        assertTrue(WaitLinePools.ALL.containsAll(WaitFillers.LINES + WaitLinePools.LONG))
        // Kevin, 12-04: the "Sorry" long-wait line was dropped; the others kept.
        assertTrue(WaitLinePools.ALL.none { it.startsWith("Sorry") })
    }
}
