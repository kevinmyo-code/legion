package com.kevin.legion.memory

import android.content.Context
import java.io.File
import java.io.FileOutputStream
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
                writeAtomically(edit(readNow()).joinToString("\n"))
                true
            } catch (ignored: IOException) {
                false
            }
        }
    }

    /**
     * A kill at any point leaves the old list or the new one, never half of either (#559: the old
     * `writeText` truncated first, and a kill in that window lost the EARLIER queued ids whose
     * "will be removed once the phone connects" sentence then went false). The text goes to a temp
     * file in the same folder, is fsynced, then renamed over the real one; a rename within a folder
     * is atomic, and a stale temp from an earlier kill is overwritten.
     */
    private fun writeAtomically(text: String) {
        val temp = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(temp).use { out ->
            out.write(text.toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        // `File.renameTo` is rename(2): atomic and replacing on Android. `Files.move` needs API 26
        // and minSdk is 24.
        if (!temp.renameTo(file)) throw IOException("could not replace ${file.name}")
    }

    private fun readNow(): Set<String> =
        try {
            if (file.exists()) file.readLines().map { it.trim() }.filter { it.isNotEmpty() }.toSet() else emptySet()
        } catch (ignored: IOException) {
            emptySet()
        }

    companion object {
        private const val FILE_NAME = "member_memories_pending_forgets.txt"

        fun forContext(context: Context): FilePendingForgets =
            FilePendingForgets(File(context.applicationContext.filesDir, FILE_NAME))
    }
}
