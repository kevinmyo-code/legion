package com.kevin.legion.memory

import android.content.Context
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The ids of memories forgotten on this phone whose delete the engine has not confirmed (ADR 0075).
 * Ids only, never words: this file must not become a copy of what it exists to remove. A delete is
 * idempotent on the engine (a repeat is a 404), so sending one twice is harmless, unlike the create
 * route that is why an offline WRITE is refused rather than queued.
 *
 * The #512 outbox (`sync_outbox`) was not reused: its rows are keyed to a legacy Room row and
 * drained through the legacy `MemoryBackend`, and a member memory has neither.
 */
interface PendingForgets {
    suspend fun ids(): Set<String>
    /** True when the id is now held; false when it could not be saved (the caller says so). */
    suspend fun add(id: String): Boolean
    suspend fun remove(id: String)
}

class InMemoryPendingForgets : PendingForgets {
    private val held = linkedSetOf<String>()
    override suspend fun ids(): Set<String> = held.toSet()
    override suspend fun add(id: String): Boolean {
        held += id
        return true
    }
    override suspend fun remove(id: String) { held -= id }
}

/** One id per line in the app's private files directory; unreadable is empty (nothing to resend). */
class FilePendingForgets(private val file: File) : PendingForgets {
    private val lock = Mutex()

    override suspend fun ids(): Set<String> = withContext(Dispatchers.IO) { lock.withLock { readNow() } }

    override suspend fun add(id: String): Boolean = change { it + id }

    override suspend fun remove(id: String) {
        change { it - id }
    }

    private suspend fun change(edit: (Set<String>) -> Set<String>): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                file.parentFile?.mkdirs()
                file.writeText(edit(readNow()).joinToString("\n"))
            } catch (e: IOException) {
                // Not writable: the id stays only in memory of this run. The phone has already
                // removed its own copies; the next forget of the same memory queues it again.
            }
        }
    }

    private fun readNow(): Set<String> =
        try {
            if (file.exists()) file.readLines().map { it.trim() }.filter { it.isNotEmpty() }.toSet() else emptySet()
        } catch (e: IOException) {
            emptySet()
        }

    companion object {
        private const val FILE_NAME = "member_memories_pending_forgets.txt"

        fun forContext(context: Context): FilePendingForgets =
            FilePendingForgets(File(context.applicationContext.filesDir, FILE_NAME))
    }
}
