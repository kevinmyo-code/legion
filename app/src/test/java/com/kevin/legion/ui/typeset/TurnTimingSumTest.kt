package com.kevin.legion.ui.typeset

import com.kevin.legion.ui.typeset.BarSpan.Kind.PART
import com.kevin.legion.ui.typeset.BarSpan.Kind.RUNNING
import com.kevin.legion.ui.typeset.BarSpan.Kind.UNKNOWN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

/**
 * The arithmetic under the turn-timing bar: every width is a measured time, the parts tile the bar to
 * the pixel, a part not measured gets no width of its own, and lines give way whole, in order.
 */
class TurnTimingSumTest {

    private val stub: (BarSpan) -> Int = { STUB * it.numbers.size }

    @Test
    fun `a finished turn - five parts whose widths are their times and add up to the bar`() {
        val parts = listOf(360L, 480L, 1_770L, 410L, 80L)
        val spans = barSpans(parts, answerMs = 3_100, live = false)
        assertEquals(parts.mapIndexed { i, ms -> BarSpan(PART, listOf(i + 1), ms) }, spans)
        val widths = spanWidths(spans, runningMs = 0, widthPx = 352, stubPx = stub)
        assertEquals(352, widths.sum())
        // Cumulative rounding: each edge is within a pixel of where its time puts it.
        var ms = 0L
        var x = 0
        parts.forEachIndexed { i, part ->
            ms += part
            x += widths[i]
            assertTrue("edge $i at $x", kotlin.math.abs(x - 352.0 * ms / 3_100) < 1.0)
        }
    }

    @Test
    fun `an unmeasured voice - the parts not measured share one hatched span carrying both numbers`() {
        // No voice means no rest: their time together is the answer less what was measured.
        val spans = barSpans(listOf(360L, 480L, 1_770L, null, null), answerMs = 3_100, live = false)
        assertEquals(BarSpan(UNKNOWN, listOf(4, 5), 490), spans.last())
        val widths = spanWidths(spans, runningMs = 0, widthPx = 310, stubPx = stub)
        assertEquals(310, widths.sum())
        assertEquals(listOf(36, 48, 177, 49), widths)
    }

    @Test
    fun `one part not measured is never given a width by subtraction`() {
        val spans = barSpans(listOf(null, 480L, 1_770L, 410L, 80L), answerMs = 2_740, live = false)
        assertEquals(BarSpan(UNKNOWN, listOf(1), null), spans.first())
        val widths = spanWidths(spans, runningMs = 0, widthPx = 352, stubPx = stub)
        assertEquals(STUB, widths.first())
        assertEquals(352, widths.sum())
    }

    @Test
    fun `a cut turn with no answer - what was measured, and a stub for the rest`() {
        val spans = barSpans(listOf(360L, 480L, null, null, null), answerMs = null, live = false)
        assertEquals(BarSpan(UNKNOWN, listOf(3, 4, 5), null), spans.last())
        val widths = spanWidths(spans, runningMs = 0, widthPx = 352, stubPx = stub)
        assertEquals(STUB * 3, widths.last())
        assertEquals(352, widths.sum())
    }

    @Test
    fun `parts not measured whose time together is too narrow for their numbers get a stub`() {
        val spans = barSpans(listOf(360L, 480L, 1_770L, null, null), answerMs = 2_620, live = false)
        assertEquals(10L, spans.last().ms)
        val widths = spanWidths(spans, runningMs = 0, widthPx = 352, stubPx = stub)
        assertEquals(STUB * 2, widths.last())
    }

    @Test
    fun `live, only the marked parts are drawn, then the time so far, and the bar never fills early`() {
        val spans = barSpans(listOf(360L, null, null, null, null), answerMs = null, live = true)
        assertEquals(listOf(BarSpan(PART, listOf(1), 360), BarSpan(RUNNING, emptyList(), null)), spans)
        // 0.6 s in: the decision's 0.36 s and 0.24 s running, on a 1.5 s floor.
        assertEquals(listOf(84, 56), spanWidths(spans, runningMs = 240, widthPx = 352, stubPx = stub))
        // 3 s in: the bar is the time so far.
        assertEquals(listOf(42, 310), spanWidths(spans, runningMs = 2_640, widthPx = 352, stubPx = stub))
    }

    @Test
    fun `cells pair up where both fit, and the widest pair goes one to a line first`() {
        assertEquals(Pairing(listOf(listOf(0, 1), listOf(2, 3)), 120), pairLines(listOf(120, 200, 100, 190), 352, 10))
        // A long tool name: that pair alone splits; the other keeps its column.
        assertEquals(
            Pairing(listOf(listOf(0, 1), listOf(2), listOf(3)), 100),
            pairLines(listOf(100, 200, 260, 190), 352, 10),
        )
        assertEquals(Pairing(listOf(listOf(0, 1), listOf(2)), 120), pairLines(listOf(120, 200, 300), 352, 10))
        assertEquals(Pairing(listOf(listOf(0), listOf(1)), 0), pairLines(listOf(300, 300), 352, 10))
    }

