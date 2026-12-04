package com.kevin.legion.service.cascade

/**
 * Alfred's tone of voice for one reply (Voice 8, Kevin 2026-11-20: the laptop voice A5 has mood clips;
 * design `.legion/reports/laptop-voice-moods-1120.md` slice 2, private). A mood
 * changes how the words sound and nothing else: never a word, a figure, or whether a thing was done
 * (CLAUDE.md section 7).
 *
 * [voice] is the laptop service's clip key for it (Expresso speaker ex03, CC BY-NC: laptop and phone
 * only). Neutral is the service's own default voice, so it sends none.
 */
enum class Mood(val word: String, val voice: String?, val use: String) {
    NEUTRAL("neutral", null, "figures, lists and plain facts"),
    WARM("warm", "ex03_calm", "reassurance and routine good things"),
    UPBEAT("upbeat", "ex03_happy", "success, good news and greetings"),
    SYMPATHETIC("sympathetic", "ex03_sympathetic", "bad news, apologies and his troubles"),
    DRY("dry", "ex03_sarcastic", "light banter only, never with bad news or figures"),
    ;

    companion object {
        /** The neutral clip of the speaker the mood clips belong to. Moods only when it is the voice. */
        const val NEUTRAL_VOICE = "ex03_default"

        fun of(word: String): Mood? = entries.firstOrNull { it.word == word.trim().lowercase() }

        /**
         * The moods a service can voice: none unless the conversation's voice is [NEUTRAL_VOICE] (another
         * speaker's neutral beside ex03's moods would change the person mid-conversation), and then only
         * those whose clip the service lists.
         */
        fun offered(conversationVoice: String?, voices: Collection<String>): Set<Mood> =
            if (conversationVoice != NEUTRAL_VOICE) {
                emptySet()
            } else {
                entries.filterTo(mutableSetOf()) { it.voice == null || it.voice in voices }
            }
    }
}

/**
 * The tag the model writes first in a reply, `[mood:upbeat]`. It lives only between the model and
 * [MoodHold]: it is never spoken, captioned, stored or compared ([strip] runs inside [TtsTags.strip],
 * so every place that strips expression tags strips this too). Pure.
 *
 * One scanner ([scan]) reads every tag, at the head, mid-reply and at the start of each round (review
 * 12-04 r2: four regexes each left a shape that went out as words). A lost word is worse than a stray one
 * (review 12-04 r3: a cut at the first `.` turned "$42.17" into "17"), so only a closed tag goes whole:
 * - `[`, any spaces and `mood` as a whole word, in any case, open a tag wherever they are.
 * - Closed: its `]` comes before any other `[`, and within [CAP] chars of its `[`, or within [RUNAWAY] when
 *   no line break or sentence end comes first. The whole tag goes; its mood is the body after any `:`,
 *   `=`, `_` or `-`.
 * - Otherwise it is unclosed, and only its head goes: `[`, `mood`, the separators after it, and the next
 *   word if that is a [Mood] word (its mood). Every other char is words, exactly as written.
 * - Its `[mood` is never let through. Text waits only while a tag is open and it cannot yet tell which:
 *   at most [RUNAWAY] chars from its `[`, and at most [CAP] chars from its `[` once a line break or
 *   sentence end comes (from the `[`, not from that sentence end).
 */
internal object MoodTag {
    /** Within this many chars of its `[`, a `]` closes a tag even after a sentence end ("[mood: warm.]"). */
    const val CAP = 40

    /** Past [CAP], a `]` closes a tag only this near its `[`: the most text that waits on an open tag. */
    const val RUNAWAY = 160

    /** A sentence this long with no end is judged as it is ([MoodHold]). */
    const val JUDGE_CAP = 120

    private const val WORD = "mood"
    private const val SEPARATORS = ":=_-"
    private const val SENTENCE_ENDS = ".!?"
    /**
     * After an unclosed tag's `mood`: its separators (a `-` before a figure is the figure's sign), then a word.
     * Any Unicode space (a no-break space, a line separator) and digit count, as [Char.isWhitespace] reads them.
     */
    private val AFTER_HEAD = Regex("""(?:[\s\p{Z}]|[:=_]|-(?![\p{Nd}$]))*(\p{L}*)""")
    private val SENTENCE_END = Regex("""[.!?]["')]*[\s\p{Z}]""")

    /** One stretch of model text in order: words outside any tag exactly as written, and each tag's mood. */
    sealed interface Piece {
        data class Words(val text: String) : Piece

        /** A removed tag, or an unclosed tag's head. Its mood is the [Mood] word it names, else neutral. */
        data class Tag(val mood: Mood) : Piece
    }

    /** [pieces] are settled; [waiting] is the tail that may still be (or become) a tag. */
    class Scan(val pieces: List<Piece>, val waiting: String)

    /** What a `[` at some index starts: not a tag, one that needs more text to tell, or a tag through [end]. */
    private sealed interface Opened {
        data object No : Opened
        data object Waits : Opened
        class Tag(val end: Int, val mood: Mood) : Opened
    }

