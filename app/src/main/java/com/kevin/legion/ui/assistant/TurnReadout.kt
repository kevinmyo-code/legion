package com.kevin.legion.ui.assistant

import com.kevin.legion.service.cascade.TurnTiming
import com.kevin.legion.service.cascade.TurnTiming.FirstSound

/**
 * What the turn-timing readout shows (Settings > Assistant > Show turn timing), mapped from the
 * phone's own [TurnTiming] records. Pure: the screen turns these values into words, and a value the
 * phone did not measure stays null here and is drawn as a dash, never as zero.
 *
 * Every figure counts from one zero per turn ([TurnReadout.origin]): his last voiced frame when the
 * phone marked it, otherwise the phone's end-of-turn decision, and the labels say which.
 */
data class TurnTimingUi(
    /** The newest turn, or null when the setting was switched on and no turn has started since. */
    val latest: TurnReadout?,
    /** The turns before it, oldest first, one line each. */
    val earlier: List<EarlierTurn>,
)

data class TurnReadout(
    val id: Long,
    val origin: Origin,
    /** Wall clock (ms since epoch) of the zero: a live counter shows now minus this. */
    val zeroAtMs: Long,
    val counter: Counter,
    val firstSound: FirstSoundLine,
    /** Where the time went, filled in as its marks arrive: a value not yet marked is null. */
    val split: Split,
    val flags: List<Flag>,
) {
    enum class Origin { SPEECH_END, DECISION }

    sealed interface Counter {
        /** Still waiting for the answer: the counter runs from [TurnReadout.zeroAtMs]. */
        data class Running(val stage: Stage) : Counter

        /**
         * The answer's first word was HEARD (the playback head passed every frame before it) [ms] after
         * the zero. Null [ms]: it was written to the player, and when it was heard was not measured.
         */
        data class Answer(val ms: Long?) : Counter

        /** The turn ended with no answer. */
        data class NoAnswer(val why: NoAnswerWhy) : Counter
    }

    enum class Stage { TRANSCRIBING, THINKING, VOICING }

    enum class NoAnswerWhy { CUT, FAILED, UNANSWERED }

    sealed interface FirstSoundLine {
        data object NothingYet : FirstSoundLine

        /** A sound before the answer, heard [ms] after the zero. */
        data class Heard(val kind: SoundKind, val ms: Long) : FirstSoundLine

        /** Nothing played before the answer: the first sound is the answer, heard [ms] after the zero. */
        data class WasTheAnswer(val ms: Long) : FirstSoundLine

        /** The turn is over and no first sound was measured. */
        data object NotMeasured : FirstSoundLine
    }

    enum class SoundKind { ACKNOWLEDGEMENT, WORKING_LINE, WAIT_LINE }

    /**
     * The split rows tile the wait: deciding + transcript + thinking + voice + [rest] = [answerMs] when
     * all are measured. [voice] is the voice's own time to first audio; [rest] is the time around it,
     * waiting for a sentence to send and for the player to sound it, a filler ahead included.
     */
    data class Split(
        val deciding: Long?,
        val transcript: Long?,
        val thinking: Long?,
        val thinkingDetail: List<Detail>,
        val voice: Long?,
        val rest: Long?,
        val answerMs: Long?,
        val path: Path,
    )

    sealed interface Detail {
        /** [firstTokenMs] null with [drafted]: a kept draft's round 1, not timed from its request. */
        data class Round(val round: Int, val firstTokenMs: Long?, val drafted: Boolean = false) : Detail

        /** [used] false: a read code ran before round 1 that was not put in the turn. */
        data class Tool(val name: String, val ms: Long?, val used: Boolean = true) : Detail

        /** The engine ran the model rounds; the phone does not see them. */
        data object EngineRounds : Detail

        /** Round 1 waited [ms] for the prompt and live context before it was sent. */
        data class PromptWait(val ms: Long?) : Detail
    }

    /**
     * Who answered, who transcribed, which voice, and why the phone decided he had finished ([end]);
     * null where the record does not say.
     */
    data class Path(
        val answeredBy: TurnTiming.AnswerPath?,
        val draftKept: Boolean,
        val speech: String?,
        val voice: String?,
        val end: TurnTiming.End? = null,
    )

    /** Something went other than planned, said in words and flagged with the accent. */
    sealed interface Flag {
        val what: String

        data class Retried(override val what: String) : Flag

        data class FellBack(override val what: String) : Flag

        data class Cut(override val what: String) : Flag

        data class Failed(override val what: String) : Flag
    }
}

/** One older turn at the foot: when it was decided, and its two figures. */
data class EarlierTurn(
    val id: Long,
    val decidedAtMs: Long,
    /** Null when nothing played before the answer, or nothing was measured. */
    val firstSoundMs: Long?,
    /** When the answer was heard; null when there was no answer or it was not measured ([answered]). */
    val answerMs: Long?,
    /** The answer reached the player (its heard time may still be unmeasured). */
    val answered: Boolean,
    /** Both figures count from the phone's decision: no end of his speech was marked. */
    val fromDecision: Boolean,
    /** Its cut, failure, retries and fallbacks: the line names them and carries the accent. */
    val flags: List<TurnReadout.Flag>,
)

object TurnReadouts {
    /** How many older turns the foot keeps (the prototype's two). */
    const val EARLIER = 2

    fun of(turns: List<TurnTiming>): TurnTimingUi {
        val latest = turns.lastOrNull() ?: return TurnTimingUi(null, emptyList())
        val earlier = turns.dropLast(1).takeLast(EARLIER).map(::earlier)
        return TurnTimingUi(readout(latest), earlier)
    }

    /**
     * Longer than any turn waits: a figure past it, or below zero, came from a wall clock that stepped
     * mid-turn (a network time sync), not from the turn, and is drawn as a dash.
     */
    const val ABSURD_MS = 600_000L

