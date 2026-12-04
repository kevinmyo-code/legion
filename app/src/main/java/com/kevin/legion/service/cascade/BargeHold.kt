package com.kevin.legion.service.cascade

import com.kevin.legion.service.WakePhrases
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * A barge-in that may not be one: a cough, the TV, a door (board card voice-bargein-resume, contract
 * section 3). The gate fires exactly as before, with no grace added (Kevin, 2026-11-19, Q2: the phone's
 * stays none); what changes is what the fire does. The reply pauses where it is, and the words of the
 * utterance the fire started decide:
 *
 * ```
 * PLAYING --fire, the reply's text all written--> HELD --nothing said ([decide])-------> RESUMED
 *                                                      --a stop or interrupt word-------> CANCELLED (his)
 *                                                      --anything else, or stale--------> CANCELLED
 * PLAYING --fire, the reply still being written--------------------------------------> CANCELLED
 * RESUMED --the gate listens again, a later fire--> HELD
 * ```
 *
 * - **Held only once the reply's text is all written** ([ReplySpeaker.textDone]): by then the turn's
 *   model and every tool it called have finished, so nothing can start while it waits. Earlier, a fire
 *   cuts at once, as it always did, so a real barge-in still stops a write, a taint or a turn exactly
 *   as before.
 * - **RESUMED** ([Port.playOn]): playback goes on from the frame it paused at (the track keeps its
 *   buffer); his utterance is dropped as if never heard; the gate listens again, so a real
 *   interruption over the rest of the reply still fires (review r1 H1).
 * - **CANCELLED** ([Port.cut]): today's cut, then his turn as an unheld barge-in's: its start, then
 *   its end, in that order, both held until now ([Released.replay]). A stop phrase or an interrupt
 *   word cuts through [Port.said] instead: the same cut, known to be his, so the gate never counts
 *   that fire as the reply's own echo (review M1).
 * - **Stale** (review r1 L5): a hold with no utterance of his [CascadeTimings.BARGE_ATTACH_MS] after
 *   the fire, or no decision by [CascadeTimings.UTTERANCE_CAP_MS], cuts, so a reply is never left
 *   paused until a tap.
 *
 * [U] is the session's utterance; the class only keeps it. State takes the object's lock: [hold] and
 * [attach] come from the mic thread, the rest from [scope], the session's loop.
 */
internal class BargeHold<U : Any>(private val scope: CoroutineScope, private val port: Port<U>) {

    /** What a hold needs from its session. */
    interface Port<U : Any> {
        /** His words on [u], the ones [CascadeSession.runTurn] would read next; null when a draft took them. */
        suspend fun words(u: U): SttResult?

        /** [words] is a stop phrase, voiced or not ([CascadeSession.endsConversation]). */
        fun stopWords(words: String): Boolean

        /** The companion's name as he calls it now: said alone, an interrupt ([WakePhrases.isInterrupt]). */
        fun companionName(): String

        /** The guard's verdict on [stt], with the session's names and languages ([SttGuard.verdict]). */
        fun verdict(stt: SttResult.Text): SttGuard.Verdict

        /** Nothing said: [u] goes as never heard, the reply plays on, and the gate listens again. */
        fun playOn(u: U)

        /** Anything else, or a stale hold ([reason]): today's cut, which [release]s this hold. */
        fun cut(reason: String)

        /**
         * A stop phrase or an interrupt word on [u]: his, however quiet. Today's cut, as [cut] with
         * [SAID], and the fire was not the reply's echo.
         */
        fun said(u: U)
    }

    /** What a cut must replay: his utterance, whether its start waited, and its end if it came. */
    data class Released<U>(val utt: U?, val startHeld: Boolean, val end: (() -> Unit)?) {
        /** His turn after the cut, as an unheld barge-in's: its start if it waited, then its end if it came. */
        fun replay(start: () -> Unit) {
            if (startHeld) start()
            end?.invoke()
        }
    }

    private var open = false
    private var utt: U? = null
    private var startHeld = false
    private var end: (() -> Unit)? = null
    /** Counts holds, so a watchdog only ever cuts the hold it was started for. */
    private var opened = 0
    private var watchdog: Job? = null

    val held: Boolean get() = synchronized(this) { open }

    /**
     * The gate fired over a reply whose text is all written: held. [existing] is the utterance already
     * open when it fired (his speech began before the reply), whose start has already run. False when a
     * hold is already open.
     */
    fun hold(existing: U?): Boolean = synchronized(this) {
        if (open) return false
        open = true
        utt = existing
        startHeld = false
        end = null
        opened++
        watchdog = watch(opened)
        true
    }

