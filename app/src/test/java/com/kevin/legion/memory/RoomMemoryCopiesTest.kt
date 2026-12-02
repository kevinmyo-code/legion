package com.kevin.legion.memory

import com.kevin.legion.data.local.CarDatabase
import com.kevin.legion.data.local.CompanionMemory
import com.kevin.legion.data.local.MemoryAudit
import com.kevin.legion.data.local.MemoryEntry
import com.kevin.legion.data.local.OutboxEntry
import com.kevin.legion.data.local.OutboxOperation
import com.kevin.legion.data.local.OutboxTarget
import com.kevin.legion.testutil.RoomTestReset
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** #552: what a forget clears on the phone outside the engine's list cache (made-up words only). */
@RunWith(RobolectricTestRunner::class)
class RoomMemoryCopiesTest {
    private val context = RuntimeEnvironment.getApplication()
    private val db get() = CarDatabase.getDatabase(context)
    private val words = "The locker code is blue"

    @Before
    fun reset() = RoomTestReset.resetCarDatabaseSingleton()

    @After
    fun drain() = RoomTestReset.drainArchDiskIoPool()

    private fun audit(event: String, store: String, detail: String, refId: Long = 0) =
        MemoryAudit(event = event, store = store, detail = detail, refId = refId, at = 1L)

    @Test
    fun `clears the legacy rows it was copied from, their audit rows and queued writes, and the lines quoting it`() =
        runBlocking {
            val flatId = db.memoryDao()
                .insert(MemoryEntry(text = "the locker  code is BLUE.", timestamp = 1L, syncId = "m-1"))
            val otherFlat = db.memoryDao()
                .insert(MemoryEntry(text = "something else entirely", timestamp = 1L, syncId = "m-2"))
            val compId = db.companionMemoryDao().insert(companion(words, "c-1"))
            db.outboxDao().insert(
                OutboxEntry(
                    targetTable = OutboxTarget.MEMORY_MEMORIES, operation = OutboxOperation.UPSERT,
                    localId = flatId, payload = """{"text":"$words"}""", createdAt = 1L,
                ),
            )
            db.outboxDao().insert(
                OutboxEntry(
                    targetTable = OutboxTarget.MEMORY_MEMORIES, operation = OutboxOperation.UPSERT,
                    localId = otherFlat, payload = "{}", createdAt = 1L,
                ),
            )
            val dao = db.memoryAuditDao()
            dao.insert(audit(MemoryAudit.Event.WRITTEN, MemoryAudit.Store.FLAT, "not words at all", refId = flatId))
            dao.insert(audit(MemoryAudit.Event.WRITTEN, MemoryAudit.Store.COMPANION, "by id only", refId = compId))
            dao.insert(audit(MemoryAudit.Event.SPOKEN, MemoryAudit.Store.SPEECH, "Noted: the locker code is blue?"))
            dao.insert(audit(MemoryAudit.Event.SPOKEN, MemoryAudit.Store.SPEECH, "Your blue lockers are fine"))
            dao.insert(audit(MemoryAudit.Event.WRITTEN, MemoryAudit.Store.FLAT, "kept", refId = otherFlat))

            RoomMemoryCopies(db).remove(words)

            assertEquals(listOf(otherFlat), db.memoryDao().getAll().map { it.id })
            assertEquals(emptyList<Long>(), db.companionMemoryDao().getAll().map { it.id })
            assertEquals(setOf("Your blue lockers are fine", "kept"), dao.getAll().map { it.detail }.toSet())
            assertEquals(listOf(otherFlat), db.outboxDao().getAll().map { it.localId })
        }

    @Test
    fun `a short memory deletes only a line that is exactly it, never every line using its words`() = runBlocking {
        val dao = db.memoryAuditDao()
        dao.insert(audit(MemoryAudit.Event.SPOKEN, MemoryAudit.Store.SPEECH, "Blue is a colour"))
        dao.insert(audit(MemoryAudit.Event.WRITTEN, MemoryAudit.Store.FLAT, "Blue."))

        RoomMemoryCopies(db).remove("blue")

        assertEquals(listOf("Blue is a colour"), dao.getAll().map { it.detail })
    }

    @Test
    fun `an empty text clears nothing`() = runBlocking {
        db.memoryAuditDao().insert(audit(MemoryAudit.Event.SPOKEN, MemoryAudit.Store.SPEECH, "anything"))
        RoomMemoryCopies(db).remove("  ... ")
        assertEquals(1, db.memoryAuditDao().getAll().size)
    }

    private fun companion(text: String, guid: String) = CompanionMemory(
        vehicleId = "veh-1", text = text, category = CompanionMemory.Category.DRIVER,
        source = CompanionMemory.Source.STATED, createdAt = 1_000L, syncId = guid, updatedAtMs = 1_000L,
    )
}
