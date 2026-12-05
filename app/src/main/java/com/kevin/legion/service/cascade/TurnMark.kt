package com.kevin.legion.service.cascade

import com.kevin.legion.service.cascade.TurnTiming.FirstSound

/**
 * One timing mark of a turn of his, taken beside the `LIVE_LATENCY` line the voice loop already
 * writes for it, and what it does to the [TurnTiming] record. Instants are wall clock (ms since
 * epoch); each becomes ms after the record's decision.
 */
internal sealed interface TurnMark {
    fun applyTo(t: TurnTiming): TurnTiming

    /** True: the turn is final after this mark. */
    val ends: Boolean get() = false

    /**
     * His final transcript was in hand at [atMs]. [eotAtMs] is the caller's own turn, so a queued turn's
     * transcript never lands on the turn after it. [engine]: the engine transcribed him; [draft]: an
     * early cloud transcript started at a pause was kept.
     */
    data class Transcript(
        val eotAtMs: Long,
        val atMs: Long,
        val backend: SpeechBackend.Kind,
        val engine: Boolean,
        val draft: Boolean,
    ) : TurnMark {
        override fun applyTo(t: TurnTiming): TurnTiming {
            if (eotAtMs != t.decisionAtMs) return t
            val who = when {
                draft -> "cloud_draft"
                engine -> "engine"
                else -> backend.token
            }
            return t.copy(transcriptAfterDecisionMs = atMs - t.decisionAtMs, speechBackend = who)
        }
    }

    /** The turn was routed: the engine answers, or the phone loop ([draftKept]: a kept draft, never on the engine). */
    data class Routed(val engine: Boolean, val draftKept: Boolean) : TurnMark {
        override fun applyTo(t: TurnTiming) = t.copy(
            path = if (engine) TurnTiming.AnswerPath.ENGINE else TurnTiming.AnswerPath.PHONE_LOOP,
            draftKept = draftKept && !engine,
        )
    }

    /** A phone loop round's first token, [ms] after its request was sent. */
    data class FirstToken(val round: Int, val ms: Long) : TurnMark {
        override fun applyTo(t: TurnTiming) = t.copy(rounds = t.rounds + TurnTiming.ModelRound(round, ms))
    }

    /** A tool finished; [ms] null for one the engine ran (the phone did not time it). */
    data class Tool(val name: String, val ms: Long?) : TurnMark {
        override fun applyTo(t: TurnTiming) = t.copy(tools = t.tools + TurnTiming.ToolTime(name, ms))
    }

    /** The reply's text reached the phone at [atMs]; only the first counts. */
    data class FirstText(val atMs: Long) : TurnMark {
        override fun applyTo(t: TurnTiming) =
            if (t.firstTextAfterDecisionMs != null) t else t.copy(firstTextAfterDecisionMs = atMs - t.decisionAtMs)
    }

    /**
     * The first sound ([TurnGap]'s kind: `backchannel`, `tool`, `wait`, `answer`) was heard at [atMs].
     * Null [atMs]: handed over and never heard, which is not a measurement and is not kept.
     */
    data class Heard(val kind: String?, val atMs: Long?) : TurnMark {
        override fun applyTo(t: TurnTiming): TurnTiming {
            val k = KINDS[kind] ?: return t
            return atMs?.let { t.copy(firstSound = FirstSound(k, it - t.decisionAtMs)) } ?: t
        }

        private companion object {
            val KINDS = mapOf(
                TurnGap.BACKCHANNEL to FirstSound.Kind.ACK,
                TurnGap.TOOL to FirstSound.Kind.TASK_LINE,
                TurnGap.WAIT to FirstSound.Kind.WAIT_LINE,
                TurnGap.ANSWER to FirstSound.Kind.ANSWER,
            )
        }
    }

    /** The answer's first audio was in hand at [atMs]; [askedAtMs]: its first clip was asked of the voice. */
    data class AnswerInHand(val atMs: Long, val askedAtMs: Long?) : TurnMark {
        override fun applyTo(t: TurnTiming) = t.copy(
            answerInHandAfterDecisionMs = atMs - t.decisionAtMs,
            voiceFirstAudioMs = askedAtMs?.let { atMs - it },
        )
    }

    /** The answer's first audio was written to the player at [atMs], after any filler holding it. */
    data class AnswerPlaying(val atMs: Long) : TurnMark {
        override fun applyTo(t: TurnTiming) =
            if (t.answerAfterDecisionMs != null) t else t.copy(answerAfterDecisionMs = atMs - t.decisionAtMs)
    }

    /** The reply's audio drained at [atMs]. */
    data class ReplyEnded(val atMs: Long) : TurnMark {
        override val ends get() = true
        override fun applyTo(t: TurnTiming) = t.copy(replyEndAfterDecisionMs = atMs - t.decisionAtMs)
    }

    /** The reply was cut ([source]: `barge_in`, `tap`). */
    data class Cut(val source: String) : TurnMark {
        override val ends get() = true
        override fun applyTo(t: TurnTiming) = t.copy(cut = source)
    }

    /** Something failed: `engine_lost`, `voice_lost`, `transcript`. */
    data class Failed(val what: String) : TurnMark {
        override fun applyTo(t: TurnTiming) = t.copy(failed = t.failed + what)
    }

    /** A fallback: `voice_default` (the cloud voice's default voice), `voice_to_cloud` (a reply said again). */
    data class FellBack(val what: String) : TurnMark {
        override fun applyTo(t: TurnTiming) = t.copy(fellBack = t.fellBack + what)
    }

    /** A request asked again: `transcript`, `transcript_hedge`, `voice`. */
    data class Retried(val what: String) : TurnMark {
        override fun applyTo(t: TurnTiming) = t.copy(retried = t.retried + what)
    }

    /** The turn's work is over (answered, dropped or failed). */
    data object Finish : TurnMark {
        override val ends get() = true
        override fun applyTo(t: TurnTiming) = t
    }

    companion object {
        /**
         * The mark in one of [CloudSpeech]'s own log lines (`stt_cloud_retry ...`), or null. Only the
         * line's first token is read.
         */
        fun ofSpeechLine(line: String): TurnMark? = when (line.substringBefore(' ')) {
            "stt_cloud_retry" -> Retried("transcript")
            "stt_cloud_hedge" -> Retried("transcript_hedge")
            "tts_cloud_retry" -> Retried("voice")
            "tts_voice_fallback" -> FellBack("voice_default")
            else -> null
        }
    }
}
