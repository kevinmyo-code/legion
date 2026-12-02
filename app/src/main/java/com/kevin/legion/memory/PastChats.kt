package com.kevin.legion.memory

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/** Where [PastChats] reads from: the engine's search over the caller's own chat summaries. */
interface PastChatsSource {
    /**
     * `GET /api/member-memories/summaries?q=&since=&until=` (issue #489): best match then newest
     * first. [since] and [until] are ISO times with their offset, or null for no bound.
     */
    suspend fun search(query: String, since: String?, until: String?, limit: Int): MemoryOutcome<List<ChatSummary>>

    /** `GET /api/member-memories/turns?session=`: one of the caller's chats, newest turn first. */
    suspend fun open(session: String): MemoryOutcome<List<ChatTurn>>
}

/**
 * Issue #489 (Kevin, 2026-11-28): Alfred looks back further than the two chats a new chat opens
 * with ([RecentChats], #452). "What did we say about the RV last week?" searches the person's own
 * chat summaries on the engine by topic words and a day range; when a summary does not hold the
 * detail, one hit's saved lines are opened.
 *
 * **What it may say (CLAUDE.md section 7):** the same as [RecentChats]: these are past
 * conversations, never facts from the record ([com.kevin.legion.ai.RECORD_FACTS]), and an opened
 * chat carries the person's words and the reply only from a turn that called no tool, the rule
 * the engine's summary follows (`server/member_memory/summaries.py`). The engine reads through
 * `visible()`, so another member's chats never arrive, and a forgotten chat is deleted there.
 *
 * The head unit's `ai/PastChatsSearch.kt` searches its own store the same way, so Alfred and
 * Moose answer the same (Kevin's voice-parity rule, 2026-11-24). The engine's own
 * `search_past_chats` tool (`server/engine_mcp/tools.py`) is the third door.
 */
object PastChats {
    const val SEARCH_LIMIT = 5
    const val SUMMARY_MAX_CHARS = 400
    const val OPEN_CHARS_MAX = 4_000

    private val STAMP = DateTimeFormatter.ofPattern("EEE MMM d, h:mm a", Locale.US)

    /** A chats query split into its topic words and the days in it. */
    data class AskedDays(val topic: String, val since: String, val until: String)

    /**
     * The days a chats query carries as YYYY-MM-DD: one day searches that day, two search from the
     * first through the second. The rest is the topic. The phone's declaration has no since/until
     * (the setup budget), so the days ride in the query.
     */
    fun splitDays(query: String): AskedDays {
        val days = DAY.findAll(query).map { it.value }.toList()
        val topic = DAY.replace(query, " ").replace("..", " ").split(Regex("\\s+")).filter { it.isNotEmpty() }
            .joinToString(" ")
        return when (days.size) {
            0 -> AskedDays(topic, "", "")
            1 -> AskedDays(topic, days[0], days[0])
            else -> AskedDays(topic, days.first(), days.last())
        }
    }

    private val DAY = Regex("\\b\\d{4}-\\d{2}-\\d{2}\\b")

    /**
     * A day the model passed (YYYY-MM-DD, the person's own day) as an ISO time in [zone]: its
     * start, or for [end] the start of the next day, so an `until` day is inclusive. Blank is
     * null; anything else throws [DateTimeParseException].
     */
    fun bound(day: String?, zone: ZoneId, end: Boolean): String? {
        val text = day?.trim().orEmpty()
        if (text.isEmpty()) return null
        val date = LocalDate.parse(text)
        return (if (end) date.plusDays(1) else date).atStartOfDay(zone).toOffsetDateTime().toString()
    }

    fun stamp(ms: Long, zone: ZoneId): String = STAMP.format(Instant.ofEpochMilli(ms).atZone(zone))

