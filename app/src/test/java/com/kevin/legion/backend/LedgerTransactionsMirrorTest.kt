package com.kevin.legion.backend

import com.kevin.legion.data.local.BudgetTarget
import com.kevin.legion.data.local.CarDatabase
import com.kevin.legion.data.local.CategoryRule
import com.kevin.legion.data.local.IngestMethod
import com.kevin.legion.data.local.LedgerCurrency
import com.kevin.legion.data.local.LedgerTransaction
import com.kevin.legion.ledger.LedgerController
import com.kevin.legion.ledger.LedgerEntity
import com.kevin.legion.testutil.RoomTestReset
import com.kevin.legion.ui.home.moneyTileDisclosure
import com.kevin.legion.ui.home.moneyTileStatus
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * [LedgerTransactionsSync.mirror] against the real (Robolectric) Room table and a fake engine -
 * backend-etl ticket 14. The pure rules are pinned in [LedgerMirrorPlanTest]; this proves they are
 * applied to Room as planned, that a failed read touches nothing, and that the result reaches the
 * Money tile's own wording for September 2026.
 */
@RunWith(RobolectricTestRunner::class)
class LedgerTransactionsMirrorTest {
    private val context = RuntimeEnvironment.getApplication()
    private val db get() = CarDatabase.getDatabase(context)

    private class FakeEngine(
        val rows: MutableList<RemoteLedgerTransaction> = mutableListOf(),
        var complete: Boolean = true,
        var failWith: Exception? = null,
        /** The list's ETag; null is an engine with none. */
        var etag: String? = null,
    ) : LedgerBackend {
        var reads = 0
        /** Runs while a read is in flight, to land a purge between the fetch and the tag save. */
        var duringRead: (suspend () -> Unit)? = null

        override suspend fun fetchActiveTransactions(): Result<List<RemoteLedgerTransaction>> = Result.success(rows)
        override suspend fun uploadMigratedTransaction(txn: MigratedLedgerTransaction): Result<Boolean> =
            Result.failure(LedgerBackendException("not used"))
        override suspend fun fetchTransactionSet(etag: String?): Result<RemoteTransactionSet> {
            if (etag != null && etag == this.etag) {
                return Result.success(RemoteTransactionSet(emptyList(), false, etag, true))
            }
            reads++
            duringRead?.invoke()
            return failWith?.let { Result.failure(it) }
                ?: Result.success(RemoteTransactionSet(rows.toList(), complete, this.etag))
        }
    }

    @Before
    fun clearState() {
        RoomTestReset.resetCarDatabaseSingleton()
    }

    private fun epoch(y: Int, m: Int, d: Int): Long =
        LocalDate.of(y, m, d).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    private fun remote(
        serverId: String,
        description: String,
        amountCents: Long,
        provenance: String = "DETERMINISTIC",
        category: String? = null,
        day: Int = 10,
    ) = RemoteLedgerTransaction(
        serverId = serverId,
        statementId = if (provenance == "UNRECONCILED") null else "stmt-1",
        accountLast4 = "9002",
        accountNickname = "BofA card",
        currency = "USD",
        txnDateEpochMs = epoch(2026, 9, day),
        description = description,
        amountCents = amountCents,
        balanceCents = null,
        lineRef = "ref-$serverId",
        category = category,
        categoryPending = category == null,
        pendingLoggedAtMs = null,
        provenance = provenance,
        createdAtMs = epoch(2026, 9, 28),
        originGuid = null,
    )

    private fun voiceRow() = LedgerTransaction(
        sourceFile = "voice",
        accountId = "BofA card",
        currency = LedgerCurrency.USD,
        txnDate = epoch(2026, 9, 27),
        description = "coffee I told you about",
        amountCents = -500L,
        lineRef = "voice-1",
        ingestMethod = IngestMethod.UNRECONCILED,
        pendingLoggedAt = epoch(2026, 9, 27),
    )

    private val noRules: suspend (android.content.Context) -> Int = { 0 }

    @Test
    fun `inserts, fills a category, deletes a superseded row, and leaves a voice row alone`() = runBlocking {
        val engine = FakeEngine()
        engine.rows += remote("s-1", "UBER *TRIP", -1_200L, "UNRECONCILED")
        engine.rows += remote("s-2", "HEB GROCERY", -6_000L)
        LedgerTransactionsSync.mirror(context, engine, noRules)
        db.ledgerTransactionDao().insertAll(listOf(voiceRow()))

        // Next day: s-1 was superseded by a statement row s-3, and s-2 got a category (a fresh row
        // on the engine would carry it from insert; here it stands in for the fill path).
        engine.rows.clear()
        engine.rows += remote("s-2", "HEB GROCERY", -6_000L, category = "Groceries")
        engine.rows += remote("s-3", "UBER *TRIP", -1_200L)
        val report = LedgerTransactionsSync.mirror(context, engine, noRules)

        assertEquals(1, report.inserted)
        assertEquals(1, report.categoriesFilled)
        assertEquals(1, report.deleted)
        assertFalse(report.deletionsSkipped)
        val stored = db.ledgerTransactionDao().getAll()
        assertEquals(setOf("s-2", "s-3"),
            stored.filter { it.sourceFile == SYNCED_SOURCE_FILE }.map { it.syncId }.toSet())
        assertEquals("Groceries", stored.single { it.syncId == "s-2" }.category)
        assertTrue("the voice-logged row survives", stored.any { it.sourceFile == "voice" })
    }

