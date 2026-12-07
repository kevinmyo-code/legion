package com.kevin.legion.service.cascade

/**
 * One turn of his, timed on the phone, for the on-screen readout (Settings > Assistant > Show turn
 * timing). Built by [TurnTimingMarks] from the marks the voice loop already takes for its
 * `LIVE_LATENCY` lines; published by [TurnTimingFeed]. A screen renders it as is: no log parsing.
 *
 * **Clocks.** Every `...AfterDecisionMs` counts from the phone's end-of-turn decision
 * ([decisionAtMs]), not from his last word: [speechToDecisionMs] is that offset, measured separately
 * (about 0.3-0.6 s on the 2026-12-04 bench). All on the phone's wall clock, not a monotonic one: the
 * zero and the first-sound stamps are the voice loop's own wall-clock marks, the ones its LIVE_LATENCY
 * lines are built on, so the readout and the log agree to the millisecond.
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
    /**
     * Why the phone decided he had finished (the wire of
     * [com.kevin.legion.service.turn.EndOfTurnPolicy.Reason]: `early`, `finished`, `base`, `extended`,
     * `cap`, `short`, `fallback`) and the silence it ended on. Null: no detector end marked
     * (the laptop or a service ended the turn, or the mark has not come yet).
     */
    val end: End? = null,
    /**
     * Decision to his final transcript in hand. Null for a turn queued behind the one before it: its
     * words were read only when that turn finished, so when they came in is not known.
     */
    val transcriptAfterDecisionMs: Long? = null,
    /** Who transcribed him: `engine`, `cloud`, `laptop`, or `cloud_draft` (an early transcript started at a pause). */
    val speechBackend: String? = null,
    /** Which brain answered; null until the turn was routed (or never, when nothing was answered). */
    val path: AnswerPath? = null,
    /**
     * The answer was a draft the phone started at a pause and kept ([SpeculativeAnswer]): its round 1
     * first token is not timed from its request ([ModelRound.firstTokenMs] is null).
     */
    val draftKept: Boolean = false,
    /**
     * The phone loop's model rounds and the tools, in the order they came in: a read the router ran
     * before round 1 is listed before it. No rounds on an engine turn: the phone does not see them.
     */
    val thinking: List<Step> = emptyList(),
    /** The first thing he heard after his turn, and what it was. Null: nothing measured as heard yet. */
    val firstSound: FirstSound? = null,
    /** Decision to the reply's first text reaching the phone (the model's, or the engine's first sentence). */
    val firstTextAfterDecisionMs: Long? = null,
    /** The voice's own share: the answer's first clip asked of the voice to its first audio in hand. */
    val voiceFirstAudioMs: Long? = null,
    /** Decision to the answer's first audio in hand (`eot_reply_ms`). */
    val answerInHandAfterDecisionMs: Long? = null,
    /**
     * Decision to the answer's first audio WRITTEN to the player, after any filler that held the play
     * gate. Kept for comparison, never drawn: a filler queued in the same track is still ahead of it.
     */
    val answerWrittenAfterDecisionMs: Long? = null,
    /**
     * Decision to the answer's first audio HEARD: the playback head passed every frame written before
     * it, as for [firstSound]. This is "the answer", and never the acknowledgement. LIVE_LATENCY peer:
     * `tts_first_audio played_ms` (the same watch on the same frames); with nothing played before the
     * answer, also the first-sound line's `first_sound_ms` with `kind=answer`.
     */
    val answerHeardAfterDecisionMs: Long? = null,
    /** Decision to the reply's audio drained (played to the end). Null when cut or never spoken. */
    val replyEndAfterDecisionMs: Long? = null,
    /** Requests asked again this turn (`transcript`, `transcript_hedge`, `voice`), in order. */
    val retried: List<String> = emptyList(),
    /** Fallbacks this turn (`voice_default`, `voice_model`, `voice_to_cloud`), in order. */
    val fellBack: List<String> = emptyList(),
    /** How the reply was cut (`barge_in`, `tap`, `speech_during_tools`), or null. */
    val cut: String? = null,
    /** What failed (`engine_lost`, `voice_lost`, `transcript`), in order. */
    val failed: List<String> = emptyList(),
    /** Null while the turn is live; set once it is final. */
    val outcome: Outcome? = null,
) {
    val isFinal: Boolean get() = outcome != null

    /** His last voiced frame to the answer's first word heard: the whole wait. Null unless both measured. */
    val totalMs: Long?
        get() = speechToDecisionMs?.let { s -> answerHeardAfterDecisionMs?.let { s + it } }

    /** [PHONE_COMMAND]: a simple command the phone did itself, with no model round (ADR 0088). */
    enum class AnswerPath { PHONE_LOOP, ENGINE, PHONE_COMMAND }

    /** A model round or a tool, under "thinking". */
    sealed interface Step

    /** The end-of-turn decision: its reason's wire and the silence it ended on, in ms. */
    data class End(val reason: String, val silenceMs: Long)

    /**
     * Round 1 waited [ms] for the conversation's prompt and live context (place, last chats), built at
     * open: time inside "thinking" before any request was sent (2026-12-07, the 9:26 turn's 2 s).
     */
    data class PromptWait(val ms: Long) : Step

    /**
     * One model round: its first token, from that round's request sent (`llm_first_ms`). Null for a
     * kept draft's round 1, whose first token is counted from when the draft was kept, not its request.
     */
    data class ModelRound(val round: Int, val firstTokenMs: Long?) : Step

    /**
     * One tool. [ms] is null when the engine ran it: the phone sees its name, not its time. [used]
     * false: code's read before round 1 ran and was not put in the turn, so the answer did not come from it.
     */
    data class ToolTime(val name: String, val ms: Long?, val used: Boolean = true) : Step

    /**
     * The first sound and when it was HEARD (the playback head moved past its first frames), from the
     * decision. [kind] [Kind.ANSWER] means nothing played before the answer: then it is the answer's heard time.
     */
    data class FirstSound(val kind: Kind, val heardAfterDecisionMs: Long) {
        enum class Kind { ACK, TASK_LINE, WAIT_LINE, ANSWER }
    }

    enum class Outcome {
        /** The answer's audio was written to the player and was not cut. */
        ANSWERED,

        /** He (or a tap) cut the turn; [answerHeardAfterDecisionMs] says whether the answer was heard. */
        CUT,

        /** Something failed ([failed]) and no answer audio reached the player. */
        FAILED,

        /** Ended without an answer and without a failure: noise, a merged half, a stop. */
        UNANSWERED,
    }
}
