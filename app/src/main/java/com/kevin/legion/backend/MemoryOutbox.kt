package com.kevin.legion.backend

import android.content.Context
import com.kevin.legion.MidnightEvents
import com.kevin.legion.backend.engine.EngineBackends
import com.kevin.legion.data.local.CarDatabase
import com.kevin.legion.data.local.CompanionMemory
import com.kevin.legion.data.local.MemoryAudit
import com.kevin.legion.data.local.MemoryEntry
import com.kevin.legion.data.local.OutboxEntry
import com.kevin.legion.data.local.OutboxOperation
import com.kevin.legion.data.local.OutboxTarget
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The forgets this phone makes in the older memory tables (`memories`, `companion_memories`), and
 * the durable outbox that keeps each one until the engine has it. Nothing on the phone creates
 * rows in these tables any more: memory v2 (ADR 0075) keeps memories on the engine through
 * `MemoryController`. [MemoryBackfill] sends the rows this phone already holds; this file sends
 * their deletes.
 *
 * **A forgotten row is blanked, then purged.** The words are blanked in the same write that
 * tombstones the row, and the tombstone is hard-deleted once the engine confirms the delete (2xx or
 * 404). Until then only ids remain, so nothing forgotten sits in Room or the Drive backup.
 *
 * **The engine is the only path (#512).** A delete tombstones the row locally first, then tells the
 * engine. When the engine cannot be reached, or this phone has no engine address and sign-in at
 * all, the delete is queued and [MemoryOutboxDrain] sends it once it can: never dropped, and never
 * sent anywhere else. Local first on purpose: a refusal on a delete is routinely a 404 for a row
 * the engine never had, and refusing to tombstone on that would leave a row nobody can forget.
 *
 * **`memory_audit` (#552).** A forget deletes this phone's audit rows that hold the words
 * ([MemoryAuditForget]). The engine's own `DELETE` of the memory sweeps ITS audit rows
 * (`server/api/memory_forget.py`), so the engine's copy goes once it hears the forget; until the
 * queued delete is sent it still holds the words, and the sentence a forget returns says so. The
 * audit table itself has no delete route: [MemoryBackfill] is its only way to the engine.
 */
object MemoryWriteThrough {
    /** Test seam, same mechanism as [BodyWriteThrough.backendOverride]. */
    @Volatile
    internal var backendOverride: MemoryBackend? = null

    /** The words a delete queued with no engine at all carries as its last error. */
    private const val NO_ENGINE = "no engine configured"

    /** What a forget says when the engine has it (or never had it): nothing is left anywhere. */
    const val FORGOTTEN = "Forgotten."

    /** What a forget says when the engine has not confirmed it (no engine address, or unreachable):
     * the words are gone from this phone now, and the engine's copy goes when the delete is sent. */
    const val FORGOTTEN_HERE_ONLY = "Forgotten on this phone. The engine has not heard it yet, so it will be " +
        "removed from the engine once the phone connects."

    /** The engine's backend, or null when this device has no usable engine. There is no other
     * path (#512): the Supabase memory backend is deleted. */
    private fun backend(context: Context): MemoryBackend? {
        backendOverride?.let { return it }
        return EngineBackends(context).memoryBackend()
    }

    /** See [BodyWriteThrough.cancelPendingCreateIfPending]'s own doc comment for the full
     * reasoning - identical shape, applied to memory's own outbox targets. */
    private suspend fun cancelPendingCreateIfPending(db: CarDatabase, target: String, localId: Long): Boolean {
        val dao = db.outboxDao()
        val pending = dao.pendingForTable(target, Int.MAX_VALUE)
            .filter { it.operation == OutboxOperation.UPSERT && it.localId == localId }
        for (entry in pending) dao.delete(entry.id)
        return pending.isNotEmpty()
    }

    private suspend fun enqueue(db: CarDatabase, target: String, operation: String, localId: Long, payload: String, error: String?) {
        db.outboxDao().insert(
            OutboxEntry(
                targetTable = target,
                operation = operation,
                localId = localId,
                payload = payload,
                createdAt = System.currentTimeMillis(),
                attempts = 0,
                lastError = error,
            ),
        )
    }

    // --- Memories --------------------------------------------------------------------------------

    @Serializable
    internal data class MemoryEntryPayload(
        val guid: String,
        val text: String,
        val loggedAtMs: Long,
    ) {
        fun toFields() = MemoryEntryFields(text, loggedAtMs)
        companion object {
            fun from(row: MemoryEntry) = MemoryEntryPayload(row.syncId, row.text, row.timestamp)
        }
    }

    /** Tombstones one remembered fact and tells the engine, or queues the delete when it cannot
     * (see the class doc). A create still waiting in the outbox is cancelled outright instead,
     * since the engine never saw it. */
    suspend fun deleteMemoryEntry(context: Context, entry: MemoryEntry): String {
        val db = CarDatabase.getDatabase(context)
        if (cancelPendingCreateIfPending(db, OutboxTarget.MEMORY_MEMORIES, entry.id)) {
            db.memoryDao().deleteById(entry.id)
            MemoryAuditForget.sweep(db, MemoryAudit.Store.FLAT, entry.id, entry.text)
            return FORGOTTEN
        }
        // Blank the words in the SAME write that tombstones: forgetting is a hard delete (ADR 0075),
        // so the text must be gone from this phone (and its Drive backup) whether or not the engine
        // can be reached. The tombstone keeps only what the queued delete needs (ids).
        db.memoryDao().update(entry.copy(text = "", deleted = true, updatedAtMs = System.currentTimeMillis()))
        // Old audit rows hold the same words in `detail`; they go in the same step (#552).
        MemoryAuditForget.sweep(db, MemoryAudit.Store.FLAT, entry.id, entry.text)
        val result = backend(context)?.softDeleteMemoryEntry(entry.syncId)
            ?: Result.failure(MemoryBackendException(NO_ENGINE))
        if (result.isSuccess) {
            db.memoryDao().purgeTombstone(entry.id)
            return FORGOTTEN
        } else {
            enqueue(
                db, OutboxTarget.MEMORY_MEMORIES, OutboxOperation.SOFT_DELETE, entry.id,
                Json.encodeToString(MemoryDeletePayload.serializer(), MemoryDeletePayload(entry.syncId)),
                result.exceptionOrNull()?.message,
            )
            return FORGOTTEN_HERE_ONLY
        }
    }

    /** The "forget everything" reset for `memories` - see
     * [com.kevin.legion.ai.CompanionReset.resetMemories]. Every active row goes through
     * [deleteMemoryEntry], so the engine hears each forget now or once it can. With no engine this
     * used to be a bare local wipe, which left the engine's copy of every row standing (#512). */
    suspend fun deleteAllMemoryEntries(context: Context): String {
        val db = CarDatabase.getDatabase(context)
        val said = db.memoryDao().getAll().filter { !it.deleted }.map { deleteMemoryEntry(context, it) }
        return if (FORGOTTEN_HERE_ONLY in said) FORGOTTEN_HERE_ONLY else FORGOTTEN
    }

    // --- Companion memories ------------------------------------------------------------------------

    @Serializable
    internal data class CompanionMemoryPayload(
        val guid: String,
        val vehicleId: String,
        val text: String,
        val category: String,
        val source: String,
        val importance: Int,
        val loggedAtMs: Long,
        val lastAccessedAtMs: Long?,
    ) {
        fun toFields() = CompanionMemoryFields(vehicleId, text, category, source, importance, loggedAtMs, lastAccessedAtMs)
        companion object {
            fun from(row: CompanionMemory) = CompanionMemoryPayload(
                row.syncId, row.vehicleId, row.text, row.category, row.source, row.importance,
                row.createdAt, row.lastAccessedAt.takeIf { it != 0L },
            )
        }
    }

    /** Tombstones one learned memory and tells the engine, or queues the delete - same shape as
     * [deleteMemoryEntry]. */
    suspend fun deleteCompanionMemory(context: Context, memory: CompanionMemory): String {
        val db = CarDatabase.getDatabase(context)
        if (cancelPendingCreateIfPending(db, OutboxTarget.MEMORY_COMPANION_MEMORIES, memory.id)) {
            db.companionMemoryDao().deleteById(memory.id)
            MemoryAuditForget.sweep(db, MemoryAudit.Store.COMPANION, memory.id, memory.text)
            return FORGOTTEN
        }
        // Same blanking as [deleteMemoryEntry], plus the embedding (a pure function of the text).
        db.companionMemoryDao().update(
            memory.copy(
                text = "", embeddingVector = null, embeddingModel = null,
                deleted = true, updatedAtMs = System.currentTimeMillis(),
            ),
        )
        MemoryAuditForget.sweep(db, MemoryAudit.Store.COMPANION, memory.id, memory.text)
        val result = backend(context)?.softDeleteCompanionMemory(memory.syncId)
            ?: Result.failure(MemoryBackendException(NO_ENGINE))
        if (result.isSuccess) {
            db.companionMemoryDao().purgeTombstone(memory.id)
            return FORGOTTEN
        } else {
            enqueue(
                db, OutboxTarget.MEMORY_COMPANION_MEMORIES, OutboxOperation.SOFT_DELETE, memory.id,
                Json.encodeToString(MemoryDeletePayload.serializer(), MemoryDeletePayload(memory.syncId)),
                result.exceptionOrNull()?.message,
            )
            return FORGOTTEN_HERE_ONLY
        }
    }

    /** The "forget everything" reset for `companion_memories` - same shape and reason as
     * [deleteAllMemoryEntries]. */
    suspend fun deleteAllCompanionMemories(context: Context): String {
        val db = CarDatabase.getDatabase(context)
        val said = db.companionMemoryDao().getAll().filter { !it.deleted }
            .map { deleteCompanionMemory(context, it) }
        return if (FORGOTTEN_HERE_ONLY in said) FORGOTTEN_HERE_ONLY else FORGOTTEN
    }
}

/** The wire shape queued for every [OutboxOperation.SOFT_DELETE] entry across memory's two
 * tables - just the [MemoryBackend]'s own upsert key, matching
 * [BodyDeletePayload]'s shape. */
@Serializable
internal data class MemoryDeletePayload(val guid: String)

/**
 * Retries every still-pending memory-table [OutboxEntry], across [OutboxTarget.MEMORY_MEMORIES]
 * and [OutboxTarget.MEMORY_COMPANION_MEMORIES] - mirrors [BodyOutboxDrain]'s own shape and
 * bounded-attempts reasoning exactly. `ui/MainActivity.kt`'s `onResume` hook calls this BEFORE
 * [MemoryBackfill.maybeAutoRun]. Old queued UPSERT entries (from the create path #512 deleted)
 * still drain, so none is lost.
 */
object MemoryOutboxDrain {
    const val MAX_ATTEMPTS = EventsOutboxDrain.MAX_ATTEMPTS

    data class DrainReport(val succeeded: Int, val stillPending: Int, val poisoned: Int) {
        operator fun plus(other: DrainReport) = DrainReport(
            succeeded + other.succeeded, stillPending + other.stillPending, poisoned + other.poisoned,
        )
    }

    suspend fun drain(context: Context, backend: MemoryBackend): DrainReport {
        val db = CarDatabase.getDatabase(context)
        var total = DrainReport(0, 0, 0)

        total += drainOne(db, OutboxTarget.MEMORY_MEMORIES) { entry ->
            when (entry.operation) {
                OutboxOperation.UPSERT -> {
                    val p = Json.decodeFromString(MemoryWriteThrough.MemoryEntryPayload.serializer(), entry.payload)
                    backend.upsertMemoryEntry(p.guid, p.toFields())
                }
                OutboxOperation.SOFT_DELETE -> {
                    val p = Json.decodeFromString(MemoryDeletePayload.serializer(), entry.payload)
                    backend.softDeleteMemoryEntry(p.guid)
                }
                else -> Result.success(Unit)
            }
        }
        total += drainOne(db, OutboxTarget.MEMORY_COMPANION_MEMORIES) { entry ->
            when (entry.operation) {
                OutboxOperation.UPSERT -> {
                    val p = Json.decodeFromString(MemoryWriteThrough.CompanionMemoryPayload.serializer(), entry.payload)
                    backend.upsertCompanionMemory(p.guid, p.toFields())
                }
                OutboxOperation.SOFT_DELETE -> {
                    val p = Json.decodeFromString(MemoryDeletePayload.serializer(), entry.payload)
                    backend.softDeleteCompanionMemory(p.guid)
                }
                else -> Result.success(Unit)
            }
        }
        return total
    }

    private suspend fun drainOne(db: CarDatabase, target: String, run: suspend (OutboxEntry) -> Result<*>): DrainReport {
        val dao = db.outboxDao()
        val pending = dao.pendingForTable(target, MAX_ATTEMPTS)
        var succeeded = 0
        var stillPending = 0
        var poisoned = 0
        for (entry in pending) {
            val result = run(entry)
            if (result.isSuccess) {
                // The engine has the delete (or never had the row: a 404 comes back as success), so
                // the blank tombstone has done its job and goes (#512 review).
                if (entry.operation == OutboxOperation.SOFT_DELETE) purgeTombstone(db, target, entry.localId)
                dao.delete(entry.id)
                succeeded++
                continue
            }
            val attempts = entry.attempts + 1
            val message = result.exceptionOrNull()?.message ?: "unknown error"
            dao.recordAttempt(entry.id, attempts, message)
            if (attempts >= MAX_ATTEMPTS) poisoned++ else stillPending++
        }
        return DrainReport(succeeded, stillPending, poisoned)
    }

    private suspend fun purgeTombstone(db: CarDatabase, target: String, localId: Long) {
        if (target == OutboxTarget.MEMORY_MEMORIES) db.memoryDao().purgeTombstone(localId)
        else db.companionMemoryDao().purgeTombstone(localId)
    }

    /** `MainActivity.onResume`'s hook - see this object's own class doc for the ordering that
     * matters. No-ops when this device has no usable engine: queued rows stay queued, with no
     * attempt spent, until there is one (#512). */
    suspend fun maybeDrain(context: Context) {
        val app = context.applicationContext
        val backend = EngineBackends(app).memoryBackend() ?: return
        try {
            val report = drain(app, backend)
            MidnightEvents.memoryOutboxDrainSucceeded(report.succeeded, report.stillPending, report.poisoned)
        } catch (e: Exception) {
            MidnightEvents.memoryOutboxDrainFailed(e)
        }
    }
}
