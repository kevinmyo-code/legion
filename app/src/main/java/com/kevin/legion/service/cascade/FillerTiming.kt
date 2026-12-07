package com.kevin.legion.service.cascade

/**
 * Every filler timing in one place (2026-11-21: Kevin wants the first sound the moment his turn is
 * over, not after a wait). Measured from the phone's end-of-turn decision (eot):
 *
 * | What | When |
 * |---|---|
 * | Acknowledgement ([Backchannel]) | at eot ([ACK_DELAY_MS]), from memory only |
 * | First holding line | wait line: [FIRST_WAIT_GAP_MS] after the acknowledgement ended (~3.0 s from eot) |
 * | | task line: its call still running after [ToolFillers.FAST_DELAY_MS] ([taskStep]) |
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

    /**
     * The first wait line: this long after the last filler ended (or eot, with none). Kevin 2026-12-07
     * (*"can u add that to the work as well"*): 2.5 s, up from 1.5 s, so it starts about 3 s after eot
     * and plays only on a really slow turn. The answer waits under the play gate for a playing line,
     * so a line at about 2 s would often start just before a 2.5 s answer and hold it back.
     */
    const val FIRST_WAIT_GAP_MS = 2_500L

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

    /** What the task line's loop does at one moment ([taskStep]). */
    enum class Step { SAY, WAIT, DROP }

    /**
     * One moment of a task line's wait, as the session reads it: when its calls started, whether the
     * engine called one slow, whether this line already had to wait, and the turn's state. Every time
     * is ms on one clock.
     */
    data class TaskNow(
        val nowMs: Long,
        val startAtMs: Long,
        val slow: Boolean,
        val waited: Boolean,
        val sameTurn: Boolean,
        val toolsRunning: Boolean,
        val answerStarted: Boolean,
        val played: Boolean,
        val lastFillerEndAtMs: Long,
        val holdingSaid: Int,
        val linePlaying: Boolean,
        /** A running call may be named now ([CallsInFlight.now]): false while every running one is too new. */
        val nameable: Boolean = true,
    )

    /**
     * The task line's rule, the one the session's loop asks at each poll and [turn] asks here. A call
     * that is not slow is not judged before [ToolFillers.FAST_DELAY_MS] (its call may not have reached
     * the executor yet); after that it plays only while a call still runs ([ToolFillers.stillDue]), and
     * only once its spacing from the last filler has passed ([holdingAtMs]) and no line is playing. While
     * calls run but none may be named yet ([TaskNow.nameable]), it waits: never a line for a call that
     * may still be refused.
     */
    fun taskStep(n: TaskNow): Step {
        val due = ToolFillers.stillDue(n.slow && !n.waited, n.sameTurn, n.toolsRunning, n.answerStarted, n.played)
        val spaced = !n.linePlaying && n.nowMs >= holdingAtMs(n.lastFillerEndAtMs, n.holdingSaid, task = true)
        return when {
            !n.slow && n.nowMs < n.startAtMs + ToolFillers.FAST_DELAY_MS -> Step.WAIT
            !due -> Step.DROP
            !n.nameable -> Step.WAIT
            spaced -> Step.SAY
            else -> Step.WAIT
        }
    }

    /** The first moment [taskStep] can say a line for calls that started at [startAtMs]. */
    fun taskAtMs(startAtMs: Long, slow: Boolean, lastFillerEndAtMs: Long, holdingSaid: Int): Long {
        val earliest = if (slow) startAtMs else startAtMs + ToolFillers.FAST_DELAY_MS
        return maxOf(earliest, holdingAtMs(lastFillerEndAtMs, holdingSaid, task = true))
    }

    enum class Kind { ACK, WAIT, TASK }

    /** One filler of a turn: its kind and when it starts, ms from eot. */
    data class Heard(val kind: Kind, val atMs: Long)

    /** A phone tool that ran from [startAtMs] to [endAtMs], ms from eot. */
    data class ToolRun(val startAtMs: Long, val endAtMs: Long)

    /**
     * The fillers a phone-loop turn plays, as a timeline a test and a reader can check: the
     * acknowledgement at eot, [ackMs] long; [tool] (null: none); the answer's audio ready at
     * [answerAtMs]; each holding line [clipMs] long. Driven by the session's own rules: the task line
     * by [taskStep], the wait line by [WaitFillers.nextAtMs], at most [MAX_PER_TURN] in all, nothing
     * that would start once the answer is ready. Where a task line and a wait line fall due at once
     * the session plays whichever asks first; this gives it to the task line.
     */
    fun turn(ackMs: Long, tool: ToolRun?, answerAtMs: Long, clipMs: Long, slow: Boolean = false): List<Heard> {
        val heard = mutableListOf(Heard(Kind.ACK, 0))
        var lastEnd = ackMs
        var taskOpen = tool != null
        while (heard.size < MAX_PER_TURN) {
            val holding = heard.size - 1
            val waitAt = WaitFillers.nextAtMs(lastEnd, holding, heard.size)
            val taskAt = tool?.takeIf { taskOpen }?.let { taskAtMs(it.startAtMs, slow, lastEnd, holding) }
            val at = listOfNotNull(waitAt, taskAt).minOrNull()?.takeIf { it < answerAtMs } ?: break
            val step = tool?.takeIf { taskOpen && at >= it.startAtMs }?.let { stepAt(it, at, slow, lastEnd, holding) }
            if (step == Step.DROP) taskOpen = false
            val kind = when {
                step == Step.SAY -> Kind.TASK
                waitAt != null && at >= waitAt -> Kind.WAIT
                else -> null
            }
            if (kind != null) {
                heard += Heard(kind, at)
                if (kind == Kind.TASK) taskOpen = false
                lastEnd = at + clipMs
            }
        }
        return heard
    }

    /** [taskStep] for [tool] at [atMs] in a [turn]: nothing played yet for it, nothing else playing. */
    private fun stepAt(tool: ToolRun, atMs: Long, slow: Boolean, lastEnd: Long, holding: Int): Step = taskStep(
        TaskNow(
            nowMs = atMs, startAtMs = tool.startAtMs, slow = slow, waited = false, sameTurn = true,
            toolsRunning = atMs < tool.endAtMs, answerStarted = false, played = false,
            lastFillerEndAtMs = lastEnd, holdingSaid = holding, linePlaying = false,
        ),
    )
}
