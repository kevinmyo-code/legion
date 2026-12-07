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
     * His final transcript was in hand at [atMs]; null for a turn queued behind another, read when that
     * one finished. [engine]: the engine transcribed him; [draft]: an early cloud transcript started at
     * a pause was kept.
     */
    data class Transcript(
        val atMs: Long?,
        val backend: SpeechBackend.Kind,
        val engine: Boolean,
        val draft: Boolean,
    ) : TurnMark {
        override fun applyTo(t: TurnTiming): TurnTiming {
            val who = when {
                draft -> "cloud_draft"
                engine -> "engine"
                else -> backend.token
            }
            return t.copy(transcriptAfterDecisionMs = atMs?.let { it - t.decisionAtMs }, speechBackend = who)
        }
    }

    /**
     * The turn was routed: the engine answers, the phone did a simple command with no model ([phoneCommand],
     * [PhoneCommands]), or the phone loop ([draftKept]: a kept draft, never on the engine).
     */
    data class Routed(val engine: Boolean, val draftKept: Boolean, val phoneCommand: Boolean = false) : TurnMark {
        override fun applyTo(t: TurnTiming) = t.copy(
            path = when {
                engine -> TurnTiming.AnswerPath.ENGINE
                phoneCommand -> TurnTiming.AnswerPath.PHONE_COMMAND
                else -> TurnTiming.AnswerPath.PHONE_LOOP
            },
            draftKept = draftKept && !engine,
        )
    }

    /**
     * A phone loop round's first token, [ms] after its request was sent. A kept draft's round 1 is
     * replayed from when it was kept (0 when it came before), so it is not timed.
     */
    data class FirstToken(val round: Int, val ms: Long) : TurnMark {
        override fun applyTo(t: TurnTiming): TurnTiming {
            val timed = ms.takeUnless { t.draftKept && round == 1 }
            return t.copy(thinking = t.thinking + TurnTiming.ModelRound(round, timed))
        }
    }

    /** The end-of-turn decision's reason ([TurnTiming.end]); the first only. */
    data class Ended(val reason: String, val silenceMs: Long) : TurnMark {
        override fun applyTo(t: TurnTiming) = if (t.end != null) t else t.copy(end = TurnTiming.End(reason, silenceMs))
    }

    /** Round 1 waited [ms] for the prompt and live context ([TurnTiming.PromptWait]). */
    data class PromptWait(val ms: Long) : TurnMark {
        override fun applyTo(t: TurnTiming) = t.copy(thinking = t.thinking + TurnTiming.PromptWait(ms))
    }

    /** A tool finished; [ms] null for one the engine ran (the phone did not time it). */
    data class Tool(val name: String, val ms: Long?) : TurnMark {
        override fun applyTo(t: TurnTiming) = t.copy(thinking = t.thinking + TurnTiming.ToolTime(name, ms))
    }

    /** Code's read before round 1 (the turn's first [name] tool) ran and was not put in the turn. */
    data class ToolUnused(val name: String) : TurnMark {
        override fun applyTo(t: TurnTiming): TurnTiming {
            val i = t.thinking.indexOfFirst { it is TurnTiming.ToolTime && it.name == name }
            val read = t.thinking.getOrNull(i) as? TurnTiming.ToolTime ?: return t
            return t.copy(thinking = t.thinking.toMutableList().also { it[i] = read.copy(used = false) })
        }
    }

    /** The reply's text reached the phone at [atMs]; only the first counts. */
    data class FirstText(val atMs: Long) : TurnMark {
        override fun applyTo(t: TurnTiming) =
            if (t.firstTextAfterDecisionMs != null) t else t.copy(firstTextAfterDecisionMs = atMs - t.decisionAtMs)
    }

    /**
     * A filler ([TurnGap]'s kind: `backchannel`, `tool`, `wait`) was the first sound, heard at [atMs].
     * Null [atMs]: handed over and never heard, which is not a measurement and is not kept. The
     * answer is never taken from here: its own reply marks it ([AnswerHeard]), so an answer of the
     * turn before can never be this turn's first sound. The earlier of two first sounds stands.
     */
    data class Heard(val kind: String?, val atMs: Long?) : TurnMark {
        override fun applyTo(t: TurnTiming): TurnTiming {
            val k = KINDS[kind]
            if (k == null || atMs == null) return t
            val ms = atMs - t.decisionAtMs
            val before = t.firstSound
            return if (before == null || ms < before.heardAfterDecisionMs) t.copy(firstSound = FirstSound(k, ms)) else t
        }

        private companion object {
            val KINDS = mapOf(
                TurnGap.BACKCHANNEL to FirstSound.Kind.ACK,
                TurnGap.TOOL to FirstSound.Kind.TASK_LINE,
                TurnGap.WAIT to FirstSound.Kind.WAIT_LINE,
            )
        }
    }

    /** The answer's first audio was in hand at [atMs]; [askedAtMs]: its first clip asked of the voice. First only. */
    data class AnswerInHand(val atMs: Long, val askedAtMs: Long?) : TurnMark {
        override fun applyTo(t: TurnTiming) = if (t.answerInHandAfterDecisionMs != null) {
            t
        } else {
            t.copy(
                answerInHandAfterDecisionMs = atMs - t.decisionAtMs,
                voiceFirstAudioMs = askedAtMs?.let { atMs - it },
            )
        }
    }

    /** The answer's first audio was written to the player at [atMs], after any filler holding the gate. First only. */
    data class AnswerWritten(val atMs: Long) : TurnMark {
        override fun applyTo(t: TurnTiming) = if (t.answerWrittenAfterDecisionMs != null) {
            t
        } else {
            t.copy(answerWrittenAfterDecisionMs = atMs - t.decisionAtMs)
        }
    }

    /**
     * The playback head passed every frame written before the answer's first audio at [atMs]: the
     * answer is being heard. First only; with no filler heard before it, it is the first sound too.
     */
    data class AnswerHeard(val atMs: Long) : TurnMark {
        override fun applyTo(t: TurnTiming): TurnTiming {
            if (t.answerHeardAfterDecisionMs != null) return t
            val ms = atMs - t.decisionAtMs
            return t.copy(
                answerHeardAfterDecisionMs = ms,
                firstSound = t.firstSound ?: FirstSound(FirstSound.Kind.ANSWER, ms),
            )
        }
    }

    /** The reply's audio drained at [atMs]. */
    data class ReplyEnded(val atMs: Long) : TurnMark {
        override val ends get() = true
        override fun applyTo(t: TurnTiming) = t.copy(replyEndAfterDecisionMs = atMs - t.decisionAtMs)
    }

    /** The reply was cut ([source]: `barge_in`, `tap`, `speech_during_tools`). */
    data class Cut(val source: String) : TurnMark {
        override val ends get() = true
        override fun applyTo(t: TurnTiming) = t.copy(cut = source)
    }

    /** Something failed: `engine_lost`, `voice_lost`, `transcript`. */
    data class Failed(val what: String) : TurnMark {
        override fun applyTo(t: TurnTiming) = t.copy(failed = t.failed + what)
    }

    /**
     * A fallback: `voice_default` (the cloud voice's default voice), `voice_model` (its standard model),
     * `voice_to_cloud` (a reply said again).
     */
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
         * The mark in one of [CloudSpeech]'s own log lines (`stt_cloud_retry ...`), or null. The line's
         * first token says which; a warm-up fetch's line (`warm=1`) is no turn's and is null.
         */
        fun ofSpeechLine(line: String): TurnMark? = if (WARM in line.split(' ')) {
            null
        } else {
            when (line.substringBefore(' ')) {
                "stt_cloud_retry" -> Retried("transcript")
                "stt_cloud_hedge" -> Retried("transcript_hedge")
                "tts_cloud_retry" -> Retried("voice")
                "tts_voice_fallback" -> FellBack("voice_default")
                "tts_model_fallback" -> FellBack("voice_model")
                else -> null
            }
        }

        /** True for a line about transcribing him (`stt_...`); false for one about the voice. */
        fun isSpeechToText(line: String): Boolean = line.startsWith("stt_")

        private const val WARM = "warm=1"
    }
}