    @Test
    fun `lines give way whole - earlier turns oldest first, then under thinking, then the legend, never the answer`() {
        val heights = listOf(20, 20, 20, 20, 20, 29, 29)
        val ranks = listOf(LEGEND, LEGEND, STAYS, UNDER_THINKING, UNDER_THINKING, EARLIER, EARLIER)
        assertEquals(emptySet<Int>(), giveWay(heights, ranks, room = 158, note = 20))
        assertEquals(setOf(5), giveWay(heights, ranks, room = 129, note = 20))
        assertEquals(setOf(5, 6), giveWay(heights, ranks, room = 100, note = 20))
        // A part's line goes: the left-out line takes its room, so one more goes to make it fit.
        assertEquals(setOf(5, 6, 4, 3), giveWay(heights, ranks, room = 99, note = 20))
        assertEquals(setOf(5, 6, 4, 3, 1, 0), giveWay(heights, ranks, room = 40, note = 20))
        assertEquals(setOf(5, 6, 4, 3, 1, 0), giveWay(heights, ranks, room = 0, note = 20))
    }

    @Test
    fun `the parts shown add up to the answer shown, each within a hundredth of its time, a zero still zero`() {
        val random = Random(SEED)
        val sets = List(SETS) { List(5) { if (random.nextInt(5) == 0) 0L else random.nextLong(0, 3_000) } }
        (sets + listOf(listOf(304L, 364L, 844L, 284L, 124L), listOf(0L, 0L, 5L, 0L, 0L))).forEach { parts ->
            val answer = parts.sum()
            val shown = shownParts(parts, answer).map { it!! }
            assertEquals("$parts", (answer + 5) / 10 * 10, shown.sum())
            parts.forEachIndexed { i, ms ->
                assertEquals("$parts: part ${i + 1} is to the hundredth", 0L, shown[i] % 10)
                assertTrue("$parts: part ${i + 1} shows ${shown[i]}", abs(shown[i] - ms) < 10)
                if (ms == 0L) assertEquals("$parts: a zero part", 0L, shown[i])
            }
            assertEquals("the same parts show the same figures", shown, shownParts(parts.toList(), answer))
            // Where each part's own rounding already adds up, nothing moves.
            val plain = parts.map { (it + 5) / 10 * 10 }
            if (plain.sum() == shown.sum()) assertEquals("$parts", plain, shown)
        }
    }

    @Test
    fun `the review's turn - 1_90 by plain rounding against 1_92, the earlier parts take the two hundredths`() {
        // Every part is 4 ms past its hundredth: a tie, so the first two take one each.
        val shown = shownParts(listOf(304L, 364L, 844L, 284L, 124L), answerMs = 1_920)
        assertEquals(listOf(310L, 370L, 840L, 280L, 120L), shown)
    }

    @Test
    fun `timed from the decision - the four measured parts add up to the answer and the deciding part stays a dash`() {
        // 364, 844, 284 and 124 ms: each rounded alone they show 1.60 against 1.62.
        val shown = shownParts(listOf(null, 364L, 844L, 284L, 124L), answerMs = 1_616)
        assertEquals(listOf(null, 370L, 850L, 280L, 120L), shown)
    }

    @Test
    fun `with one part unmeasured in any place, the parts shown add up to the answer shown and it stays unmeasured`() {
        val random = Random(SEED)
        repeat(SETS) {
            val measured = List(4) { if (random.nextInt(5) == 0) 0L else random.nextLong(0, 3_000) }
            val answer = measured.sum()
            for (gap in 0..4) {
                val parts = measured.take(gap) + null + measured.drop(gap)
                val shown = shownParts(parts, answer)
                assertEquals("$parts: the unmeasured part", null, shown[gap])
                val figures = shown.filterIndexed { i, _ -> i != gap }.map { it!! }
                assertEquals("$parts", (answer + 5) / 10 * 10, figures.sum())
                measured.forEachIndexed { i, ms ->
                    assertEquals("$parts: a part is to the hundredth", 0L, figures[i] % 10)
                    assertTrue("$parts: a part shows ${figures[i]} for $ms", abs(figures[i] - ms) < 10)
                }
                assertEquals("the same parts show the same figures", shown, shownParts(parts.toList(), answer))
            }
        }
    }

    @Test
    fun `with measured parts that do not add up to the answer, or no answer yet, each part is its own rounding`() {
        val plain = listOf(300L, 360L, 840L, 280L, 120L)
        // An unmeasured voice: no rest either, and the three left are short of the answer.
        assertEquals(plain.take(3) + listOf(null, null), shownParts(listOf(304L, 364L, 844L, null, null), 1_920))
        // Timed from the decision, with the four measured parts short of the answer.
        assertEquals(listOf(null) + plain.drop(1), shownParts(listOf(null, 364L, 844L, 284L, 124L), 1_630))
        // Live: parts still to come, and no answer.
        assertEquals(plain.take(2) + listOf(null, null, null), shownParts(listOf(304L, 364L, null, null, null), null))
        assertEquals(plain, shownParts(listOf(304L, 364L, 844L, 284L, 124L), answerMs = null))
        // Parts that do not add up to the answer are never bent to it.
        assertEquals(plain, shownParts(listOf(304L, 364L, 844L, 284L, 124L), answerMs = 1_930))
    }

    private companion object {
        const val STUB = 24
        const val SEED = 20_261_205
        const val SETS = 20_000
    }
}
