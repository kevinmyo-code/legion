package com.kevin.legion.memory

/**
 * "Remember that X", read off the person's own words in code (issue #454, Kevin 2026-11-25: Alfred
 * announced "saved to memory" and saved things nobody asked him to).
 *
 * Saving is automatic now: every finished turn goes to the engine (#450), a chat's summary is
 * written when it ends (#451) and the hourly job still distils memories. So the model no longer
 * decides what to save, and the `memory` tool has no `remember` action. The one save left is the
 * one he asks for in so many words, and this object finds it: the turn pipeline
 * ([com.kevin.legion.service.conversationlog.TurnAssembler]) marks such a turn and keeps the fact,
 * in his words, as a memory, on a turn the phone's own loop answered. A turn the engine brain has is the
 * engine's to save (its router sends the same asks to its own `remember`), so each ask is kept once.
 *
 * **What counts as asking.** A sentence that starts with "remember", "keep in mind" or "don't
 * forget" (after "hey", "okay", "also", "can you", "please" and the like, or a name and a comma),
 * or a sentence that ends with "remember that" / "keep that in mind" after the fact it points at.
 * Never a question ("do you remember...", "remember when...?"), never "remember to..." (that is a
 * reminder, which has its own tool), and never a fact of a single word.
 *
 * The head unit keeps a copy in `headunit/.../ai/RememberAsk.kt`, the same rules in the same
 * order, so Alfred and Moose save the same asks (Kevin's voice-parity rule, 2026-11-24). Pinned on
 * both sides by the same cases.
 */
object RememberAsk {

    /** The longest fact kept: the engine's own ceiling is larger, and a fact is a sentence. */
    const val MAX_CHARS = 300

    private val SENTENCE_END = Regex("(?<=[.!?])\\s+")
    private val LEAD = Regex(
        "^(?:(?:hey|hi|ok|okay|so|and|also|oh|alright|right|um|uh|well|actually|please|just|" +
            "can you|could you|will you|would you|i want you to|i need you to|i'?d like you to)\\b[,]?\\s+)+",
        RegexOption.IGNORE_CASE,
    )
    private val NAME_COMMA = Regex("^[\\p{L}][\\p{L}'-]{1,20},\\s+")
    private val ASK = Regex(
        "^(?:remember|keep in mind|don'?t forget|do not forget)\\b(?:\\s+(?:that|this)\\b)?[\\s,:-]*",
        RegexOption.IGNORE_CASE,
    )
    // Only after a comma, a semicolon, a dash or on its own: "I'll try to remember that" is not an ask.
    private val TRAILING_ASK = Regex(
        "(?:^|\\s*[,;-]\\s*)(?:(?:please|so)\\s+)?(?:remember (?:that|this|it)|keep (?:that|this|it) in mind|" +
            "don'?t forget (?:that|this|it))(?:\\s+for me)?(?:,?\\s+(?:please|okay|ok))?[.!]*$",
        RegexOption.IGNORE_CASE,
    )
    private val NOT_A_FACT = Regex(
        "^(?:to|when|what|where|who|whom|whose|why|how|which|if|whether|me|you|us|time|the time|" +
            "the day|the night)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val TAIL = Regex("(?:[,\\s]+(?:please|for me|okay|ok|thanks|thank you))+[.!]*$", RegexOption.IGNORE_CASE)
    private val WHITESPACE = Regex("\\s+")

    /** The facts [words] asks to be kept, in his words and in the order he said them; empty when none. */
    fun facts(words: String): List<String> {
        val sentences = words.trim().replace(WHITESPACE, " ").split(SENTENCE_END).filter { it.isNotBlank() }
        val out = mutableListOf<String>()
        sentences.forEachIndexed { i, sentence ->
            leading(sentence)?.let { out += it }
                ?: trailing(sentence, sentences.getOrNull(i - 1))?.let { out += it }
        }
        return out.distinct()
    }

    /** "Remember that X": the fact after the ask. */
    private fun leading(sentence: String): String? {
        var rest = LEAD.replaceFirst(sentence.trim(), "")
        // A name and a comma ("Alfred, remember..."), never the ask's own word ("Remember, ...").
        if (!ASK.containsMatchIn(rest)) rest = LEAD.replaceFirst(NAME_COMMA.replaceFirst(rest, ""), "")
        return ASK.find(rest)?.let { fact(rest.substring(it.range.last + 1)) }
    }

    /**
     * "X, remember that." or "X. Remember that.": the fact before the ask, in the same sentence or,
     * when the ask stands alone, the sentence before it.
     */
    private fun trailing(sentence: String, before: String?): String? {
        val head = TRAILING_ASK.find(sentence)?.let { sentence.substring(0, it.range.first).trim() }
        // "Hey, remember that." stands alone as much as "Remember that." does.
        return when {
            head == null -> null
            wordCount(head) > 1 -> fact(LEAD.replaceFirst(head, ""))
            else -> before?.let { fact(it) }
        }
    }

    private fun fact(raw: String): String? {
        val text = TAIL.replace(raw.trim(), "").trim().trimEnd('.', '!', ',', ';', ' ').trim()
        val keep = !text.endsWith("?") && !NOT_A_FACT.containsMatchIn(text) &&
            wordCount(text) >= 2 && text.length <= MAX_CHARS
        return if (keep) text.replaceFirstChar { it.uppercaseChar() } else null
    }

    private fun wordCount(text: String): Int = text.split(' ').count { it.isNotBlank() }
}
