package com.kevin.legion.backend

import com.kevin.legion.ai.CompanionReset
import com.kevin.legion.data.local.CarDatabase
import com.kevin.legion.data.local.CompanionMemory
import com.kevin.legion.data.local.MemoryAudit
import com.kevin.legion.data.local.MemoryEntry
import com.kevin.legion.data.local.OutboxEntry
import com.kevin.legion.data.local.OutboxOperation
import com.kevin.legion.data.local.OutboxTarget
import com.kevin.legion.data.local.record
import com.kevin.legion.testutil.RoomTestReset
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * #512: memory syncs only through the engine. With no usable engine (no override, no engine
 * address and token) a forget used to hard-delete the rows and tell nobody, so an engine that
 * already held them kept them. Each forget must now leave a queued delete that the drain sends
 * once an engine exists.
 */
@RunWith(RobolectricTestRunner::class)
class MemoryNoEngineQueueTest {
    private val context = RuntimeEnvironment.getApplication()
    private val db get() = CarDatabase.getDatabase(context)

    private class Recorder : MemoryBackend {
        val memoryDeletes = mutableListOf<String>()
        val companionDeletes = mutableListOf<String>()

        /** What every delete answers: success(true) = engine removed it, success(false) = 404. */
        var deleteResult: Result<Boolean> = Result.success(true)

        private fun unused(): Nothing = throw UnsupportedOperationException("not used")
        override suspend fun fetchChangedMemoryEntriesSince(sinceMs: Long): Result<List<RemoteMemoryEntry>> =
            unused()
        override suspend fun upsertMemoryEntry(
            originGuid: String,
            fields: MemoryEntryFields,
        ): Result<RemoteMemoryEntry> = unused()
        override suspend fun softDeleteMemoryEntry(originGuid: String): Result<Boolean> {
            memoryDeletes += originGuid
            return deleteResult
        }
        override suspend fun fetchChangedCompanionMemoriesSince(
            sinceMs: Long,
        ): Result<List<RemoteCompanionMemory>> = unused()
        override suspend fun upsertCompanionMemory(
            originGuid: String,
            fields: CompanionMemoryFields,
        ): Result<RemoteCompanionMemory> = unused()
        override suspend fun softDeleteCompanionMemory(originGuid: String): Result<Boolean> {
            companionDeletes += originGuid
            return deleteResult
        }
        override suspend fun fetchChangedMemoryAuditSince(sinceMs: Long): Result<List<RemoteMemoryAudit>> =
            unused()
        override suspend fun upsertMemoryAudit(
            originGuid: String,
            fields: MemoryAuditFields,
        ): Result<RemoteMemoryAudit> = unused()
    }

    @Before
    fun reset() {
        RoomTestReset.resetCarDatabaseSingleton()
        MemoryWriteThrough.backendOverride = null
    }

    @After
    fun clear() {
        MemoryWriteThrough.backendOverride = null
        RoomTestReset.drainArchDiskIoPool()
    }

    private suspend fun queued(target: String) = db.outboxDao().pendingForTable(target, Int.MAX_VALUE)

    private fun companion(guid: String) = CompanionMemory(
        vehicleId = "veh-1",
        text = "a made-up fact",
        category = CompanionMemory.Category.DRIVER,
        source = CompanionMemory.Source.STATED,
        createdAt = 1_000L,
        syncId = guid,
        updatedAtMs = 1_000L,
    )

