package com.kevin.legion.ledger

import android.content.Context
import android.util.Log
import com.kevin.legion.backend.LedgerTransactionsPullCursor
import com.kevin.legion.data.local.CarDatabase
import com.kevin.legion.data.local.IngestedFile
import com.kevin.legion.data.local.IngestMethod
import com.kevin.legion.data.local.LedgerCurrency
import com.kevin.legion.data.local.LedgerTransaction
import androidx.room.withTransaction
import com.kevin.legion.engine.migration.EngineLedgerRetirementCopy
import com.kevin.legion.service.SpendEstimate
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneOffset

/**
 * Reads and manages `ledger_transactions` for the money surfaces on the phone - mirrors
 * [com.kevin.legion.vehicle.VehicleController]/
 * [com.kevin.legion.vehicle.BuildSheetController]'s naming and shape.
 * `.claude/plans/wiggly-beaming-quasar.md`.
 *
 * **AMENDED 2026-08-29, backend-erp ticket 25 ("statement ingestion leaves the phone
 * entirely").** This object's original purpose was named "orchestrates ledger statement
 * ingestion" - Kevin ruled the phone never ingests a statement at all now (the web app does,
 * against `public.commit_statement`). Every statement-import function
 * (`importStatement`/`commitResult`/`importWithoutRecord`/`commitPlain`/`dedupAgainstExisting`
 * and the SAF-URI helpers that fed them) is gone, along with `ledger/parsers/`,
 * `LedgerFolderPreferences`, `service/IngestScanner`, and `service/ScanState`. What remains is
 * every READ surface (`allTransactions` and everything built on it), the categorisation/budget
 * tools, [logPendingTransaction] (a voice-logged charge, never a file), and the quarantine
 * read/retry functions ([quarantinedFiles]/[retryQuarantined]/[retryAllQuarantined]) - `ingested_files`
 * itself is untouched (no Room migration here) and these still work exactly as before against
 * whatever rows already exist there; there is simply no phone-side producer left to add more.
 *
 * **Engine retirement step 5** (`.scratch/backend-erp/issues/15-engine-retirement-sequence.md`),
 * the "before" half of ticket 03's "lands before or with the `commit_statement` RPC move". Every
 * function below keeps its ORIGINAL signature and return type
 * (`LedgerTransaction`/`AccountBalance`/`BudgetVsActual`/etc) so every caller -
 * `ui/LedgerImportActivity`, the Money tab screens, `service/LiveToolbox.kt`'s ledger tools -
 * is unaffected by this step (ADR 0035: "the controller keeps its seam"). What changed is
 * entirely internal: cutover 3 (2026-08-24) had repointed every read/write at the engine's
 * `Transaction` record type; this step repoints them back at the legacy `ledger_transactions`
 * table, which is the ONLY local store an unconfigured (no Supabase project) clone-and-run install
 * has. [ensureLegacyReconciled] runs [EngineLedgerRetirementCopy] once, first, so any transaction
 * written directly through the engine between the 2026-08-24 cutover and this repoint (a folder
 * scan, a voice-logged pending charge, a category correction) is not silently invisible the moment
 * the read flips tables.
 *
 * **This is a REWIRE, not a re-implementation** (ticket 15's own framing): the engine's Transaction
 * records are read here and never trashed, updated, or touched, and
 * [com.kevin.legion.backend.LedgerReconcile] (the configured-transition upload tool) keeps reading
 * the engine directly, exactly as `PlacesReconcile`/`PantryReconcile` were left alone in the two
 * prior steps.
 *
 * **Read volume**: every read function below funnels through [allTransactions], which loads every
 * row of `ledger_transactions` into memory and filters/aggregates in Kotlin rather than SQL - the
 * same "personal household app's data volume, not an enterprise table scan" tradeoff this file
 * already accepted for its engine-backed reads pre-repoint, now simply pointed at ordinary SQL
 * instead of a JSON-payload table scan (ticket 03's own "consequences for whoever builds this"
 * section: this is exactly what removes the per-statement fan-out that made a 40-row commit run
 * 200+ statements).
 *
 * `ingested_files` (the per-file ingestion ledger), `categories`/`category_rules` (the
 * classification vocabulary), and `budget_targets` are all **plugin-internal and untouched by this
 * step**, unchanged from cutover 3.
 */
object LedgerController {
    private const val TAG = "LedgerController"

    /**
     * Shortest merchant name [setCategory] will act on (audit fix, 2026-08-07).
     *
     * Four characters, chosen because the update is an unconditional
     * `LIKE '%key%'` over every stored description that rewrites history (D19),
     * and the key arrives as free text from a half-duplex speech pipe where a
     * garble is routine. Two and three character fragments ("AT", "CO", "ONE",
     * "WAL") are substrings of a great many real bank descriptions; four is
     * where an accidental match stops being likely without refusing names a
     * driver would plausibly say.
     *
     * It is a floor, not a guarantee - [CategorySetResult.merchantsTouched]
     * exists because a long key can still be too broad, and the surface has to
     * say how far the correction actually reached.
     */
    const val MIN_MERCHANT_KEY_LENGTH = 4

    // ------------------------------------------------------------------------- legacy table access

    private fun db(context: Context) = CarDatabase.getDatabase(context)

    /**
     * One-time reconcile gate for the unconfigured path (engine retirement step 5): before EVER
     * reading or writing `ledger_transactions` from this controller (or from [IngestPipeline]'s own
     * commit path, which calls this too), make sure anything written directly through the engine
     * between the 2026-08-24 cutover and this repoint has landed here first. [EngineLedgerRetirementCopy.copyIfNeeded]
     * short-circuits on its own completion flag, so this is a SharedPreferences read on every later
     * call, not a repeat scan. Same shape as
     * [com.kevin.legion.pantry.PantryController.ensureLegacyReconciled]/
     * [com.kevin.legion.location.PlaceController.ensureLegacyReconciled].
     */
    private suspend fun ensureLegacyReconciled(context: Context) {
        EngineLedgerRetirementCopy.copyIfNeeded(context)
    }

    /**
     * Every row of `ledger_transactions`, unconditionally - the ONE place every read below funnels
     * through, so there is exactly one query per read (matching
     * [com.kevin.legion.pantry.PantryController.allReceipts]'s own precedent). Ordered by `id`
     * (statement/insert order), same convention [com.kevin.legion.data.local.LedgerTransactionDao.getAll]'s
     * own doc comment states.
     */
    private suspend fun allTransactions(context: Context): List<LedgerTransaction> {
        ensureLegacyReconciled(context)
        return db(context).ledgerTransactionDao().getAll()
    }

    /**
     * Writes one [LedgerTransaction] into `ledger_transactions` - the shared write shape
     * [logPendingTransaction] uses. Not used by [IngestPipeline]'s own commit path, which writes
     * its own multi-row batch inside its own `db.withTransaction` block - see that object's own
     * doc comment.
     */
    private suspend fun writeTransaction(context: Context, txn: LedgerTransaction) {
        ensureLegacyReconciled(context)
        db(context).ledgerTransactionDao().insertAll(listOf(txn))
    }

    suspend fun latestBalanceCents(context: Context, accountId: String): Long? =
        latestBalanceRow(allTransactions(context), accountId)?.balanceCents

    suspend fun allAccountIds(context: Context): List<String> =
        allTransactions(context).map { it.accountId }.distinct()

    suspend fun recentTransactions(context: Context, limit: Int = 20): List<LedgerTransaction> =
        allTransactions(context).sortedByDescending { it.txnDate }.take(limit)

    /**
     * Every row of [currency] whose `txnDate` falls in `[fromMs, toMs]`, oldest-first with `id` as
     * the tie-break - the engine-backed successor to
     * [com.kevin.legion.data.local.LedgerTransactionDao.getForCurrencyInRange]. Exposed as its own
     * public function (cutover 3) because `advisor/digest/CredDigestBuilder.kt`/
     * `advisor/digest/HomeDigestBuilder.kt` called that DAO method directly, bypassing this
     * controller's seam entirely - a real gap the pre-cutover reader/writer sweep caught (see the
     * cutover doc's ruling table). Those two builders now call this instead of the (now-frozen,
     * zero-writer) legacy table.
     */
    suspend fun transactionsForCurrencyInRange(context: Context, currency: LedgerCurrency, fromMs: Long, toMs: Long): List<LedgerTransaction> =
        allTransactions(context)
            .filter { it.currency == currency && it.txnDate in fromMs..toMs }
            .sortedWith(compareBy<LedgerTransaction> { it.txnDate }.thenBy { it.id })

    /** The `[latestBalanceCents]`/`[provisionalDeltaCentsAfter]` shared anchor row - the row
     * `ORDER BY txnDate DESC, id DESC LIMIT 1` used to pick, replicated in Kotlin over [rows]. Both
     * legacy DAO queries carried the identical `id DESC` tie-break specifically so they would always
     * agree on which row is the anchor - see [LedgerTransactionDao.latestBalanceCents]'s own (now
     * historical) doc comment for why that agreement is load-bearing; this single function is what
     * keeps [accountBalances] reading the SAME anchor for both figures now that both reads funnel
     * through Kotlin instead of two separate SQL queries. */
    private fun latestBalanceRow(rows: List<LedgerTransaction>, accountId: String): LedgerTransaction? =
        rows.filter { it.accountId == accountId && it.balanceCents != null }
            .maxWithOrNull(compareBy<LedgerTransaction> { it.txnDate }.thenBy { it.id })

