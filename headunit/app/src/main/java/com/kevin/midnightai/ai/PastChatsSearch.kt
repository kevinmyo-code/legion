package com.kevin.midnightai.ai

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * Issue #489 for Moose: search past chats beyond the two the note carries ([RecentChatsNote]).
 * "What did we say about the brakes last week?" searches this unit's own finished chats
 * ([RecentChatStore]) by topic words and a day range, newest and best first; a hit can be opened
 * by its id for the driver's own lines of it.
 *
 * **Same answers as Alfred.** The phone searches the engine's summaries (`memory/PastChats.kt`,
 * `server/member_memory/past_chats.py`) with the same topic words, the same day bounds (until
 * inclusive) and the same order, so Alfred and Moose behave the same (Kevin's voice-parity rule,
 * 2026-11-24). Its memory is local, so it searches its local copy, not the engine.
 *
 * **What it may say (CLAUDE.md section 7).** Only what [RecentChatStore] kept: each chat's summary
 * and the driver's own words, never a reply (this unit cannot mark which replies called a tool), and
 * never a crisis chat ([CrisisMemoryGate] drops it before it is stored). A memory reset clears the
 * store, so a forgotten chat is gone. Results are labelled as past conversations, never as facts.
 */
object PastChatsSearch {
    const val SEARCH_LIMIT = 5
    const val SUMMARY_MAX_CHARS = 400

    /** How many of the driver's lines a stored chat keeps, so it can be opened. */
    const val STORED_LINES = 12

    private val STAMP = DateTimeFormatter.ofPattern("EEE MMM d, h:mm a", Locale.US)

    /** A day (YYYY-MM-DD) as epoch ms in [zone]; for [end], the next day's start. Blank is null. */
    fun bound(day: String?, zone: ZoneId, end: Boolean): Long? {
        val text = day?.trim().orEmpty()
        if (text.isEmpty()) return null
        val date = LocalDate.parse(text)
        return (if (end) date.plusDays(1) else date).atStartOfDay(zone).toInstant().toEpochMilli()
    }

    /**
     * This car's chats ending in `[sinceMs, untilMs)` that hold a topic word of [query], most
     * words then newest first; with no topic words, the newest in the range.
     */
    fun search(
        chats: List<RecentChat>,
        vehicleId: String,
        query: String,
        sinceMs: Long?,
        untilMs: Long?,
        limit: Int = SEARCH_LIMIT,
    ): List<RecentChat> {
        val inRange = chats.filter {
            it.vehicleId == vehicleId &&
                (sinceMs == null || it.endedAtMs >= sinceMs) &&
                (untilMs == null || it.endedAtMs < untilMs)
        }
        val topic = topicWords(query)
        if (topic.isEmpty()) return inRange.sortedByDescending { it.endedAtMs }.take(limit)
        val patterns = topic.map { Regex("(?<![a-z0-9])" + Regex.escape(it)) }
        return inRange
            .map { chat ->
                val text = (listOfNotNull(chat.summary) + chat.driverLines).joinToString(" ").lowercase(Locale.US)
                chat to patterns.count { it.containsMatchIn(text) }
            }
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<RecentChat, Int>> { it.second }.thenByDescending { it.first.endedAtMs })
            .take(limit)
            .map { it.first }
    }

    /** A chat's id in a result: its end time, which the store keeps once per chat. */
    fun idOf(chat: RecentChat): String = chat.endedAtMs.toString()

    fun find(chats: List<RecentChat>, vehicleId: String, id: String): RecentChat? =
        chats.firstOrNull { it.vehicleId == vehicleId && idOf(it) == id.trim() }

    /** The tool's answer to a search. */
    fun searchResult(
        chats: List<RecentChat>,
        vehicleId: String,
        query: String,
        since: String,
        until: String,
        zone: ZoneId,
    ): JSONObject {
        val sinceMs: Long?
        val untilMs: Long?
        try {
            sinceMs = bound(since, zone, end = false)
            untilMs = bound(until, zone, end = true)
        } catch (_: DateTimeParseException) {
            return JSONObject().put("success", false).put("message", BAD_DAY_NOTE)
        }
        val hits = search(chats, vehicleId, query, sinceMs, untilMs)
        val out = JSONObject().put("success", true).put("count", hits.size)
        if (hits.isEmpty()) return out.put("message", EMPTY_NOTE)
        val arr = JSONArray()
        for (hit in hits) {
            arr.put(
                JSONObject()
                    .put("id", idOf(hit))
                    .put("ended", stamp(hit.endedAtMs, zone))
                    .put("summary", RecentChatsNote.clip(hit.summary.orEmpty(), SUMMARY_MAX_CHARS))
                    .put("driver_said", JSONArray(hit.driverLines.takeLast(RecentChatsNote.LAST_CHAT_LINES))),
            )
        }
        return out.put("chats", arr).put("how_to_use", USE_NOTE)
    }

    /** The tool's answer to opening one chat by its id. */
    fun openResult(chats: List<RecentChat>, vehicleId: String, id: String, zone: ZoneId): JSONObject {
        if (id.isBlank()) {
            return JSONObject().put("success", false)
                .put("message", "Nothing was read. Search first and pass a chat's id.")
        }
        val chat = find(chats, vehicleId, id)
            ?: return JSONObject().put("success", true).put("message", NO_CHAT_NOTE)
        return JSONObject()
            .put("success", true)
            .put("id", idOf(chat))
            .put("ended", stamp(chat.endedAtMs, zone))
            .put("summary", chat.summary.orEmpty())
            .put("lines", JSONArray(chat.driverLines.map { "Driver: $it" }))
            .put("how_to_use", USE_NOTE)
    }

    fun stamp(ms: Long, zone: ZoneId): String = STAMP.format(Instant.ofEpochMilli(ms).atZone(zone))

    /** The topic words of a query, as the engine's `past_chats.words` finds them. */
    fun topicWords(query: String): List<String> {
        val found = mutableListOf<String>()
        for (match in WORD.findAll(query.lowercase(Locale.US))) {
            val word = match.value.trim('\'', '-')
            if (word.length < 2 || word in STOPWORDS || word in found) continue
            found.add(word)
            if (found.size >= QUERY_WORDS_MAX) break
        }
        return found
    }

    const val USE_NOTE =
        "These describe past conversations, not facts from the record: use them to say what you " +
            "talked about, quoting only what they say, and still call the tool before you state an " +
            "appointment, a figure or any other fact. Open one with its id when the summary does not " +
            "hold the detail. Never comment on how long it has been since you talked."

    const val EMPTY_NOTE =
        "No past chat matches. Say so in a clause and ask; never guess and never refuse."

    const val NO_CHAT_NOTE =
        "No chat has that id: it was never kept or was forgotten. Nothing was read."

    const val BAD_DAY_NOTE =
        "Nothing was searched: since and until are days as YYYY-MM-DD, worked out from today's date."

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
            "conversation conversations discuss discussed"
        ).split(' ').toSet()
}
