package com.kevin.legion.service

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject

/**
 * LIVE_AUDIT lines for TYPED chat (conversation-records ticket 03: "typed-chat turns included").
 * Typed chat runs on a text model ([TypedChat]), never the Live session, so [GeminiLiveSession]'s
 * own [LiveAudit] never sees it. This feeds a second [LiveAudit] the same events in the same
 * format: `user final=true typed=true`, each `tool_call`/`tool_result`, the reply as one
 * `assistant` line, then `turn_complete`. Its lines reach logcat and the engine spool through the
 * same sink as voice ([LiveLatency.audit]).
 *
 * **CLAUDE.md sec 7 holds by construction:** [LiveAudit] redacts a read-through tool's result and
 * every assistant line after it, and [TypedTurnRecord.readThrough] redacts the reply too.
 *
 * [enabled] is read at each user line, so a settings change applies from the next typed message.
 */
internal class TypedChatAudit(
    private val enabled: () -> Boolean,
    private val audit: LiveAudit = LiveAudit(onSession = {}),
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val ids = AtomicLong()
    private val started = ConcurrentHashMap<String, Long>()

    fun user(text: String) {
        audit.enabled = enabled()
        audit.user(text, final = true, typed = true)
    }

    /** Logs the call and returns the id [toolResult] closes it with. */
    fun toolCall(name: String, args: JSONObject): String {
        val id = "typed-${ids.incrementAndGet()}"
        started[id] = now()
        audit.toolCall(id, name, async = false, argsJson = args.toString())
        return id
    }

    fun toolResult(id: String, name: String, response: JSONObject) {
        val ms = started.remove(id)?.let { (now() - it).coerceAtLeast(0L) } ?: 0L
        val success = LiveAudit.successOf(
            hasSuccess = response.has("success"),
            success = response.optBoolean("success"),
            hasError = response.has("error"),
        )
        audit.toolResult(
            LiveAudit.ToolResult(id, name, success, ms, async = false, sent = true, responseJson = response.toString()),
        )
    }

    /** The typed turn was marked read-through: `read_through source=<tool|fleet_web> [tool=<name>]`. */
    fun readThrough(source: String, tool: String?) = audit.readThrough(source, tool)

    /** The engine brain has this typed turn: its remember asks are the engine's to save ([LiveAudit.engineTurn]). */
    fun engineTurn() = audit.engineTurn(true)

    /** The engine's `done` for this typed turn ([LiveAudit.engineDone]). */
    fun engineDone(status: String, saveAskUnsaved: Boolean) = audit.engineDone(status, saveAskUnsaved)

    /** A typed crisis line: its conversation is forgotten now, since no turn end follows it. */
    fun crisis() = audit.crisis()

    fun turn(record: TypedTurnRecord) {
        if (record.replyText.isNotBlank()) {
            audit.assistant(record.replyText, readThrough = record.readThrough)
        } else if (record.readThrough) {
            // No reply carries the mark (the turn failed or came back blank), yet his words were
            // typed with third-party text in the model's history: the turn is read-through still.
            audit.readThrough(HISTORY_SOURCE)
        }
        audit.turnComplete()
    }

    private companion object {
        /** `read_through source=history`: the typed model's history held a read-through line. */
        const val HISTORY_SOURCE = "history"
    }
}