    /**
     * Per-account balance for ticket 08's balances surface (resolution §5):
     * one row per known [LedgerTransaction.accountId], each carrying its own
     * currency, never combined into a single headline figure across SGD and
     * USD. [AccountBalance.balanceCents] is null when the source format
     * never printed a running balance at all (Bank of America's section
     * layout, per [LedgerTransactionDao.latestBalanceCents]'s doc comment) -
     * the UI must render that as "not stated", never as zero.
     *
     * **Returns the UNGROUPED, one-row-per-`accountId` list** (review finding
     * 4 - spec drift). Grouping on [sameCard] used to happen in here, which
     * looked harmless until [ui.LedgerScreen]'s `knownAccountIds` turned out
     * to read straight off this function's result
     * (`state.balances.map { it.accountId }.distinct()`, `LedgerScreen.kt`)
     * to drive the one-tap "map this folder to an existing account" chips - see
     * [groupAccountBalances]'s own doc comment for the full reasoning.
     */
    suspend fun accountBalances(context: Context): List<AccountBalance> {
        val rows = allTransactions(context)
        return rows.map { it.accountId }.distinct().map { accountId ->
            val anchorRow = latestBalanceRow(rows, accountId)
            val balanceCents = anchorRow?.balanceCents
            // Every id here came from the row set itself, so at least one row exists for it;
            // currencyForAccount can only be null for an account with zero rows, which
            // requireNotNull turns into a loud crash rather than a silently wrong currency.
            val currency = requireNotNull(
                rows.filter { it.accountId == accountId }.maxByOrNull { it.txnDate }?.currency,
            ) { "accountId '$accountId' has no rows to read a currency from" }
            val rawAnchorDate = anchorRow?.txnDate
            // No printed balance at all (BofA card statements never print one) means there is no
            // anchor date either - Long.MIN_VALUE makes "strictly after" true for every
            // UNRECONCILED row that exists, which is correct: with nothing printed, every
            // provisional row is unposted movement, not something a nonexistent balance covers.
            val anchorDate = rawAnchorDate ?: Long.MIN_VALUE
            val provisionalDeltaCents = rows.filter {
                it.ingestMethod == IngestMethod.UNRECONCILED && it.pendingLoggedAt == null &&
                    sameCard(it.accountId, accountId) && it.currency == currency && it.txnDate > anchorDate
            }.sumOf { it.amountCents }
            val pendingDeltaCents = rows.filter {
                it.pendingLoggedAt != null && sameCard(it.accountId, accountId) && it.currency == currency
            }.sumOf { it.amountCents }
            AccountBalance(
                accountId = accountId,
                currency = currency,
                balanceCents = balanceCents,
                asOfMs = rawAnchorDate,
                provisionalDeltaCents = provisionalDeltaCents,
                isProvisional = provisionalDeltaCents != 0L,
                hasReconciledRows = rows.any {
                    it.ingestMethod != IngestMethod.UNRECONCILED && sameCard(it.accountId, accountId) && it.currency == currency
                },
                pendingDeltaCents = pendingDeltaCents,
                hasPendingRows = pendingDeltaCents != 0L,
            )
        }
    }

    /**
     * Writes one voice-logged pending transaction (`log_pending_transaction`). [accountId]/
     * [currency] are expected to have already been resolved against a real, existing account (see
     * [resolveAccountForPending]) - this function does not itself validate them, matching
     * [importStatement]'s split between resolution and the actual write.
     *
     * `sourceFile = "voice"`, `sourceFileId = null`, `balanceCents = null` (nothing printed this),
     * `ingestMethod = UNRECONCILED`, `lineRef = "voice:<uuid>"` (never collides with a real
     * statement's own line numbering, which is what [LedgerTransaction.lineRef] is for) - see
     * [LedgerTransaction.pendingLoggedAt]'s doc comment for why the row is still tagged
     * UNRECONCILED without a new [com.kevin.legion.data.local.IngestMethod] constant.
     *
     * **Engine retirement step 5**: writes through
     * [com.kevin.legion.data.local.LedgerTransactionDao.insertAll] again, via [writeTransaction].
     * A single-row insert needs no surrounding `db.withTransaction` the way a multi-row statement
     * commit does.
     */
    suspend fun logPendingTransaction(
        context: Context,
        accountId: String,
        currency: LedgerCurrency,
        description: String,
        amountCents: Long,
        txnDate: Long,
    ) {
        val row = LedgerTransaction(
            sourceFile = "voice",
            accountId = accountId,
            currency = currency,
            txnDate = txnDate,
            description = description,
            amountCents = amountCents,
            balanceCents = null,
            lineRef = "voice:${java.util.UUID.randomUUID()}",
            ingestMethod = IngestMethod.UNRECONCILED,
            sourceFileId = null,
            pendingLoggedAt = System.currentTimeMillis(),
        )
        writeTransaction(context, row)
        // Engine-brain ticket 03: the engine home (`pending_transactions`), keyed by this row's syncId.
        com.kevin.legion.backend.HomesWriteThrough.pendingLogged(context, row)
    }

    /** Every voice-logged pending row, most recently logged first - `list_pending_transactions`'s read. */
    suspend fun pendingTransactions(context: Context): List<LedgerTransaction> =
        allTransactions(context).filter { it.pendingLoggedAt != null }.sortedByDescending { it.pendingLoggedAt }

    /**
     * `clear_pending_transaction`'s write. Returns true only if a row was actually removed.
     *
     * **Engine retirement step 5**: [id] is the `ledger_transactions` row id again - every
     * [LedgerTransaction] this controller hands back carries `id = LedgerTransaction.id` straight
     * off [com.kevin.legion.data.local.LedgerTransactionDao.getAll]. The `AND pendingLoggedAt IS
     * NOT NULL` guard lives directly in
     * [com.kevin.legion.data.local.LedgerTransactionDao.deletePendingById]'s own SQL, load-bearing
     * for the identical reason its doc comment states: this can never delete anything but a
     * genuinely pending row, even if the caller passed the wrong id.
     */
    suspend fun clearPendingTransaction(context: Context, id: Long): Boolean {
        ensureLegacyReconciled(context)
        val dao = db(context).ledgerTransactionDao()
        val syncId = dao.pendingRows().firstOrNull { it.id == id }?.syncId
        val removed = dao.deletePendingById(id) > 0
        // Engine-brain ticket 03: clear the engine's copy too (queued if the engine is unreachable).
        if (removed && syncId != null) com.kevin.legion.backend.HomesWriteThrough.pendingCleared(context, syncId)
        return removed
    }

    /**
     * `.scratch/legion-shape/issues/06-budget-versus-actual.md`. Fetches [month]'s rows for
     * [entity]'s currency plus enough padding on either side to catch a transfer whose two legs
     * post in different months, resolves [month]'s currently-effective budget per category
     * (D2's "copy forward"), computes coverage, and hands all three to the pure
     * [buildBudgetVsActual]. Direct successor to the deleted `profitAndLoss` - same fetch shape,
     * same coverage computation, different pure builder at the end.
     *
     * **The pairing window is wider than the period, on purpose.** [monthPairingWindow]
     * filters [allTransactions] ONCE, over the period padded by [PAIRING_WINDOW_DAYS] on each side
     * - not once for the period and again for the window - because [analyzeTransfers]'s own doc
     * comment is explicit that only rows actually in the period may ever appear in its output; the
     * wider fetch exists solely to hand it enough candidate partners to see a transfer whose other
     * leg fell outside the calendar month.
     *
     * **UTC month boundaries throughout**, matching every parser's `atStartOfDay(ZoneOffset.UTC)`
     * convention (CLAUDE.md §3, and MEMORY.md already records a dates-a-day-early bug from a mismatched
     * convention once). `monthEndMs` is the LAST millisecond actually inside the month - the moment
     * before the next month's own `atStartOfDay` - not the next month's start itself, so the `BETWEEN`
     * queries this feeds stay inclusive at both ends without a fencepost error.
     *
     * [accountFilter] (2026-08-18, the Money tab's SPEND toggle) is passed straight through to
     * [buildBudgetVsActual] - see its own doc comment for why every field of the returned
     * [BudgetVsActual] narrows together rather than only the category lines. `null` (the default)
     * is every existing caller's behaviour, unchanged.
     */
    suspend fun budgetVsActual(
        context: Context,
        entity: LedgerEntity,
        month: YearMonth,
        accountFilter: Set<String>? = null,
    ): BudgetVsActual {
        val db = db(context)
        val fileDao = db.ingestedFileDao()
        val rows = allTransactions(context)

        val monthStartMs = monthStartMillis(month)
        val monthEndMs = monthEndMillis(month)
        val (pairingWindow, inPeriod) = monthPairingWindow(rows, entity, month)

        val targets = db.budgetTargetDao().currentTargets(entity.currency, monthStartMs)
            .associate { it.category to it.amountCents }

        // Union every INGESTED file's window per accountId (ingested_files stays plugin-internal
        // legacy, unaffected by this cutover), then keep only the accounts that actually belong to
        // this entity's currency - the coverage query itself has no currency column to filter on
        // (IngestedFile carries none, see its own doc comment), so this is the same per-account
        // currency lookup accountBalances already does above, over the in-memory row set.
        fun currencyForAccount(accountId: String) = rows.filter { it.accountId == accountId }.maxByOrNull { it.txnDate }?.currency

        val coverage = fileDao.coverageInRange(monthStartMs, monthEndMs)
            .groupBy { it.accountId }
            .mapNotNull { (accountId, cRows) ->
                if (currencyForAccount(accountId) != entity.currency) return@mapNotNull null
                val from = cRows.minOf { it.fromMs }
                val to = cRows.maxOf { it.toMs }
                val windows = cRows.map { it.fromMs to it.toMs }
                AccountCoverage(
                    accountId = accountId,
                    // A REAL interval merge, not `from <= start && to >= end`.
                    // Those two look equivalent and are not: an account with a
                    // file covering the 1st-10th and another covering the
                    // 20th-31st has min = 1st and max = 31st, and a nine-day
                    // hole min/max cannot see. See coversMonthWithoutGaps.
                    coversWholeMonth = coversMonthWithoutGaps(windows, monthStartMs, monthEndMs),
                    // Still the outer bounds, because that is what the UI
                    // shows the user as "covered from X to Y". The gap, when
                    // there is one, is what coversWholeMonth reports.
                    coveredFromMs = from,
                    coveredToMs = to,
                    // Same interval merge as coversWholeMonth, walked from the
                    // month's own start (2026-08-18) - "good through this
                    // date", null when coverage never reaches the month start
                    // at all. See coveredThroughMs's own doc comment for why
                    // this cannot just be coveredToMs.
                    coveredThroughMs = coveredThroughMs(windows, monthStartMs, monthEndMs),
                )
            }

        val ownAccountIds = rows.filter { it.currency == entity.currency }.map { it.accountId }.toSet()
        return buildBudgetVsActual(
            entity, month, inPeriod, pairingWindow, targets, coverage,
            ownAccountIds = ownAccountIds, accountFilter = accountFilter,
            notSpending = notSpendingCategories(context),
        )
    }

