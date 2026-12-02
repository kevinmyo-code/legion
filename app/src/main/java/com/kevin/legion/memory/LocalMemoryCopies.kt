package com.kevin.legion.memory

import com.kevin.legion.data.local.CarDatabase
import com.kevin.legion.data.local.MemoryAudit
import com.kevin.legion.data.local.OutboxTarget

/**
 * The copies of a forgotten memory's words this phone keeps OUTSIDE the engine's list cache
 * (ADR 0075: forgetting is a hard delete, so none may survive). [MemoryController.forget] calls it
 * with the words it read from the cache row, once the engine confirmed or the delete was queued.
 */
fun interface LocalMemoryCopies {
    suspend fun remove(text: String)
}

/** For a controller that holds no Room (most tests): nothing outside the cache to clear. */
object NoLocalCopies : LocalMemoryCopies {
    override suspend fun remove(text: String) = Unit
}

/** Case, whitespace and punctuation stripped, so a quote matches however it was spoken. */
internal fun normaliseWords(text: String): String =
    buildString { for (ch in text.lowercase()) append(if (ch.isLetterOrDigit()) ch else ' ') }
        .split(' ').filter { it.isNotEmpty() }.joinToString(" ")

/**
 * The Room copies: the legacy `memories` and `companion_memories` rows the engine's importer
 * copied this memory from (whole normalised text equal, with their audit rows by id and any
 * queued outbox write, whose payload holds the text), and every `memory_audit` line quoting it.
 *
 * An audit line is swept when it IS the words, or holds them as whole words and they run to at
 * least [MIN_QUOTE_WORDS]: a short memory would otherwise delete every line using the word.
 * Not reached: a legacy row whose text was edited after import (no link to it on the phone), and an
 * audit line cut at `AUDIT_DETAIL_LIMIT` characters in the middle of a longer memory.
 */
class RoomMemoryCopies(private val db: CarDatabase) : LocalMemoryCopies {
    override suspend fun remove(text: String) {
        val words = normaliseWords(text)
        if (words.isEmpty()) return
        val audit = db.memoryAuditDao()
        val outbox = db.outboxDao()
        val queued = outbox.getAll()
        for (row in db.memoryDao().getAll().filter { normaliseWords(it.text) == words }) {
            db.memoryDao().deleteById(row.id)
            audit.deleteForMemory(MemoryAudit.Store.FLAT, row.id)
            queued.filter { it.targetTable == OutboxTarget.MEMORY_MEMORIES && it.localId == row.id }
                .forEach { outbox.delete(it.id) }
        }
        for (row in db.companionMemoryDao().getAll().filter { normaliseWords(it.text) == words }) {
            db.companionMemoryDao().deleteById(row.id)
            audit.deleteForMemory(MemoryAudit.Store.COMPANION, row.id)
            queued.filter { it.targetTable == OutboxTarget.MEMORY_COMPANION_MEMORIES && it.localId == row.id }
                .forEach { outbox.delete(it.id) }
        }
        val padded = " $words "
        val long = words.split(' ').size >= MIN_QUOTE_WORDS
        val quoting = audit.getAll().filter {
            val norm = normaliseWords(it.detail)
            norm == words || (long && padded in " $norm ")
        }.map { it.id }
        quoting.chunked(DELETE_CHUNK).forEach { audit.deleteByIds(it) }
    }

    companion object {
        const val MIN_QUOTE_WORDS = 3
        private const val DELETE_CHUNK = 500
    }
}
