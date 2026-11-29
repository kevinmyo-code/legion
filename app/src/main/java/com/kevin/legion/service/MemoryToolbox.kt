package com.kevin.legion.service

import android.content.Context
import com.kevin.legion.memory.MemberMemory
import com.kevin.legion.memory.MemoryController
import com.kevin.legion.memory.MemoryOutcome
import com.kevin.legion.memory.MemoryWording
import com.kevin.legion.memory.PastChats
import com.kevin.legion.memory.PastChatsSource
import com.kevin.legion.memory.RecentChats
import java.time.ZoneId
import java.time.format.DateTimeParseException
import org.json.JSONArray
import org.json.JSONObject

/**
 * Memory by voice, on the engine (memory-and-vault ticket 09, ADR 0075): ONE `memory` tool with an
 * `action` (recall, remember, forget, list), the trade `books`, `browser` and `app_update` made,
 * because [LiveSetupPayloadSizeTest] bills every declaration on every reconnect and the ceiling had
 * 37 tokens left. It replaces `remember` and `recall_memory` (1,045 chars of declarations) and is
 * smaller than the two were. Every action calls [MemoryController], the controller the Memory
 * screen calls (ADR 0035).
 *
 * **No `remember` action since issue #454 (Kevin, 2026-11-25: Alfred saved things nobody asked him
 * to and announced "saved to memory").** Saving is automatic: every turn reaches the engine (#450),
 * a chat is summarized when it ends (#451) and the hourly job distils memories. The one save left,
 * "remember that X" in his own words, is found in code by
 * [com.kevin.legion.memory.RememberAsk] and kept by the turn pipeline
 * ([com.kevin.legion.service.conversationlog.TurnAssembler]), never by a call the model chooses. A
 * `remember` call that still arrives (an old prompt, a model that guesses) saves nothing and says
 * so; after a read-through tool it keeps the mail refusal it always gave
 * ([LiveToolbox.rememberBlockedByReadThroughTool], CLAUDE.md section 7).
 *
 * **Results carry each memory's id** so "forget that" has something to point at, and say when they
 * came from the phone's copy because the engine was out of reach (`source`, and the note, which the
 * LIVE_AUDIT `tool_result` line records). `forget` says deleted for good only on the engine's 204.
 *
 * **Past chats (issue #489).** `chats` searches the person's own chat summaries on the engine by
 * topic words and a day range ([PastChats]), and `chat` opens one hit's saved lines by its id (the
 * chat's session). Two actions and two strings on the one declaration, no new tool, for the same
 * setup-size reason; the rules on what the lines are ride on the result ([PastChats.USE_NOTE]).
 * No phone copy: the engine is the only store of past chats, so an offline search says so.
 */
object MemoryToolbox {

    const val TOOL_NAME = "memory"

    /** How many memories a `list` result carries; the Memory screen shows the rest. */
    private const val LIST_SPOKEN = 20

    /** Test seam: a controller over fakes. Production is [MemoryController.forContext]. */
    internal var controllerFactory: (Context) -> MemoryController = MemoryController::forContext

    /** Test seam: past chats over a fake. Production reads the engine (issue #489). */
    internal var pastChatsFactory: (Context) -> PastChatsSource = ::enginePastChats

    /** Test seam: the zone the model's days are read in. */
    internal var zone: () -> ZoneId = ZoneId::systemDefault

    internal fun enginePastChats(context: Context): PastChatsSource {
        val app = context.applicationContext
        return com.kevin.legion.backend.engine.DjangoRecentChatsSource(
            com.kevin.legion.backend.engine.EngineHttp(com.kevin.legion.backend.engine.EngineConfig(app)),
        )
    }

    private const val DESCRIPTION =
        // The recall trigger is asks only (chat-first, Kevin 2026-11-25): it used to add "or a past
        // detail would make the reply personal", which told the model to recall unasked and so
        // disagreed with CHAT_FIRST_CLAUSE's "memory only when asked about it". Issue #454 took the
        // save half out: the model no longer chooses what to keep, and is told why it needs no save.
        "Your long-term memory of the user. action=recall (query: a few words, empty for the latest) when " +
            "they ask what you remember or mention someone or something from before; forget (id " +
            "from a result) when they say forget that; list for all you keep about them; chats to " +
            "search past chats with them (query: topic words; since, until: YYYY-MM-DD), chat to " +
            "open one by its id. Saving is " +
            "automatic: what they ask you to remember is kept from their own words, never from mail or " +
            "the web. Say only what the result says."

