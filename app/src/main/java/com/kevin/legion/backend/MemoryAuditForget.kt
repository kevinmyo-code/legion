package com.kevin.legion.backend

import com.kevin.legion.data.local.CarDatabase

/**
 * The audit-trail half of forgetting a memory on this phone (ADR 0075, #552).
 *
 * `memory_audit.detail` can hold a forgotten memory's words two ways: rows linked to it by
 * (store, refId) - the legacy writers - and rows with refId 0 that merely QUOTE it, chiefly the
 * assistant's own SPOKEN line (`AriaBrain.audit`). Both go, in the same step that blanks the
 * memory. The engine runs the same sweep on its copy (`server/api/memory_forget.py`).
 *
 * The text match is deliberately narrow: only the whole normalised text (case, whitespace and
 * punctuation ignored), and only when it is at least [MIN_WORDS] words, so forgetting a one-word
 * memory never deletes every line that happens to use the word.
 */
internal object MemoryAuditForget {
    const val MIN_WORDS = 2

    fun normalise(text: String): String =
        buildString {
            for (ch in text.lowercase()) append(if (ch.isLetterOrDigit()) ch else ' ')
        }.trim().split(Regex(" +")).filter { it.isNotEmpty() }.joinToString(" ")

    /** Deletes the rows about memory [refId] of [store], and every row quoting [text]. */
    suspend fun sweep(db: CarDatabase, store: String, refId: Long, text: String) {
        val dao = db.memoryAuditDao()
        dao.deleteForMemory(store, refId)
        val words = normalise(text)
        if (words.split(' ').size < MIN_WORDS) return
        val quoting = dao.getAll().filter { words in normalise(it.detail) }.map { it.id }
        if (quoting.isNotEmpty()) dao.deleteByIds(quoting)
    }

    /** "Forget everything": the whole trail goes (a stray line the sweep missed is not worth a copy). */
    suspend fun clearAll(db: CarDatabase) = db.memoryAuditDao().deleteAll()
}
