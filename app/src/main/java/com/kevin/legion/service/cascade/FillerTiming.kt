package com.kevin.legion.service.cascade

/**
 * Every filler timing in one place (2026-11-21: Kevin wants the first sound the moment his turn is
 * over, not after a wait). Measured from the phone's end-of-turn decision (eot):
 *
 * | What | When |
 * |---|---|
 * | Acknowledgement ([Backchannel]) | at eot ([ACK_DELAY_MS]), from memory only |
 * | First holding line | wait line: [FIRST_WAIT_GAP_MS] after the acknowledgement ended (~2.0 s from eot) |
 * | | task line: its call still running after [ToolFillers.FAST_DELAY_MS] |
 * | Each further holding line | [NEXT_WAIT_GAP_MS] after the one before ended, a wait line or a task line alike |
 * | Cap, all kinds | [MAX_PER_TURN] a turn |
 *
 * A holding line is a wait line ([WaitFillers]) or a task line ([ToolFillers]): one spacing rule for
 * both ([holdingAtMs]). Before 12-04 each kind had its own clock, so a wait line at 2.1 s was followed
 * 0.2 to 1.3 s later by a task line, three clips inside 4 s on a phone-loop turn.
 *
 * The task line is the working line when the call has one ([WorkingLine]). The rule, stated once: a
 * real wait gets one true line, an instant one gets none. A call done within [ToolFillers.FAST_DELAY_MS]
 * is instant: its answer, or code's done line for a write, is what comes next. One still running then
 * is a real wait: one round of the model at least still follows, so its line plays, once a turn,
 * never after the answer's text, never inside the spacing after another filler, and over a reply too
 * (where the acknowledgement and the wait lines are skipped, review finding 3).
 */
internal object FillerTiming {
    /** The acknowledgement starts as soon as his turn is decided over. */
    const val ACK_DELAY_MS = 0L

    /**
     * The latest the acknowledgement's first sample may reach the player, from eot: what "instant"
     * means. Guarded by `AckTimingTest` (the whole end-of-turn path, timed) and read off every turn's
     * `first_sound_ms` line ([TurnGap]).
     */
    const val ACK_MAX_START_MS = 150L

    /** The first wait line: this long after the last filler ended (or eot, with none). */
    const val FIRST_WAIT_GAP_MS = 1_500L

    /** Each holding line after the first: this long after the one before ended. */
    const val NEXT_WAIT_GAP_MS = 2_500L

    /** Never two clips back to back: a task line waits this long after the acknowledgement's end. */
    const val SPACING_MS = 400L

    /**
     * Fillers of every kind in one turn. Kevin, 12-04 (#521): 4, down from 6 (2026-11-20); six in one
     * wait sounded like a stutter. The acknowledgement still plays every turn.
     */
    const val MAX_PER_TURN = 4

    /**
     * When the next holding line may start, [holdingSaid] of them already said this turn and the last
     * filler of any kind ended at [lastFillerEndAtMs]. After a holding line, [NEXT_WAIT_GAP_MS],
     * whichever kind it was and whichever kind comes next. Before any: a [task] line (it names the work
     * that is running) [SPACING_MS] after the acknowledgement, a wait line [FIRST_WAIT_GAP_MS].
     */
    fun holdingAtMs(lastFillerEndAtMs: Long, holdingSaid: Int, task: Boolean): Long = lastFillerEndAtMs + when {
        holdingSaid > 0 -> NEXT_WAIT_GAP_MS
        task -> SPACING_MS
        else -> FIRST_WAIT_GAP_MS
    }

    enum class Kind { ACK, WAIT, TASK }

    /** One filler of a turn: its kind and when it starts, ms from eot. */
    data class Heard(val kind: Kind, val atMs: Long)

    /** A phone tool that ran from [startAtMs] to [endAtMs], ms from eot. */
    data class ToolRun(val startAtMs: Long, val endAtMs: Long)

    /**
     * The fillers a phone-loop turn plays, as a timeline a test and a reader can check: the
     * acknowledgement at eot, [ackMs] long; [tool] (null: none); the answer's audio ready at
     * [answerAtMs]; each holding line [clipMs] long. The rules the session runs: a task line only for a
     * tool still running [ToolFillers.FAST_DELAY_MS] after it started, every holding line by
     * [holdingAtMs], at most [MAX_PER_TURN] in all, nothing that would start once the answer is ready.
     * Where a task line and a wait line fall due at once the session plays whichever asks first; this
     * gives it to the task line.
     */
    fun turn(ackMs: Long, tool: ToolRun?, answerAtMs: Long, clipMs: Long): List<Heard> {
        val heard = mutableListOf(Heard(Kind.ACK, 0))
        var lastEnd = ackMs
        var taskOwed = tool != null
        while (heard.size < MAX_PER_TURN) {
            val next = nextHolding(lastEnd, heard.size - 1, heard.size, tool?.takeIf { taskOwed })
                ?.takeIf { it.atMs < answerAtMs } ?: break
            heard += next
            if (next.kind == Kind.TASK) taskOwed = false
            lastEnd = next.atMs + clipMs
        }
        return heard
    }

    /** The next holding line [turn] would play: the task line while [tool] still runs, else a wait line. */
    private fun nextHolding(lastEnd: Long, holding: Int, said: Int, tool: ToolRun?): Heard? {
        val waitAt = WaitFillers.nextAtMs(lastEnd, holding, said) ?: return null
        val taskAt = tool?.let {
            maxOf(it.startAtMs + ToolFillers.FAST_DELAY_MS, holdingAtMs(lastEnd, holding, task = true))
                .takeIf { at -> at < it.endAtMs }
        }
        return if (taskAt != null && taskAt <= waitAt) Heard(Kind.TASK, taskAt) else Heard(Kind.WAIT, waitAt)
    }
}
