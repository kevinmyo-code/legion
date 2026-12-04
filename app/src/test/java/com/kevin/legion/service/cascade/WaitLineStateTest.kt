package com.kevin.legion.service.cascade

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * [WaitLineState] (#521 review r1): every conversation is a new session, so what the wait lines
 * carry to the next one goes through the real [VoiceEngineSettings]. Each `WaitLineState(...)` here is
 * a fresh conversation; made-up words and times. Robolectric for SharedPreferences.
 */
@RunWith(RobolectricTestRunner::class)
class WaitLineStateTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val night = LocalDateTime.of(2026, 12, 3, 23, 0)
    private val noon = LocalDateTime.of(2026, 12, 3, 12, 0)
    private val weather = "what's the weather like tomorrow"
    private val calendar = "what's on my calendar tomorrow"

    /** A fresh conversation's first wait line at [at] for [words], said; its pool and line. */
    private fun opens(at: LocalDateTime, words: String, inHand: (String, Int) -> Boolean = { _, _ -> true }) =
        runBlocking {
            val state = WaitLineState(ctx) { at }
            state.heard()
            val ask = WaitLineState.Ask(0, words, toolStarted = false, saidThisTurn = setOf("Mm."))
            state.choose(ask, inHand) { _, _ -> 800L }?.also { (pool, chosen) -> state.said(pool, chosen.line, 0) }
        }

    @Test
    fun `two fresh conversations in a row open on different lines, and only one on a time-of-day line`() {
        val a = checkNotNull(opens(night, weather))
        val b = checkNotNull(opens(night.plusMinutes(10), weather))
        assertNotEquals(a.second.line, b.second.line)
        // The first may have a time-of-day line; the second's first turn may not.
        assertEquals(WaitLinePools.Pool.TOD, a.first.pool)
        assertNotEquals(WaitLinePools.Pool.TOD, b.first.pool)
    }

    @Test
    fun `with the switch off, fresh conversations still open on different neutral lines`() {
        VoiceEngineSettings.setTimeOfDayLines(ctx, false)
        val firsts = (0 until 8).map { checkNotNull(opens(noon.plusMinutes(it.toLong()), weather)) }
        assertTrue(firsts.all { it.first.pool == WaitLinePools.Pool.NEUTRAL })
        val lines = firsts.map { it.second.line }
        assertTrue(lines.toString(), lines.zipWithNext().none { (x, y) -> x == y })
        // Not one fixed opener: the rotation goes on from where the last conversation left it.
        assertTrue(lines.toString(), lines.toSet().size >= 5)
    }

    @Test
    fun `the same subject twice in two conversations does not get the same kind line`() {
        val a = checkNotNull(opens(noon, calendar))
        val b = checkNotNull(opens(noon.plusMinutes(5), calendar))
        assertEquals(WaitLinePools.Pool.KIND, a.first.pool)
        assertEquals(WaitLinePools.Pool.KIND, b.first.pool)
        assertNotEquals(a.second.line, b.second.line)
    }

    @Test
    fun `at most one conversation's first turn in three gets a time-of-day line, never two running`() {
        val pools = (0 until 9).map { checkNotNull(opens(noon.plusMinutes(it.toLong()), weather)).first.pool }
        val tod = pools.map { it == WaitLinePools.Pool.TOD }
        assertTrue(tod.toString(), tod.zipWithNext().none { (x, y) -> x && y })
        assertEquals(tod.toString(), 3, tod.count { it })
    }

    @Test
    fun `again is said only after a late conversation the night before`() {
        val againOnly = { line: String, _: Int -> line in WaitLinePools.AGAIN }
        // He spoke late on the 3rd, with nothing on record before: the "again" line is not offered,
        // and nothing else is in hand.
        assertNull(opens(night, weather, againOnly))
        // Past midnight on the night of the 4th, the night before is on record: "again".
        val next = opens(night.plusDays(1).plusHours(2), weather, againOnly)
        assertNotNull(next)
        assertTrue(next!!.second.line in WaitLinePools.AGAIN)
    }

    @Test
    fun `a night skipped is not again`() {
        opens(night, weather)
        opens(noon.plusDays(1), weather)
        opens(noon.plusDays(1).plusMinutes(1), weather)
        // The 3rd was late, the 4th was not: on the night of the 5th there is no "again".
        assertNull(opens(night.plusDays(2), weather) { line, _ -> line in WaitLinePools.AGAIN })
    }

    @Test
    fun `the time-of-day switch is on by default and off stops the lines`() {
        assertTrue(VoiceEngineSettings.timeOfDayLines(ctx))
        VoiceEngineSettings.setTimeOfDayLines(ctx, false)
        assertFalse(VoiceEngineSettings.timeOfDayLines(ctx))
        // Off: a first turn that would have had one (nothing on record) gets a neutral line.
        assertEquals(WaitLinePools.Pool.NEUTRAL, checkNotNull(opens(night, weather)).first.pool)
        VoiceEngineSettings.setTimeOfDayLines(ctx, true)
        assertEquals(WaitLinePools.Pool.TOD, checkNotNull(opens(night.plusMinutes(1), weather)).first.pool)
    }
}
