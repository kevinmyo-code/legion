package com.kevin.legion.service.cascade

import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import org.json.JSONObject

/**
 * How one engine request came back. Every route of the relay answers one of these three ways, so
 * the turn logic ([EngineRelay]) branches on the shape, never on a transport exception.
 */
internal sealed interface WireReply {
    /** `text/event-stream`: the events in order; the channel closes when the stream ends. */
    class Events(val events: ReceiveChannel<EngineEvent>, val close: () -> Unit) : WireReply

    /** Any other answer (a 2xx JSON, or a refusal): [body] is `{}` when it was not JSON. */
    data class Json(val status: Int, val body: JSONObject, val retryAfterS: Long? = null) : WireReply {
        val code: String get() = body.optString("code")
        val detail: String get() = body.optString("detail")
    }

    /** Nothing came back: offline, refused connection, a dropped socket. [reason] is a log token. */
    data class Unreachable(val reason: String) : WireReply
}

/** One streamed utterance's upload, open while he speaks (`POST /api/agents/turn/stream`). */
internal interface EngineUpload {
    /** Queues one frame; false once the upload failed or was closed (nothing more goes). */
    fun send(frame: ByteArray): Boolean

    /** Ends the body (right after the `E` frame). */
    fun finish()

    /** Drops the request: nothing runs on the engine (no `E` frame was sent). */
    fun abort()

    /** The engine's answer, once the body ended. */
    suspend fun reply(): WireReply
}

/**
 * The engine's agents routes as the phone uses them (relay contract, engine report section 11).
 * The production transport is [EngineWireHttp]; JVM tests use a fake engine behind this seam.
 */
internal interface EngineWire {
    /** `POST /api/agents/limb`: the manifest, answered with the brain that answers his turns. */
    suspend fun attach(manifest: JSONObject): WireReply

    /** `POST /api/agents/turn/stream`, opened with its `M` frame already queued. */
    fun openStream(meta: JSONObject): EngineUpload

    /** `POST /api/agents/turn` (multipart): one whole clip, the stream route's fallback. */
    suspend fun turnClip(fields: Map<String, String>, wav: ByteArray): WireReply

    /** `POST /api/agents/turn` (JSON): one transcript, for a voice whose words the phone already has. */
    suspend fun turnText(body: JSONObject): WireReply

    /** `POST /api/agents/turn/<id>/tool_result`. */
    suspend fun toolResult(turnId: String, body: JSONObject): WireReply

    /**
     * The phone's decision on a held turn (Contract v2, hold): `POST /api/agents/turn/<id>/go` (the
     * engine answers it) or `.../take` (the phone keeps it; nothing acts, nothing is recorded).
     * [heard] is what he heard of an earlier cut-off reply (`heard_until`), stored by the engine
     * whatever the decision's answer (review r2 L4); null sends none.
     */
    suspend fun decide(turnId: String, go: Boolean, heard: JSONObject? = null): WireReply

    /** `POST /api/agents/turn/<id>/cancel`. */
    suspend fun cancel(turnId: String): WireReply

    /** `GET /api/agents/turn/<id>`: the calls still waited for, after a dropped stream. */
    suspend fun status(turnId: String): WireReply

    /**
     * `POST /api/agents/conversation/<id>/close`: the conversation is over. Posted for a TEST
     * conversation only, which has every word it left on the engine scrubbed (voice-wire-v1 section 5).
     */
    suspend fun closeConversation(conversationId: String): WireReply
}

/**
 * [EngineWire.turnText], posted once more after [EngineUtterance.BUSY_RETRY_MS] when the engine
 * answers 409 `conversation_busy` (12-04: a merged text turn met the taken turn before it still
 * finishing, and his words were lost), as [EngineUtterance] does for a clip. The same body and
 * `turn_id`: a refused post was never recorded.
 */
internal suspend fun EngineWire.turnTextOnceMore(body: JSONObject): WireReply {
    val reply = turnText(body)
    if ((reply as? WireReply.Json)?.code != "conversation_busy") return reply
    delay(EngineUtterance.BUSY_RETRY_MS)
    return turnText(body)
}

/**
 * r1 F2: a text post with no answer yet may still be waiting for its conversation on the engine
 * (`turn_locks.TAKEN_WAIT_S`, 8 s) with no turn row, so its cancel is a 404 there and the post would
 * run once the lock frees, beside the merged turn that replaced it. Asked again every
 * [UNLANDED_CANCEL_EVERY_MS] while the engine answers 404, past that wait.
 */
internal suspend fun EngineWire.cancelUntilFound(turnId: String) {
    repeat(UNLANDED_CANCEL_TRIES) {
        delay(UNLANDED_CANCEL_EVERY_MS)
        if ((cancel(turnId) as? WireReply.Json)?.status != EngineBrainRules.HTTP_NOT_FOUND) return
    }
}

private const val UNLANDED_CANCEL_EVERY_MS = 300L
private const val UNLANDED_CANCEL_TRIES = 30
