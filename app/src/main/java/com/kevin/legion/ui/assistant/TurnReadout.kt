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
    /** Where the time went; null while the turn is live and the answer has not started. */
    val split: Split?,
    val flags: List<Flag>,
) {
    enum class Origin { SPEECH_END, DECISION }

    sealed interface Counter {
        /** Still waiting for the answer: the counter runs from [TurnReadout.zeroAtMs]. */
        data class Running(val stage: Stage) : Counter

        /** The answer's first audio reached the player [ms] after the zero. */
        data class Answer(val ms: Long) : Counter

        /** The turn ended with no answer. */
        data class NoAnswer(val why: NoAnswerWhy) : Counter
    }

    enum class Stage { TRANSCRIBING, THINKING, VOICING }

    enum class NoAnswerWhy { CUT, FAILED, UNANSWERED }

    sealed interface FirstSoundLine {
        data object NothingYet : FirstSoundLine

        /** A sound before the answer, heard [ms] after the zero. */
        data class Heard(val kind: SoundKind, val ms: Long) : FirstSoundLine

        /** Nothing played before the answer. */
        data object WasTheAnswer : FirstSoundLine

        /** The turn is over and no first sound was measured. */
        data object NotMeasured : FirstSoundLine
    }

    enum class SoundKind { ACKNOWLEDGEMENT, WORKING_LINE, WAIT_LINE }

    /** The split rows tile the wait: deciding + transcript + thinking + voice = [answerMs] when all are measured. */
    data class Split(
        val deciding: Long?,
        val transcript: Long?,
        val thinking: Long?,
        val thinkingDetail: List<Detail>,
        val voice: Long?,
        val answerMs: Long?,
        val path: Path,
    )

    sealed interface Detail {
        data class Round(val round: Int, val firstTokenMs: Long) : Detail

        data class Tool(val name: String, val ms: Long?) : Detail

        /** The engine ran the model rounds; the phone does not see them. */
        data object EngineRounds : Detail
    }

    /** Who answered, who transcribed, which voice; null where the record does not say. */
    data class Path(
        val answeredBy: TurnTiming.AnswerPath?,
        val draftKept: Boolean,
        val speech: String?,
        val voice: String?,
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
    val answerMs: Long?,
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

    fun readout(t: TurnTiming): TurnReadout {
        val offset = t.speechToDecisionMs ?: 0L
        val origin = if (t.speechToDecisionMs != null) TurnReadout.Origin.SPEECH_END else TurnReadout.Origin.DECISION
        val answer = t.answerAfterDecisionMs?.plus(offset)
        return TurnReadout(
            id = t.id,
            origin = origin,
            zeroAtMs = t.decisionAtMs - offset,
            counter = counter(t, answer),
            firstSound = firstSound(t, offset),
            split = if (answer != null || t.isFinal) split(t, answer) else null,
            flags = flags(t),
        )
    }

    private fun counter(t: TurnTiming, answer: Long?): TurnReadout.Counter = when {
        answer != null -> TurnReadout.Counter.Answer(answer)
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
        return when {
            heard == null && t.isFinal -> TurnReadout.FirstSoundLine.NotMeasured
            heard == null -> TurnReadout.FirstSoundLine.NothingYet
            heard.kind == FirstSound.Kind.ANSWER -> TurnReadout.FirstSoundLine.WasTheAnswer
            else -> TurnReadout.FirstSoundLine.Heard(KINDS.getValue(heard.kind), heard.heardAfterDecisionMs + offset)
        }
    }

    private val KINDS = mapOf(
        FirstSound.Kind.ACK to TurnReadout.SoundKind.ACKNOWLEDGEMENT,
        FirstSound.Kind.TASK_LINE to TurnReadout.SoundKind.WORKING_LINE,
        FirstSound.Kind.WAIT_LINE to TurnReadout.SoundKind.WAIT_LINE,
    )

    private fun split(t: TurnTiming, answer: Long?): TurnReadout.Split {
        val thinkingDetail = buildList {
            t.rounds.forEach { add(TurnReadout.Detail.Round(it.round, it.firstTokenMs)) }
            if (t.path == TurnTiming.AnswerPath.ENGINE) add(TurnReadout.Detail.EngineRounds)
            t.tools.forEach { add(TurnReadout.Detail.Tool(it.name, it.ms)) }
        }
        return TurnReadout.Split(
            deciding = t.speechToDecisionMs,
            transcript = t.transcriptAfterDecisionMs?.takeIf { it >= 0 },
            thinking = between(t.transcriptAfterDecisionMs, t.firstTextAfterDecisionMs),
            thinkingDetail = thinkingDetail,
            voice = between(t.firstTextAfterDecisionMs, t.answerAfterDecisionMs),
            answerMs = answer,
            path = TurnReadout.Path(t.path, t.draftKept, t.speechBackend, t.voiceBackend),
        )
    }

    /** [to] minus [from], or null when either is unmeasured or they ran out of order. */
    private fun between(from: Long?, to: Long?): Long? =
        if (from == null || to == null) null else (to - from).takeIf { it >= 0 }

    private fun flags(t: TurnTiming): List<TurnReadout.Flag> = buildList {
        t.retried.forEach { add(TurnReadout.Flag.Retried(it)) }
        t.fellBack.forEach { add(TurnReadout.Flag.FellBack(it)) }
        t.cut?.let { add(TurnReadout.Flag.Cut(it)) }
        t.failed.forEach { add(TurnReadout.Flag.Failed(it)) }
    }

    private fun earlier(t: TurnTiming): EarlierTurn {
        val r = readout(t)
        return EarlierTurn(
            id = t.id,
            decidedAtMs = t.decisionAtMs,
            firstSoundMs = (r.firstSound as? TurnReadout.FirstSoundLine.Heard)?.ms,
            answerMs = (r.counter as? TurnReadout.Counter.Answer)?.ms,
            fromDecision = r.origin == TurnReadout.Origin.DECISION,
            flags = r.flags,
        )
    }
}