    /** Cuts the hold opened as [id] if it goes stale (class doc). */
    private fun watch(id: Int): Job = scope.launch {
        delay(CascadeTimings.BARGE_ATTACH_MS)
        if (stale(id, unattached = true)) {
            port.cut(NO_UTTERANCE)
        } else {
            delay(CascadeTimings.UTTERANCE_CAP_MS - CascadeTimings.BARGE_ATTACH_MS)
            if (stale(id, unattached = false)) port.cut(NO_DECISION)
        }
    }

    private fun stale(id: Int, unattached: Boolean): Boolean = synchronized(this) {
        open && opened == id && (!unattached || utt == null)
    }

    /**
     * The utterance the fire started: its start waits for the decision. A start at all means no
     * activity was open, so it replaces any [hold] took as open. False when nothing is held for it.
     */
    fun attach(u: U): Boolean = synchronized(this) {
        if (!open || startHeld) return false
        utt = u
        startHeld = true
        true
    }

    fun holds(u: U): Boolean = synchronized(this) { open && utt === u }

    /**
     * His held utterance ended: its words decide, on [scope]. [replay] is its end of turn, run only if
     * the hold is cut. False when [u] is not held: its end runs as it always did.
     */
    fun ended(u: U, replay: () -> Unit): Boolean {
        synchronized(this) {
            if (!open || utt !== u) return false
            end = replay
        }
        scope.launch { decide(u) }
        return true
    }

    private suspend fun decide(u: U) {
        val stt = port.words(u)
        // A tap, the gate turning off or the watchdog cut it while the words were on their way.
        if (!holds(u)) return
        when (decision(stt, port::stopWords, port::verdict, port.companionName())) {
            Decision.NOTHING -> if (release() != null) port.playOn(u)
            Decision.SAID -> port.said(u)
            Decision.WORDS -> port.cut(WORDS)
        }
    }

    /** What a held utterance's words decide ([decision]). */
    enum class Decision {
        /** Nothing said: the reply plays on. */
        NOTHING,

        /** A stop phrase or an interrupt word alone: cut, and it was him. */
        SAID,

        /** Anything else: cut. */
        WORDS,
    }

    /** Closes the hold; what it held, or null when none was open. */
    fun release(): Released<U>? = synchronized(this) {
        if (!open) return null
        val r = Released(utt, startHeld, end)
        open = false
        utt = null
        startHeld = false
        end = null
        watchdog?.cancel()
        watchdog = null
        r
    }

    companion object {
        /** The transcriber's own word for an utterance cancelled under it. */
        const val CANCELLED = "cancelled"

        /** [Port.cut]'s reasons, for the log. */
        const val WORDS = "words"
        const val SAID = "said"
        const val NO_UTTERANCE = "no_utterance"
        const val NO_DECISION = "no_decision"

        /**
         * What the held utterance's words decide ([stt] null: a draft took them, so they were words).
         * [Decision.NOTHING], the reply plays on: a blank transcript, one the guard drops as noise
         * ([SttGuard.SILENT_REASONS], the drops the phone already answers with silence), or an
         * utterance cancelled under it. [Decision.SAID]: a stop phrase ([stopWords]) or an interrupt
         * word ([WakePhrases.isInterrupt]: "no", "wait", [name] alone) cuts by its words alone, voiced
         * or not (review r1 H2 and r2 M1: a quiet one-word "Stop." or "No." is exactly what the noise
         * drop catches); [CascadeSession.runTurn] then reads the utterance as it reads any other.
         * [verdict] is the guard's. [Decision.WORDS] for anything else: words, a language the guard
         * will not take, a transcriber that failed or timed out.
         */
        fun decision(
            stt: SttResult?,
            stopWords: (String) -> Boolean,
            verdict: (SttResult.Text) -> SttGuard.Verdict,
            name: String,
        ): Decision = when {
            stt is SttResult.Failed -> if (stt.reason == CANCELLED) Decision.NOTHING else Decision.WORDS
            stt !is SttResult.Text -> Decision.WORDS
            stt.text.isBlank() -> Decision.NOTHING
            cutsAlone(stt.text, stopWords, name) -> Decision.SAID
            silent(verdict(stt)) -> Decision.NOTHING
            else -> Decision.WORDS
        }

        /** [words] cut the reply whatever the guard says of them: a stop phrase or an interrupt word. */
        private fun cutsAlone(words: String, stopWords: (String) -> Boolean, name: String): Boolean =
            stopWords(words) || WakePhrases.isInterrupt(words, name)

        private fun silent(v: SttGuard.Verdict): Boolean =
            v is SttGuard.Verdict.Drop && v.reason in SttGuard.SILENT_REASONS
    }
}