    /**
     * The names of the categories that are not spending (Kevin, 2026-09-29: "ignore zelle for
     * spending"), read from [com.kevin.legion.data.local.Category.excludedFromSpend] - the one
     * definition, synced from the server's `categories.excluded_from_spend`. Every spend figure on
     * this phone passes this set to [operatingExpenses]/[buildBudgetVsActual]; nothing compares a
     * category against a hard-coded name.
     */
    suspend fun notSpendingCategories(context: Context): Set<String> =
        db(context).categoryDao().notSpendingNames().toSet()

    /**
     * The Money page's read: one section per account active in [month], from the ONE row read every
     * other figure here funnels through. Throws when the read itself fails - the caller says
     * "couldn't read", it never renders that as an empty month. See [buildAccountMonthResults].
     */
    suspend fun accountMonthResults(context: Context, month: YearMonth): MoneyMonthData =
        buildMoneyMonthData(allTransactions(context), month, notSpendingCategories(context))

    /**
     * Ticket 04 (quant-viz): month-over-month total spend for [entity], one [MonthSpend] per month
     * from `max(oldest txnDate month, now - maxMonths + 1)` through the current month. Calls the
     * SAME [budgetVsActual] every screen already reads for each month in range (map taste call 6:
     * "one definition of spend... never a parallel SQL aggregate that could drift from the exclusion
     * rules") - no separate query, no re-derived total.
     *
     * [maxMonths] bounds how far back this walks even on an account with years of history; the true
     * lower bound is still [monthsWithData]'s own earliest scan when that is more recent than
     * `now - maxMonths + 1`.
     *
     * **A month with zero operating-expense rows AND no ingested coverage at all is OMITTED, not
     * returned as a `MonthSpend(totalCents = 0)`** - see [MonthSpend]'s own doc comment for why a
     * month nothing was ever ingested for is a different claim from "ingested, and nothing was
     * spent". A month WITH coverage (even partial) and zero spend still returns as a real
     * `totalCents = 0` entry, because a statement covering that month is itself the anchor a plain
     * zero needs.
     */
    suspend fun monthlySpendTrend(context: Context, entity: LedgerEntity, maxMonths: Int = 24): List<MonthSpend> {
        val allMonths = monthsWithData(context, entity)
        if (allMonths.isEmpty()) return emptyList()
        val now = YearMonth.now(ZoneOffset.UTC)
        val earliestAllowed = now.minusMonths((maxMonths - 1).toLong())
        var cursor = maxOf(allMonths.first(), earliestAllowed)
        val out = mutableListOf<MonthSpend>()
        while (!cursor.isAfter(now)) {
            val budget = budgetVsActual(context, entity, cursor)
            // The gap-vs-zero guard, and the totalCents/isComplete/hasProvisionalRows aggregation,
            // both live in monthSpendFrom - the same pure rule this loop applied inline until it was
            // extracted so a unit test could exercise it without Room (LedgerBudgetTest).
            monthSpendFrom(cursor, budget)?.let { out += it }
            cursor = cursor.plusMonths(1)
        }
        return out
    }

    /**
     * The category drill-down (Kevin, 2026-08-07: "I want to be able to drill down into a category
     * and see the transactions in there") - every operating expense row for [month]/[entity] whose
     * [LedgerTransaction.category] equals [category], newest first. `null` for [category] means the
     * uncategorised bucket (D11's own loud bucket - see [UncategorizedSpend]'s doc comment), NOT
     * "every row" - a caller wanting the whole month's activity should use [recentTransactions]/
     * [budgetVsActual] instead.
     *
     * Reads [operatingExpenses] - the SAME transfer-exclusion and expense-only definition
     * [buildBudgetVsActual] sums each category line from - so a driver drilling into "Travel" sees
     * exactly the rows that produced that line's total, never a re-derived approximation of it (see
     * [operatingExpenses]'s own doc comment for the bug shape two independent definitions caused
     * once already).
     *
     * [accountFilter] (2026-08-18) is the SAME per-account toggle [budgetVsActual] takes - a row
     * list drilled into from a filtered category total must show exactly the rows that made that
     * total, never every account's rows for a total that only counted one.
     */
    suspend fun categoryTransactions(
        context: Context, entity: LedgerEntity, month: YearMonth, category: String?,
        accountFilter: Set<String>? = null,
    ): List<LedgerTransaction> {
        val rows = allTransactions(context)
        val (pairingWindow, inPeriod) = monthPairingWindow(rows, entity, month)
        val ownAccountIds = rows.filter { it.currency == entity.currency }.map { it.accountId }.toSet()
        // Drilling INTO a not-spending category (Transfers) shows its rows - the disclosure's
        // "inspectable, not asserted" half - so only the OTHER flagged categories are dropped.
        val notSpending = notSpendingCategories(context) - setOfNotNull(category)
        val expenses = operatingExpenses(
            entity, inPeriod, pairingWindow, ownAccountIds = ownAccountIds, accountFilter = accountFilter,
            notSpending = notSpending,
        )
        return expenses.filter { it.category == category }.sortedByDescending { it.txnDate }
    }

    /**
     * quant-viz ticket 10's Money-tab hero graphic: every operating expense row for [month]/[entity],
     * ACROSS every category, newest first - the unfiltered sibling of [categoryTransactions]
     * (map taste call 6, "one definition of spend": this calls the SAME [operatingExpenses] the
     * category drill-down and [buildBudgetVsActual]'s own category lines are built from, never a
     * parallel SQL aggregate that could drift from the transfer/own-account exclusion rules - see
     * [categoryTransactions]'s own doc comment for the bug shape two independent definitions caused
     * once already). The Money tab folds this into [com.kevin.legion.ui.ledger.categoryDailySpendBars]
     * ([category] left `null` there has a DIFFERENT meaning - "the uncategorised bucket" - so this
     * function exists rather than the tab reusing `categoryTransactions(..., category = null)`, which
     * would silently narrow the daily bars to only the uncategorised rows).
     */
    suspend fun monthOperatingExpenses(
        context: Context, entity: LedgerEntity, month: YearMonth,
        accountFilter: Set<String>? = null,
    ): List<LedgerTransaction> {
        val rows = allTransactions(context)
        val (pairingWindow, inPeriod) = monthPairingWindow(rows, entity, month)
        val ownAccountIds = rows.filter { it.currency == entity.currency }.map { it.accountId }.toSet()
        return operatingExpenses(
            entity, inPeriod, pairingWindow, ownAccountIds = ownAccountIds, accountFilter = accountFilter,
            notSpending = notSpendingCategories(context),
        )
    }

    /**
     * The own-account-movements drill-down (Kevin, 2026-08-13) - the SAME [buildBudgetVsActual]
     * call [budgetVsActual] makes, returning only [BudgetVsActual.excludedOwnAccountMovements] so
     * `ui.ledger.ExcludedOwnAccountMovementsScreen` reads the identical classification the caveat
     * sentence itself was built from, never a re-derived approximation (see [categoryTransactions]'s
     * own doc comment for why this repo insists on reusing the one call rather than a second one).
     */
    suspend fun excludedOwnAccountMovements(context: Context, entity: LedgerEntity, month: YearMonth): ExcludedOwnAccountMovements =
        budgetVsActual(context, entity, month).excludedOwnAccountMovements

    /** The Housing charges [budgetMonthOf] moved across [month]'s edges - the SAME [buildBudgetVsActual]
     * classification [budgetVsActual] discloses, for a surface that sums [monthOperatingExpenses]
     * itself and must say the same words. */
    suspend fun earlyChargesMoved(context: Context, entity: LedgerEntity, month: YearMonth): EarlyChargesMoved =
        budgetVsActual(context, entity, month).earlyChargesMoved

