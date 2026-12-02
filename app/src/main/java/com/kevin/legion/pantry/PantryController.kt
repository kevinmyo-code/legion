package com.kevin.legion.pantry

import android.content.Context
import com.kevin.legion.backend.PantryBackend
import com.kevin.legion.backend.engine.EngineBackends
import com.kevin.legion.data.local.CarDatabase
import com.kevin.legion.data.local.LedgerCurrency
import com.kevin.legion.data.local.PantryCurrencyTotal
import com.kevin.legion.data.local.PantryLineItem
import com.kevin.legion.data.local.PantryLineItemWithCurrency
import com.kevin.legion.data.local.PantryReceipt
import com.kevin.legion.data.local.PantryReceiptSummary
import com.kevin.legion.engine.migration.EnginePantryRetirementCopy

/**
 * Reads of stored receipts and their line items - mirrors
 * [com.kevin.legion.ledger.LedgerController]'s shape. **Receipt-photo ingestion was retired**
 * (Kevin, 2026-11-12, ADR 0089): `importReceipt`, `writeReceipt`, `commitReceiptRemote` and the
 * vision agent behind them were removed, not hidden. The rows already stored stay readable with
 * their provenance and `UNRECONCILED` labels unchanged (CLAUDE.md section 4 rule 7). The notes
 * below describe the write paths as they WERE, kept for the history the reads still rest on.
 * `.claude/plans/wiggly-beaming-quasar.md`.
 *
 * **Cutover 2** (`docs/architecture/cutover2-2026-08-24.md`,
 * `.scratch/aspect-engine/issues/22-cutover-per-aspect.md`) moved every function below onto the
 * engine. **That cutover is itself retired as of engine retirement step 2**
 * (`.scratch/backend-erp/issues/15-engine-retirement-sequence.md`) - see the class doc's "Not
 * configured" bullet below for the current shape, which is `pantry_receipts`/`pantry_line_items`
 * for both branches. Every function below keeps its ORIGINAL signature and return type
 * (`PantryReceipt`/`PantryLineItem`/`PantryCurrencyTotal`/`PantryReceiptSummary` - the legacy Room
 * entity/row shapes) so every caller - `ui/PantryScreen.kt`, `service/LiveToolbox.kt`'s
 * `list_recent_groceries`/`get_grocery_spend` - never had to change across either cutover.
 *
 * **The reconciliation gate was unaffected by either cutover.** The (removed)
 * `PantryReceiptAgent.parseAndReconcile` ran entirely upstream of any write in this file, and a
 * `PantryIngestResult.Quarantined` caused `importReceipt` to write NOTHING, in every era.
 *
 * **Backend-erp Phase 4, aspect 2 of 5** (`.scratch/backend-erp/issues/05-migration-path.md`).
 * DUAL-PATH, exactly [com.kevin.legion.location.PlaceController]'s shape - every function checks
 * [backend] first:
 * - **Not configured**: **repointed onto the SAME `pantry_receipts`/`pantry_line_items` tables as
 *   of engine retirement step 2** - the engine cutover above is retired.
 *   [ensureLegacyReconciled] runs [EnginePantryRetirementCopy] once, first, so any receipt
 *   imported directly through the engine since cutover 2 is not silently lost the moment this read
 *   flips. **This file no longer touches [com.kevin.legion.engine.RecordStore] or
 *   `engineRecordDao()` at all** - the engine's Receipt/LineItem records are left exactly where
 *   they are (ticket 15: nothing is deleted until every aspect is repointed and soaked), just no
 *   longer read or written from here. **v44 (coordinator-authorised follow-up, same ticket):**
 *   [PantryReceipt] gained `subtotalCents`/`taxCents`/`otherChargesCents` (`MIGRATION_43_44`)
 *   specifically so this repoint would not recreate CLAUDE.md section 4 rule 7's 2026-08-26
 *   amendment (ticket 08) prospectively - the first version of this repoint left those three
 *   engine-only fields (see [com.kevin.legion.engine.pantry.PantryAspectSeeder]'s own doc comment,
 *   "the gate invariant is re-checkable post-hoc") with nowhere to land on the legacy entity, which
 *   would have silently discarded the gate's own inputs for every receipt an unconfigured install
 *   wrote from then on - the exact "new ingestion path" that amendment refuses to license. Fixed
 *   before shipping: `writeReceipt` (removed) now stamps them onto the receipt it inserts, and
 *   [EnginePantryRetirementCopy] carries them through for any receipt already sitting in the
 *   engine. `null` still means "not printed" (or, for a genuinely pre-v44 row, "predates this
 *   column"), never a fabricated zero - the arithmetic itself was never affected, only whether it
 *   could be re-checked from storage after the fact.
 * - **Configured**: reads come from the Room [PantryReceipt]/[PantryLineItem] replica (cache-first,
 *   ticket 01 ruling 9); writes go straight to the server. **Two distinct write paths, kept apart
 *   on purpose:** a NEW receipt import always goes through `PantryBackend.commitReceipt` (removed), so
 *   CLAUDE.md §4's gate runs server-side exactly once - `importReceipt` (removed) never inserts a receipt
 *   directly when configured, because that would bypass the gate. (The one-time Supabase migration
 *   upload of receipts gated on-device was deleted in #514.) Room is written **only on a genuine server
 *   ACK**, never ahead of it, never on a failure - a failed write is reported as failed in words and
 *   leaves Room untouched (CLAUDE.md §7).
 *
 * **Receipt photos stay on this phone (#514).** Ticket 09 uploaded each photo to a Supabase Storage
 * bucket before the commit; that upload is deleted with the phone's Supabase client. Nothing read
 * the bucket back, it held no objects when #514 counted, and ADR 0089 retires receipt photos, so
 * the engine got no photo route. `importReceipt` (removed) therefore never deletes the local photo: it is the
 * only copy of the evidence (CLAUDE.md section 4 rule 8). The commit carries no `photo_object_path`.
 */