    /** [ms] when it can be a real wait, else null (drawn as a dash, never a wrong figure). */
    private fun sane(ms: Long?): Long? = ms?.takeIf { it in 0..ABSURD_MS }

    fun readout(t: TurnTiming): TurnReadout {
        val deciding = sane(t.speechToDecisionMs)
        val offset = deciding ?: 0L
        val origin = if (deciding != null) TurnReadout.Origin.SPEECH_END else TurnReadout.Origin.DECISION
        val answer = sane(t.answerHeardAfterDecisionMs?.plus(offset))
        return TurnReadout(
            id = t.id,
            origin = origin,
            zeroAtMs = t.decisionAtMs - offset,
            counter = counter(t, answer),
            firstSound = firstSound(t, offset),
            split = split(t, answer, deciding),
            flags = flags(t),
        )
    }

    private fun counter(t: TurnTiming, answer: Long?): TurnReadout.Counter = when {
        answer != null -> TurnReadout.Counter.Answer(answer)
        // Heard, at a time the clock cannot vouch for ([sane]).
        t.answerHeardAfterDecisionMs != null -> TurnReadout.Counter.Answer(null)
        t.isFinal && t.cut == null && t.answerWrittenAfterDecisionMs != null -> TurnReadout.Counter.Answer(null)
        t.isFinal -> TurnReadout.Counter.NoAnswer(
            when {
                t.cut != null -> TurnReadout.NoAnswerWhy.CUT
                t.failed.isNotEmpty() -> TurnReadout.NoAnswerWhy.FAILED
                else -> TurnReadout.NoAnswerWhy.UNANSWERED
            },
        )
        t.transcriptAfterDecisionMs == null -> TurnReadout.Counter.Running(TurnReadout.Stage.TRANSCRIBING)
        t.firstTextAfterDecisionMs == null -> TurnReadout.Counter.Running(TurnReadout.Stage.THINKING)
        else -> TurnReadout.Counter.Running(TurnReadout.Stage.VOICING)
    }

    private fun firstSound(t: TurnTiming, offset: Long): TurnReadout.FirstSoundLine {
        val heard = t.firstSound
        val ms = heard?.let { sane(it.heardAfterDecisionMs + offset) }
        return when {
            (heard == null || ms == null) && t.isFinal -> TurnReadout.FirstSoundLine.NotMeasured
            heard == null || ms == null -> TurnReadout.FirstSoundLine.NothingYet
            heard.kind == FirstSound.Kind.ANSWER -> TurnReadout.FirstSoundLine.WasTheAnswer(ms)
            else -> TurnReadout.FirstSoundLine.Heard(KINDS.getValue(heard.kind), ms)
        }
    }

    private val KINDS = mapOf(
        FirstSound.Kind.ACK to TurnReadout.SoundKind.ACKNOWLEDGEMENT,
        FirstSound.Kind.TASK_LINE to TurnReadout.SoundKind.WORKING_LINE,
        FirstSound.Kind.WAIT_LINE to TurnReadout.SoundKind.WAIT_LINE,
    )

    private fun split(t: TurnTiming, answer: Long?, deciding: Long?): TurnReadout.Split {
        // In the order they came in: a read the router ran before round 1 is listed before it.
        val thinkingDetail = buildList {
            if (t.path == TurnTiming.AnswerPath.ENGINE) add(TurnReadout.Detail.EngineRounds)
            t.thinking.forEach {
                when (it) {
                    is TurnTiming.ModelRound -> add(
                        TurnReadout.Detail.Round(it.round, sane(it.firstTokenMs), drafted = it.firstTokenMs == null),
                    )
                    is TurnTiming.ToolTime -> add(TurnReadout.Detail.Tool(it.name, sane(it.ms), it.used))
                    is TurnTiming.PromptWait -> add(TurnReadout.Detail.PromptWait(sane(it.ms)))
                }
            }
        }
        val voice = sane(t.voiceFirstAudioMs)
        return TurnReadout.Split(
            deciding = deciding,
            transcript = sane(t.transcriptAfterDecisionMs),
            thinking = between(t.transcriptAfterDecisionMs, t.firstTextAfterDecisionMs),
            thinkingDetail = thinkingDetail,
            voice = voice,
            rest = voice?.let { v ->
                sane(between(t.firstTextAfterDecisionMs, t.answerHeardAfterDecisionMs)?.minus(v))
            },
            answerMs = answer,
            path = TurnReadout.Path(t.path, t.draftKept, t.speechBackend, t.voiceBackend, t.end),
        )
    }

    /** [to] minus [from], or null when either is unmeasured, they ran out of order, or it is absurd. */
    private fun between(from: Long?, to: Long?): Long? = if (from == null || to == null) null else sane(to - from)

    private fun flags(t: TurnTiming): List<TurnReadout.Flag> = buildList {
        t.retried.forEach { add(TurnReadout.Flag.Retried(it)) }
        t.fellBack.forEach { add(TurnReadout.Flag.FellBack(it)) }
        t.cut?.let { add(TurnReadout.Flag.Cut(it)) }
        t.failed.forEach { add(TurnReadout.Flag.Failed(it)) }
    }

    private fun earlier(t: TurnTiming): EarlierTurn {
        val r = readout(t)
        val answer = r.counter as? TurnReadout.Counter.Answer
        return EarlierTurn(
            id = t.id,
            decidedAtMs = t.decisionAtMs,
            firstSoundMs = (r.firstSound as? TurnReadout.FirstSoundLine.Heard)?.ms,
            answerMs = answer?.ms,
            answered = answer != null,
            fromDecision = r.origin == TurnReadout.Origin.DECISION,
            flags = r.flags,
        )
    }
}
