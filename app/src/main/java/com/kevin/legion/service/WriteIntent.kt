package com.kevin.legion.service

/**
 * Did HIS words in this turn ask for a change? The carry's one exception (ADR 0090, amended
 * 2026-11-21): a turn that refused a change the person asked for does not carry. A copy of the
 * engine's `server/assistant/write_intent.py`, pinned by one shared case list both suites read; the
 * engine owns the rule, so a change there is a change here (the second copy, named as debt).
 *
 * Deliberately narrow and failing closed: no words, words in a language it cannot read, or no
 * match is "did not ask", so the next turn stays carried (one more ask at worst). The words are the
 * person's own, never the model's text, a tool's output or a page.
 */
object WriteIntent {
    private const val VERBS = "add|put|remember|save|note|delete|remove|cancel|move|reschedule|set|change|update|" +
        "edit|log|record|tick|untick|check off|uncheck|rename|create|make|mark|schedule|skip|archive|forget|" +
        "clear|start|finish|swap|lock|accept|dismiss|discard|draft|write|book|remind"

    private const val LEAD = "(?:please|kindly|can you|could you|would you|will you|go ahead and|" +
        "i want you to|i'd like you to|i need you to|you can|ok|okay|now|just|also|then|and|lets|let's|alfred)"

    private const val CLAUSE = "(?:^|[,.;:!?]|\\band\\b|\\bthen\\b|\\balso\\b|\\bbut\\b)"

    private val ASK = Regex("$CLAUSE\\s*(?:$LEAD\\s+)*(?:$VERBS)\\b", RegexOption.IGNORE_CASE)

    /** True when [words] ask for a change in so many words; false for null, blank or no match. */
    fun asksForChange(words: String?): Boolean {
        val text = words?.trim()?.lowercase()?.replace('\u2019', '\'').orEmpty()
        return text.isNotEmpty() && ASK.containsMatchIn(text)
    }
}