    /** [YearMonth]'s own UTC start, matching every parser's `atStartOfDay(ZoneOffset.UTC)` convention. */
    private fun monthStartMillis(month: YearMonth): Long =
        month.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    /** The last millisecond actually inside [month], UTC - one before the next month's own start. */
    private fun monthEndMillis(month: YearMonth): Long =
        month.plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() - 1

    /**
     * [budgetVsActual]'s fetch, factored out so [categoryTransactions] reads the identical rows
     * rather than re-querying with its own copy of the same math - "one definition, one place"
     * applied to the FETCH, not only the pure builder underneath it. See [budgetVsActual]'s own doc
     * comment for why the pairing window is padded wider than the period itself. [rows] is the
     * caller's own [allTransactions] read, so a single logical operation never re-reads the engine
     * twice for one call.
     */
    private fun monthPairingWindow(
        rows: List<LedgerTransaction>, entity: LedgerEntity, month: YearMonth,
    ): Pair<List<LedgerTransaction>, List<LedgerTransaction>> =
        // 2026-09-29 (Kevin, "b"): the period is the BUDGET month (budgetMonthOf - a Housing charge in
        // the last 3 days counts in the next month); the pairing window stays on calendar dates.
        budgetMonthRows(rows, entity.currency, month, PAIRING_WINDOW_DAYS)

    /** D9: sets [category]'s budget for [entity]'s currency from [month] onward - D2's "copy forward", written at the point of change rather than duplicated every month. See [com.kevin.legion.data.local.BudgetTarget]'s doc comment for why this is a single upsert, not a per-month row.
     *
     * ledger-config-supabase ticket: routes through [com.kevin.legion.backend.LedgerConfigWriteThrough.setBudgetTarget]
     * rather than a direct DAO upsert - writes locally first, unconditionally, then pushes to
     * Supabase if configured, enqueueing on failure. Reuses an existing same-key row's own
     * [com.kevin.legion.data.local.BudgetTarget.guid] via [com.kevin.legion.data.local.BudgetTargetDao.getByKey]
     * rather than minting a fresh one - see that DAO method's own doc comment for why a fresh guid
     * here would orphan a server row on `upsert`'s `REPLACE` conflict. */
    suspend fun setBudget(context: Context, entity: LedgerEntity, category: String, month: YearMonth, amountCents: Long) {
        val monthStartMs = month.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val db = CarDatabase.getDatabase(context)
        val guid = db.budgetTargetDao().getByKey(category, entity.currency, monthStartMs)?.guid
            ?: java.util.UUID.randomUUID().toString()
        com.kevin.legion.backend.LedgerConfigWriteThrough.setBudgetTarget(
            context,
            com.kevin.legion.data.local.BudgetTarget(
                category = category,
                currency = entity.currency,
                amountCents = amountCents,
                effectiveFromMonthEpoch = monthStartMs,
                updatedAt = System.currentTimeMillis(),
                guid = guid,
            ),
        )
    }

    /**
     * The literal explicit budget target on record for [category] as of [month] (quant-viz ticket
     * 09, Kevin follow-on 2026-08-13: "set a budget target so i can see the meters"). `null` when
     * NO [com.kevin.legion.data.local.BudgetTarget] row has EVER been written for this category -
     * distinct from a row that explicitly recorded `0L` (a driver silencing the meter on purpose).
     * [BudgetLine.gap.target] cannot make this distinction: [buildBudgetVsActual] defaults an
     * untargeted-but-spending category's line to `target = 0L` purely as a display convenience (see
     * its own "$0 budgeted, $42 spent" comment), which would read identically to a true explicit-zero
     * target if the UI tried to derive "was a target ever set" from that field alone. This reads the
     * DAO directly instead - the SAME "latest effective on or before this month" copy-forward read
     * (`currentTargets`) [budgetVsActual] itself already calls, just narrowed to one category.
     */
    suspend fun currentTargetCents(context: Context, entity: LedgerEntity, category: String, month: YearMonth): Long? {
        val monthStartMs = monthStartMillis(month)
        return CarDatabase.getDatabase(context).budgetTargetDao().currentTargets(entity.currency, monthStartMs)
            .firstOrNull { it.category == category }
            ?.amountCents
    }

    /** The fixed category set (ticket 07 D14), for a budget-editing screen or a category-guess prompt. */
    suspend fun allCategories(context: Context): List<com.kevin.legion.data.local.Category> =
        CarDatabase.getDatabase(context).categoryDao().getAll()

    /**
     * Kevin adding a category through the ledger screen (2026-08-07) - see
     * [validateNewCategoryName]'s doc comment for why this is a different door than
     * `set_category`'s D14 fixed-list boundary, not a violation of it. Validates against the
     * CURRENT stored list (never a stale one the caller might be holding), trims, and only then
     * writes - the same "validate against the live DB, then write" order [setCategory] already
     * follows. [isFoodCategory] defaults false; nothing in this UI surface offers Kevin a way to
     * mark a hand-added category as a food category (D15), which is fine - `Pets` and everything
     * else a driver is likely to add by hand is not food, and the flag only ever gates the
     * still-deferred grocery-vs-meals cross-check (ticket 09), not the budget-vs-actual split D15
     * exists for today.
     */
    suspend fun addCategory(context: Context, name: String): NewCategoryValidation {
        val db = CarDatabase.getDatabase(context)
        val existing = db.categoryDao().allNames()
        val result = validateNewCategoryName(name, existing)
        if (result is NewCategoryValidation.Valid) {
            // ledger-config-supabase ticket: LedgerConfigWriteThrough.addCategory, not a direct DAO
            // insert - see setBudget's own comment for the write-through/outbox shape this follows.
            com.kevin.legion.backend.LedgerConfigWriteThrough.addCategory(
                context,
                com.kevin.legion.data.local.Category(name = result.trimmed, isFoodCategory = false),
            )
        }
        return result
    }

    /**
     * D16: applies every stored [com.kevin.legion.data.local.CategoryRule] against every
     * currently-uncategorised row, oldest rule first (see [com.kevin.legion.data.local.CategoryRule]'s
     * doc comment for why order matters). Idempotent - only ever touches `category IS NULL` rows,
     * so re-running after a scan that added new transactions costs nothing for rows a rule already
     * claimed. Returns how many rows were newly categorised, for a caller that wants to say so.
     *
     * Applies each rule inside its own `db.withTransaction` ([updateCategoryOnRows]), writing every
     * matched row through [com.kevin.legion.data.local.LedgerTransactionDao.updateCategoryById] - a
     * multi-row write, so it is wrapped for atomicity the same way [IngestPipeline]'s commit is,
     * even though a category correction is not itself money-gated.
     */
    suspend fun applyCategoryRules(context: Context): Int {
        val db = CarDatabase.getDatabase(context)
        val rules = db.categoryRuleDao().getAll()
        var applied = 0
        for (rule in rules) {
            applied += applyToMatching(context) { it.category == null && it.description.uppercase().contains(rule.substring.uppercase()) }
                .let { matched -> updateCategoryOnRows(context, matched, rule.category, categoryPending = false) }
        }
        return applied
    }

    /** Rows in [allTransactions] satisfying [predicate] - a small helper so every category-application
     * function below reads the same way. */
    private suspend fun applyToMatching(context: Context, predicate: (LedgerTransaction) -> Boolean): List<LedgerTransaction> =
        allTransactions(context).filter(predicate)

    /** Writes [category]/[categoryPending] onto every one of [rows] via
     * [com.kevin.legion.data.local.LedgerTransactionDao.updateCategoryById], all inside one
     * `db.withTransaction` - the SQL successor to the engine-backed `RecordStore.update` loop
     * cutover 3 introduced. Returns how many rows were actually updated (a zero-row SQL update -
     * the id no longer exists - is logged and skipped, never silently dropped from the count, "in
     * words what did NOT happen" applied to a bulk write, not just a single one). */
    private suspend fun updateCategoryOnRows(context: Context, rows: List<LedgerTransaction>, category: String, categoryPending: Boolean): Int {
        if (rows.isEmpty()) return 0
        val database = db(context)
        val dao = database.ledgerTransactionDao()
        var updated = 0
        database.withTransaction {
            for (row in rows) {
                val rowsChanged = dao.updateCategoryById(row.id, category, categoryPending)
                if (rowsChanged > 0) updated++
                else Log.w(TAG, "updateCategoryOnRows: couldn't update row #${row.id}: no longer exists")
            }
        }
        return updated
    }