    /**
     * [text] scanned for tags. With [final] (a round's end, or a whole text) nothing waits: an opener that
     * never finished is words, a tag that never closed loses its head only.
     */
    fun scan(text: String, final: Boolean): Scan {
        val pieces = mutableListOf<Piece>()
        var from = 0
        var held = text.length
        var at = text.indexOf('[')
        while (at >= 0) {
            when (val opened = openAt(text, at, final)) {
                Opened.No -> at = text.indexOf('[', at + 1)
                Opened.Waits -> {
                    held = at
                    at = -1
                }
                is Opened.Tag -> {
                    if (at > from) pieces += Piece.Words(text.substring(from, at))
                    pieces += Piece.Tag(opened.mood)
                    from = opened.end
                    while (from < text.length && text[from].isWhitespace()) from++
                    at = text.indexOf('[', from)
                }
            }
        }
        if (held > from) pieces += Piece.Words(text.substring(from, held))
        return Scan(pieces, text.substring(maxOf(from, held)))
    }

    /** [text] with every tag removed, as [scan] reads it at a round's end. Any other bracket is left as written. */
    fun strip(text: String): String =
        if ('[' !in text) {
            text
        } else {
            scan(text, final = true).pieces.joinToString("") { (it as? Piece.Words)?.text.orEmpty() }
        }

    private fun openAt(text: String, open: Int, final: Boolean): Opened {
        val head = headEnd(text, open, final)
        val close = head?.takeIf { it >= 0 }?.let { closeAt(text, open, it, final) }
        return when {
            head != null && head < 0 -> Opened.No
            head == null || close == null -> Opened.Waits
            close < 0 -> unclosed(text, head, final)
            else -> {
                val body = text.substring(head, close).trimStart { it.isWhitespace() || it in SEPARATORS }
                Opened.Tag(close + 1, Mood.of(body) ?: Mood.NEUTRAL)
            }
        }
    }

    /**
     * The `]` that closes the tag whose `[` is at [open] and whose head ends at [head] (see [MoodTag]): -1
     * when none does, null when the text ends before that can be told.
     */
    @Suppress("ReturnCount") // a close, a `[`, or text too short to tell
    private fun closeAt(text: String, open: Int, head: Int, final: Boolean): Int? {
        var limit = open + RUNAWAY
        var i = head
        while (i < minOf(limit, text.length)) {
            when (text[i]) {
                ']' -> return i
                '[' -> return -1
                '\n', '\r' -> limit = minOf(limit, open + CAP)
                in SENTENCE_ENDS -> when (endsSentence(text, i, final)) {
                    null -> return null
                    true -> limit = minOf(limit, open + CAP)
                    false -> Unit
                }
            }
            i++
        }
        return if (i < limit && !final) null else -1
    }

    /**
     * Whether the `.`, `!` or `?` at [at] ends a sentence: whitespace after it and any closing quote. Null
     * when the text ends before that can be told.
     */
    private fun endsSentence(text: String, at: Int, final: Boolean): Boolean? {
        var j = at + 1
        while (j < text.length && text[j] in "\"')") j++
        return if (j < text.length) text[j].isWhitespace() else false.takeIf { final }
    }

    /**
     * An unclosed tag: its head through [head], the separators after it, and the next word if it is a [Mood]
     * word. A `-` before a figure is its sign and stays. At a round's end, a last word that is only the start
     * of a mood word ("[mood:dr") goes too. Everything else is words.
     */
    private fun unclosed(text: String, head: Int, final: Boolean): Opened.Tag {
        val word = AFTER_HEAD.matchAt(text, head)?.groups?.get(1) ?: return Opened.Tag(head, Mood.NEUTRAL)
        val end = word.range.last + 1
        val mood = Mood.of(word.value)?.takeUnless { text.getOrNull(end)?.isDigit() == true }
        val partial = final && end == text.length &&
            Mood.entries.any { it.word.startsWith(word.value, ignoreCase = true) }
        return Opened.Tag(if (mood != null || partial) end else word.range.first, mood ?: Mood.NEUTRAL)
    }

    /**
     * Where `[`, any spaces (within [CAP]) and [WORD] as a whole word end, from the `[` at [open]: -1 when they do not
     * start there, null when the text ends before that can be told (never at [final]: the text's end is then
     * a boundary, and an opener cut short is words).
     */
    private fun headEnd(text: String, open: Int, final: Boolean): Int? {
        var i = open + 1
        while (i < text.length && i - open < CAP && text[i].isWhitespace()) i++
        val after = i + WORD.length
        val seen = minOf(WORD.length, text.length - i)
        return when {
            !text.regionMatches(i, WORD, 0, seen, ignoreCase = true) -> -1
            after < text.length -> after.takeUnless { text[after].isLetterOrDigit() } ?: -1
            !final -> null
            after == text.length -> after
            else -> -1
        }
    }

    /** Where the last sentence end in [text] (its `.`, `!` or `?`, any closing quote and a space) ends; 0 with none. */
    fun lastSentenceEnd(text: String): Int = SENTENCE_END.findAll(text).lastOrNull()?.range?.last?.plus(1) ?: 0

    /** The moods [guard] checks: no bad news is ever said in them, and no figure is said dry. */
    val GUARDED = setOf(Mood.DRY, Mood.UPBEAT)

