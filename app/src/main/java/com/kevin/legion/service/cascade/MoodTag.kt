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
 */
internal object MoodTag {
    /** Longest text held while it may still become a tag. */
    const val CAP = 24

    /** A sentence this long with no end is judged as it is ([MoodHold]). */
    const val JUDGE_CAP = 120

    private val ANY = Regex("""\[\s*mood\s*:\s*[a-zA-Z]*\s*]\s*""", RegexOption.IGNORE_CASE)
    private val LEADING = Regex("""^\s*\[\s*mood\s*:\s*([a-zA-Z]*)\s*]\s*""", RegexOption.IGNORE_CASE)

    /** A tag's head that never closed. */
    private val OPEN_HEAD = Regex("""^\s*\[\s*mood\s*:\s*[a-zA-Z]*\s*""", RegexOption.IGNORE_CASE)
    private val SENTENCE_END = Regex("""[.!?]["')]*\s""")
    private const val HEAD = "[mood:"

    /** [text] with every whole tag removed. Any other bracket is left as written. */
    fun strip(text: String): String = if ('[' !in text) text else ANY.replace(text, "")

    /** The leading tag of [text], if it has one: its mood (unknown word: neutral) and where the text resumes. */
    fun leading(text: String): Pair<Mood, Int>? =
        LEADING.find(text)?.let { (Mood.of(it.groupValues[1]) ?: Mood.NEUTRAL) to it.range.last + 1 }

    /** [text] (from a `[` on) may still become a tag: nothing closed it, it is short, and it reads like one. */
    fun mayBecome(text: String): Boolean {
        if (']' in text || text.length > CAP) return false
        val n = text.filterNot(Char::isWhitespace).lowercase()
        return n.startsWith("[") &&
            (HEAD.startsWith(n) || (n.startsWith(HEAD) && n.drop(HEAD.length).all(Char::isLetter)))
    }

    /** [text] with an unclosed tag head at its start removed. */
    fun dropOpenHead(text: String): String = OPEN_HEAD.find(text)?.let { text.substring(it.range.last + 1) } ?: text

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
 * One turn's model text with its mood tag taken off, before anything else reads it ([GeminiTextLoop]).
 * - A tag counts only at the very start of the reply; anywhere else it is removed and ignored.
 * - Text that does not start like a tag goes on at once, neutral. While it might still be one, it is
 *   held, up to [MoodTag.CAP] chars.
 * - An unknown or malformed tag is neutral and removed.
 * - Dry and upbeat are held to the first sentence and checked there ([MoodTag.guard]).
 * The mood is known before the first word is let through ([takeMood], once). Not thread-safe; one per turn.
 */
internal class MoodHold {
    private val held = StringBuilder()
    private var judging: Mood? = null
    private var decided: Mood? = null
    private var told = false

    /** The reply's mood the first time it is asked for after it is known; null otherwise. */
    fun takeMood(): Mood? = decided?.takeUnless { told }?.also { told = true }

    /** Streamed text in; what may go on now out. */
    fun feed(delta: String): String {
        held.append(delta)
        return release(roundEnd = false)
    }

    /** A round ended: nothing waits behind its tools, except a tag or a guarded mood with no words yet. */
    fun endRound(): String = release(roundEnd = true)

    private fun release(roundEnd: Boolean): String {
        if (decided == null && judging == null) opening(roundEnd)
        if (decided == null && judging != null) judge(roundEnd)
        if (decided == null) return ""
        return rest(roundEnd)
    }

    @Suppress("ReturnCount") // no words yet, a tag, one still arriving, or none
    private fun opening(roundEnd: Boolean) {
        val s = held.toString()
        val start = s.indexOfFirst { !it.isWhitespace() }
        if (start < 0) return
        val tag = MoodTag.leading(s)
        if (tag != null) {
            held.delete(0, tag.second)
            if (tag.first == Mood.DRY || tag.first == Mood.UPBEAT) judging = tag.first else decided = tag.first
            return
        }
        if (!roundEnd && MoodTag.mayBecome(s.substring(start))) return
        val bare = MoodTag.dropOpenHead(s)
        held.setLength(0)
        held.append(if (bare.length == s.length) s else bare.trimStart())
        decided = Mood.NEUTRAL
    }

    private fun judge(roundEnd: Boolean) {
        val s = held.toString()
        val sure = MoodTag.hasSentenceEnd(s) || s.length >= MoodTag.JUDGE_CAP || (roundEnd && s.isNotBlank())
        if (!sure) return
        decided = MoodTag.guard(checkNotNull(judging), MoodTag.strip(s))
        judging = null
    }

    /** After the mood: whole tags removed, one still arriving held (dropped at a round's end). */
    private fun rest(roundEnd: Boolean): String {
        val s = held.toString()
        val open = s.lastIndexOf('[')
        val tail = if (open >= 0) s.substring(open) else ""
        val cut = if (open >= 0 && MoodTag.mayBecome(tail)) open else s.length
        held.setLength(0)
        if (cut < s.length && !roundEnd) held.append(tail)
        val out = s.substring(0, cut) + if (cut < s.length && roundEnd) MoodTag.dropOpenHead(tail) else ""
        return MoodTag.strip(out)
    }
}
