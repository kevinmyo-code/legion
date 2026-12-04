package com.kevin.legion.service.cascade

/**
 * Every deadline the laptop pipeline keeps, in one place, sized to what the laptop service
 * MEASURED with Kyutai on the RTX 4060 (service report 2026-11-11, `laptop-voice-1110.md`) with
 * headroom, not to the contract's phone-side 250/400/500 ms figures (those assume a phone STT and
 * would send every reply to Live). Kevin rules on the final values; these defaults must let the
 * pipeline work. A miss is never silent: the conversation goes to the cloud voice (Live if that
 * fails too) and the log says which.
 *
 * | Deadline | Value | Measured |
 * |---|---|---|
 * | `/health` probe at open | 1.2 s | answered without touching the GPU; Tailscale adds a round trip |
 * | WebSocket open to `ready` | 2.5 s | models are already loaded when `/health` says ready |
 * | Final text after the phone ends a turn | 3.0 s | median 0.32 s, p90 0.56 s; service budget 5 s per step |
 * | First audio of a reply | 2.5 s | `tts.speak` median 0.75 s (p90 0.76); streamed text ~1.0 s |
 * | Phone silence cap when the service ends turns (`EndOfTurnPolicy.CAP_MS`) | 2.5 s | median 0.8 s, max 1.9 s |
 * | Wall-clock utterance cap | 28 s | service closes at 30 s |
 * | "Recently unreachable": skip the probe | 30 s | so the wake word does not wait out a probe while Tailscale is off |
 */
object CascadeTimings {
    const val PROBE_TIMEOUT_MS = 1_200L
    const val OPEN_TIMEOUT_MS = 2_500L

    /** Silero / Smart Turn loading on the phone (Live's own wait is similar). */
    const val MODEL_WAIT_MS = 1_500L
    const val STT_FINAL_TIMEOUT_MS = 3_000L
    const val TTS_FIRST_AUDIO_TIMEOUT_MS = 2_500L
    const val UTTERANCE_CAP_MS = 28_000L

    /**
     * A barge-in held over a paused reply ([BargeHold]) with no utterance of his this long after the
     * fire is cut (review r1 L5). His start normally follows the fire in the same mic buffer.
     */
    const val BARGE_ATTACH_MS = 1_000L
    const val RECENT_UNREACHABLE_MS = 30_000L

    /** Settings > Test connection: a person is waiting for an answer, so a little longer. */
    const val SETTINGS_TEST_TIMEOUT_MS = 3_000L

    /**
     * The cloud fallback's own deadlines ([CloudSpeech]). NOT measured yet (2026-11-15: no live call
     * from this code): sized for a whole utterance uploaded on mobile data and one model call, so an
     * unmeasured path does not quietly fall to Live on every turn. A miss still goes to Live.
     * 2026-11-18: a backstop above two tries at [GeminiStt.ATTEMPT_CAP_MS]; each try's own deadline
     * ([GeminiStt.attemptTimeoutFor]) decides, so a short turn still fails in about 7 s.
     */
    const val CLOUD_STT_FINAL_TIMEOUT_MS = 2 * GeminiStt.ATTEMPT_CAP_MS + 1_000L

    /**
     * How long the first model call waits for the conversation's live context (clock, place,
     * continuity) still building from the open; past it the call goes with the date paragraph alone.
     * Reasoned, not measured: the 11-15 phone logs show the whole prompt build at ~6.5 s cold.
     */
    const val LIVE_CONTEXT_WAIT_MS = 2_000L
    /**
     * The reply's backstop: above the clip's own two tries ([GeminiTts.FIRST_AUDIO_MS] each), so the
     * retry always gets to run before the speaker gives up on the clip.
     */
    const val CLOUD_TTS_FIRST_AUDIO_TIMEOUT_MS = 2 * GeminiTts.FIRST_AUDIO_MS + 1_500L
}
