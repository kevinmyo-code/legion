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
 * Nothing is asserted that was not observed (CLAUDE.md section 7, Kevin 2026-12-03, round 4): the
 * tool result says the recording will start as the conversation closes and that this is not yet
 * confirmed, and the model says only [SAY] ("Starting", an intent). The outcome is reported
 * afterwards from the recorder's own result: [RECORDING] on `Started`, and on a refusal, a throw or
 * a dropped arm a line that says in words the recording did NOT start. Every close either takes the
 * request ([take], via [closeThenStart]) or drops it with that line ([dropArmed]); an arm never
 * dangles silently.
 */
internal class VoiceNoteHandover {
    internal class Request(val kind: String, val title: String?)

    private val pending = AtomicReference<Request?>(null)

    /** A start is waiting for the conversation to close. */
    val armed: Boolean get() = pending.get() != null

    fun arm(kind: String, title: String?) {
        pending.set(Request(kind, title))
    }

    /** Takes the ask (a close that will run the start itself). Null when nothing is armed. */
    fun take(): Request? = pending.getAndSet(null)

    /**
     * Drops an armed ask that no hand-over close took (a barge-in, an error, a timeout, a user
     * cancel, a new conversation): says in words that nothing started. Returns whether one was
     * armed, so a caller can also undo the dismissal the arm set.
     */
    fun dropArmed(report: (String) -> Unit): Boolean {
        if (take() == null) return false
        report(DROPPED)
        return true
    }

    /**
     * Runs [close] (the session's full release, mic claim included), then the start of [request]
     * (taken before the close unless the caller took it earlier), if any, and reports the outcome
     * through [report] from the recorder's own result. With nothing armed this is just [close].
     */
    @Suppress("TooGenericExceptionCaught") // a recorder that throws must still tell the user in words
    suspend fun closeThenStart(
        close: suspend () -> Unit,
        start: suspend (kind: String, title: String?) -> VoiceNoteStartResult,
        report: (String) -> Unit,
        request: Request? = take(),
    ) {
        close()
        if (request == null) return
        val result = try {
            start(request.kind, request.title)
        } catch (e: Exception) {
            report("$NOT_STARTED ${e.message ?: "the recorder failed to open"}")
            return
        }
        when (result) {
            is VoiceNoteStartResult.Started -> report(RECORDING)
            is VoiceNoteStartResult.Refused -> report("$NOT_STARTED ${result.reason}")
        }
    }

    companion object {
        /** What the model says before the close: intent only, no claim that it is recording. */
        const val SAY = "Starting the recording."

        /** Shown once the recorder has actually opened. */
        const val RECORDING = "Recording. Say stop recording or tap stop when you're done."

        const val NOT_STARTED = "The recording did NOT start:"

        const val DROPPED = "The recording did NOT start: the conversation ended first."
    }
}