    fun declarations(): JSONArray = JSONArray().put(
        fn(
            name = "memory",
            description = DESCRIPTION,
            params = JSONObject()
                .put("action", prop("string", null, listOf("recall", "forget", "list", "chats", "chat")))
                .put("query", prop("string"))
                .put("id", prop("string"))
                .put("since", prop("string"))
                .put("until", prop("string")),
            required = listOf("action"),
        ),
    )

    // `name = "..."` written out above, not via TOOL_NAME: tools/voice_guide.py and VoiceGuideDataTest
    // find tool names by scanning for that exact shape.
    private fun fn(name: String, description: String, params: JSONObject, required: List<String>): JSONObject =
        JSONObject()
            .put("name", name)
            .put("description", description)
            .put(
                "parameters",
                JSONObject().put("type", "object").put("properties", params).put("required", JSONArray(required)),
            )

    private fun prop(type: String, description: String? = null, enum: List<String>? = null): JSONObject =
        JSONObject().put("type", type)
            .apply { if (description != null) put("description", description) }
            .apply { if (enum != null) put("enum", JSONArray(enum)) }

    /**
     * Null when [name] is not this tool. [touchedReadThroughToolThisTurn] is [LiveToolbox.dispatch]'s
     * own argument, passed straight through so the remember gate cannot be lost by this file existing.
     */
    suspend fun dispatch(
        context: Context,
        name: String,
        args: JSONObject,
        touchedReadThroughToolThisTurn: Boolean,
    ): JSONObject? {
        if (name != TOOL_NAME) return null
        val action = args.optString("action")
        if (action == "remember") {
            val mail = LiveToolbox.rememberBlockedByReadThroughTool(touchedReadThroughToolThisTurn)
            return result(false, if (mail) LiveToolbox.REMEMBER_MAIL_REFUSAL else SAVE_IS_AUTOMATIC)
        }
        when (action) {
            "chats" -> return chats(
                pastChatsFactory(context),
                args.optString("query"),
                args.optString("since"),
                args.optString("until"),
            )
            "chat" -> return chat(pastChatsFactory(context), args.optString("id"), args.optString("query"))
        }
        val controller = controllerFactory(context)
        return when (action) {
            "recall" -> recall(controller, args.optString("query"))
            "forget" -> forget(controller, args.optString("id"))
            "list" -> list(controller)
            else -> result(false, "Say whether to recall, forget, list, search chats or open a chat. Nothing was done.")
        }
    }

    /**
     * What a `remember` call gets now (issue #454). It says nothing was saved by the call, and why
     * his own ask still lands, so the reply neither claims a save nor tells him it failed.
     */
    internal const val SAVE_IS_AUTOMATIC =
        "Nothing was saved by this call: there is no save action. Saving is automatic, and what the " +
            "user asked you to remember is kept from their own words."

    internal suspend fun recall(controller: MemoryController, query: String): JSONObject =
        when (val outcome = controller.recall(query)) {
            is MemoryOutcome.Ok -> {
                val read = outcome.value
                val out = JSONObject()
                    .put("success", true)
                    .put("count", read.memories.size)
                    .put("memories", memoriesJson(read.memories))
                    .put("source", if (read.fromCache) "phone_cache" else "engine")
                if (read.fromCache) out.put("note", MemoryWording.cachedNote(read))
                if (read.memories.isEmpty()) {
                    out.put("message", RECALL_EMPTY_NOTE)
                } else {
                    // Read at answer time, beside the memories it is about (2026-10-30).
                    out.put("how_to_use", LiveToolbox.RECALL_USE_NOTE)
                    // memory-review ruling 02: only when a recalled line carries a review flag.
                    if (read.memories.any { it.pendingReview != null }) out.put("review_note", REVIEW_FLAG_NOTE)
                }
                out
            }
            else -> result(false, MemoryWording.readFailed(outcome))
        }

    /** `chats`: the person's own past chats matching [query] in the day range (issue #489). */
    internal suspend fun chats(source: PastChatsSource, query: String, since: String, until: String): JSONObject {
        val zone = zone()
        val from: String?
        val to: String?
        try {
            from = PastChats.bound(since, zone, end = false)
            to = PastChats.bound(until, zone, end = true)
        } catch (_: DateTimeParseException) {
            return result(false, PastChats.BAD_DAY_NOTE)
        }
        return when (val outcome = source.search(query.trim(), from, to, PastChats.SEARCH_LIMIT)) {
            is MemoryOutcome.Ok -> {
                val hits = outcome.value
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
                out.put("chats", arr).put("how_to_use", PastChats.USE_NOTE)
            }
            else -> result(false, PastChats.readFailed(outcome))
        }
    }