object PantryController {
    private fun db(context: Context) = CarDatabase.getDatabase(context)

    /** Test seam: settable from a unit test so a [PantryBackend] fake can be injected without a
     * real engine / network - same mechanism as
     * [com.kevin.legion.location.PlaceController.backendOverride]. Defaults to null, meaning
     * "resolve normally"; production code never sets this. */
    @Volatile
    internal var backendOverride: PantryBackend? = null

    /** The engine's pantry backend, or null when this device has no usable engine (#514: the
     * Supabase path is deleted) - the signal every function below branches on. Never performs
     * network I/O itself, and never waits on a session: it resolves inside a receipt-commit path
     * that must not block. */
    private fun backend(context: Context): PantryBackend? {
        backendOverride?.let { return it }
        return EngineBackends(context).pantryBackend()
    }

    private fun receiptDao(context: Context) = db(context).pantryReceiptDao()
    private fun lineItemDao(context: Context) = db(context).pantryLineItemDao()

    /** One-time reconcile gate for the unconfigured path (engine retirement step 2): before EVER
     * reading or writing `pantry_receipts`/`pantry_line_items` from an unconfigured branch, make
     * sure any engine-only receipt has already landed there. Cheap after the first call -
     * [EnginePantryRetirementCopy.copyIfNeeded] itself short-circuits on its own completion flag,
     * so this is a SharedPreferences read on every later call, not a repeat scan. Every unconfigured
     * function below calls this first so none of them can read the legacy tables before the copy
     * has run, regardless of call order - same shape as
     * [com.kevin.legion.location.PlaceController.ensureLegacyReconciled]. */
    private suspend fun ensureLegacyReconciled(context: Context) {
        EnginePantryRetirementCopy.copyIfNeeded(context)
    }

