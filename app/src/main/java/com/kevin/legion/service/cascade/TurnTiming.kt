package com.kevin.legion.service.cascade

/**
 * One turn of his, timed on the phone, for the on-screen readout (Settings > Assistant > Show turn
 * timing). Built by [TurnTimingMarks] from the marks the voice loop already takes for its
 * `LIVE_LATENCY` lines; published by [TurnTimingFeed]. A screen renders it as is: no log parsing.
 *
 * **Clocks.** Every `...AfterDecisionMs` counts from the phone's end-of-turn decision
 * ([decisionAtMs]), not from his last word: [speechToDecisionMs] is that offset, measured separately
 * (about 0.3-0.6 s on the 2026-12-04 bench). All on the phone's wall clock.
 *
 * **Absent is not zero.** A null field is one the phone did not measure this turn; nothing here is
 * ever filled with 0 or a guess. The record updates as marks arrive and is final once [outcome] is
 * set (the reply ended, was cut, or the turn ended without one).
 */
data class TurnTiming(
    /** Increasing per turn in this process; a screen keys its rows by it. */
    val id: Long,
    /** Wall clock (ms since epoch) of the end-of-turn decision: the zero of every field below and of a live counter. */
    val decisionAtMs: Long,
    /** His last voiced frame (the phone's voice detector) to the end-of-turn decision. Null: no voiced frame marked. */
    val speechToDecisionMs: Long?,
    /** The voice the reply is spoken in (`laptop`, `cloud`) when the turn started; a later swap is in [fellBack]. */
    val voiceBackend: String?,
    /** Decision to his final transcript in hand. */
    val transcriptAfterDecisionMs: Long? = null,
    /** Who transcribed him: `engine`, `cloud`, `laptop`, or `cloud_draft` (an early transcript started at a pause). */
    val speechBackend: String? = null,
    /** Which brain answered; null until the turn was routed (or never, when nothing was answered). */
    val path: AnswerPath? = null,
    /**
     * The answer was a draft the phone started at a pause and kept ([SpeculativeAnswer]): its round 1
     * first token counts from when the draft was kept, not from its request.
     */
    val draftKept: Boolean = false,
    /** The phone loop's model rounds, in order. Empty on an engine turn: the phone does not see the engine's rounds. */
    val rounds: List<ModelRound> = emptyList(),
    /** Tools this turn ran, in the order they finished. */
    val tools: List<ToolTime> = emptyList(),
    /** The first thing he heard after his turn, and what it was. Null: nothing measured as heard yet. */
    val firstSound: FirstSound? = null,
    /** Decision to the reply's first text reaching the phone (the model's, or the engine's first sentence). */
    val firstTextAfterDecisionMs: Long? = null,
    /** The voice's own share: the answer's first clip asked of the voice to its first audio in hand. */
    val voiceFirstAudioMs: Long? = null,
    /** Decision to the answer's first audio in hand (`eot_reply_ms`). */
    val answerInHandAfterDecisionMs: Long? = null,
    /**
     * Decision to the answer's first audio written to the player: in hand plus the time a filler clip
     * held the player (`answer_hold_ms`). Playback starts a few tens of ms later; that is not measured
     * per turn. This is "the answer", and never the acknowledgement ([firstSound]).
     */
    val answerAfterDecisionMs: Long? = null,
    /** Decision to the reply's audio drained (played to the end). Null when cut or never spoken. */
    val replyEndAfterDecisionMs: Long? = null,
    /** Requests asked again this turn (`transcript`, `transcript_hedge`, `voice`), in order. */
    val retried: List<String> = emptyList(),
    /** Fallbacks this turn (`voice_default`, `voice_to_cloud`), in order. */
    val fellBack: List<String> = emptyList(),
    /** How the reply was cut (`barge_in`, `tap`), or null. */
    val cut: String? = null,
    /** What failed (`engine_lost`, `voice_lost`, `transcript`), in order. */
    val failed: List<String> = emptyList(),
    /** Null while the turn is live; set once it is final. */
    val outcome: Outcome? = null,
) {
    val isFinal: Boolean get() = outcome != null

    /** His last voiced frame to the answer's first audio at the player: the whole wait. Null unless both measured. */
    val totalMs: Long?
        get() = speechToDecisionMs?.let { s -> answerAfterDecisionMs?.let { s + it } }

    enum class AnswerPath { PHONE_LOOP, ENGINE }

    /** One model round: its first token, from that round's request sent (`llm_first_ms`). */
    data class ModelRound(val round: Int, val firstTokenMs: Long)

    /** One tool. [ms] is null when the engine ran it: the phone sees its name, not its time. */
    data class ToolTime(val name: String, val ms: Long?)

    /**
     * The first sound and when it was HEARD (the playback head moved past its first frames), from the
     * decision. [kind] [Kind.ANSWER] means nothing played before the answer.
     */
    data class FirstSound(val kind: Kind, val heardAfterDecisionMs: Long) {
        enum class Kind { ACK, TASK_LINE, WAIT_LINE, ANSWER }
    }

    enum class Outcome {
        /** The answer's audio reached the player and was not cut. */
        ANSWERED,

        /** He (or a tap) cut the turn; [answerAfterDecisionMs] says whether the answer had started. */
        CUT,

        /** Something failed ([failed]) and no answer audio reached the player. */
        FAILED,

        /** Ended without an answer and without a failure: noise, a merged half, a stop. */
        UNANSWERED,
    }
}
