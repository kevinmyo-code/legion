package com.kevin.legion.service

import android.content.Context
import com.kevin.legion.backend.engine.DjangoRecentChatsSource
import com.kevin.legion.backend.engine.EngineConfig
import com.kevin.legion.backend.engine.EngineHttp
import com.kevin.legion.memory.MemoryOutcome
import com.kevin.legion.memory.PastChats
import com.kevin.legion.memory.PastChatsSource
import com.kevin.legion.memory.RecentChats
import java.time.ZoneId
import java.time.format.DateTimeParseException
import org.json.JSONArray
import org.json.JSONObject

/**
 * The `memory` tool's `chats` and `chat` actions (issue #489): search the person's own past chats
 * on the engine by topic words and days, and open one by its id (the chat's session). The days ride
 * in the query as YYYY-MM-DD ([PastChats.splitDays]), because the declaration's size is budgeted
 * (`LiveSetupPayloadSizeTest`). No phone copy: the engine is the only store of past chats, so an
 * offline search says so in words.
 */
object PastChatsTool {

    /** Test seam: past chats over a fake. Production reads the engine. */
    internal var sourceFactory: (Context) -> PastChatsSource = ::engineSource

    /** Test seam: the zone the person's days are read in. */
    internal var zone: () -> ZoneId = ZoneId::systemDefault

    internal fun engineSource(context: Context): PastChatsSource =
        DjangoRecentChatsSource(EngineHttp(EngineConfig(context.applicationContext)))

    suspend fun dispatch(context: Context, action: String, args: JSONObject): JSONObject {
        val source = sourceFactory(context)
        val query = args.optString("query")
        return if (action == "chat") {
            chat(source, args.optString("id"), query)
        } else {
            val asked = PastChats.splitDays(query)
            chats(
                source,
                asked.topic,
                args.optString("since").ifBlank { asked.since },
                args.optString("until").ifBlank { asked.until },
            )
        }
    }

    /** `chats`: the person's own past chats matching [query] in the day range. */
    internal suspend fun chats(source: PastChatsSource, query: String, since: String, until: String): JSONObject {
        val zone = zone()
        val range = (
            try {
                PastChats.bound(since, zone, end = false) to PastChats.bound(until, zone, end = true)
            } catch (_: DateTimeParseException) {
                null
            }
            ) ?: return result(false, PastChats.BAD_DAY_NOTE)
        return when (val outcome = source.search(query.trim(), range.first, range.second, PastChats.SEARCH_LIMIT)) {
            is MemoryOutcome.Ok -> hitsResult(outcome.value, zone)
            else -> result(false, PastChats.readFailed(outcome))
        }
    }

    private fun hitsResult(hits: List<com.kevin.legion.memory.ChatSummary>, zone: ZoneId): JSONObject {
        val out = JSONObject().put("success", true).put("count", hits.size).put("source", "engine")
        if (hits.isEmpty()) return out.put("message", PastChats.EMPTY_NOTE)
        val arr = JSONArray()
        for (hit in hits) {
            arr.put(
                JSONObject()
                    .put("id", hit.session)
                    .put("ended", PastChats.stamp(hit.endedAtMs, zone))
                    .put("summary", RecentChats.clip(hit.text, PastChats.SUMMARY_MAX_CHARS)),
            )
        }
        return out.put("chats", arr).put("how_to_use", PastChats.USE_NOTE)
    }

    /** `chat`: one past chat's saved lines, by the id a `chats` result gave. */
    internal suspend fun chat(source: PastChatsSource, id: String, query: String): JSONObject {
        val session = id.trim()
        if (session.isEmpty()) return result(false, NO_ID)
        return when (val outcome = source.open(session)) {
            is MemoryOutcome.Ok -> linesResult(outcome.value.filter { it.session == session }, session, query)
            else -> result(false, PastChats.readFailed(outcome))
        }
    }

    private fun linesResult(turns: List<com.kevin.legion.memory.ChatTurn>, session: String, query: String): JSONObject {
        if (turns.isEmpty()) return result(true, PastChats.NO_CHAT_NOTE)
        val (lines, clipped) = PastChats.fit(PastChats.lines(turns), query)
        val out = JSONObject()
            .put("success", true)
            .put("id", session)
            .put("started", PastChats.stamp(turns.minOf { it.spokenAtMs }, zone()))
            .put("lines", JSONArray(lines))
            .put("how_to_use", PastChats.USE_NOTE)
        if (clipped) out.put("note", CLIPPED)
        return out
    }

    private const val NO_ID = "Nothing was read. Search with action=chats first and pass a chat's id."
    private const val CLIPPED = "Only part of the chat is shown: the lines that match first, then the newest."

    private fun result(success: Boolean, message: String): JSONObject =
        JSONObject().put("success", success).put("message", message)
}