    @Test
    fun `provenance and money survive the mirror exactly, never upgraded or rounded`() = runBlocking {
        // Carried over from the retired Supabase pull's tests (#513): CLAUDE.md section 4 says a row
        // keeps the tag it arrived with and money is exact Long cents, on the one path left.
        val engine = FakeEngine()
        engine.rows += remote("s-d", "HEB GROCERY", -123_456_789L, "DETERMINISTIC")
        engine.rows += remote("s-l", "WHOLE FOODS", -1_000L, "LLM_RECONCILED")

        LedgerTransactionsSync.mirror(context, engine, noRules)

        val stored = db.ledgerTransactionDao().getAll().associateBy { it.syncId }
        assertEquals(IngestMethod.DETERMINISTIC, stored.getValue("s-d").ingestMethod)
        assertEquals(-123_456_789L, stored.getValue("s-d").amountCents)
        assertEquals(IngestMethod.LLM_RECONCILED, stored.getValue("s-l").ingestMethod)
    }

    @Test
    fun `an unchanged list is answered by its etag and touches nothing, a changed one is read again`() = runBlocking {
        val engine = FakeEngine(etag = "t1")
        engine.rows += remote("s-1", "A", -100L, "UNRECONCILED")
        LedgerTransactionsSync.mirror(context, engine, noRules)
        assertEquals(1, engine.reads)

        // Same tag: the engine sends no rows, and what the phone holds stays. (The list now holds a
        // different row; an unchanged tag means the phone never looks.)
        engine.rows.clear()
        engine.rows += remote("s-2", "B", -100L)
        val unchanged = LedgerTransactionsSync.mirror(context, engine, noRules)
        assertEquals(1, engine.reads)
        assertEquals(0, unchanged.deleted)
        assertFalse(unchanged.deletionsSkipped)
        assertEquals(setOf("s-1"), db.ledgerTransactionDao().getAll().map { it.syncId }.toSet())

        // A new tag is a full read again, and the removed row goes.
        engine.etag = "t2"
        val changed = LedgerTransactionsSync.mirror(context, engine, noRules)
        assertEquals(2, engine.reads)
        assertEquals(1, changed.deleted)
        assertEquals(setOf("s-2"), db.ledgerTransactionDao().getAll().map { it.syncId }.toSet())
    }

    @Test
    fun `purging the ledger forgets the etag, so the next pass reads the table instead of a 304`() = runBlocking {
        val engine = FakeEngine(etag = "t1")
        engine.rows += remote("s-1", "A", -100L)
        LedgerTransactionsSync.mirror(context, engine, noRules)
        assertEquals("t1", LedgerTransactionsPullCursor.mirrorEtag(context))

        LedgerController.purgeAll(context)
        assertNull(LedgerTransactionsPullCursor.mirrorEtag(context))

        LedgerTransactionsSync.mirror(context, engine, noRules)
        assertEquals(2, engine.reads)
        assertEquals(setOf("s-1"), db.ledgerTransactionDao().getAll().map { it.syncId }.toSet())
    }

    @Test
    fun `a purge that lands during a pass is not undone by the pass saving its tag`() = runBlocking {
        val engine = FakeEngine(etag = "t1")
        engine.rows += remote("s-1", "A", -100L)
        engine.duringRead = { LedgerController.purgeAll(context) }

        LedgerTransactionsSync.mirror(context, engine, noRules)

        assertNull(LedgerTransactionsPullCursor.mirrorEtag(context))
    }

    @Test
    fun `a pass that refused a row does not remember the etag`() = runBlocking {
        val engine = FakeEngine(etag = "t1")
        engine.rows += remote("s-1", "A", -100L, "SOMETHING_NEW")
        LedgerTransactionsSync.mirror(context, engine, noRules)
        LedgerTransactionsSync.mirror(context, engine, noRules)
        assertEquals(2, engine.reads)
    }