    /**
     * D17's candidate pool: distinct merchant keys ([extractMerchantKey]) among rows that are
     * STILL uncategorised, with every transfer-shaped row taken OUT of the pool first. Callers are
     * expected to call [applyCategoryRules] first - this function does not re-check rules itself,
     * so what it returns is genuinely rule-less, not just "not yet re-swept".
     *
     * **The transfer gate (`.scratch/car-probe-transfers/`, 2026-08-13).** Moving your own money
     * between your own accounts has no merchant and no category, but before this fix nothing
     * stopped it acquiring one: [analyzeTransfers] existed and correctly flagged a `PAYMENT TO CRD`
     * row as [ExclusionReason.MATCHED_TRANSFER] or [ExclusionReason.SUSPECTED_TRANSFER], but was
     * only ever wired into [budgetVsActual]/[categoryTransactions] - never into this function, so a
     * flagged row still flowed straight into [CategoryAgent] and could come back with a
     * [com.kevin.legion.data.local.CategoryRule] confirming it into "Subscriptions" or whatever the
     * model guessed. On Kevin's real data this was the single largest candidate: 57 rows of `MOBILE
     * BANKING PAYMENT TO CRD` and 18 of `ONLINE BANKING PAYMENT TO CRD`, together the two biggest
     * merchant keys the guesser ever saw.
     *
     * **Reuses [analyzeTransfers] rather than adding a second detector** - the whole defect here
     * was two systems answering "is this a transfer" that should have been one; a third would
     * compound it. Both [ExclusionReason.MATCHED_TRANSFER] and [ExclusionReason.SUSPECTED_TRANSFER]
     * rows are dropped here, which is a DIFFERENT (stricter) rule than [budgetVsActual]'s own -
     * that function keeps a `SUSPECTED_TRANSFER` row IN spend on Kevin's 2026-08-07 decision that an
     * unconfirmed guess must never silently understate a total. Categorisation carries no such
     * downside: refusing to *guess a category* for a row that merely LOOKS like a transfer costs
     * nothing (it stays uncategorised, exactly where an ordinary unrecognised merchant would sit,
     * and a driver can still hand-categorise it via `set_category` if the wording turned out to be
     * a coincidence), while guessing one that turns out wrong writes a permanent
     * [com.kevin.legion.data.local.CategoryRule]. Two different costs of being wrong justify two
     * different thresholds from the SAME classification - this is not a second opinion on what a
     * transfer is, only a different question asked of the identical answer.
     *
     * [pairingWindow] is [allTransactions] itself rather than anything currency- or month-scoped,
     * because a transfer's matching leg can already carry a category (a matched pair must exclude
     * BOTH legs, not only the one still uncategorised) or fall outside any single month's
     * [budgetVsActual] pairing window.
     */
    suspend fun uncategorizedMerchants(context: Context): UncategorizedMerchants {
        val split = uncategorizedTransactionsSplit(context)
        val keys = split.real.map { extractMerchantKey(it.description) }.distinct()

        if (split.transfers.isNotEmpty()) {
            // Visible, not silent (CLAUDE.md §4 rule 6's principle, applied here to a guesser gate
            // rather than a reconciliation gate): a row dropped from the candidate pool with no
            // trace anywhere is indistinguishable from a row that was never uncategorised at all.
            // The caller-facing half of this lives in LiveToolbox's categorizeTransactions response
            // text (UncategorizedMerchants.transfersSkipped); this log line is the one trace that
            // survives even when nobody is listening to the voice response.
            Log.d(TAG, "uncategorizedMerchants: skipped ${split.transfers.size} transfer-shaped row(s), " +
                "${keys.size} merchant key(s) remain")
        }
        return UncategorizedMerchants(keys, split.transfers.size)
    }

    /**
     * The full row-level split behind [uncategorizedMerchants] (2026-08-18, the CATEGORIZE
     * drilldown's "44 uncategorised rows are invisible" fix -
     * `.scratch/ledger-drive-ingestion/issues/` money/categorize screen). [uncategorizedMerchants]
     * only ever needed distinct MERCHANT KEYS for the guesser's candidate pool; the driver-facing
     * "see and hand-categorise" surface needs the actual rows, both the ones that genuinely need a
     * category ([UncategorizedSplit.real]) and the ones [analyzeTransfers] correctly excludes as
     * transfer-shaped ([UncategorizedSplit.transfers]) - shown too, per CLAUDE.md §4 rule 6's
     * principle applied to a UI count: hiding 22 of 44 real rows behind an invisible filter is
     * exactly the shape of the bug this function exists to stop repeating. Same transfer gate as
     * [uncategorizedMerchants]'s own doc comment: both [ExclusionReason.MATCHED_TRANSFER] and
     * [ExclusionReason.SUSPECTED_TRANSFER] rows count as transfers here.
     */
    suspend fun uncategorizedTransactionsSplit(context: Context): UncategorizedSplit {
        val rows = allTransactions(context)
        val candidates = rows.filter { it.category == null }
        if (candidates.isEmpty()) return UncategorizedSplit(emptyList(), emptyList())

        val analysis = analyzeTransfers(inPeriod = candidates, pairingWindow = rows)
        val transferIds = analysis.excluded.mapTo(mutableSetOf()) { it.txn.id }

        val (transfers, real) = candidates.partition { it.id in transferIds }
        return UncategorizedSplit(real = real, transfers = transfers)
    }

    /**
     * The spend-gate estimate for guessing [merchantCount] merchants' categories -
     * `.scratch/ledger-drive-ingestion/issues/06-llm-spend-gate.md`'s exact-count-before-any-spend
     * shape, reusing [SpendEstimate] rather than a second cost model. A merchant-name batch is a
     * single short prompt, not a whole statement's text - [CATEGORY_GUESS_PROMPT_TOKENS]/
     * [CATEGORY_GUESS_RESPONSE_TOKENS] are `reasoned` constants sized for that (a handful of tokens
     * per merchant name plus its category answer), not measured from any real call, unlike
     * [service.IngestScanner]'s per-file estimate which upgrades to a measured average once real
     * statement calls exist. Nothing here upgrades the same way yet - `basedOnMeasuredAverage` is
     * always false.
     */
    fun categoryGuessEstimate(merchantCount: Int): SpendEstimate = SpendEstimate(
        fileCount = merchantCount,
        estimatedPromptTokensPerFile = CATEGORY_GUESS_PROMPT_TOKENS,
        estimatedResponseTokensPerFile = CATEGORY_GUESS_RESPONSE_TOKENS,
        basedOnMeasuredAverage = false,
    )

    /**
     * Runs the actual Gemini batch. **Only call after the caller has shown [categoryGuessEstimate]
     * and gotten an explicit yes** - ticket 06's "ask every time, never silently spend" (§5)
     * applies to this gate exactly as it does to the statement-reading one; this function itself
     * does not ask, it spends. Every guess lands [com.kevin.legion.data.local.LedgerTransaction.categoryPending]
     * `= true` (D17/D18) - never auto-confirmed. Returns how many rows were touched.
     */
    suspend fun applyCategoryGuesses(context: Context, merchantKeys: List<String>): CategoryGuessResult {
        val db = CarDatabase.getDatabase(context)
        val categories = db.categoryDao().allNames()
        val outcome = CategoryAgent.guessBatch(merchantKeys, categories)
        var rows = 0
        for ((merchantKey, category) in outcome.guesses) {
            val matched = applyToMatching(context) { it.category == null && it.description.uppercase().contains(merchantKey.uppercase()) }
            rows += updateCategoryOnRows(context, matched, category, categoryPending = true)
        }
        return CategoryGuessResult(rowsCategorized = rows, merchantsCategorized = outcome.guesses.size)
    }

    /**
     * Every row still carrying a pending AI guess (D17/D18) - `categorize_transactions`'s "see and
     * confirm" surface, both the voice tool and the ledger screen's own section (B2), read this
     * rather than re-deriving it from [uncategorizedMerchants], which only sees rows with NO
     * category at all.
     */
    suspend fun pendingCategoryGuesses(context: Context): List<LedgerTransaction> =
        allTransactions(context).filter { it.categoryPending }.sortedByDescending { it.txnDate }

    /**
     * `set_category`'s write (ticket B1, 2026-08-07): confirms OR corrects a category for every
     * transaction matching [merchant], by substring against the UPPERCASED description - the same
     * matching convention [extractMerchantKey]/[matchCategory] already use. Writes a
     * [com.kevin.legion.data.local.CategoryRule] first (D18's "a merchant is guessed at most once,
     * ever" - a hand-set category is as durable a fact as a confirmed guess, so it governs future
     * transactions from the same merchant too), then applies it to every matching row on file,
     * unconditionally (D19's "recategorising rewrites history").
     *
     * [category] is assumed already validated against the fixed set (D14) by the caller - this
     * function does not itself re-check, matching [confirmCategoryGuess]'s split.
     */
    suspend fun setCategory(context: Context, merchant: String, category: String): CategorySetResult {
        val merchantKey = merchant.trim().uppercase()

        // Audit fix 2026-08-07, and the order of what follows is the fix.
        //
        // This used to write the CategoryRule FIRST and unconditionally, then
        // run the update. Three defects fell out of that, all of them silent:
        //
        //  1. A key too short to mean anything ("AT") is a substring of a huge
        //     number of real bank descriptions, and the update rewrites every
        //     match unconditionally (D19). One garbled utterance at a
        //     half-duplex voice pipe could re-file a large slice of the ledger.
        //  2. The rule was written even when the update matched NOTHING, so
        //     `set_category` could answer "I don't see any transactions from X"
        //     while having just installed a permanent rule that fires on every
        //     future import. The spoken answer and the stored effect disagreed.
        //  3. `CategoryRuleDao.insert` has no conflict strategy and there is no
        //     unique index on `substring`, so correcting the same merchant twice
        //     stacked a second rule that `getAll` kept applying forever.
        //
        // So: refuse a key too short to be meant, MEASURE the blast radius,
        // update first, and only then write the rule - replacing any rule for
        // the same key rather than stacking one.
        if (merchantKey.length < MIN_MERCHANT_KEY_LENGTH) {
            return CategorySetResult(rowsTouched = 0, merchantsTouched = 0, keyTooShort = true)
        }

        // 2026-08-13 fix: refuse a rule whose substring IS bank-generated boilerplate
        // (CHECKCARD/CHKCARD/PURCHASE, see isBankNoiseKey's doc comment). Checked
        // separately from the length floor above - "CHECKCARD" is nine characters,
        // well past MIN_MERCHANT_KEY_LENGTH, so the floor alone never would have caught
        // this. This is the systemic half of the fix: extractMerchantKey no longer
        // GUESSES this key, but a driver or voice command can still say it directly,
        // and without this check the trap re-arms itself exactly as before.
        if (isBankNoiseKey(merchantKey)) {
            return CategorySetResult(rowsTouched = 0, merchantsTouched = 0, isNoiseKey = true)
        }

        val rows = allTransactions(context)
        val matched = rows.filter { it.description.uppercase().contains(merchantKey) }
        val merchantsTouched = matched.map { it.description }.distinct().size
        val rowsTouched = updateCategoryOnRows(context, matched, category, categoryPending = false)
        // A person named this category, so every row it reached is a person's choice on the
        // server too (backend-etl ticket 14 option 2) - not only the future rows the rule governs.
        val server = if (rowsTouched > 0) {
            com.kevin.legion.backend.LedgerTransactionCategoryWriteThrough.push(context, matched, category)
        } else {
            com.kevin.legion.backend.LedgerTransactionCategoryWriteThrough.Report.NONE
        }

        if (rowsTouched > 0) {
            // ledger-config-supabase ticket: LedgerConfigWriteThrough, not the DAO directly - the
            // delete soft-deletes and pushes a tombstone per matched row on a configured install
            // (see LedgerConfigWriteThrough.deleteCategoryRulesBySubstring's own doc comment), and
            // the insert writes locally first then pushes, exactly matching addCategory's own
            // write-through shape.
            com.kevin.legion.backend.LedgerConfigWriteThrough.deleteCategoryRulesBySubstring(context, merchantKey)
            com.kevin.legion.backend.LedgerConfigWriteThrough.addCategoryRule(
                context,
                com.kevin.legion.data.local.CategoryRule(
                    category = category, substring = merchantKey, createdAt = System.currentTimeMillis(),
                ),
            )
        }
        return CategorySetResult(rowsTouched = rowsTouched, merchantsTouched = merchantsTouched, server = server)
    }

