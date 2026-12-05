package com.kevin.legion.service.cascade

import com.kevin.legion.service.local.LocalCommand
import com.kevin.legion.service.local.LocalCommandMatcher
import com.kevin.legion.service.local.MediaAction

/**
 * Where the shared matcher's reading is right for Live but doubtful on the cascade (review of
 * 2026-12-05): any of these is a miss, and the model answers as it would have. The shared matcher
 * is untouched, so Live reads exactly as before. A confident wrong action is the failure; a miss
 * only costs a model round.
 */
internal object PhoneCommandDoubts {

    /** Whether [command], as the matcher read [heard], is left to the model; [ringing]: an alarm or timer rings. */
    fun doubtful(command: LocalCommand, heard: String, companionName: String, ringing: Boolean): Boolean {
        val words = LocalCommandMatcher.tokens(heard)
        return asks(heard, words, companionName) || stutters(words) || doubtfulKind(command, words, ringing)
    }

    @Suppress("CyclomaticComplexMethod") // one line per command kind, each with its own reason
    private fun doubtfulKind(command: LocalCommand, words: List<String>, ringing: Boolean): Boolean = when (command) {
        // The cascade's own stop rule closes a conversation, and it leaves "never mind" after a
        // question to the model (2026-11-23): that rule decides, before this one runs.
        LocalCommand.Sleep -> true
        // "Open the garage" is the garage door's sentence and "show me my agenda" another tool's; a
        // screen said "Opening X." with nothing observed and skipped the executor and its audit row.
        is LocalCommand.OpenScreen -> true
        // "Alarm for 12 tonight" set noon and "2 at night" 2 pm: a night word with an hour that
        // reads as afternoon is not a clear time. "12 in the evening" set noon too.
        is LocalCommand.Alarm -> (words.any { it in NIGHT } && command.hour in AFTERNOON_FROM..AFTERNOON_TO) ||
            ("evening" in words && command.hour == NOON)
        // While an alarm or timer rings, "pause" or "turn it down" may be meant for the ring, which
        // neither tool touches: it said "Done." and the ring went on.
        // "Play that again" is not resume; "go back" alone may be the app, not the music.
        is LocalCommand.Media -> ringing || "again" in words ||
            (command.action == MediaAction.PREVIOUS && words.none { it in PREVIOUS_SURE })
        // "Remove the tick from groceries" unticks one line; clearing is never the reading.
        is LocalCommand.ClearTicked -> words.any { it in UNTICK }
        is LocalCommand.Volume -> ringing
        is LocalCommand.Timer -> false
    }

    /**
     * A question, by its transcript's own mark, unless it is a polite command ("Could you pause the
     * music?"): "Next week?" or "Pause?" answers or asks something, which only the model can tell.
     */
    private fun asks(heard: String, words: List<String>, companionName: String): Boolean {
        val name = LocalCommandMatcher.tokens(companionName).toSet()
        val first = words.firstOrNull { it !in name }
        return heard.trimEnd().endsWith('?') && (first == null || first !in POLITE)
    }

    /** Two or three words said twice in a row ("ten minutes ten minutes"): a stutter, never twice the timer. */
    private fun stutters(words: List<String>): Boolean = (2..LONGEST_STUTTER).any { n ->
        (0..words.size - 2 * n).any { i -> words.subList(i, i + n) == words.subList(i + n, i + 2 * n) }
    }

    private val NIGHT = setOf("tonight", "night")

    /** 12 and 1 to 5 o'clock, which the matcher's "tonight is pm" reads as noon to 5 pm (hours 12 to 17). */
    private const val NOON = 12
    private const val AFTERNOON_FROM = NOON
    private const val AFTERNOON_TO = 17
    private const val LONGEST_STUTTER = 3
    private val POLITE = setOf("can", "could", "would", "will")
    private val PREVIOUS_SURE = setOf("previous", "music", "song", "track", "playback", "tune")
    private val UNTICK = setOf("tick", "ticks", "untick", "unticked", "uncheck", "unchecked", "uncross", "uncrossed")
}
