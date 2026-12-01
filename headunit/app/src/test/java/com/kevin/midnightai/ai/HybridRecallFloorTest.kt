package com.kevin.midnightai.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The recall floor (#539): cosines of made-up related and unrelated pairs, measured once
 * (2026-12-01, gemini-embedding-2 at 768, the code's prefixes). The sets overlap, so the floor sits
 * above every unrelated pair: a missed meaning match falls back to words, a false one is spoken as
 * a memory. `server/tests/test_memory_floor.py` holds the same table.
 */
class HybridRecallFloorTest {

    private val related = listOf(
        0.829, 0.731, 0.813, 0.811, 0.803, 0.800, 0.780, 0.751,
        0.725, 0.830, 0.827, 0.724, 0.820, 0.789, 0.743, 0.753,
        0.817, 0.782, 0.769, 0.809, 0.796, 0.662, 0.783, 0.723,
        0.759, 0.812, 0.783, 0.756, 0.791, 0.822, 0.800, 0.766,
        0.714, 0.753, 0.728, 0.779, 0.785
    )
    private val unrelated = listOf(
        0.567, 0.602, 0.607, 0.574, 0.631, 0.609, 0.605, 0.601,
        0.640, 0.549, 0.602, 0.647, 0.687, 0.676, 0.666, 0.607,
        0.661, 0.649, 0.699, 0.672, 0.617, 0.697, 0.649, 0.676,
        0.609, 0.673, 0.714, 0.708, 0.697, 0.672, 0.672, 0.665,
        0.698, 0.665, 0.621, 0.681, 0.674, 0.654, 0.706, 0.651
    )

    @Test
    fun boundsAreTheMeasuredOnes() {
        assertEquals(0.72, HybridRecall.SEMANTIC_FLOOR, 0.0)
        assertEquals(0.82, HybridRecall.SEMANTIC_FULL, 0.0)
    }

    @Test
    fun noUnrelatedPairPassesTheGate() {
        assertTrue(unrelated.all { it < HybridRecall.SEMANTIC_FLOOR })
        assertTrue(unrelated.all { HybridRecall.semantic(it) == 0.0 })
        // With no word match either, relevance is 0 and the row fails the gate.
        assertTrue(unrelated.all { HybridRecall.relevance(0.0, it) == 0.0 })
    }

    @Test
    fun relatedPairsAboveTheFloorPassAndTwoFallBackToWords() {
        val passing = related.filter { it > HybridRecall.SEMANTIC_FLOOR }
        assertTrue(passing.all { HybridRecall.relevance(0.0, it) > 0.0 })
        // By design: these two score 0 on meaning and are left to the lexical share.
        val fallen = related.filter { HybridRecall.semantic(it) == 0.0 }
        assertEquals(listOf(0.662, 0.714), fallen.sorted())
        assertEquals(related.size - 2, passing.size)
    }
}