    /**
     * The live blast-radius preview [setCategory]'s hand-entry surface shows BEFORE committing
     * (`ui/ledger/LedgerCategoryDrilldown.kt`, 2026-08-07: "Kevin must see and be able to correct
     * the key before it is applied"). Mirrors [setCategory]'s own `merchant.trim().uppercase()`
     * normalisation and [MIN_MERCHANT_KEY_LENGTH] floor exactly - a key this reports as reaching N
     * rows must reach the SAME N rows if [setCategory] is then actually called with it, or the
     * preview is a lie. Read-only: never writes a [com.kevin.legion.data.local.CategoryRule], never
     * touches a row.
     */
    suspend fun previewRecategorizeCount(context: Context, merchant: String): Int {
        val merchantKey = merchant.trim().uppercase()
        if (merchantKey.length < MIN_MERCHANT_KEY_LENGTH) return 0
        // Mirrors setCategory's noise-key refusal (2026-08-13) - a preview that shows a real row
        // count for a key [setCategory] would then refuse to act on is a lie by omission.
        if (isBankNoiseKey(merchantKey)) return 0
        return allTransactions(context).count { it.description.uppercase().contains(merchantKey) }
    }

    /**
     * The undo path for [setCategory] (audit fix, 2026-08-07). Removes every
     * stored rule for [merchant] so it stops governing future imports.
     *
     * **Deliberately does NOT un-categorise the rows the rule already reached.**
     * Deleting a rule and rewriting history are different intentions, and
     * guessing which one was meant would risk wiping categories the driver
     * actually wanted. Correcting the rows is what [setCategory] is for; this
     * only stops the bleeding.
     */
    suspend fun clearCategoryRules(context: Context, merchant: String): Int {
        val merchantKey = merchant.trim().uppercase()
        if (merchantKey.isEmpty()) return 0
        // ledger-config-supabase ticket: LedgerConfigWriteThrough, not the DAO directly - see
        // setCategory's own comment for why.
        return com.kevin.legion.backend.LedgerConfigWriteThrough.deleteCategoryRulesBySubstring(context, merchantKey)
    }

    // --- Merchant aliases (Kevin, 2026-10-07): display-only renames --------------------------------

    /** Live aliases, oldest first, as a stream: what [com.kevin.legion.ui.ledger.ProvideMerchantAliases]
     * hands to every composable that renders a description. */
    fun merchantAliasesFlow(context: Context): kotlinx.coroutines.flow.Flow<List<com.kevin.legion.data.local.MerchantAlias>> =
        db(context).merchantAliasDao().observeActive()

    /** Live aliases, oldest first, for the non-Compose display sites (digest, tools, view runner). */
    suspend fun merchantAliases(context: Context): List<com.kevin.legion.data.local.MerchantAlias> =
        db(context).merchantAliasDao().getActive()

    /**
     * Saves a rename: rows whose bank text contains [substring] show as [displayName]. Returns null
     * (and writes nothing) when either is blank. Display only; no row is touched. Goes through
     * [com.kevin.legion.backend.LedgerConfigWriteThrough], which pushes it or queues the push.
     */
    suspend fun addMerchantAlias(context: Context, substring: String, displayName: String): com.kevin.legion.data.local.MerchantAlias? {
        val sub = substring.trim()
        val name = displayName.trim()
        if (sub.isEmpty() || name.isEmpty()) return null
        return com.kevin.legion.backend.LedgerConfigWriteThrough.addMerchantAlias(
            context,
            com.kevin.legion.data.local.MerchantAlias(
                substring = sub, displayName = name, createdAt = System.currentTimeMillis(),
            ),
        )
    }

    /** Removes a rename; the rows go back to showing the bank's own text. */
    suspend fun removeMerchantAlias(context: Context, id: Long): Boolean =
        com.kevin.legion.backend.LedgerConfigWriteThrough.deleteMerchantAlias(context, id)

    /**
     * D18: "confirming a guess creates the rule automatically... the whole stability answer: a
     * merchant is guessed at most once, ever." Clears [com.kevin.legion.data.local.LedgerTransaction.categoryPending]
     * on every row this [merchantKey] was guessed onto (not just one row - the guess was made once
     * per merchant key, [applyCategoryGuesses] above, not once per row) and writes the
     * [com.kevin.legion.data.local.CategoryRule] that means the same merchant is never sent to
     * [CategoryAgent] again.
     */
    suspend fun confirmCategoryGuess(context: Context, merchantKey: String, category: String) {
        // ledger-config-supabase ticket: LedgerConfigWriteThrough, not the DAO directly - see
        // addCategory's own comment for the write-through/outbox shape this follows.
        com.kevin.legion.backend.LedgerConfigWriteThrough.addCategoryRule(
            context,
            com.kevin.legion.data.local.CategoryRule(
                category = category, substring = merchantKey, createdAt = System.currentTimeMillis(),
            ),
        )
        val matched = applyToMatching(context) {
            it.categoryPending && it.category == category && it.description.uppercase().contains(merchantKey.uppercase())
        }
        updateCategoryOnRows(context, matched, category, categoryPending = false)
        // Confirming a guess is a person's choice (D18), so it reaches the server as one.
        com.kevin.legion.backend.LedgerTransactionCategoryWriteThrough.push(context, matched, category)
    }

    /**
     * D19: "recategorising REWRITES HISTORY... last month's figure was always wrong and is now
     * right." Touches exactly the one transaction, unconditionally - past months included, no
     * "future only" guard - and always lands as confirmed, never pending: a driver picking a
     * category directly is as confirmed a fact as this record has.
     */
    suspend fun recategorize(
        context: Context,
        transactionId: Long,
        category: String,
    ): com.kevin.legion.backend.LedgerTransactionCategoryWriteThrough.Report {
        ensureLegacyReconciled(context)
        db(context).ledgerTransactionDao().setCategoryConfirmed(transactionId, category)
        // backend-etl ticket 14 option 2: the choice reaches the server as a person override, or is
        // queued and said so. The local write above has already happened either way.
        val row = allTransactions(context).firstOrNull { it.id == transactionId }
            ?: return com.kevin.legion.backend.LedgerTransactionCategoryWriteThrough.Report.NONE
        return com.kevin.legion.backend.LedgerTransactionCategoryWriteThrough.push(context, listOf(row), category)
    }

    /** Reasoned "typical" constants for a short merchant-name-plus-category prompt - see [categoryGuessEstimate]'s doc comment for why these aren't measured. */
    private const val CATEGORY_GUESS_PROMPT_TOKENS = 60
    private const val CATEGORY_GUESS_RESPONSE_TOKENS = 20

    /**
     * Every calendar month from [entity]'s earliest to latest transaction, inclusive - the month
     * picker's paging bound (ticket resolution §5: "Disabled past the ends of `monthsWithData`; never
     * let the user page into months that cannot have data."). Empty when [entity] has zero rows for
     * its currency, which the caller reads as "nothing to page to" rather than an error.
     */
    suspend fun monthsWithData(context: Context, entity: LedgerEntity): List<YearMonth> {
        val rows = allTransactions(context).filter { it.currency == entity.currency }
        val earliestMs = rows.minOfOrNull { it.txnDate } ?: return emptyList()
        val latestMs = rows.maxOfOrNull { it.txnDate } ?: return emptyList()
        val start = YearMonth.from(Instant.ofEpochMilli(earliestMs).atZone(ZoneOffset.UTC))
        val end = YearMonth.from(Instant.ofEpochMilli(latestMs).atZone(ZoneOffset.UTC))
        val months = mutableListOf<YearMonth>()
        var cursor = start
        while (!cursor.isAfter(end)) {
            months += cursor
            cursor = cursor.plusMonths(1)
        }
        return months
    }

