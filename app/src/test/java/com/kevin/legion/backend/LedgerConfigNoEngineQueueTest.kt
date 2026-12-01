package com.kevin.legion.backend

import com.kevin.legion.data.local.BudgetTarget
import com.kevin.legion.data.local.CarDatabase
import com.kevin.legion.data.local.CategoryRule
import com.kevin.legion.data.local.IngestMethod
import com.kevin.legion.data.local.LedgerCurrency
import com.kevin.legion.data.local.LedgerTransaction
import com.kevin.legion.data.local.MerchantAlias
import com.kevin.legion.data.local.OutboxOperation
import com.kevin.legion.data.local.OutboxTarget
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
 * #513 review blocker: with no usable engine (no override, no engine address and token) an edit or
 * delete of a row that already has a server id used to be kept locally and queued nowhere, so the
 * backfill (which only sends rows with no server id) never sent it. Each path must now leave an
 * outbox row, and the drain must send it once an engine exists.
 */
@RunWith(RobolectricTestRunner::class)
class LedgerConfigNoEngineQueueTest {
    private val context = RuntimeEnvironment.getApplication()
    private val db get() = CarDatabase.getDatabase(context)

    private class Recorder : LedgerConfigBackend {
        val ruleDeletes = mutableListOf<String>()
        val aliasDeletes = mutableListOf<String>()
        val budgetUpserts = mutableListOf<String>()
        val aliasUpserts = mutableListOf<String>()
        val ruleUpserts = mutableListOf<String>()
        val categoryUpserts = mutableListOf<String>()

        private fun unused(): Nothing = throw UnsupportedOperationException("not used")
        override suspend fun fetchChangedCategoriesSince(sinceMs: Long) = Result.success(emptyList<RemoteCategory>())
        override suspend fun upsertCategory(originGuid: String, fields: CategoryFields): Result<RemoteCategory> {
            categoryUpserts += originGuid
            return Result.success(RemoteCategory(originGuid, fields.name, fields.isFoodCategory, 0L, false, originGuid))
        }
        override suspend fun softDeleteCategory(originGuid: String) = Result.success(true)
        override suspend fun fetchChangedCategoryRulesSince(sinceMs: Long) =
            Result.success(emptyList<RemoteCategoryRule>())
        override suspend fun upsertCategoryRule(
            originGuid: String,
            fields: CategoryRuleFields,
        ): Result<RemoteCategoryRule> {
            ruleUpserts += originGuid
            val ms = fields.createdAtMs
            return Result.success(
                RemoteCategoryRule(originGuid, fields.category, fields.substring, ms, ms, false, originGuid),
            )
        }
        override suspend fun softDeleteCategoryRule(originGuid: String): Result<Boolean> {
            ruleDeletes += originGuid
            return Result.success(true)
        }
        override suspend fun fetchChangedMerchantAliasesSince(sinceMs: Long) =
            Result.success(emptyList<RemoteMerchantAlias>())
        override suspend fun upsertMerchantAlias(
            originGuid: String,
            fields: MerchantAliasFields,
        ): Result<RemoteMerchantAlias> {
            aliasUpserts += originGuid
            val ms = fields.createdAtMs
            return Result.success(
                RemoteMerchantAlias(originGuid, fields.substring, fields.displayName, ms, ms, false, originGuid),
            )
        }
        override suspend fun softDeleteMerchantAlias(originGuid: String): Result<Boolean> {
            aliasDeletes += originGuid
            return Result.success(true)
        }
        override suspend fun fetchChangedBudgetTargetsSince(sinceMs: Long) =
            Result.success(emptyList<RemoteBudgetTarget>())
        override suspend fun upsertBudgetTarget(
            originGuid: String,
            fields: BudgetTargetFields,
        ): Result<RemoteBudgetTarget> {
            budgetUpserts += originGuid
            return Result.success(
                RemoteBudgetTarget(
                    originGuid, fields.category, fields.currency, fields.amountCents,
                    fields.effectiveFromMonthEpochMs, 0L, false, originGuid,
                ),
            )
        }
        override suspend fun softDeleteBudgetTarget(originGuid: String) = Result.success(true)
    }

    @Before
    fun reset() {
        RoomTestReset.resetCarDatabaseSingleton()
        LedgerConfigWriteThrough.backendOverride = null
        LedgerTransactionCategoryWriteThrough.backendOverride = null
    }

    @After
    fun clear() {
        LedgerConfigWriteThrough.backendOverride = null
        LedgerTransactionCategoryWriteThrough.backendOverride = null
    }

    private suspend fun queued(target: String) = db.outboxDao().pendingForTable(target, Int.MAX_VALUE)