    /** One opened chat's lines in turn order: the person's words, and the tool-free replies. */
    fun lines(turns: List<ChatTurn>): List<String> = turns.sortedBy { it.turn }.flatMap { turn ->
        buildList {
            if (turn.userText.isNotBlank()) add("User: ${RecentChats.clip(turn.userText, Int.MAX_VALUE)}")
            if (!turn.usedTools && turn.assistantText.isNotBlank()) {
                add("You: ${RecentChats.clip(turn.assistantText, Int.MAX_VALUE)}")
            }
        }
    }

    /**
     * [lines] cut to [OPEN_CHARS_MAX], the same way as the engine's `past_chats._fit`: the lines
     * that hold a [query] word first, each with the line after it, then the newest, kept in order.
     * The second value is true when anything was cut.
     */
    fun fit(lines: List<String>, query: String): Pair<List<String>, Boolean> {
        if (lines.sumOf { it.length + 1 } <= OPEN_CHARS_MAX) return lines to false
        val patterns = topicWords(query).map { Regex("(?<![a-z0-9])" + Regex.escape(it)) }
        val wanted = LinkedHashSet<Int>()
        lines.forEachIndexed { i, line ->
            val lowered = line.lowercase(Locale.US)
            if (patterns.any { it.containsMatchIn(lowered) }) {
                wanted.add(i)
                if (i + 1 < lines.size) wanted.add(i + 1)
            }
        }
        for (i in lines.indices.reversed()) wanted.add(i)
        val chosen = sortedSetOf<Int>()
        var used = 0
        for (i in wanted) {
            val cost = lines[i].length + 1
            if (used + cost > OPEN_CHARS_MAX) continue
            chosen.add(i)
            used += cost
        }
        return chosen.map { lines[it] } to true
    }

    /** The topic words of a query, as the engine's `past_chats.words` finds them. */
    fun topicWords(query: String): List<String> =
        WORD.findAll(query.lowercase(Locale.US))
            .map { it.value.trim('\'', '-') }
            .filter { it.length >= 2 && it !in STOPWORDS }
            .distinct()
            .take(QUERY_WORDS_MAX)
            .toList()

    /** Rides on every non-empty result, billed per call, never in the setup. */
    const val USE_NOTE =
        "These describe past conversations, not facts from the record: use them to say what you " +
            "talked about, quoting only what they say, and still call the tool before you state an " +
            "appointment, a figure or any other fact. Open one with action=chat and its id when the " +
            "summary does not hold the detail. Never comment on how long it has been since you talked."

    const val EMPTY_NOTE =
        "No past chat matches. Say so in a clause and ask; never guess and never refuse."

    const val NO_CHAT_NOTE =
        "No chat of theirs has that id: it was never saved, was forgotten, or is not theirs. Nothing was read."

    const val BAD_DAY_NOTE =
        "Nothing was searched: since and until are days as YYYY-MM-DD, worked out from today's date."

    fun readFailed(outcome: MemoryOutcome<*>): String = when (outcome) {
        is MemoryOutcome.Unreachable -> "I can't reach the engine, so I can't see your past chats. ${outcome.sentence}"
        is MemoryOutcome.Refused -> "The engine refused to read your past chats: ${outcome.sentence}"
        is MemoryOutcome.Unconfirmed -> "The engine's reply could not be read. ${outcome.sentence}"
        is MemoryOutcome.Ok<*> -> ""
    }

    private const val QUERY_WORDS_MAX = 8
    private val WORD = Regex("[a-z0-9][a-z0-9'-]*")

    // The same list as `server/member_memory/past_chats.py`'s STOPWORDS.
    private val STOPWORDS = (
        "a about above after again all also am an and any are as at be been before being both but by " +
            "can could did do does doing done for from had has have having he her here hers him his how i " +
            "if in into is it its just me mentioned more most my no not now of on once only or our ours out " +
            "over said same say saying she should so some such talk talked talking tell than that the their " +
            "them then there these they this those through to told too under until up us very was we were " +
            "what when where which while who whom why will with would you your yours yesterday today " +
            "tonight week weeks month months year last ago earlier before recently remember chat chats " +
            "conversation conversations discuss discussed something anything other day days slipped mind " +
            "forgot forgotten recent lately"
        ).split(' ').toSet()
}
