package com.kevin.legion.service.turn

import java.util.Locale

/**
 * Whether his words so far, as the streaming transcriber guesses them, read as a finished English
 * sentence: the second signal that lets a Smart Turn "done" below [EndOfTurnPolicy.EARLY_THRESHOLD]
 * end a turn early ([EndOfTurnPolicy.EARLY_THRESHOLD_WORDS], Kevin 2026-12-07: "can u take on 1 and
 * 2?", item 2 being a lower early bar).
 *
 * Pure, and deliberately one-sided: a "no" only keeps the turn on the score-alone bar it had before,
 * so a word list that is too long costs a little speed, never a cut-off. The guess is read only when
 * it is CAUGHT UP: it changed at or after his last speech, so it has heard the end of what he said
 * (reasoned, not measured: a guess that lags by a whole word can still pass; `eot_early_resumed` in a
 * drive log, read with `eot_early_bar`, is how that shows).
 */
internal object TurnWords {
    /**
     * Words that leave an English sentence open when they come last: conjunctions, articles,
     * prepositions that need an object, possessives, fillers. Not "on", "off", "up", "in", "out",
     * "it" or "that": those end commands ("turn it on", "what's that").
     */
    val OPEN_ENDINGS: Set<String> = setOf(
        "and", "or", "but", "so", "because", "cause", "cuz", "if", "then", "than", "as", "also", "plus",
        "the", "a", "an", "to", "of", "for", "with", "from", "by", "at", "into", "onto", "about", "like",
        "my", "your", "our", "their", "his", "her", "its", "is", "are", "was", "were", "be",
        "which", "who", "whose", "when", "where", "while", "whether",
        "um", "uh", "uhm", "umm", "er", "erm", "hmm", "mm",
    )

    private val WORD = Regex("[\\p{L}\\p{N}']+")

    /** The last word of [text], lower case, or null when it has none. */
    fun lastWord(text: String): String? =
        WORD.findAll(text.replace('\u2019', '\'')).lastOrNull()?.value?.lowercase(Locale.ROOT)

    /** [text]'s last word does not leave the sentence open ([OPEN_ENDINGS]); false for no words. */
    fun endsClosed(text: String): Boolean = lastWord(text)?.let { it !in OPEN_ENDINGS } ?: false

    /**
     * His words read as finished: there are some, the guess changed at or after his last speech
     * ([guessAtMs] >= [lastSpeechAtMs], both wall clock), and the last word does not leave it open.
     */
    fun lookFinished(text: String, guessAtMs: Long, lastSpeechAtMs: Long): Boolean =
        lastSpeechAtMs > 0 && guessAtMs >= lastSpeechAtMs && endsClosed(text)
}