    @Test
    fun `deleting a synced alias with no engine queues the delete, and the drain sends it`() = runBlocking {
        val row = MerchantAlias(
            substring = "ACME", displayName = "Acme", createdAt = 1L, guid = "a-1", serverId = "srv-a",
        )
        val id = db.merchantAliasDao().insert(row)

        assertTrue(LedgerConfigWriteThrough.deleteMerchantAlias(context, id))

        val entries = queued(OutboxTarget.LEDGER_MERCHANT_ALIASES)
        assertEquals(1, entries.size)
        assertEquals(OutboxOperation.SOFT_DELETE, entries.single().operation)
        val engine = Recorder()
        LedgerConfigOutboxDrain.drain(context, engine)
        assertEquals(listOf("a-1"), engine.aliasDeletes)
        assertTrue(queued(OutboxTarget.LEDGER_MERCHANT_ALIASES).isEmpty())
    }

    @Test
    fun `deleting a synced rule with no engine queues the tombstone, and the drain sends it`() = runBlocking {
        db.categoryRuleDao().insert(
            CategoryRule(
                category = "Food", substring = "ACME", createdAt = 1L, guid = "r-1", serverId = "srv-r",
                updatedAtMs = 1L,
            ),
        )

        assertEquals(1, LedgerConfigWriteThrough.deleteCategoryRulesBySubstring(context, "ACME"))

        assertTrue(db.categoryRuleDao().getActiveBySubstring("ACME").isEmpty())
        val entries = queued(OutboxTarget.LEDGER_CATEGORY_RULES)
        assertEquals(1, entries.size)
        assertEquals(OutboxOperation.SOFT_DELETE, entries.single().operation)
        val engine = Recorder()
        LedgerConfigOutboxDrain.drain(context, engine)
        assertEquals(listOf("r-1"), engine.ruleDeletes)
        assertTrue(queued(OutboxTarget.LEDGER_CATEGORY_RULES).isEmpty())
    }

    @Test
    fun `changing a synced budget with no engine queues the upsert in cents, and the drain sends it`() = runBlocking {
        val row = BudgetTarget(
            category = "Food", currency = LedgerCurrency.USD, amountCents = 45_000L,
            effectiveFromMonthEpoch = 1_788_000_000_000L, updatedAt = 1L, guid = "b-1", serverId = "srv-b",
        )

        LedgerConfigWriteThrough.setBudgetTarget(context, row)

        val entries = queued(OutboxTarget.LEDGER_BUDGET_TARGETS)
        assertEquals(1, entries.size)
        assertEquals(OutboxOperation.UPSERT, entries.single().operation)
        assertTrue(entries.single().payload.contains("45000"))
        val engine = Recorder()
        LedgerConfigOutboxDrain.drain(context, engine)
        assertEquals(listOf("b-1"), engine.budgetUpserts)
        assertTrue(queued(OutboxTarget.LEDGER_BUDGET_TARGETS).isEmpty())
    }

    @Test
    fun `adding an alias and a rule with no engine queues both, and the drain sends them`() = runBlocking {
        LedgerConfigWriteThrough.addMerchantAlias(
            context, MerchantAlias(substring = "ACME", displayName = "Acme", createdAt = 1L, guid = "a-2"),
        )
        LedgerConfigWriteThrough.addCategoryRule(
            context,
            CategoryRule(category = "Food", substring = "ACME", createdAt = 1L, guid = "r-2", updatedAtMs = 1L),
        )

        assertEquals(1, queued(OutboxTarget.LEDGER_MERCHANT_ALIASES).size)
        assertEquals(1, queued(OutboxTarget.LEDGER_CATEGORY_RULES).size)
        val engine = Recorder()
        LedgerConfigOutboxDrain.drain(context, engine)
        assertEquals(listOf("a-2"), engine.aliasUpserts)
        assertEquals(listOf("r-2"), engine.ruleUpserts)
    }

    @Test
    fun `a person-set transaction category with no engine is queued and the drain sends it`() = runBlocking {
        val txn = LedgerTransaction(
            id = 7, sourceFile = SYNCED_SOURCE_FILE, accountId = "checking", currency = LedgerCurrency.USD,
            txnDate = 1_788_000_000_000L, description = "ACME 7", amountCents = -100L, lineRef = "l-7",
            ingestMethod = IngestMethod.UNRECONCILED, syncId = "s-7",
        )

        val report = LedgerTransactionCategoryWriteThrough.push(context, listOf(txn), "Transfers")

        assertEquals(1, report.queued)
        assertEquals(setOf("s-7"), LedgerTransactionCategoryWriteThrough.pendingServerIds(context))
        val sent = mutableListOf<Pair<String, String>>()
        val engine = object : LedgerBackend {
            override suspend fun fetchActiveTransactions(): Result<List<RemoteLedgerTransaction>> =
                Result.success(emptyList())
            override suspend fun uploadMigratedTransaction(txn: MigratedLedgerTransaction): Result<Boolean> =
                Result.failure(LedgerBackendException("not used"))
            override suspend fun setTransactionCategory(serverId: String, category: String): Result<Unit> {
                sent += serverId to category
                return Result.success(Unit)
            }
        }
        LedgerTransactionCategoryOutboxDrain.drain(context, engine)
        assertEquals(listOf("s-7" to "Transfers"), sent)
        assertTrue(queued(OutboxTarget.LEDGER_TRANSACTION_CATEGORIES).isEmpty())
    }
}