    /** Every receipt - the one place every receipt read below funnels through. **Configured**:
     * reads the Room replica, never the network - cache-first (ticket 01 ruling 9). **Unconfigured**:
     * `pantry_receipts` too, as of engine retirement step 2 - reconciled against the engine first
     * (see [ensureLegacyReconciled]) so nothing imported while engine-backed is silently dropped by
     * the repoint. Both branches now read the exact same query, matching
     * [com.kevin.legion.location.PlaceController.all]'s own convergence. */
    private suspend fun allReceipts(context: Context): List<PantryReceipt> {
        if (backend(context) == null) ensureLegacyReconciled(context)
        return receiptDao(context).getAll()
    }

    /** Every line item - same cache-first/legacy split as [allReceipts]. */
    private suspend fun allLineItems(context: Context): List<PantryLineItem> {
        if (backend(context) == null) ensureLegacyReconciled(context)
        return lineItemDao(context).getAll()
    }

    // ------------------------------------------------------------------------------------ reads

    suspend fun recentLineItems(context: Context, limit: Int = 20): List<PantryLineItem> {
        val receipts = allReceipts(context).associateBy { it.id }
        return allLineItems(context)
            .sortedByDescending { receipts[it.receiptId]?.purchaseDate ?: Long.MIN_VALUE }
            .take(limit)
    }

    /** [recentLineItems], each tagged with its own receipt's currency - see [PantryLineItemWithCurrency]'s doc comment. */
    suspend fun recentLineItemsWithCurrency(context: Context, limit: Int = 20): List<PantryLineItemWithCurrency> {
        val receipts = allReceipts(context).associateBy { it.id }
        return allLineItems(context)
            .sortedByDescending { receipts[it.receiptId]?.purchaseDate ?: Long.MIN_VALUE }
            .take(limit)
            .map { PantryLineItemWithCurrency(item = it, currency = receipts[it.receiptId]?.currency ?: LedgerCurrency.USD) }
    }

    /** Combines every currency into one bare cents figure - kept only for signature compatibility
     * (see [com.kevin.legion.data.local.PantryReceiptDao.totalSpendCents]'s own pre-cutover doc
     * comment: "left in place only because nothing besides this new query needs to change it, not
     * because it's still safe to call on its own"). Prefer [totalSpendCentsByCurrency]. */
    suspend fun totalSpendCents(context: Context): Long = allReceipts(context).sumOf { it.totalCents }

    /** Total grocery spend PER currency, never combined - see [com.kevin.legion.data.local.PantryReceiptDao.totalSpendCentsByCurrency]'s doc comment. */
    suspend fun totalSpendCentsByCurrency(context: Context): List<PantryCurrencyTotal> =
        allReceipts(context).groupBy { it.currency }.map { (currency, receipts) ->
            PantryCurrencyTotal(
                currency = currency,
                totalCents = receipts.sumOf { it.totalCents },
                // See PantryCurrencyTotal's own doc comment: this total is unverified as a whole
                // the moment ANY receipt behind it is (CLAUDE.md section 4 rule 7 condition 3).
                hasUnreconciled = receipts.any { it.unaccountedCents != null },
            )
        }

    /**
     * The [limitReceipts] most recent receipts, each paired with its own line
     * items - what ticket 09's pantry screen (resolution §2, TREATMENT B
     * SEGREGATED) groups by, one receipt per `ON THE RECEIPT` / `ESTIMATED,
     * NOT ON THE RECEIPT` pair.
     */
    suspend fun recentReceiptsWithItems(context: Context, limitReceipts: Int = 10): List<Pair<PantryReceipt, List<PantryLineItem>>> {
        val receipts = allReceipts(context).sortedByDescending { it.purchaseDate }.take(limitReceipts)
        val items = allLineItems(context).groupBy { it.receiptId }
        return receipts.map { receipt -> receipt to (items[receipt.id] ?: emptyList()) }
    }

    /**
     * Every receipt's date/total/currency (quant-viz ticket 07) - the SPEND panel's monthly bars
     * need the driver's whole ingestion history, not [recentReceiptsWithItems]'s capped list.
     */
    suspend fun allReceiptSummaries(context: Context): List<PantryReceiptSummary> =
        allReceipts(context).map { PantryReceiptSummary(purchaseDate = it.purchaseDate, totalCents = it.totalCents, currency = it.currency) }
}