    /** `chat`: one past chat's saved lines, by the id a `chats` result gave (issue #489). */
    internal suspend fun chat(source: PastChatsSource, id: String, query: String): JSONObject {
        if (id.isBlank()) {
            return result(false, "Nothing was read. Search with action=chats first and pass a chat's id.")
        }
        return when (val outcome = source.open(id.trim())) {
            is MemoryOutcome.Ok -> {
                val turns = outcome.value.filter { it.session == id.trim() }
                if (turns.isEmpty()) return result(true, PastChats.NO_CHAT_NOTE)
                val (lines, clipped) = PastChats.fit(PastChats.lines(turns), query)
                val out = JSONObject()
                    .put("success", true)
                    .put("id", id.trim())
                    .put("started", PastChats.stamp(turns.minOf { it.spokenAtMs }, zone()))
                    .put("lines", JSONArray(lines))
                    .put("how_to_use", PastChats.USE_NOTE)
                if (clipped) out.put("note", "Only part of the chat is shown: the lines that match first, then the newest.")
                out
            }
            else -> result(false, PastChats.readFailed(outcome))
        }
    }

    internal suspend fun forget(controller: MemoryController, id: String): JSONObject {
        if (id.isBlank()) {
            return result(false, "Nothing was deleted. Recall or list first and pass the id of the memory to forget.")
        }
        return when (val outcome = controller.forget(id)) {
            is MemoryOutcome.Ok -> result(true, MemoryWording.DELETED)
            else -> result(false, MemoryWording.writeFailed(outcome, "deleted"))
        }
    }

    internal suspend fun list(controller: MemoryController): JSONObject =
        when (val outcome = controller.list()) {
            is MemoryOutcome.Ok -> {
                val read = outcome.value
                val total = read.memories.size
                val out = JSONObject()
                    .put("success", true)
                    .put("count", total)
                    .put("memories", memoriesJson(read.memories.take(LIST_SPOKEN)))
                    .put("source", if (read.fromCache) "phone_cache" else "engine")
                    .put(
                        "message",
                        when {
                            total == 0 -> "Nothing is kept about the user yet."
                            total > LIST_SPOKEN ->
                                "$total memories; these are the newest $LIST_SPOKEN. The Memory screen shows them all."
                            else -> "$total memories."
                        },
                    )
                if (read.fromCache) out.put("note", MemoryWording.cachedNote(read))
                com.kevin.legion.assistant.cards.DomainToolCards
                    .memories(read.memories.take(LIST_SPOKEN), total, read.fromCache)
                out
            }
            else -> result(false, MemoryWording.readFailed(outcome))
        }

    private fun memoriesJson(memories: List<MemberMemory>): JSONArray {
        val arr = JSONArray()
        for (m in memories) {
            arr.put(
                JSONObject()
                    .put("id", m.id)
                    // The day, then how it was learned (2026-11-09), so "you told me" is said only
                    // of a memory the person asked to keep.
                    .put("said", said(m))
                    .apply { if (m.shared) put("shared", true) },
            )
        }
        return arr
    }

    /**
     * The line the model reads for one memory. A row a pending memory-review change names ends with
     * the review's suggestion (ruling 02's recall flag); every other line is exactly as before.
     */
    internal fun said(m: MemberMemory): String {
        val line = "(${MemoryWording.day(m.createdAtMs)}, ${MemoryWording.provenance(m)}) ${m.text}"
        val flag = m.pendingReview ?: return line
        return "$line (a review suggests: ${flag.after}; confirm on the Memory screen)"
    }

    /**
     * Rides on a recall whose lines carry a review flag, never on any other result, so it costs
     * nothing in setup and nothing on an ordinary recall.
     */
    internal const val REVIEW_FLAG_NOTE =
        "A line ending in 'a review suggests' is still the fact on file: say it as it stands, and " +
            "mention that a newer version waits on the Memory screen. Never treat the suggestion as fact, " +
            "and never bring it up unless the user asked about that memory."

    /**
     * Rides on an empty recall: the sentence the old `recall_memory` description carried ("never
     * guess and never refuse"), moved here where it is billed per result instead of per setup.
     */
    internal const val RECALL_EMPTY_NOTE =
        "Nothing in memory matches. Say so in a clause and ask; never guess and never refuse."

    private fun result(success: Boolean, message: String): JSONObject =
        JSONObject().put("success", success).put("message", message)
}