    @Test
    fun `forget everything with no engine queues a delete per row, and the drain sends each once`() = runBlocking {
        db.memoryDao().insert(MemoryEntry(text = "fact one", timestamp = 1L, syncId = "m-1", serverId = "srv-1"))
        db.memoryDao().insert(MemoryEntry(text = "fact two", timestamp = 2L, syncId = "m-2"))
        db.companionMemoryDao().insert(companion("c-1"))

        CompanionReset.resetMemories(context)

        val memories = queued(OutboxTarget.MEMORY_MEMORIES)
        val companions = queued(OutboxTarget.MEMORY_COMPANION_MEMORIES)
        assertEquals(2, memories.size)
        assertEquals(1, companions.size)
        assertTrue((memories + companions).all { it.operation == OutboxOperation.SOFT_DELETE })
        assertTrue("nothing left active", db.memoryDao().getAll().all { it.deleted })
        assertTrue("nothing left active", db.companionMemoryDao().getAll().all { it.deleted })

        // With no engine the drain does not run, so nothing burns an attempt.
        MemoryOutboxDrain.maybeDrain(context)
        assertEquals(3, db.outboxDao().getAll().count { it.attempts == 0 })

        val recorder = Recorder()
        val report = MemoryOutboxDrain.drain(context, recorder)

        assertEquals(listOf("m-1", "m-2"), recorder.memoryDeletes.sorted())
        assertEquals(listOf("c-1"), recorder.companionDeletes)
        assertEquals(3, report.succeeded)
        assertTrue("queue empty once sent", db.outboxDao().getAll().isEmpty())
        assertTrue("tombstones purged once sent", db.memoryDao().getAll().isEmpty())
        assertTrue("tombstones purged once sent", db.companionMemoryDao().getAll().isEmpty())
    }

    private suspend fun forgetBoth(memGuid: String, compGuid: String) {
        db.memoryDao().insert(
            MemoryEntry(text = "secret words $memGuid", timestamp = 1L, syncId = memGuid, serverId = "srv-$memGuid"),
        )
        db.companionMemoryDao().insert(
            companion(compGuid).copy(
                text = "secret words $compGuid", embeddingVector = "0.1,0.2", embeddingModel = "m",
            ),
        )
        MemoryWriteThrough.deleteMemoryEntry(context, db.memoryDao().getAll().single())
        MemoryWriteThrough.deleteCompanionMemory(context, db.companionMemoryDao().getAll().single())
    }

    @Test
    fun `forget with no engine leaves no words in any local table and the queued delete keeps its ids`() = runBlocking {
        forgetBoth("m-5", "c-5")

        val memRow = db.memoryDao().getAll().single()
        val compRow = db.companionMemoryDao().getAll().single()
        assertTrue(memRow.deleted && compRow.deleted)
        assertEquals("", memRow.text)
        assertEquals("", compRow.text)
        assertEquals(null, compRow.embeddingVector)
        assertEquals(null, compRow.embeddingModel)
        assertEquals("srv-m-5", memRow.serverId)
        val everything = listOf(memRow, compRow).toString() + db.outboxDao().getAll().toString()
        assertTrue(everything, !everything.contains("secret words"))
        assertTrue(queued(OutboxTarget.MEMORY_MEMORIES).single().payload.contains("m-5"))
        assertTrue(queued(OutboxTarget.MEMORY_COMPANION_MEMORIES).single().payload.contains("c-5"))
    }

    @Test
    fun `a drain the engine accepts, or answers 404, removes the tombstone row`() = runBlocking {
        forgetBoth("m-6", "c-6")
        val recorder = Recorder()
        MemoryOutboxDrain.drain(context, recorder)
        assertTrue(db.memoryDao().getAll().isEmpty())
        assertTrue(db.companionMemoryDao().getAll().isEmpty())

        forgetBoth("m-7", "c-7")
        recorder.deleteResult = Result.success(false)
        MemoryOutboxDrain.drain(context, recorder)
        assertTrue("404 means already gone", db.memoryDao().getAll().isEmpty())
        assertTrue("404 means already gone", db.companionMemoryDao().getAll().isEmpty())
        assertTrue(db.outboxDao().getAll().isEmpty())
    }

