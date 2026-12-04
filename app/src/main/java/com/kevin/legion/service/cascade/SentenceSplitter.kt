package com.kevin.legion.service.cascade

/**
 * Cuts a streamed reply into sentences for text-to-speech, one at a time (design doc, "How
 * sentence streaming gets there"): the first sentence is spoken while the model is still writing
 * the next, so speech adds the time of one short sentence, never the whole reply.
 *
 * A boundary is `.`, `!` or `?` (closing quotes and brackets ride along) followed by whitespace, or
 * a line break. Not a boundary: a decimal or money figure (`3.5`, `$1,284.17`: no space after the
 * point), an abbreviation (`Dr.`, `p.m.`, `e.g.`), or a single-letter initial (`J. Smith`).
 *
 * The FIRST sentence of a reply may also be cut at a comma, semicolon, colon or dash once it holds
 * [FIRST_CLAUSE_WORDS] words, so a long opening sentence does not hold back the first audio.
 *
 * Not thread-safe; one per reply.
 */
class SentenceSplitter(private val firstClauseWords: Int = FIRST_CLAUSE_WORDS) {
    private val buf = StringBuilder()
    private var emitted = 0

    /** Appends [delta]; returns every sentence it completed, trimmed, in order. */
    fun feed(delta: String): List<String> {
        if (delta.isEmpty()) return emptyList()
        buf.append(delta)
        val out = mutableListOf<String>()
        while (true) {
            val cut = nextCut() ?: break
            val sentence = buf.substring(0, cut).trim()
            buf.delete(0, cut)
            if (sentence.isNotEmpty()) {
                out.add(sentence)
                emitted++
            }
        }
        return out
    }

    /** Whatever is left once the reply is complete, or null if nothing is. */
    fun flush(): String? {
        val rest = buf.toString().trim()
        buf.setLength(0)
        if (rest.isEmpty()) return null
        emitted++
        return rest
    }

    /**
     * The model's text stops here for a round of tools: what is left goes now (a "Let me check." with
     * no space after it yet is a whole sentence), and the first sentence after the tools is a first
     * sentence again, so it may be cut at a clause.
     */
    fun endRound(): String? = flush().also { emitted = 0 }

    /** The end index (exclusive) of the next complete sentence in [buf], or null. */
    @Suppress("ReturnCount")
    private fun nextCut(): Int? {
        var i = 0
        while (i < buf.length) {
            val c = buf[i]
            if (c == '\n') return i + 1
            if (c in SENTENCE_ENDS) {
                var j = i + 1
                while (j < buf.length && buf[j] in CLOSERS) j++
                // Need to see what follows: a boundary is only known once whitespace arrives.
                if (j >= buf.length) return clauseCut()
                if (buf[j].isWhitespace() && !(c == '.' && isAbbreviation(i))) return j
            }
            i++
        }
        return clauseCut()
    }

    /** First sentence only: a clause break after enough words. */
    @Suppress("ReturnCount")
    private fun clauseCut(): Int? {
        if (emitted > 0) return null
        var words = 0
        var inWord = false
        for (k in 0 until buf.length) {
            val c = buf[k]
            if (c.isWhitespace()) {
                inWord = false
            } else if (!inWord) {
                inWord = true
                words++
            }
            val spaceAfter = k + 1 < buf.length && buf[k + 1].isWhitespace()
            if (words >= firstClauseWords && c in CLAUSE_MARKS && spaceAfter) {
                // "1,284" has no space after the comma, so it never lands here.
                return k + 1
            }
        }
        return null
    }

    /** True when the `.` at [dot] ends an abbreviation or an initial rather than a sentence. */
    @Suppress("ReturnCount")
    private fun isAbbreviation(dot: Int): Boolean {
        var s = dot - 1
        while (s >= 0 && (buf[s].isLetter() || buf[s] == '.')) s--
        val word = buf.substring(s + 1, dot).lowercase()
        if (word.isEmpty()) return false
        if (word.length == 1 && word[0].isLetter() && buf[dot - 1].isUpperCase()) return true
        return word in ABBREVIATIONS
    }

