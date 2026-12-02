package com.kevin.legion.pantry

import com.kevin.legion.backend.PantryBackend
import com.kevin.legion.backend.RemoteReceipt
import com.kevin.legion.data.local.CarDatabase
import com.kevin.legion.data.local.LedgerCurrency
import com.kevin.legion.data.local.PantryLineItem
import com.kevin.legion.data.local.PantryReceipt
import com.kevin.legion.testutil.RoomTestReset
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * PantryController's CONFIGURED (engine) read path. Exercised entirely through
 * [PantryController.backendOverride] and an in-memory [PantryBackend] fake - never a real engine.
 * [PantryControllerTest] (this package) covers the no-engine path. The commit and photo-upload
 * cases left with the receipt-photo path (ADR 0089).
 */
@RunWith(RobolectricTestRunner::class)
class PantryControllerBackendTest {
    private val context = RuntimeEnvironment.getApplication()
    private val db get() = CarDatabase.getDatabase(context)

    private class FakePantryBackend : PantryBackend {
        override suspend fun fetchActiveReceipts(): Result<List<RemoteReceipt>> =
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

    @Test
    fun `reads come from the replica when configured`() = runBlocking {
        PantryController.backendOverride = FakePantryBackend()
        val receiptId = db.pantryReceiptDao().insert(
            PantryReceipt(store = "Aldi", purchaseDate = 500L, currency = LedgerCurrency.USD, totalCents = 700L, sourceImagePath = ""),
        )
        db.pantryLineItemDao().insertAll(listOf(PantryLineItem(receiptId = receiptId, name = "eggs", totalPriceCents = 700L)))

        val receipts = PantryController.recentReceiptsWithItems(context)

        assertEquals(1, receipts.size)
        assertEquals("Aldi", receipts.single().first.store)
    }
}
