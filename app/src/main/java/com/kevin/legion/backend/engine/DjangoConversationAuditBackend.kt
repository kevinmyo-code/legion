package com.kevin.legion.backend.engine

import com.kevin.legion.backend.ConversationAuditBackend
import com.kevin.legion.backend.ConversationAuditUpload
import java.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

private const val CONVERSATION_AUDIT_ROOT = "/api/memory/conversation_audit/"
private const val CONVERSATION_AUDIT_BATCH_PATH = CONVERSATION_AUDIT_ROOT + "batch/"
private const val CONVERSATION_AUDIT_COUNT_PATH = CONVERSATION_AUDIT_ROOT + "count/"

/** Rows per request. The reconcile hands over up to 500 at a time; the engine caps a request at
 *  1000 (`api/conversation_audit.py`'s `CONVERSATION_AUDIT_BATCH_MAX`) and refuses more whole. */
internal const val CONVERSATION_AUDIT_CHUNK_ROWS = 200

/** Characters of row text per request. A tool result row can be long, so a row count alone does
 *  not bound a request's size; this keeps each one modest for a phone on a weak connection and for
 *  whatever proxy sits in front of the engine. A single row over this budget still goes, alone. */
internal const val CONVERSATION_AUDIT_CHUNK_CHARS = 1_000_000

/**
 * [ConversationAuditBackend] on the engine (#162): `POST /api/memory/conversation_audit/batch/`
 * and `GET /api/memory/conversation_audit/count/`.
 *
 * Replaces [com.kevin.legion.backend.SupabaseConversationAuditBackend] for any install whose
 * `memory` aspect is on Django, which since 2026-09-10 is the shipped default. The Supabase path
 * has failed every batch since the tenancy migration (2026-09-08): the row carries no
 * `household_id`, which became `NOT NULL` with no default, and its bare `on_conflict=client_uuid`
 * no longer names an inferable index once that index became `(household_id, client_uuid)`. The
 * engine takes the household from the device token and names the conflict target itself, so
 * neither is a string this client has to get right.
 *
 * **What [uploadConversationAuditBatch] returns.** The rows of [batch] the engine now holds: its
 * `held` (inserted plus already present under the same `client_uuid`) plus any rows that repeated
 * a uuid earlier in the same body, summed over every request. A row the household already holds
 * under its `client_uuid` IS that row - the phone mints the uuid once per turn - so it counts:
 * counting only `inserted` would leave a batch that half-landed before a dropped response
 * re-offered forever, never moving
 * [com.kevin.legion.backend.ConversationAuditReconcile.run]'s watermark. Any failed request fails
 * the whole call, so the watermark moves only on a batch the engine confirmed end to end; the
 * re-post next run is free.
 */
class DjangoConversationAuditBackend(private val http: EngineHttp) : ConversationAuditBackend {

    override suspend fun uploadConversationAuditBatch(batch: List<ConversationAuditUpload>): Result<Int> =
        translatingEngineCall("upload the conversation audit rows") {
            var confirmed = 0
            for (chunk in chunks(batch.map(::write))) {
                val body = engineSyncedJson.encodeToString(
                    ListSerializer(DjangoConversationAuditWrite.serializer()),
                    chunk,
                )
                val response = http.post(CONVERSATION_AUDIT_BATCH_PATH, body).getOrThrow()
                val result =
                    engineSyncedJson.decodeFromString(DjangoConversationAuditBatchResult.serializer(), response.body)
                confirmed += result.held + result.duplicatesInBatch
            }
            confirmed
        }

    override suspend fun countConversationAudit(): Result<Long> =
        translatingEngineCall("count the conversation audit rows on the engine") {
            val response = http.get(CONVERSATION_AUDIT_COUNT_PATH).getOrThrow()
            engineSyncedJson.decodeFromString(DjangoConversationAuditCount.serializer(), response.body).count
        }

    private fun write(row: ConversationAuditUpload) = DjangoConversationAuditWrite(
        deviceId = row.deviceId,
        localId = row.localId,
        clientUuid = row.clientUuid,
        turnSeq = row.turnSeq,
        kind = row.kind,
        toolName = row.toolName,
        args = row.args,
        content = row.content,
        redacted = row.redacted,
        vehicleId = row.vehicleId,
        recordedAt = Instant.ofEpochMilli(row.recordedAtMs).toString(),
    )

    internal companion object {
        /** Splits [rows] into requests of at most [CONVERSATION_AUDIT_CHUNK_ROWS] rows and, past the
         *  first row of each, [CONVERSATION_AUDIT_CHUNK_CHARS] characters of row text. Order is kept,
         *  which is what lets the reconcile treat a confirmed count as a prefix of its batch. */
        internal fun chunks(rows: List<DjangoConversationAuditWrite>): List<List<DjangoConversationAuditWrite>> {
            val out = mutableListOf<List<DjangoConversationAuditWrite>>()
            var current = mutableListOf<DjangoConversationAuditWrite>()
            var chars = 0
            for (row in rows) {
                val size = row.approximateChars()
                val full = current.size >= CONVERSATION_AUDIT_CHUNK_ROWS ||
                    (current.isNotEmpty() && chars + size > CONVERSATION_AUDIT_CHUNK_CHARS)
                if (full) {
                    out += current
                    current = mutableListOf()
                    chars = 0
                }
                current += row
                chars += size
            }
            if (current.isNotEmpty()) out += current
            return out
        }
    }
}

/** One row of `POST .../batch/`, `openapi.yaml`'s `ConversationAuditUpload`. */
@Serializable
internal data class DjangoConversationAuditWrite(
    @SerialName("device_id") val deviceId: String,
    @SerialName("local_id") val localId: Long,
    @SerialName("client_uuid") val clientUuid: String,
    @SerialName("turn_seq") val turnSeq: Long,
    val kind: String,
    @SerialName("tool_name") val toolName: String,
    val args: String,
    val content: String,
    val redacted: Boolean,
    @SerialName("vehicle_id") val vehicleId: String,
    @SerialName("recorded_at") val recordedAt: String,
) {
    /** The text fields' length plus a fixed allowance for keys and the short fields. Escaping can
     *  push the real encoded size a little past this, which the budget's headroom absorbs. */
    fun approximateChars(): Int =
        deviceId.length + clientUuid.length + kind.length + toolName.length + args.length +
            content.length + vehicleId.length + CONVERSATION_AUDIT_ROW_OVERHEAD_CHARS
}

/** [DjangoConversationAuditWrite.approximateChars]'s allowance for keys and the short fields. Top
 *  level, not in the class's companion: the serialization plugin puts `serializer()` on that
 *  companion, so a private one would hide it. */
private const val CONVERSATION_AUDIT_ROW_OVERHEAD_CHARS = 256

/** `POST .../batch/`'s reply, `openapi.yaml`'s `ConversationAuditBatchResult`. */
@Serializable
internal data class DjangoConversationAuditBatchResult(
    val received: Int,
    val inserted: Int,
    @SerialName("already_present") val alreadyPresent: Int,
    @SerialName("duplicates_in_batch") val duplicatesInBatch: Int,
    val held: Int,
)

/** `GET .../count/`'s reply: one integer. */
@Serializable
internal data class DjangoConversationAuditCount(val count: Long)