    @Test
    fun `a failed drain keeps the blank tombstone queued`() = runBlocking {
        forgetBoth("m-8", "c-8")
        val recorder = Recorder().apply { deleteResult = Result.failure(MemoryBackendException("503")) }

        val report = MemoryOutboxDrain.drain(context, recorder)

        assertEquals(0, report.succeeded)
        assertEquals("", db.memoryDao().getAll().single().text)
        assertTrue(db.companionMemoryDao().getAll().single().deleted)
        assertEquals(2, db.outboxDao().getAll().size)
    }

    @Test
    fun `a delete the engine takes at once leaves no row behind`() = runBlocking {
        MemoryWriteThrough.backendOverride = Recorder()
        forgetBoth("m-9", "c-9")
        assertTrue(db.memoryDao().getAll().isEmpty())
        assertTrue(db.companionMemoryDao().getAll().isEmpty())
        assertTrue(db.outboxDao().getAll().isEmpty())
    }

    @Test
    fun `forgetting one memory with no engine keeps a tombstone and queues the delete`() = runBlocking {
        val id = db.companionMemoryDao().insert(companion("c-9"))
        val row = db.companionMemoryDao().getAll().single { it.id == id }

        MemoryWriteThrough.deleteCompanionMemory(context, row)

        assertTrue(db.companionMemoryDao().getAll().single().deleted)
        val entry = queued(OutboxTarget.MEMORY_COMPANION_MEMORIES).single()
        assertEquals(OutboxOperation.SOFT_DELETE, entry.operation)
        assertTrue(entry.payload, entry.payload.contains("c-9"))
    }

    @Test
    fun `forgetting a memory deletes its audit rows and no other memory's`() = runBlocking {
        val memId = db.memoryDao().insert(MemoryEntry(text = "audit words", timestamp = 1L, syncId = "m-a"))
        val compId = db.companionMemoryDao().insert(companion("c-a").copy(text = "audit words"))
        val other = db.memoryDao().insert(MemoryEntry(text = "keep me", timestamp = 2L, syncId = "m-b"))
        val audit = db.memoryAuditDao()
        for (event in listOf(MemoryAudit.Event.WRITTEN, MemoryAudit.Event.RECALLED, MemoryAudit.Event.DELETED)) {
            audit.record(event, MemoryAudit.Store.FLAT, "audit words", memId)
            audit.record(event, MemoryAudit.Store.COMPANION, "audit words", compId)
        }
        audit.record(MemoryAudit.Event.WRITTEN, MemoryAudit.Store.FLAT, "keep me", other)
        // Same numeric id in the other store must survive: the link is store plus refId.
        audit.record(MemoryAudit.Event.WRITTEN, MemoryAudit.Store.COMPANION, "unrelated", memId + 100)

        MemoryWriteThrough.deleteMemoryEntry(context, db.memoryDao().getAll().single { it.id == memId })
        MemoryWriteThrough.deleteCompanionMemory(context, db.companionMemoryDao().getAll().single())

        val left = audit.getAll()
        assertTrue(left.toString(), left.none { it.detail.contains("audit words") })
        assertEquals(setOf("keep me", "unrelated"), left.map { it.detail }.toSet())
    }

    @Test
    fun `forgetting a memory deletes the spoken lines that quote it and no others`() = runBlocking {
        val id = db.memoryDao().insert(
            MemoryEntry(text = "The spare key is under the blue flowerpot.", timestamp = 1L, syncId = "m-q"),
        )
        val audit = db.memoryAuditDao()
        audit.record(
            MemoryAudit.Event.SPOKEN, MemoryAudit.Store.SPEECH,
            "Sure - the SPARE key is under the blue   flowerpot, as you told me",
        )
        audit.record(MemoryAudit.Event.SPOKEN, MemoryAudit.Store.SPEECH, "The spare key, as you asked")
        audit.record(MemoryAudit.Event.SPOKEN, MemoryAudit.Store.SPEECH, "Nothing about that today")

        MemoryWriteThrough.deleteMemoryEntry(context, db.memoryDao().getAll().single { it.id == id })

        assertEquals(
            setOf("The spare key, as you asked", "Nothing about that today"),
            audit.getAll().map { it.detail }.toSet(),
        )
    }

