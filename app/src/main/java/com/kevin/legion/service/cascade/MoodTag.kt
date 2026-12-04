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
 * 12-04 r2: four regexes each left a shape that went out as words):
 * - `[`, up to 3 spaces and `mood` as a whole word, in any case, open a tag wherever they are.
 * - The tag ends at its first `]` or line break, or just before another `[`.
 * - If none comes within [CAP] chars of its `[` (or the round ends first), the tag also ends at its first
 *   `.`, `!` or `?`, and at [RUNAWAY] chars at the latest. A cap cut through the middle of the body would
 *   say the rest of it ("...si" cut, "r." said), so the cut waits for the body's own end.
 * - Its `[mood` is never let through. Text waits only while a tag is open or may still be opening.
 */
internal object MoodTag {
    /** How far from its `[` a tag's `]` or line break may come: the most text waits for a tag that closes. */
    const val CAP = 40

    /**
     * A tag not closed within [CAP] runs through its first close or sentence end, cut here at the latest
     * if neither comes: the most text one such tag can take.
     */
    const val RUNAWAY = 160

    /** A sentence this long with no end is judged as it is ([MoodHold]). */
    const val JUDGE_CAP = 120

    private const val WORD = "mood"
    private const val MAX_SPACES = 3
    private const val CLOSERS = "]\n\r["
    private const val SENTENCE_ENDS = ".!?"
    private val SENTENCE_END = Regex("""[.!?]["')]*\s""")

    /** One stretch of model text in order: words outside any tag exactly as written, and each tag's mood. */
    sealed interface Piece {
        data class Words(val text: String) : Piece

        /** A removed tag. Its mood is the body after a `:` or `=` when that is a [Mood] word, else neutral. */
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
     * never finished is words, a tag that never closed is cut as above.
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
        val close = head?.takeIf { it >= 0 }?.let { stopIn(text, it, open + CAP, CLOSERS) }
        return when {
            head == null -> Opened.Waits
            head < 0 -> Opened.No
            close != null -> closedAt(text, head, close)
            text.length < open + CAP && !final -> Opened.Waits
            else -> cut(text, head, open + RUNAWAY, final)
        }
    }

    /** A tag not closed within [CAP]: it runs through its first close or sentence end, or to [limit]. */
    private fun cut(text: String, head: Int, limit: Int, final: Boolean): Opened {
        val stop = stopIn(text, head, limit, CLOSERS + SENTENCE_ENDS)
        var end = stop ?: minOf(limit, text.length)
        while (stop != null && end < text.length && text[end] in SENTENCE_ENDS) end++
        return when {
            stop == null && text.length < limit && !final -> Opened.Waits
            stop == null || text[stop] in SENTENCE_ENDS -> Opened.Tag(end, Mood.NEUTRAL)
            else -> closedAt(text, head, stop)
        }
    }

    /** A tag closed at [stop]: a `]` is its own and gives its body's mood; a line break or `[` ends it neutral. */
    private fun closedAt(text: String, head: Int, stop: Int): Opened = when (text[stop]) {
        ']' -> Opened.Tag(stop + 1, Mood.of(text.substring(head, stop).trim().trimStart(':', '=')) ?: Mood.NEUTRAL)
        '[' -> Opened.Tag(stop, Mood.NEUTRAL)
        else -> Opened.Tag(stop + 1, Mood.NEUTRAL)
    }

    private fun stopIn(text: String, from: Int, limit: Int, stops: String): Int? =
        (from until minOf(limit, text.length)).firstOrNull { text[it] in stops }

    /**
     * Where `[`, up to 3 spaces and [WORD] as a whole word end, from the `[` at [open]: -1 when they do not
     * start there, null when the text ends before that can be told (never at [final]: the text's end is then
     * a boundary, and an opener cut short is words).
     */
    private fun headEnd(text: String, open: Int, final: Boolean): Int? {
        var i = open + 1
        while (i < text.length && i - open <= MAX_SPACES && text[i] == ' ') i++
        val after = i + WORD.length
        val seen = minOf(WORD.length, text.length - i)
        return when {
            !text.regionMatches(i, WORD, 0, seen, ignoreCase = true) -> -1
            after < text.length -> after.takeUnless { text[after].isLetterOrDigit() || text[after] == '_' } ?: -1
            !final -> null
            after == text.length -> after
            else -> -1
        }
    }

    fun hasSentenceEnd(text: String): Boolean = SENTENCE_END.containsMatchIn(text)

    /**
     * The model's [mood] checked against the reply's first sentence [bare]: dry on a figure or bad news
     * is neutral, upbeat on bad news is sympathetic (the same words [TtsTags] keeps tags off).
     */
    fun guard(mood: Mood, bare: String): Mood = when {
        mood == Mood.DRY && TtsTags.mustBePlain(bare) -> Mood.NEUTRAL
        mood == Mood.UPBEAT && TtsTags.badNews(bare) -> Mood.SYMPATHETIC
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
 * - No tag first, or an unknown or malformed one, is neutral.
 * - Dry and upbeat are held to the first sentence and checked there ([MoodTag.guard]).
 * The mood is known before the first word is let through ([takeMood], once). Not thread-safe; one per turn.
 */
internal class MoodHold {
    /** The scanner's tail: a tag still open, or the start of one. */
    private var waiting = ""

    /** Words the scanner let through that wait for the mood. */
    private val words = StringBuilder()
    private var judging: Mood? = null
    private var decided: Mood? = null
    private var told = false

    /** The reply's mood the first time it is asked for after it is known; null otherwise. */
    fun takeMood(): Mood? = decided?.takeUnless { told }?.also { told = true }

    /** Streamed text in; what may go on now out. */
    fun feed(delta: String): String = release(waiting + delta, roundEnd = false)

    /** A round ended: nothing waits behind its tools, except a guarded mood with no words yet. */
    fun endRound(): String = release(waiting, roundEnd = true)

    private fun release(text: String, roundEnd: Boolean): String {
        val scan = MoodTag.scan(text, final = roundEnd)
        waiting = scan.waiting
        scan.pieces.forEach(::take)
        val mood = judging
        if (mood != null && firstSentence(roundEnd)) {
            decided = MoodTag.guard(mood, words.toString())
            judging = null
        }
        return if (decided == null) "" else words.toString().also { words.setLength(0) }
    }

    /** A tag before any words sets the mood; the first words with none set neutral. */
    private fun take(piece: MoodTag.Piece) {
        val opening = decided == null && judging == null
        when (piece) {
            is MoodTag.Piece.Tag -> if (opening && words.isBlank()) {
                words.setLength(0)
                if (piece.mood == Mood.DRY || piece.mood == Mood.UPBEAT) judging = piece.mood else decided = piece.mood
            }
            is MoodTag.Piece.Words -> {
                words.append(piece.text)
                if (opening && words.isNotBlank()) decided = Mood.NEUTRAL
            }
        }
    }

    private fun firstSentence(roundEnd: Boolean): Boolean {
        val s = words.toString()
        return MoodTag.hasSentenceEnd(s) || s.length >= MoodTag.JUDGE_CAP || (roundEnd && s.isNotBlank())
    }
}
