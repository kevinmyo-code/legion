package com.kevin.legion.service.cascade

import java.util.IdentityHashMap

/**
 * A pause that ended his turn, then more speech, while the first half's transcript is still being
 * made (2026-11-21 review of the early Smart Turn end: a pause over [EndOfTurnPolicy.FINISHED_MS]
 * already ended turns this way, and an earlier end makes it likelier).
 *
 * [CascadeRules.newSpeech] only knows a turn once its words are in (`turn` is set after the
 * transcript), so speech over that window met no turn at all: the first half was answered on its
 * own, its reply could start while he was still talking, and on Bluetooth (half duplex) the mic is
 * deaf while it plays, so the second half was lost. This remembers every utterance whose transcript
 * is awaited (more than one when the second half also ended before the first half's words came).
 * If he speaks again before an utterance's words land, those words are carried into his next turn
 * instead of being answered ([textIn] true), as the merge of a turn that already has words does.
 *
 * All calls come from the session's single-threaded loop. Times never enter: only the order of
 * three events does (turn end, new speech, transcript), which a test can state with any clock.
 */
internal class FirstHalfHold {
    /** Utterances awaiting their words, each with whether he resumed speaking over it. */
    private val awaiting = IdentityHashMap<Any, Boolean>()

    /** His turn ended with [utt]: its transcript is now awaited. */
    fun turnEnded(utt: Any) {
        awaiting[utt] = false
    }

    /** He started speaking again with no turn record yet: true when this held an awaited utterance. */
    fun speechStarted(): Boolean {
        var marked = false
        for (e in awaiting.entries) {
            if (!e.value) {
                e.setValue(true)
                marked = true
            }
        }
        return marked
    }

    /** [utt]'s transcript is in: true when he resumed over it, so its words are to be carried. */
    fun textIn(utt: Any): Boolean = awaiting.remove(utt) == true

    /** The turn of [utt] is over, however it ended: nothing stale is left to hold the next one. */
    fun end(utt: Any) {
        awaiting.remove(utt)
    }
}
