package com.kevin.legion.service.cascade

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Whether the streaming transcriber ([StreamingGeminiStt]) may open a socket, for the whole process.
 * One instance ([PROCESS]) is handed to every conversation's transcriber by
 * [CascadeSession.defaultCloudSpeech], so a service that hangs costs one wait, not one per conversation:
 * most conversations are one or two turns, and a per-conversation count would never trip.
 *
 * - A refusal that would only come again ([FATAL]: the key, a bad request) turns streaming off at once.
 * - Any other fault counts, a busy service (429, 503) included: [FAULTS_IN_A_ROW] in a row, or
 *   [FAULTS_IN_WINDOW] within [OFF_MS], turn it off. After a fault the next final wait is the short
 *   one ([shortWait]).
 * - Off lasts [OFF_MS], doubled on each trip with no prompt final between ([MAX_DOUBLINGS]). When it
 *   ends, one utterance probes on the short wait, and one more fault turns it off again.
 * - A prompt final clears the trip, the run and the doubling; the window's faults only age out.
 * - [NOISY] outcomes (a noisy room) and [NEUTRAL] ones neither count nor reset. Noise is counted for
 *   the log ([noise]).
 *
 * In memory only. A process restart pays one more trip (at most [LiveSttWire.FINAL_TIMEOUT_MS] plus
 * [LiveSttWire.PROMPT_FINAL_MS]); keeping it across restarts would need storage this pure class does
 * not have, for one wait per restart. Every method takes the caller's clock, so a test drives time;
 * production's is [android.os.SystemClock.elapsedRealtime], which a change of the phone's time does
 * not move. Switching streaming off and on in Settings clears it ([reset]).
 */
internal class SttStreamBreaker {
    /** Off since [at] for [forMs], because of [reason]. */
    data class Off(val reason: String, val at: Long, val forMs: Long) {
        val until: Long get() = at + forMs
    }

    private var current: Off? = null
    private var trips = 0
    private var inARow = 0
    private val recent = ArrayDeque<Long>()
    private var plainAt: Long? = null
    private var noisy = 0

    /** Why streaming is off at [now], or null while it may stream. A clock that ran backwards ends it. */
    @Synchronized
    fun off(now: Long): Off? = current?.takeIf { now - it.at in 0 until it.forMs }

    /** The last streamed outcome was a fault, and no prompt final came since: wait only the short wait. */
    @Synchronized
    fun shortWait(): Boolean = inARow > 0

    /** A setup without `customVocabulary` was the one the service took, within [OFF_MS] of [now]. */
    @Synchronized
    fun plainSetup(now: Long): Boolean = plainAt?.let { now - it in 0 until OFF_MS } == true

    /** The service refused the vocabulary and took the plain setup: send that one for [OFF_MS]. */
    @Synchronized
    fun preferPlain(now: Long) {
        plainAt = now
    }

    /** How many streamed finals this process sent to the batch path as a noisy room's. */
    @Synchronized
    fun noise(): Int = noisy

    /** One streamed utterance's outcome ([token]: null for a prompt final); the [Off] it started, or null. */
    @Synchronized
    fun settle(token: String?, now: Long): Off? {
        while (recent.isNotEmpty() && now - recent.first() !in 0 until OFF_MS) recent.removeFirst()
        if (token == null) {
            current = null
            trips = 0
            inARow = 0
            return null
        }
        return when (token) {
            in NOISY -> {
                noisy++
                null
            }
            in NEUTRAL -> null
            in FATAL -> trip(token, now)
            else -> {
                inARow++
                recent.addLast(now)
                if (inARow >= FAULTS_IN_A_ROW || recent.size >= FAULTS_IN_WINDOW) trip(token, now) else null
            }
        }
    }

    /** He switched streaming off and on again: no pause, no run of faults, no doubling stands. */
    @Synchronized
    fun reset() {
        current = null
        trips = 0
        inARow = 0
        recent.clear()
    }

    /**
     * Settings' line under the streaming switch while it is off at [now]: why, and the time on the
     * phone's clock ([wallNow], [zone]) it is tried again, in the phone's 12- or 24-hour form
     * ([hour24]). Null while it may stream.
     */
    @Synchronized
    fun pausedWords(now: Long, wallNow: Long, zone: ZoneId, hour24: Boolean): String? {
        val o = off(now) ?: return null
        val at = Instant.ofEpochMilli(wallNow + (o.until - now)).atZone(zone)
        val clock = if (hour24) HOUR_MINUTE else HOUR_MINUTE_12
        return "Paused after ${reasonWords(o.reason)}, trying again at ${clock.format(at)}"
    }

    /** Off from [now]; nothing when it already is (an overlapping utterance's fault). */
    private fun trip(token: String, now: Long): Off? {
        if (off(now) != null) return null
        val next = Off(token, now, OFF_MS shl minOf(trips, MAX_DOUBLINGS))
        trips++
        current = next
        return next
    }

    companion object {
        /** The one every conversation shares ([CascadeSession.defaultCloudSpeech]). */
        val PROCESS = SttStreamBreaker()

        /**
         * One hour. Streaming only saves a few hundred ms a turn, and the batch path carries every turn
         * while it is off, so an hour off costs little; a shorter time pays a probe more often against
         * a service that is down for good. Doubled on each trip with no prompt final between: 1, 2, 4,
         * then 8 h.
         */
        const val OFF_MS = 60L * 60 * 1000
        const val MAX_DOUBLINGS = 3
        const val FAULTS_IN_A_ROW = 2
        const val FAULTS_IN_WINDOW = 3

        /**
         * Refusals that would only come again: streaming is off at once ([OFF_MS]). A busy service
         * (`server_error_quota`, `server_error_unavailable`) is not one: it counts as a fault.
         */
        val FATAL = setOf(
            "server_error_auth",
            "server_error_bad_request",
        )

        private val HOUR_MINUTE: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
        private val HOUR_MINUTE_12: DateTimeFormatter = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

        /** A fault token as Settings says it; never the token itself. */
        private fun reasonWords(token: String): String = when {
            token == "server_error_auth" -> "a refused key"
            token == "server_error_bad_request" -> "a refused request"
            token.startsWith("server_error_") -> "a busy service"
            token in SLOW -> "slow answers"
            token.endsWith("_network") || token == StreamingGeminiStt.SOCKET_CLOSED -> "dropped connections"
            else -> "errors"
        }

        private val SLOW = setOf(
            "final_timeout",
            "no_final_after_interim",
            "no_final_after_end",
            StreamingGeminiStt.SLOW_FINAL,
            StreamingGeminiStt.SETUP_TIMEOUT,
        )

        /** Signs of a noisy room, not of a broken service: the turn pays the batch call it would anyway. */
        val NOISY = setOf(
            StreamingGeminiStt.SECOND_OPINION,
            StreamingGeminiStt.NO_WORDS_HEARD,
            StreamingGeminiStt.EMPTY_FINAL,
        )

        /** Outcomes that say nothing about the service: nothing said, all quiet, off, a cancel, a timeout. */
        val NEUTRAL = setOf(
            StreamingGeminiStt.TOO_SHORT,
            StreamingGeminiStt.QUIET,
            StreamingGeminiStt.STREAM_OFF,
            StreamingGeminiStt.CANCELLED,
            StreamingGeminiStt.TIMEOUT,
        )
    }
}