    /** Matches [analyzeTransfers]'s default `maxDaysApart` - kept as one named constant rather than duplicated so the fetch window and the pairing tolerance can never silently drift apart. */
    internal const val PAIRING_WINDOW_DAYS = 5

    /**
     * Drops EVERY ledger transaction and EVERY ingested-file record, so the
     * next folder scan starts from nothing. Returns what was removed, for the
     * caller to report - a destructive action that says nothing about what it
     * destroyed is indistinguishable from one that silently failed.
     *
     * **Engine retirement step 5**: "every ledger transaction" once again means a single
     * `DELETE FROM ledger_transactions` - back to the pre-cutover-3 shape, since a hard delete on
     * the legacy table has no engine trash to preserve instead. Both that delete and the
     * [IngestedFileDao.deleteAll] wipe happen inside ONE `db.withTransaction` - same "both tables
     * or neither" invariant cutover 3 preserved for the engine-backed version:
     *
     * Dropping only the transactions leaves `ingested_files` claiming every file is already
     * INGESTED, so a rescan skips them all and the ledger stays permanently empty with no way to
     * refill it short of this function again. Dropping only the file records re-imports every file
     * on the next scan and `resolveDedup` has no prior rows to count against, so nothing is caught
     * as a duplicate. Either half alone is worse than neither.
     *
     * **Scope is the ledger aspect and nothing else.** Fleet (vehicles, OBD
     * samples, the 2026-08-04 Midnight AI import), pantry, companion memory
     * and profiles are untouched - which is the whole reason this exists as a
     * function rather than as an app-data wipe.
     *
     * Not undoable BY THE DRIVER-FACING SURFACE - the caller is responsible for confirming intent
     * before calling; nothing here asks. **No 30-day trash safety net on this path anymore** - a
     * legacy `DELETE` is exactly as final as it always was pre-cutover-3, which is why nothing here
     * asks and the UI caller is expected to confirm first.
     */
    suspend fun purgeAll(context: Context): PurgeResult {
        ensureLegacyReconciled(context)
        val database = db(context)
        var transactions = 0
        var files = 0
        database.withTransaction {
            transactions = database.ledgerTransactionDao().deleteAll()
            files = database.ingestedFileDao().deleteAll()
        }
        // The engine's list tag describes a table this phone no longer holds: a 304 against it
        // would leave the ledger empty.
        LedgerTransactionsPullCursor.setMirrorEtag(context, null)
        Log.d(TAG, "purgeAll: dropped $transactions transactions and $files file records")
        return PurgeResult(transactionsDeleted = transactions, filesDeleted = files)
    }

    /** Every currently-quarantined file, for ticket 08's quarantine surface (resolution §6, provisional). */
    suspend fun quarantinedFiles(context: Context): List<IngestedFile> =
        CarDatabase.getDatabase(context).ingestedFileDao().listQuarantined()

    /** Just the count - mission-control ticket 04's shell ALARM segment, see
     * [com.kevin.legion.data.local.IngestedFileDao.countQuarantined]'s own doc for why this is a
     * count query rather than [quarantinedFiles] with the list thrown away, and for why DTC is
     * deliberately not a second source here. */
    suspend fun quarantinedCount(context: Context): Int =
        CarDatabase.getDatabase(context).ingestedFileDao().countQuarantined()

    /**
     * The quarantine row's RETRY action (resolution §6). Only flips the
     * record back to [com.kevin.legion.data.local.IngestState.NEW] - it does
     * not re-read or re-parse [driveFileId] itself. See
     * [com.kevin.legion.data.local.IngestedFileDao.retryQuarantined]'s doc
     * comment for why that split is deliberate rather than a shortcut.
     */
    suspend fun retryQuarantined(context: Context, driveFileId: String) {
        CarDatabase.getDatabase(context).ingestedFileDao().retryQuarantined(driveFileId)
    }

    /**
     * The quarantine header's RETRY ALL action. Same one-file semantics as
     * [retryQuarantined], applied across the whole quarantine list, returning
     * how many records moved back to [com.kevin.legion.data.local.IngestState.NEW]
     * so the caller can say so rather than leaving a bulk action silent.
     *
     * Deliberately does NOT kick off a scan, matching the per-file RETRY it
     * sits beside - see
     * [com.kevin.legion.data.local.IngestedFileDao.retryAllQuarantined].
     */
    suspend fun retryAllQuarantined(context: Context): Int =
        CarDatabase.getDatabase(context).ingestedFileDao().retryAllQuarantined()
}

/**
 * One account's latest known balance, in its own currency. See
 * [LedgerController.accountBalances]'s doc comment for why [balanceCents]
 * being null is a real, distinct state from it being zero.
 *
 * [provisionalDeltaCents] (ticket 12 §4/§6) is the sum of
 * [com.kevin.legion.data.local.IngestMethod.UNRECONCILED] rows dated after
 * whatever row [balanceCents] itself came from - mid-cycle card activity the
 * printed balance (or its total absence) hasn't accounted for yet. Zero when
 * there is none. [isProvisional] is [provisionalDeltaCents] `!= 0` - the UI
 * label is driven by this field, never by inferring it from a colour, per
 * the resolution §4 fix-3 rule [com.kevin.legion.ui.ledger.LedgerRows]
 * already follows for [com.kevin.legion.data.local.IngestMethod.LLM_RECONCILED].
 *
 * [hasReconciledRows] (review finding 5) answers "has this physical
 * card/account ever been reconciled against a real statement", which is a
 * DIFFERENT question from "[balanceCents] is non-null" - Bank of America's
 * card PDF reconciles against a printed TOTAL and never prints a running
 * balance at all, so a card account can be fully reconciled and still carry
 * `balanceCents == null` forever. The UI must ask this field the "has a
 * statement ever landed" question, never infer it from [balanceCents].
 */
/**
 * What [LedgerController.purgeAll] actually removed. Reported back rather than
 * swallowed so the surface can say "nothing to purge" and "dropped 40 rows"
 * differently - a destructive action that reports nothing looks identical to
 * one that quietly did nothing.
 */
data class PurgeResult(val transactionsDeleted: Int, val filesDeleted: Int) {
    val isEmpty: Boolean get() = transactionsDeleted == 0 && filesDeleted == 0
}

/**
 * [LedgerController.applyCategoryGuesses]'s result: rows actually touched versus distinct
 * merchants the model returned a guess for (never per-row - the whole point of the batching D17
 * demands, see that function's doc comment). The two numbers can legitimately differ - one
 * merchant key often matches several transactions (`KROGER #115`/`KROGER #122` both reduce to
 * `KROGER`) - so a caller reporting only one of them would understate or overstate what actually
 * happened.
 */
data class CategoryGuessResult(val rowsCategorized: Int, val merchantsCategorized: Int)

/**
 * [LedgerController.uncategorizedMerchants]'s result. [keys] is exactly what a caller previously
 * got back as a bare `List<String>` - every distinct merchant key still worth guessing a category
 * for. [transfersSkipped] is new (2026-08-13, `.scratch/car-probe-transfers/`): how many
 * transfer-shaped rows were excluded from the pool that produced [keys], so a caller can say so
 * out loud rather than have them vanish with no trace - see that function's own doc comment for
 * why this matters and why it is a row count, not a merchant-key count (one transfer wording,
 * `PAYMENT TO CRD`, can be dozens of rows across many months).
 */
data class UncategorizedMerchants(val keys: List<String>, val transfersSkipped: Int)

/**
 * [LedgerController.uncategorizedTransactionsSplit]'s result - every `category IS NULL` row, split
 * into [real] (needs a category, either by rule, by guess, or by hand) and [transfers] (correctly
 * excluded by [analyzeTransfers], never sent to a rule or a guess, but not hidden from the driver
 * either - see that function's own doc comment for why both are surfaced).
 */
data class UncategorizedSplit(val real: List<LedgerTransaction>, val transfers: List<LedgerTransaction>)

/**
 * [LedgerController.setCategory]'s result.
 *
 * [rowsTouched] is how many already-committed rows the correction reached.
 * [merchantsTouched] is how many DISTINCT descriptions it reached, and it is
 * the number that reveals a runaway match: forty rows from one merchant is
 * ordinary, forty rows from twelve merchants means the spoken key was a
 * substring of things the driver never named. **The surface must report it**,
 * because the update is unconditional and rewrites history (D19).
 *
 * [keyTooShort] means the correction was REFUSED before touching anything -
 * see [LedgerController.MIN_MERCHANT_KEY_LENGTH]. Distinct from
 * `rowsTouched == 0`, which means a long-enough key simply matched nothing.
 * A caller that conflates the two will tell the driver "no transactions found"
 * when the real answer is "that name was too short to be safe".
 *
 * [isNoiseKey] means the correction was REFUSED because the key is bank-generated boilerplate
 * (`CHECKCARD`, `CHKCARD`, `PURCHASE` - see [isBankNoiseKey]'s doc comment), not a merchant at all.
 * A THIRD distinct reason from the two above: the key was long enough and isn't a length problem,
 * it's a category-of-thing problem. 2026-08-13 fix, closing the exact bug shape the `CHECKCARD`
 * `category_rules` row caused: it confirmed 48 unrelated transactions into "Subscriptions".
 */
