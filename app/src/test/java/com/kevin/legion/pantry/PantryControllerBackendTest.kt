package com.kevin.legion.pantry

import com.kevin.legion.backend.CommitOutcome
import com.kevin.legion.backend.MigratedReceipt
import com.kevin.legion.backend.PantryBackend
import com.kevin.legion.backend.RemoteReceipt
import com.kevin.legion.data.local.CarDatabase
import com.kevin.legion.data.local.LedgerCurrency
import com.kevin.legion.data.local.PantryLineItem
import com.kevin.legion.data.local.PantryReceipt
import com.kevin.legion.testutil.RoomTestReset
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * PantryController's CONFIGURED (engine) path (backend-erp Phase 4, pantry). Exercised entirely
 * through [PantryController.backendOverride] and an in-memory [FakePantryBackend] - never a real
 * engine - same posture as `PlaceControllerBackendTest`. [PantryControllerTest] (this package)
 * covers the no-engine path. The `PantryReconcile` and photo-upload cases left with that code (#514).
 */
@RunWith(RobolectricTestRunner::class)
class PantryControllerBackendTest {
    private val context = RuntimeEnvironment.getApplication()
    private val db get() = CarDatabase.getDatabase(context)

    private class FakePantryBackend(
        var commitFails: Boolean = false,
        var nextCommitOutcome: CommitOutcome? = null,
    ) : PantryBackend {
        val committedShas = mutableSetOf<String>()
        var commitCalls = 0
        var lastPayload: JSONObject? = null
        private var nextId = 1

        override suspend fun fetchActiveReceipts(): Result<List<RemoteReceipt>> =
            Result.failure(IllegalStateException("not used"))

        override suspend fun commitReceipt(payload: String): Result<CommitOutcome> {
            if (commitFails) return Result.failure(IllegalStateException("simulated network failure"))
            val json = JSONObject(payload)
            lastPayload = json
            val sha = json.getString("content_sha256")
            if (sha in committedShas) return Result.success(CommitOutcome.AlreadyCommitted)
            commitCalls++
            nextCommitOutcome?.let { outcome ->
                if (outcome is CommitOutcome.Committed) committedShas.add(sha)
                return Result.success(outcome)
            }
            val itemCount = json.getJSONArray("items").length()
            val id = "server-receipt-${nextId++}"
            committedShas.add(sha)
            return Result.success(CommitOutcome.Committed(receiptId = id, insertedLines = itemCount))
        }

        override suspend fun uploadMigratedReceipt(receipt: MigratedReceipt): Result<Boolean> =
            Result.failure(IllegalStateException("not used"))
    }

    @Before
    fun clearState() {
        RoomTestReset.resetCarDatabaseSingleton()
    }

    @After
    fun clearOverride() {
        // Drains ArchTaskExecutor's disk-IO pool before anything else in this @After - see
        // RoomTestReset's class doc comment and
        // .scratch/hardening/issues/13-the-suite-is-green-by-luck.md: a DAO write earlier in
        // this test can leave a Room InvalidationTracker refresh in flight, and it must finish
        // before this test method returns or it races Robolectric's per-method reset.
        RoomTestReset.drainArchDiskIoPool()

        PantryController.backendOverride = null
    }

    private fun success(
        store: String = "Trader Joe's",
        purchaseDate: Long = System.currentTimeMillis(),
        currency: LedgerCurrency = LedgerCurrency.USD,
        totalCents: Long = 1000L,
        subtotalCents: Long? = null,
        taxCents: Long? = null,
        otherChargesCents: Long? = null,
        items: List<PantryLineItem> = listOf(PantryLineItem(receiptId = 0, name = "milk", totalPriceCents = 1000L)),
    ): PantryIngestResult.Success = PantryIngestResult.Success(
        receipt = PantryReceipt(
            store = store, purchaseDate = purchaseDate, currency = currency,
            totalCents = totalCents, sourceImagePath = "/data/pantry_receipts/1.jpg",
        ),
        items = items,
        subtotalCents = subtotalCents,
        taxCents = taxCents,
        otherChargesCents = otherChargesCents,
    )

    // ------------------------------------------------------------------------- commitReceiptRemote

    @Test
    fun `a successful commit writes the replica exactly once`() = runBlocking {
        val backend = FakePantryBackend()
        PantryController.backendOverride = backend

        val outcome = PantryController.commitReceiptRemote(context, backend, "photo-a".toByteArray(), success(store = "Walmart"))

        assertTrue(outcome.success)
        assertEquals(1, backend.commitCalls)
        val receipts = db.pantryReceiptDao().getAll()
        assertEquals(1, receipts.size)
        assertEquals("Walmart", receipts.single().store)
        assertEquals(1, db.pantryLineItemDao().getAll().size)
    }

    @Test
    fun `a FAILED commit leaves the replica untouched and returns no success wording`() = runBlocking {
        val backend = FakePantryBackend(commitFails = true)
        PantryController.backendOverride = backend

        val outcome = PantryController.commitReceiptRemote(context, backend, "photo-a".toByteArray(), success())

        assertFalse(outcome.success)
        assertTrue(
            "a failed commit must say in words that it did not save",
            outcome.message.contains("couldn't reach") || outcome.message.contains("try again"),
        )
        assertTrue(db.pantryReceiptDao().getAll().isEmpty())
    }

    @Test
    fun `a good receipt is already stored, the next commit fails, and the stored receipt survives unchanged`() = runBlocking {
        val backend = FakePantryBackend()
        PantryController.backendOverride = backend
        PantryController.commitReceiptRemote(context, backend, "photo-a".toByteArray(), success(store = "Walmart"))
        val before = db.pantryReceiptDao().getAll().single()

        backend.commitFails = true
        val outcome = PantryController.commitReceiptRemote(context, backend, "photo-b".toByteArray(), success(store = "Target"))

        assertFalse(outcome.success)
        val after = db.pantryReceiptDao().getAll()
        assertEquals("the previously stored receipt must survive, and no second one must appear", 1, after.size)
        assertEquals("Walmart", after.single().store)
        assertEquals(before.id, after.single().id)
    }

    @Test
    fun `a gate QUARANTINE is reported as a quarantine, not a transport error, and writes nothing`() = runBlocking {
        val backend = FakePantryBackend(nextCommitOutcome = CommitOutcome.Quarantined("the numbers didn't tie out"))
        PantryController.backendOverride = backend

        val outcome = PantryController.commitReceiptRemote(context, backend, "photo-a".toByteArray(), success())

        assertFalse(outcome.success)
        assertEquals("the numbers didn't tie out", outcome.message)
        assertTrue(db.pantryReceiptDao().getAll().isEmpty())
    }

    @Test
    fun `an idempotent re-commit of the same content_sha256 does not duplicate`() = runBlocking {
        val backend = FakePantryBackend()
        PantryController.backendOverride = backend
        val bytes = "same-photo".toByteArray()

        val first = PantryController.commitReceiptRemote(context, backend, bytes, success(store = "Walmart"))
        val second = PantryController.commitReceiptRemote(context, backend, bytes, success(store = "Walmart"))

        assertTrue(first.success)
        assertTrue(second.success)
        assertEquals(1, db.pantryReceiptDao().getAll().size)
    }

    // ------------------------------------------------------------------------- #514: no photo upload

    @Test
    fun `a commit sends no photo and stores no photo object path`() = runBlocking {
        val backend = FakePantryBackend()
        PantryController.backendOverride = backend

        val outcome = PantryController.commitReceiptRemote(context, backend, "photo-a".toByteArray(), success())

        assertTrue(outcome.success)
        assertFalse(backend.lastPayload!!.has("photo_object_path"))
        assertEquals(null, db.pantryReceiptDao().getAll().single().photoObjectPath)
        assertEquals("/data/pantry_receipts/1.jpg", db.pantryReceiptDao().getAll().single().sourceImagePath)
    }

    // --------------------------------------------------------------------------------------- reads

    @Test
    fun `reads come from the replica when configured`() = runBlocking {
        val backend = FakePantryBackend()
        PantryController.backendOverride = backend
        val receiptId = db.pantryReceiptDao().insert(
            PantryReceipt(store = "Aldi", purchaseDate = 500L, currency = LedgerCurrency.USD, totalCents = 700L, sourceImagePath = ""),
        )
        db.pantryLineItemDao().insertAll(listOf(PantryLineItem(receiptId = receiptId, name = "eggs", totalPriceCents = 700L)))

        val receipts = PantryController.recentReceiptsWithItems(context)

        assertEquals(1, receipts.size)
        assertEquals("Aldi", receipts.single().first.store)
        assertEquals(0, backend.commitCalls)
    }
}