    @Test
    fun `a one word memory sweeps its own rows but never the lines that use the word`() = runBlocking {
        val id = db.memoryDao().insert(MemoryEntry(text = "Pizza", timestamp = 1L, syncId = "m-w"))
        val audit = db.memoryAuditDao()
        audit.record(MemoryAudit.Event.WRITTEN, MemoryAudit.Store.FLAT, "Pizza", id)
        audit.record(MemoryAudit.Event.SPOKEN, MemoryAudit.Store.SPEECH, "Pizza tonight?")

        MemoryWriteThrough.deleteMemoryEntry(context, db.memoryDao().getAll().single { it.id == id })

        assertEquals(listOf("Pizza tonight?"), audit.getAll().map { it.detail })
    }

    @Test
    fun `forget everything clears the whole audit trail`() = runBlocking {
        db.memoryDao().insert(MemoryEntry(text = "fact one", timestamp = 1L, syncId = "m-1"))
        val audit = db.memoryAuditDao()
        audit.record(MemoryAudit.Event.SPOKEN, MemoryAudit.Store.SPEECH, "an unrelated spoken line")
        audit.record(MemoryAudit.Event.RECALL, MemoryAudit.Store.FLAT, "a recall query")

        CompanionReset.resetMemories(context)

        assertTrue(audit.getAll().isEmpty())
    }

    @Test
    fun `cancelling a create the engine never saw also deletes the audit rows`() = runBlocking {
        val id = db.memoryDao().insert(MemoryEntry(text = "never sent words", timestamp = 1L, syncId = "m-c"))
        db.outboxDao().insert(
            OutboxEntry(
                targetTable = OutboxTarget.MEMORY_MEMORIES, operation = OutboxOperation.UPSERT,
                localId = id, payload = "{}", createdAt = 1L,
            ),
        )
        val audit = db.memoryAuditDao()
        audit.record(MemoryAudit.Event.WRITTEN, MemoryAudit.Store.FLAT, "never sent words", id)
        audit.record(MemoryAudit.Event.SPOKEN, MemoryAudit.Store.SPEECH, "I kept: never sent words")

        MemoryWriteThrough.deleteMemoryEntry(context, db.memoryDao().getAll().single())

        assertTrue(db.memoryDao().getAll().isEmpty())
        assertTrue(queued(OutboxTarget.MEMORY_MEMORIES).isEmpty())
        assertTrue(audit.getAll().isEmpty())
    }

    @Test
    fun `a forget says in words whether the engine has it yet`() = runBlocking {
        val first = db.memoryDao().insert(MemoryEntry(text = "fact one", timestamp = 1L, syncId = "m-s1"))
        val noEngine = MemoryWriteThrough.deleteMemoryEntry(context, db.memoryDao().getAll().single { it.id == first })
        assertEquals(MemoryWriteThrough.FORGOTTEN_HERE_ONLY, noEngine)
        assertTrue(noEngine, noEngine.contains("removed from the engine"))

        MemoryWriteThrough.backendOverride = Recorder()
        val second = db.memoryDao().insert(MemoryEntry(text = "fact two", timestamp = 2L, syncId = "m-s2"))
        val sent = MemoryWriteThrough.deleteMemoryEntry(context, db.memoryDao().getAll().single { it.id == second })
        assertEquals(MemoryWriteThrough.FORGOTTEN, sent)

        MemoryWriteThrough.backendOverride = null
        db.memoryDao().insert(MemoryEntry(text = "fact three", timestamp = 3L, syncId = "m-s3"))
        assertEquals(MemoryWriteThrough.FORGOTTEN_HERE_ONLY, CompanionReset.resetMemories(context))
    }
}
