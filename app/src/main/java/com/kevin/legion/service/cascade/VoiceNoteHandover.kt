package com.kevin.legion.service.cascade

import com.kevin.legion.voice.VoiceNoteStartResult
import java.util.concurrent.atomic.AtomicReference

/**
 * "Start recording" asked by voice, inside a voice conversation (Kevin, 2026-12-02, relay census
 * review finding 3).
 *
 * The conversation holds [com.kevin.legion.voice.MicArbiter.Claimant.LIVE_TURN] for as long as it
 * is open, and a voice note does not outrank it by design, so a recorder started mid-conversation
 * is always refused ("the microphone is in use"). The ask is therefore ARMED, the reply says its
 * words, the conversation closes (releasing the mic claim), and only then does the recorder start.
 * The order is the whole point: [closeThenStart] never starts before [close] has returned.
 *
 * Nothing is asserted that was not observed: the tool result says the recording will start as the
 * conversation closes; a refusal after the close is shown as a notice, since nothing can speak.
 */
internal class VoiceNoteHandover {
    private class Request(val kind: String, val title: String?)

    private val pending = AtomicReference<Request?>(null)

    /** A start is waiting for the conversation to close. */
    val armed: Boolean get() = pending.get() != null

    fun arm(kind: String, title: String?) {
        pending.set(Request(kind, title))
    }

    /** The ask is dropped (a close that is not the end of a conversation: nothing starts). */
    fun disarm() {
        pending.set(null)
    }

    /**
     * Runs [close] (the session's full release, mic claim included), then the armed start, if
     * any. A refusal reaches [refused] with the recorder's own words. With nothing armed this is
     * just [close].
     */
    suspend fun closeThenStart(
        close: suspend () -> Unit,
        start: suspend (kind: String, title: String?) -> VoiceNoteStartResult,
        refused: (String) -> Unit,
    ) {
        val request = pending.getAndSet(null)
        close()
        if (request == null) return
        val result = start(request.kind, request.title)
        if (result is VoiceNoteStartResult.Refused) refused(result.reason)
    }

    companion object {
        /** What the model says before the conversation closes (Kevin's wording). */
        const val SAY = "Recording now. Say stop recording or tap stop when you're done."
    }
}
