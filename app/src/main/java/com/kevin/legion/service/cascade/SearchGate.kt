package com.kevin.legion.service.cascade

/**
 * Whether a cascade turn is sent with Google Search (Kevin, 2026-12-07: "normal turns should answer
 * from model training and web search should be only when thats not enough"). Off by default: the
 * model answers general knowledge from what it knows, and his own life from his tools.
 *
 * On only when his own words ask for one of three things the model cannot know:
 * - a lookup, in words ("look it up", "search", "google", "online");
 * - something that changes: news, weather, scores, prices, or anything asked as "latest" or "right now";
 * - a real place near him ("near me", "nearest", "open now").
 *
 * A turn right after one that matched keeps search once ("and tomorrow?" after the weather). A
 * question pinned to a past year ("who won the world cup in 2018") is the model's own to answer,
 * unless he asked for a lookup in words.
 *
 * Decided once per turn from his words, never by a model call. Each search cost about 0.8 s on
 * 12-07, and round 1 of a calendar question ran four of them (3.2 s of 4.2 s). A search turn is
 * sent inline ([CascadePrefix.cacheable] false), so the one cache holds the common no-search prefix.
 */
internal object SearchGate {

    /** [why] is a log token. */
    data class Verdict(val on: Boolean, val why: String)

    private fun words(vararg w: String) = Regex("\\b(?:${w.joinToString("|")})\\b")

    private val ASKED = words(
        "look (?:it |that |this |them )?up", "search(?: for)?", "google", "online", "on the web",
        "the internet", "find out",
    )

    private val CHANGES = words(
        "news", "headlines?",
        "weather", "forecast", "temperature", "rain(?:ing)?", "snow(?:ing)?", "storms?", "humid(?:ity)?",
        "scores?", "who won", "who'?s winning", "game", "match", "standings", "playoffs?",
        "prices?", "stocks?", "bitcoin", "crypto", "exchange rate",
        "latest", "current(?:ly)?", "recent(?:ly)?", "right now", "nowadays",
    )

    private val PLACE = words(
        "near me", "nearby", "near here", "around here", "closest", "nearest", "on the way", "open now",
        "closing time", "restaurants?", "coffee shop", "gas station",
    )

    private val YEAR = Regex("\\b(1[5-9]\\d\\d|20\\d\\d)\\b")

    /**
     * The verdict for a turn. Off when it is not his own speech ([ownWords] false: an opener or carried
     * turn states its own facts). [carried]: the turn before matched on its own words. [year] is this
     * year, so a question about a past one stays off.
     */
    fun decide(heard: String, ownWords: Boolean, carried: Boolean, year: Int, companion: String?): Verdict {
        val t = if (ownWords) ToolGate.normalise(heard, companion) else ""
        val changes = CHANGES.containsMatchIn(t)
        return when {
            !ownWords -> Verdict(false, "not_his_words")
            ASKED.containsMatchIn(t) -> Verdict(true, "asked")
            PLACE.containsMatchIn(t) -> Verdict(true, "place")
            changes && YEAR.findAll(t).any { it.value.toInt() < year - 1 } -> Verdict(false, "past_year")
            changes -> Verdict(true, "changes")
            carried -> Verdict(true, "carry")
            else -> Verdict(false, "none")
        }
    }

    /** True when [verdict] came from his words this turn, so the next turn may carry it. */
    fun carries(verdict: Verdict): Boolean = verdict.on && verdict.why != "carry"

    /** [prefix] with search on (sent inline, no cache of its own) or as it is. */
    fun prefixFor(prefix: CascadePrefix, verdict: Verdict): CascadePrefix =
        if (verdict.on) prefix.copy(search = true, cacheable = false) else prefix.copy(search = false)
}
