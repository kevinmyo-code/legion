package com.kevin.legion.service.cascade

/**
 * A barge-in that may not be one: a cough, the TV, a door (board card voice-bargein-resume, contract
 * section 3). The gate fires exactly as before, with no grace added (Kevin, 2026-11-19, Q2: the phone's
 * stays none); what changes is what the fire does. The reply pauses where it is, and the words of the
 * utterance the fire started decide:
 *
 * ```
 * PLAYING --fire, the reply's text all written--> HELD --nothing said ([nothingSaid])--> RESUMED
 *                                                      --anything else-----------------> CANCELLED
 * PLAYING --fire, the reply still being written--------------------------------------> CANCELLED
 * ```
 *
 * - **Held only once the reply's text is all written** ([ReplySpeaker.textDone]): by then the turn's
 *   model and every tool it called have finished, so nothing can start while it waits. Earlier, a fire
 *   cuts at once, as it always did, so a real barge-in still stops a write, a taint or a turn exactly
 *   as before.
 * - **RESUMED**: playback goes on from the frame it paused at (the track keeps its buffer); his
 *   utterance is dropped as if never heard. The gate is not armed again: one fire per reply.
 * - **CANCELLED**: today's cut, then his turn as an unheld barge-in's: its start, then its end, in
 *   that order, both held until now ([Released]).
 *
 * [U] is the session's utterance; the class itself only keeps it. Every call takes the object's lock:
 * [hold] and [attach] come from the mic thread, the rest from the session's loop.
 */
internal class BargeHold<U : Any> {

    /** What a cut must replay: his utterance, whether its start waited, and its end if it came. */
    data class Released<U>(val utt: U?, val startHeld: Boolean, val end: (() -> Unit)?)

    private var open = false
    private var utt: U? = null
    private var startHeld = false
    private var end: (() -> Unit)? = null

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
        true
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

    /** His held utterance ended: [replay] is its end of turn, run only if the hold is cut. False when not held. */
    fun ended(u: U, replay: () -> Unit): Boolean = synchronized(this) {
        if (!open || utt !== u) return false
        end = replay
        true
    }

    /** Closes the hold; what it held, or null when none was open. */
    fun release(): Released<U>? = synchronized(this) {
        if (!open) return null
        val r = Released(utt, startHeld, end)
        open = false
        utt = null
        startHeld = false
        end = null
        r
    }

    companion object {
        /** The transcriber's own word for an utterance cancelled under it. */
        const val CANCELLED = "cancelled"

        /**
         * Whether the held utterance said nothing, so the reply plays on: a blank transcript, one
         * [SttGuard] drops as noise ([SttGuard.SILENT_REASONS], the drops the phone already answers
         * with silence), or an utterance cancelled under it. [stop] is a voiced stop phrase, a cut even
         * where the guard would drop it, as in [CascadeSession.runTurn]. [drop] is the guard's drop
         * reason, null when it kept the words. Anything else is his: words, a language the guard will
         * not take, a transcriber that failed or timed out.
         */
        fun nothingSaid(stt: SttResult, stop: Boolean, drop: String?): Boolean = when (stt) {
            is SttResult.Failed -> stt.reason == CANCELLED
            is SttResult.Text -> !stop && (stt.text.isBlank() || (drop != null && drop in SttGuard.SILENT_REASONS))
        }
    }
}
