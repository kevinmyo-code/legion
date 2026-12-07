package com.kevin.legion.service.cascade

import com.kevin.legion.service.cascade.FillerTiming.Heard
import com.kevin.legion.service.cascade.FillerTiming.Kind.ACK
import com.kevin.legion.service.cascade.FillerTiming.Kind.TASK
import com.kevin.legion.service.cascade.FillerTiming.Kind.WAIT
import com.kevin.legion.service.cascade.FillerTiming.ToolRun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a phone-loop turn sounds like (12-04): the acknowledgement, then holding lines (wait lines and
 * task lines) on one spacing rule. Times are ms from the end-of-turn decision; the turns replay the
 * 12-04 phone run's timings with an 800 ms holding line.
 */
class FillerTimingTest {
    private val clip = 800L

    @Test
    fun `a 2 s turn is the acknowledgement alone`() {
        val heard = FillerTiming.turn(ackMs = 600, tool = null, answerAtMs = 2_000, clipMs = clip)
        assertEquals(listOf(Heard(ACK, 0)), heard)
    }

    @Test
    fun `a 4 s turn with an instant tool gets one wait line and no task line`() {
        // "what's on tomorrow": the calendar read started at 2,398 and took 77 ms; the answer at 4,023.
        // Before: acknowledgement, "Still on it." at 2,228, then a task line at 2,410: three clips.
        // 2026-12-07 (Kevin): the wait line 2.5 s after the acknowledgement, at 3,137.
        val heard = FillerTiming.turn(ackMs = 637, tool = ToolRun(2_398, 2_475), answerAtMs = 4_023, clipMs = clip)
        assertEquals(listOf(Heard(ACK, 0), Heard(WAIT, 3_137)), heard)
    }

    @Test
    fun `an 8 s turn gets a line at about 3 s and one at about 6 s, a running tool naming itself first`() {
        // 2026-12-07 (Kevin): the first wait line 2.5 s after the acknowledgement, about 3 s from eot.
        val noTool = FillerTiming.turn(ackMs = 600, tool = null, answerAtMs = 8_000, clipMs = clip)
        // 600 + 2,500 = 3,100; it ends at 3,900; 3,900 + 2,500 = 6,400; 7,200 + 2,500 > 8,000.
        assertEquals(listOf(Heard(ACK, 0), Heard(WAIT, 3_100), Heard(WAIT, 6_400)), noTool)
        // A tool from 2,000 to 7,000: its line at 2,300, before the wait line's 3,100; then 3,100 + 2,500 = 5,600.
        val slowTool = FillerTiming.turn(ackMs = 600, tool = ToolRun(2_000, 7_000), answerAtMs = 8_000, clipMs = clip)
        assertEquals(listOf(Heard(ACK, 0), Heard(TASK, 2_300), Heard(WAIT, 5_600)), slowTool)
    }

    @Test
    fun `a tool already running when the first line is due names itself instead of the wait line`() {
        // A specialist started at 1,200: still running at 1,500, before the wait line's 3,100.
        val heard = FillerTiming.turn(ackMs = 600, tool = ToolRun(1_200, 6_000), answerAtMs = 6_500, clipMs = clip)
        assertEquals(listOf(Heard(ACK, 0), Heard(TASK, 1_500), Heard(WAIT, 4_800)), heard)
    }

    @Test
    fun `a call of 300 to 900 ms names itself, an instant one never does`() {
        // Review finding 1: at 700 ms a 300 to 900 ms call never named itself, though a round followed.
        // The call starts at 1,000; its line is due at 1,300, before the wait line at 3,100 (600 + 2,500).
        for (runs in listOf(350L, 600L, 900L)) {
            val heard = FillerTiming.turn(600, ToolRun(1_000, 1_000 + runs), answerAtMs = 5_000, clipMs = clip)
            assertEquals("runs $runs", listOf(Heard(ACK, 0), Heard(TASK, 1_300)), heard.take(2))
        }
        for (runs in listOf(3L, 50L, 299L)) {
            val heard = FillerTiming.turn(600, ToolRun(1_000, 1_000 + runs), answerAtMs = 5_000, clipMs = clip)
            assertTrue("runs $runs: $heard", heard.none { it.kind == TASK })
        }
    }

    @Test
    fun `the session's rule - not judged before the delay, then said only while its call runs`() {
        fun at(now: Long, running: Boolean, slow: Boolean = false, waited: Boolean = false, playing: Boolean = false,
               answer: Boolean = false, played: Boolean = false) = FillerTiming.taskStep(
            FillerTiming.TaskNow(
                nowMs = now, startAtMs = 1_000, slow = slow, waited = waited, sameTurn = true, toolsRunning = running,
                answerStarted = answer, played = played, lastFillerEndAtMs = 0, holdingSaid = 0, linePlaying = playing,
            ),
        )
        // Its call may not have reached the executor yet: never dropped inside the delay.
        assertEquals(FillerTiming.Step.WAIT, at(1_100, running = false))
        assertEquals(FillerTiming.Step.SAY, at(1_300, running = true))
        assertEquals(FillerTiming.Step.DROP, at(1_300, running = false))
        // A line already playing: wait for it.
        assertEquals(FillerTiming.Step.WAIT, at(1_300, running = true, playing = true))
        // Never after the answer's text, never twice a turn.
        assertEquals(FillerTiming.Step.DROP, at(1_300, running = true, answer = true))
        assertEquals(FillerTiming.Step.DROP, at(1_300, running = true, played = true))
        // The engine's slow call: at once, running or not; once it has had to wait, only while it runs.
        assertEquals(FillerTiming.Step.SAY, at(1_000, running = false, slow = true))
        assertEquals(FillerTiming.Step.DROP, at(1_000, running = false, slow = true, waited = true))
    }

    @Test
    fun `within 4 s at most one holding line, and no two holding lines inside the gap, for any timing`() {
        for (ack in 300L..700L step 200) {
            for (len in listOf(WaitFillers.MIN_CLIP_MS, clip, WaitFillers.MAX_CLIP_MS)) {
                for (start in 1_000L..6_000L step 250) sweepTool(ack, len, start)
            }
        }
    }

    /** Every tool length and answer time for one ack, clip and tool start. */
    private fun sweepTool(ack: Long, len: Long, start: Long) {
        for (runs in listOf(0L, 50L, 700L, 1_500L, 3_000L, 6_000L)) {
            for (answer in listOf(2_000L, 3_000L, 4_000L, 6_000L, 8_000L, 12_000L)) {
                checkTurn(ack, len, ToolRun(start, start + runs), answer)
            }
        }
    }

    private fun checkTurn(ack: Long, len: Long, tool: ToolRun, answer: Long) {
        val heard = FillerTiming.turn(ack, tool, answer, len)
        val holding = heard.filter { it.kind != ACK }
        val case = "ack=$ack clip=$len tool=$tool answer=$answer: $heard"
        if (answer <= 4_000) assertTrue(case, holding.size <= 1)
        holding.zipWithNext { a, b ->
            assertTrue(case, b.atMs - (a.atMs + len) >= FillerTiming.NEXT_WAIT_GAP_MS)
        }
        // A task line only for a tool still running FAST_DELAY_MS after it started.
        holding.filter { it.kind == TASK }.forEach {
            assertTrue(case, it.atMs >= tool.startAtMs + ToolFillers.FAST_DELAY_MS && it.atMs < tool.endAtMs)
        }
        assertTrue(case, heard.size <= FillerTiming.MAX_PER_TURN)
    }
}