    @Test
    fun `an incomplete list inserts but removes nothing`() = runBlocking {
        val engine = FakeEngine()
        engine.rows += remote("s-1", "A", -100L, "UNRECONCILED")
        LedgerTransactionsSync.mirror(context, engine, noRules)

        engine.rows.clear()
        engine.rows += remote("s-2", "B", -100L)
        engine.complete = false
        val report = LedgerTransactionsSync.mirror(context, engine, noRules)

        assertTrue(report.deletionsSkipped)
        assertEquals(0, report.deleted)
        assertEquals(setOf("s-1", "s-2"), db.ledgerTransactionDao().getAll().map { it.syncId }.toSet())
    }

    @Test
    fun `an unreachable engine leaves Room exactly as it was and the Money line says so`() = runBlocking {
        val engine = FakeEngine()
        engine.rows += remote("s-1", "HEB GROCERY", -6_000L)
        LedgerTransactionsSync.runMirror(context, engine)
        assertNull(LedgerMirrorStatus.line(context))
        val before = db.ledgerTransactionDao().getAll()

        engine.rows.clear()
        engine.failWith = LedgerBackendException("Couldn't reach the engine to load your transactions.")
        try {
            LedgerTransactionsSync.runMirror(context, engine)
            fail("an unreachable engine must surface as a failure, not a quiet pass")
        } catch (expected: LedgerBackendException) {
            // expected
        }

        assertEquals(before, db.ledgerTransactionDao().getAll())
        assertEquals(
            "Not synced: the server couldn't be read just now, so this shows what this phone last had",
            LedgerMirrorStatus.line(context),
        )

        engine.failWith = null
        engine.rows += remote("s-1", "HEB GROCERY", -6_000L)
        LedgerTransactionsSync.runMirror(context, engine)
        assertNull("a later success clears the line", LedgerMirrorStatus.line(context))
    }

    /**
     * The phone's categoriser, on the same vectors `server/tests/test_ledger_categories_and_paging.py`
     * runs against `ingest/category_rules.py` - the port claims identical semantics, so both sides
     * are held to one set of cases: case-insensitive substring, oldest rule wins, deleted rules
     * ignored, `ß` uppercases to `SS`, and a category already set is never touched.
     */
    @Test
    fun `the mirror's categoriser matches the server port's semantics`() = runBlocking {
        val rules = db.categoryRuleDao()
        rules.insert(CategoryRule(category = "Transport", substring = "uber", createdAt = 1L))
        rules.insert(CategoryRule(category = "Dining", substring = "UBER EATS", createdAt = 5L))
        rules.insert(CategoryRule(category = "Shopping", substring = "uber", createdAt = 0L, deleted = true))
        rules.insert(CategoryRule(category = "Travel", substring = "STRASSE", createdAt = 2L))
        rules.insert(CategoryRule(category = "Coffee", substring = "starbucks", createdAt = 3L))

        val engine = FakeEngine()
        engine.rows += remote("s-1", "Uber Eats 555", -1_000L)
        engine.rows += remote("s-2", "Hauptstraße 5", -2_000L)
        engine.rows += remote("s-3", "STAR BUCKS", -300L)
        engine.rows += remote("s-4", "starbucks #1", -400L, category = "Gifts")
        val report = LedgerTransactionsSync.mirror(context, engine)

        val byId = db.ledgerTransactionDao().getAll().associateBy { it.syncId }
        assertEquals("Transport", byId.getValue("s-1").category)
        assertEquals("Travel", byId.getValue("s-2").category)
        assertNull(byId.getValue("s-3").category)
        assertEquals("Gifts", byId.getValue("s-4").category)
        assertFalse(byId.getValue("s-1").categoryPending)
        assertEquals(2, report.rulesApplied)
    }

    @Test
    fun `September 2026 on the Money tile - spent of budget, uncategorised excluded, unverified said`() = runBlocking {
        val sept = epoch(2026, 9, 1)
        db.budgetTargetDao().upsert(BudgetTarget(category = "Groceries", currency = LedgerCurrency.USD,
            amountCents = 50_000L, effectiveFromMonthEpoch = sept, updatedAt = 1L))
        db.budgetTargetDao().upsert(BudgetTarget(category = "Dining", currency = LedgerCurrency.USD,
            amountCents = 20_000L, effectiveFromMonthEpoch = sept, updatedAt = 1L))

        val engine = FakeEngine()
        engine.rows += remote("s-1", "HEB GROCERY", -6_000L, category = "Groceries")
        engine.rows += remote("s-2", "TACO PLACE", -1_200L, "UNRECONCILED", category = "Dining")
        engine.rows += remote("s-3", "MYSTERY MERCHANT", -300L, "UNRECONCILED")
        // August: must not count toward September.
        engine.rows += remote("s-4", "HEB GROCERY", -9_900L, category = "Groceries").copy(txnDateEpochMs = epoch(2026,
            8, 31))
        LedgerTransactionsSync.mirror(context, engine, noRules)

        val budget = LedgerController.budgetVsActual(context, LedgerEntity.US, YearMonth.of(2026, 9))

        assertEquals(7_200L, budget.spentCents)
        assertEquals("USD 72.00 of USD 700.00", moneyTileStatus(budget).text)
        val disclosure = moneyTileDisclosure(budget)
        assertNotNull(disclosure)
        assertTrue(disclosure!!, disclosure.contains("Excludes USD 3.00 uncategorized"))
        assertTrue(disclosure, disclosure.contains("unverified"))
        assertTrue(
            "a failed sync leads the tile's disclosure",
            moneyTileDisclosure(budget, "Not synced - this phone's last copy")!!.startsWith("Not synced"),
        )
    }