    /**
     * The model's [mood] checked against words about to be said in it, [bare]: upbeat on bad news is
     * sympathetic, and dry on a figure or bad news is neutral (the same words [TtsTags] keeps tags off).
     * Upbeat on a figure with no bad news (a good-morning count, a birthday age) stays upbeat.
     */
    fun guard(mood: Mood, bare: String): Mood = when {
        mood !in GUARDED -> mood
        mood == Mood.UPBEAT -> if (TtsTags.badNews(bare)) Mood.SYMPATHETIC else mood
        TtsTags.mustBePlain(bare) -> Mood.NEUTRAL
        else -> mood
    }

    /**
     * The line that asks the model for a tag, in his turns' preamble ([CascadePrompt]); empty when the
     * voice offers no mood but neutral, so the cloud voice's prompt is unchanged.
     */
    fun promptNote(moods: Set<Mood>): String {
        if (moods.size < 2) return ""
        val ordered = Mood.entries.filter { it in moods }
        val tags = ordered.joinToString(", ") { "[mood:${it.word}]" }
        val uses = ordered.joinToString("; ") { "${it.word} for ${it.use}" }
        return "(Voice: begin every reply with exactly one tone tag, one of $tags. It sets only how your " +
            "words sound: it is never read out and never changes what you say. Use $uses. Let the tone " +
            "follow the conversation the way a person's does.)\n\n"
    }
}

/**
 * One turn's model text with its mood tags taken off, before anything else reads it ([GeminiTextLoop]).
 * - [MoodTag.scan] removes every tag, wherever it is; only one before the reply's first words sets the mood.
 * - Text goes on as soon as the mood is known; until then, and while a tag is open, it waits.
 * - No tag first, or an unknown or malformed one, is neutral; an unclosed one that names a mood sets it.
 * - While the tone is dry or upbeat ([MoodTag.GUARDED]), words go on a whole sentence at a time, each
 *   batch checked first ([MoodTag.guard]), every round included. The first batch sets the mood; bad news
 *   (or, after dry, a figure) in a later one turns the rest of the reply neutral (a reply's tone may change
 *   only to neutral once words are out), reported before that batch goes on.
 * The mood is known before the first word is let through ([takeMood]). Not thread-safe; one per turn.
 */
internal class MoodHold {
    /** The scanner's tail: a tag still open, or the start of one. */
    private var waiting = ""

    /** Words the scanner let through that wait for the mood, or for a whole sentence to check. */
    private val words = StringBuilder()
    private var judging: Mood? = null
    private var decided: Mood? = null
    private var told: Mood? = null

    /** The reply's mood when it is known and differs from the last one taken; null otherwise. */
    fun takeMood(): Mood? = decided?.takeUnless { it == told }?.also { told = it }

    /** Streamed text in; what may go on now out. */
    fun feed(delta: String): String = release(waiting + delta, roundEnd = false)

    /** A round ended: nothing waits behind its tools, except a guarded mood with no words yet. */
    fun endRound(): String = release(waiting, roundEnd = true)

    private fun release(text: String, roundEnd: Boolean): String {
        val scan = MoodTag.scan(text, final = roundEnd)
        waiting = scan.waiting
        scan.pieces.forEach(::take)
        val tone = judging ?: decided?.takeIf { it in MoodTag.GUARDED }
        val upTo = if (tone == null) words.length else checkable(roundEnd)
        if (decided == null && (judging == null || words.substring(0, upTo).isBlank())) return ""
        if (tone != null) {
            val checked = MoodTag.guard(tone, words.substring(0, upTo))
            // Once words are out, only neutral can follow ([ReplySpeaker.mood]).
            decided = if (judging == null && checked != tone) Mood.NEUTRAL else checked
            judging = null
        }
        return words.substring(0, upTo).also { words.delete(0, upTo) }
    }

    /**
     * How much of [words] a guarded tone may check and let go now: through the last sentence end; with
     * none past [MoodTag.JUDGE_CAP], through the last space (all with none); all at a round's end. Never a
     * part word, so a figure or bad news word ("fai" + "led") is always checked whole.
     */
    private fun checkable(roundEnd: Boolean): Int {
        val s = words.toString()
        val sentences = MoodTag.lastSentenceEnd(s)
        return when {
            roundEnd -> s.length
            sentences > 0 -> sentences
            s.length < MoodTag.JUDGE_CAP -> 0
            else -> (s.indexOfLast { it.isWhitespace() } + 1).takeIf { it > 0 } ?: s.length
        }
    }

    /** A tag before any words sets the mood; the first words with none set neutral. */
    private fun take(piece: MoodTag.Piece) {
        val opening = decided == null && judging == null
        when (piece) {
            is MoodTag.Piece.Tag -> if (opening && words.isBlank()) {
                words.setLength(0)
                if (piece.mood in MoodTag.GUARDED) judging = piece.mood else decided = piece.mood
            }
            is MoodTag.Piece.Words -> {
                words.append(piece.text)
                if (opening && words.isNotBlank()) decided = Mood.NEUTRAL
            }
        }
    }
}