    companion object {
        /**
         * 6 (voice-fast step 4, 2026-11-15; was 12): a first sentence goes to the voice at its first
         * clause mark once it holds six words, so a sentence-by-sentence voice (the cloud's Gemini
         * TTS, Kokoro) starts a clause sooner. Six keeps a lone "Sure," or "Well," from becoming a
         * clip of its own, and a comma is a pause in speech anyway, so the cut is where a speaker
         * breathes. Kyutai takes streamed text and never uses this splitter.
         */
        const val FIRST_CLAUSE_WORDS = 6
        private const val CLOSERS = "\"')]”’"

        /** Latin, plus Burmese ။, CJK 。！？ and Thai/others' Latin marks (2026-11-17, more languages). */
        const val SENTENCE_ENDS = ".!?။。！？"
        private const val CLAUSE_MARKS = ",;:–—"
        private val ABBREVIATIONS = setOf(
            "mr", "mrs", "ms", "dr", "st", "jr", "sr", "vs", "etc", "e.g", "i.e", "a.m", "p.m",
            "approx", "u.s", "u.k", "mt", "inc", "ave",
        )
    }
}

/**
 * "One breath" grouping (voice-out, 2026-12-03), the web demo's shape (ADR 0103,
 * `server/agents/voice/speaker.py` `SPEECH_GROUPING = "breath"`): the reply's first piece (its first
 * clause or sentence, from [SentenceSplitter]) goes to the voice alone and at once, for speed; the
 * sentences after it are held and go together, [GROUP_SENTENCES] at a time or once they reach
 * [GROUP_CHARS], so a voice that resets its intonation per request does not reset it per sentence.
 * What is held goes at [flush]: the reply is done, a round of tools starts, or a line comes between.
 *
 * Not thread-safe; one per reply.
 */
class BreathGroups(
    private val maxSentences: Int = GROUP_SENTENCES,
    private val maxChars: Int = GROUP_CHARS,
) {
    private val held = mutableListOf<String>()
    private var firstOut = false

    /**
     * One speakable sentence; returns the piece that goes to the voice now (its sentences, in order),
     * or null while it is held.
     */
    fun add(sentence: String): List<String>? {
        if (!firstOut) {
            firstOut = true
            return listOf(sentence)
        }
        held.add(sentence)
        return if (held.size >= maxSentences || held.sumOf { it.length } >= maxChars) flush() else null
    }

    /** Everything held, as one piece; null when nothing is. */
    fun flush(): List<String>? {
        if (held.isEmpty()) return null
        return held.toList().also { held.clear() }
    }

    /**
     * A round of tools starts: what is held goes now, and the first sentence after the tools goes
     * alone again, so he is not kept waiting twice for a group to fill.
     */
    fun endRound(): List<String>? = flush().also { firstOut = false }

    companion object {
        /** The web's numbers (`GROUP_SENTENCES`, `GROUP_CHARS` in `speaker.py`). */
        const val GROUP_SENTENCES = 3
        const val GROUP_CHARS = 400
    }
}

/**
 * What the laptop voice is handed: plain speakable text (contract section 4: "the phone normalises
 * numbers before sending"). The espeak front end behind Kokoro reads `$1,284.17` as "dollar one
 * thousand ... point one seven" (design doc, measured), so money and grouped numbers are rewritten
 * here, and markdown the model sometimes emits despite the voice clause is stripped.
 */
object SpokenText {
    private val MONEY = Regex("\\$(\\d{1,3}(?:,\\d{3})+|\\d+)(?:\\.(\\d{1,2}))?")
    private val GROUPED = Regex("(?<=\\d),(?=\\d{3}\\b)")
    private val BULLET = Regex("(?m)^\\s*(?:[-*•]|#{1,6})\\s+")
    private val EMPHASIS = Regex("[*_`]{1,3}")
    private val PERCENT = Regex("(\\d)\\s?%")
    private val SPACES = Regex("[ \\t]{2,}")

    fun forSpeech(text: String): String {
        var t = text
        t = BULLET.replace(t, "")
        t = EMPHASIS.replace(t, "")
        t = MONEY.replace(t) { m ->
            val dollars = m.groupValues[1].replace(",", "")
            val centsRaw = m.groupValues[2]
            val cents = if (centsRaw.isEmpty()) 0 else centsRaw.padEnd(2, '0').toInt()
            val unit = if (dollars == "1") "dollar" else "dollars"
            when {
                cents == 0 -> "$dollars $unit"
                dollars == "0" -> "$cents ${if (cents == 1) "cent" else "cents"}"
                else -> "$dollars $unit and $cents ${if (cents == 1) "cent" else "cents"}"
            }
        }
        t = GROUPED.replace(t, "")
        t = PERCENT.replace(t, "$1 percent")
        t = t.replace("&", " and ")
        t = SPACES.replace(t, " ")
        return t.trim()
    }
}