    /**
     * "Freeze the pass" (Kevin, 2026-10-11): a PARTIAL pass, known rows beside a refused one, stores
     * nothing and removes nothing, so the phone never holds both a replacement and the row it
     * replaced. The known rows appear once a build that knows the value runs the same list.
     */
    @Test
    fun `a partial pass inserts 0 and deletes 0, and the known rows appear after the update`() = runBlocking {
        val engine = FakeEngine()
        engine.rows += remote("old-1", "CARD 1", -100L, "UNRECONCILED")
        engine.rows += remote("old-2", "CARD 2", -200L, "UNRECONCILED")
        LedgerTransactionsSync.runMirror(context, engine)
        val before = db.ledgerTransactionDao().getAll()

        engine.rows.clear()
        engine.rows += remote("new-1", "CARD 1", -100L, "DETERMINISTIC")
        engine.rows += remote("new-2", "CARD 2", -200L, "FROM_THE_FUTURE")
        val report = LedgerTransactionsSync.runMirror(context, engine)

        assertEquals(0, report.inserted)
        assertEquals(0, report.deleted)
        assertEquals(1, report.unrecognizedProvenance.size)
        assertEquals("the previous snapshot, whole", before, db.ledgerTransactionDao().getAll())
        assertEquals(
            "Some bank rows need a newer app (1 not shown). Update LEGION.",
            LedgerMirrorStatus.line(context),
        )

        engine.rows.clear()
        engine.rows += remote("new-1", "CARD 1", -100L, "DETERMINISTIC")
        engine.rows += remote("new-2", "CARD 2", -200L, "BANK_API")
        val repaired = LedgerTransactionsSync.runMirror(context, engine)

        assertEquals(2, repaired.inserted)
        assertEquals(2, repaired.deleted)
        assertEquals(setOf("new-1", "new-2"), db.ledgerTransactionDao().getAll().map { it.syncId }.toSet())
        assertNull(LedgerMirrorStatus.line(context))
    }

    /**
     * Kevin's phone, 2026-10-11, end to end at small scale: a build that does not know the engine's
     * new provenance meets a list where the old rows are gone and every replacement carries it.
     * It used to delete the old rows, store none, and say nothing. Now Room keeps every row, the
     * line says so in words, and a build that knows the value later repairs it from the same list.
     */
    @Test
    fun `refused replacements keep the old rows and the Money line says to update`() = runBlocking {
        val engine = FakeEngine()
        (1..4).forEach { engine.rows += remote("old-$it", "CARD $it", -100L * it, "UNRECONCILED") }
        LedgerTransactionsSync.runMirror(context, engine)
        assertNull(LedgerMirrorStatus.line(context))
        val before = db.ledgerTransactionDao().getAll()
        assertEquals(4, before.size)

        engine.rows.clear()
        (1..5).forEach { engine.rows += remote("new-$it", "CARD $it", -100L * it, "PLAID_V2") }
        val report = LedgerTransactionsSync.runMirror(context, engine)

        assertEquals(5, report.unrecognizedProvenance.size)
        assertEquals(0, report.inserted)
        assertEquals(0, report.deleted)
        assertTrue(report.deletionsSkipped)
        assertEquals("not one row lost", before, db.ledgerTransactionDao().getAll())
        assertEquals(
            "Some bank rows need a newer app (5 not shown). Update LEGION.",
            LedgerMirrorStatus.line(context),
        )
        assertEquals("Some bank rows need a newer app - update LEGION", LedgerMirrorStatus.line(context, short = true))

        // The first build that knows the value: same list, now recognised. The old rows are
        // replaced and the line clears - the refusal did not make the repair impossible.
        engine.rows.clear()
        (1..5).forEach { engine.rows += remote("new-$it", "CARD $it", -100L * it, "BANK_API") }
        val repaired = LedgerTransactionsSync.runMirror(context, engine)

        assertEquals(5, repaired.inserted)
        assertEquals(4, repaired.deleted)
        assertNull("a clean pass clears the line", LedgerMirrorStatus.line(context))
        assertEquals(
            (1..5).map { "new-$it" }.toSet(),
            db.ledgerTransactionDao().getAll().map { it.syncId }.toSet(),
        )
    }
}