data class CategorySetResult(
    val rowsTouched: Int,
    val merchantsTouched: Int = 0,
    val keyTooShort: Boolean = false,
    val isNoiseKey: Boolean = false,
    /** What reaching the server did (backend-etl ticket 14 option 2); its sentence, when non-null,
     * is said beside the result. */
    val server: com.kevin.legion.backend.LedgerTransactionCategoryWriteThrough.Report =
        com.kevin.legion.backend.LedgerTransactionCategoryWriteThrough.Report.NONE,
)

/**
 * [pendingDeltaCents] is the sum of [com.kevin.legion.data.local.LedgerTransaction.pendingLoggedAt]
 * rows - what the driver has logged BY VOICE, not read from any file. [hasPendingRows] is
 * `pendingDeltaCents != 0` (same convention, and same known limitation, as [isProvisional] below:
 * two pending rows that happen to net to exactly zero would read as "none", which is judged an
 * acceptable edge case rather than worth a second query per account).
 *
 * **The available figure is `balanceCents + provisionalDeltaCents + pendingDeltaCents`.** A
 * surface rendering that combined figure must say IN WORDS that it includes unconfirmed activity
 * (CLAUDE.md §4 rule 7: never by colour or a glyph alone) - and [provisionalDeltaCents] and
 * [pendingDeltaCents] must NEVER be collapsed into one field before that figure is built, because
 * they are two different claims that need two different sentences: "not yet on a statement" (a
 * file said this, unconfirmed) versus "not yet confirmed by the bank" (nobody but the driver has
 * said this at all). See [com.kevin.legion.data.local.LedgerTransaction.pendingLoggedAt]'s doc
 * comment for the full reasoning.
 */
data class AccountBalance(
    val accountId: String,
    val currency: LedgerCurrency,
    val balanceCents: Long?,
    // 2026-08-18 (Kevin: "say when the balance was last known"): the txnDate of the exact row
    // [balanceCents] was read from, straight off the same anchor row [accountBalances]'s own
    // [provisionalDeltaCents] read is computed against - never a second, independently-derived
    // one, because that would risk the two disagreeing on which row is the anchor. Null is a
    // REAL, DISTINCT state, not "unknown" and not "today": it means [accountId] has never printed
    // a balance at all (Bank of America's card layout, the same case [balanceCents] being null
    // already covers) - never render a missing [asOfMs] as current.
    val asOfMs: Long? = null,
    val provisionalDeltaCents: Long = 0L,
    val isProvisional: Boolean = false,
    val hasReconciledRows: Boolean = false,
    val pendingDeltaCents: Long = 0L,
    val hasPendingRows: Boolean = false,
) {
    /**
     * The available figure: the posted balance plus BOTH kinds of unposted
     * movement. **Every surface must read it from here rather than adding the
     * terms itself.**
     *
     * That rule was written the hard way. `get_balance` and
     * `ui.ledger.AccountBalanceRow` each computed this independently, and on
     * 2026-08-07 the UI's copy was short the `pendingDeltaCents` term: Kevin
     * logged three pending charges totalling 123.79, the note under the figure
     * changed to mention them, and the headline stayed at 440.68 while his bank
     * showed 316.89. The voice tool had it right the whole time. Two call sites
     * computing one definition is the bug; one property with two callers is the
     * fix.
     *
     * [balanceCents] being null is NOT zero - a format that never prints a
     * running balance (Bank of America's card layout) still has real unposted
     * movement, and this returns that movement alone. Ask [hasAnyFigure] first;
     * when it is false there is genuinely nothing to state and the surface must
     * render "not stated", never `0.00`.
     */
    val availableCents: Long
        get() = (balanceCents ?: 0L) + provisionalDeltaCents + pendingDeltaCents

    /**
     * True when there is any figure at all worth showing - a printed balance,
     * file-derived provisional activity, or voice-logged pending rows. False
     * means "not stated", which is a real state distinct from zero.
     */
    val hasAnyFigure: Boolean
        get() = balanceCents != null || isProvisional || hasPendingRows

    /** True when [availableCents] contains anything unconfirmed, so the surface must say so in words. */
    val isUnconfirmed: Boolean
        get() = isProvisional || hasPendingRows
}

/**
 * Collapses [balances] on [sameCard] so the same physical card - its monthly
 * PDF's full printed account id and its mid-cycle CSV export's filename
 * last-4 (ticket 12 §0) - renders as one row, not two. This is the third of
 * the three places §0 names the suffix relation must be used; the other two
 * (the supersede delete and the per-account provisional-delta sum) are
 * already suffix-aware, now inside [LedgerController]'s own in-memory reads
 * (cutover 3) rather than at the SQL layer.
 *
 * **Call this at the render site, never inside [LedgerController.accountBalances]**
 * (review finding 4 - spec drift, corrected). Ticket 12 §6 literally says
 * "`BalancesSection` groups on `sameCard`" - it does not say `accountBalances`
 * does. Grouping used to live inside `accountBalances` and it broke a second
 * consumer of that same list silently: `ui.LedgerScreen`'s
 * `knownAccountIds = state.balances.map { it.accountId }.distinct()` drives
 * the one-tap "map this Drive folder to an existing account" chips, which
 * exist specifically so mapping a folder is a tap instead of a typo-prone
 * retype. An id [groupAccountBalances] absorbed into another cluster stopped
 * appearing as a chip - the exact account someone would most want to tap
 * (one already carrying rows) silently lost its shortcut. The fix is call-site
 * discipline, not a smarter grouping function: `accountBalances` returns the
 * ungrouped one-row-per-`accountId` list, and `ui.LedgerScreen`'s
 * `BalancesSection(state.balances)` call site wraps it in
 * `groupAccountBalances(...)` right before rendering, matching the ticket.
 *
 * The representative kept per cluster is whichever entry states a real
 * printed [AccountBalance.balanceCents] - there is at most one in practice,
 * since a provisional-only account id (a card's bare filename last-4, before
 * its own PDF has ever been imported) never has one. Falls back to the entry
 * with the longer `accountId` (the full printed PAN reads better in the UI
 * than a bare last-4) when no cluster member has a printed balance at all.
 */
fun groupAccountBalances(balances: List<AccountBalance>): List<AccountBalance> {
    val clusters = mutableListOf<MutableList<AccountBalance>>()
    for (balance in balances) {
        // Currency guard (review finding 3): accountId is free text from the
        // folder-mapping field, not a bank-assigned identifier, so two
        // completely different accounts can share a last-4 by pure
        // coincidence of naming - "BOFA-CHECKING" and "DBS-CHECKING" both end
        // "KING". Without also requiring the same currency, sameCard alone
        // would merge them: one account vanishes from the list and the
        // survivor shows the wrong currency for its combined figure, which
        // is exactly what this function's own doc comment (and the
        // BalancesSection UI text "Not combined. No exchange rate is
        // applied.") promises never happens.
        val cluster = clusters.firstOrNull { existing ->
            existing.any { it.currency == balance.currency && sameCard(it.accountId, balance.accountId) }
        }
        if (cluster != null) cluster.add(balance) else clusters.add(mutableListOf(balance))
    }
    return clusters.map { cluster ->
        if (cluster.size == 1) return@map cluster.first()
        val representative = cluster.firstOrNull { it.balanceCents != null }
            ?: cluster.maxBy { it.accountId.length }
        // BLOCKING review fix: use ONLY representative.provisionalDeltaCents,
        // never a sibling's. Each cluster member's delta was computed in
        // accountBalances() against its OWN anchor date - the entry with a
        // printed balance is anchored at that balance's own txnDate, an
        // entry with no printed balance at all (provisional-only, e.g. the
        // bare filename-last-4 accountId before its card's PDF ever landed)
        // is anchored at Long.MIN_VALUE, i.e. "every UNRECONCILED row for
        // this id counts". Picking whichever cluster member's delta happened
        // to be non-zero (the old `firstOrNull { != 0L }`) paired
        // representative.balanceCents - anchored at date D - with a
        // sibling's delta - anchored at MIN_VALUE - which double-counts any
        // provisional row dated before D: it is already inside
        // representative.balanceCents (that's what "anchored at D" means)
        // AND gets re-added because the sibling's sum never excluded it.
        // representative.provisionalDeltaCents is the only value anchored to
        // representative.balanceCents's own date, so it is the only one that
        // composes correctly with it.
        val provisionalDeltaCents = representative.provisionalDeltaCents
        // pendingDeltaCents does NOT get summed across the cluster the way it
        // might look like it should from provisionalDeltaCents's shape just
        // above - it takes the OPPOSITE fix for a reason specific to its own
        // query. LedgerTransactionDao.pendingDeltaCents (now retired - see
        // cutover 3) had no per-accountId date anchor at all, only a
        // suffix+currency match, so every member of a same-last-4/
        // same-currency cluster already computed the IDENTICAL total in
        // accountBalances() - summing them here would multiply a single
        // driver-logged charge by the cluster's own size. representative's
        // value already IS the cluster's total, exactly the same reasoning
        // provisionalDeltaCents's "use ONLY representative, never a sibling's"
        // fix above states, just arriving at "don't touch it" instead of
        // "pick one" because there is nothing here that could differ member
        // to member in the first place.
        representative.copy(
            provisionalDeltaCents = provisionalDeltaCents,
            isProvisional = provisionalDeltaCents != 0L,
        )
    }
}
