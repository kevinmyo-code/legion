package com.kevin.legion.backend

/**
 * One line on a [RemoteReceipt] - a `public.receipt_line_items` row
 * (`supabase/migrations/20260825000300_aspect_ledger_pantry.sql`). The four `estimated*` fields
 * are exactly that - ESTIMATES a model guessed from the product name, never printed on the
 * receipt and never part of any reconciliation arithmetic (CLAUDE.md section 4 rule 5). Any
 * surface rendering one must say "estimate".
 */
data class RemoteReceiptLine(
    val name: String,
    val quantity: Double,
    val unitPriceCents: Long?,
    val totalPriceCents: Long,
    val estimatedCaloriesKcal: Double?,
    val estimatedProteinG: Double?,
    val estimatedCarbsG: Double?,
    val estimatedFatG: Double?,
)

/**
 * A `public.receipts` header plus its lines, as the engine reports them - the shape
 * [com.kevin.legion.backend.engine.DjangoPantryBackend] hands back, and the shape
 * [PantryReceiptsSync] copies into the Room replica ([com.kevin.legion.data.local.PantryReceiptDao]/
 * [com.kevin.legion.data.local.PantryLineItemDao]).
 *
 * [currency] is kept as the server's raw wire string ("SGD"/"USD") rather than
 * [com.kevin.legion.data.local.LedgerCurrency] deliberately - this package stays free of a
 * pantry-domain enum dependency, matching [RemotePlace]'s own posture; the caller maps it.
 * [createdAtMs] is the "as of" clock for the cache-first read path (ticket 01 ruling 9) - receipts
 * are immutable once gated (the `forbid_mutation_of_facts` trigger blocks UPDATE outright), so
 * there is no `updated_at` column to prefer over it, unlike [RemotePlace.updatedAtMs].
 * [originGuid] is the phase 4 migration-provenance column (`supabase/migrations/
 * 20260826000100_origin_guid.sql`) - null for anything committed after cutover through
 * removed commitReceipt, set only on a row the Supabase-era migration upload wrote. [PantryReceiptsSync]
 * reads it so a migrated receipt this phone already holds is not inserted twice.
 */
/**
 * [unaccountedCents] is `receipts.unaccounted_cents`
 * (`supabase/migrations/20260826000300_receipt_unaccounted.sql`) - null on every healthy row.
 * Non-null means this receipt charged more than its captured lines explain and could not be
 * re-verified (CLAUDE.md section 4 rule 7's 2026-08-26 amendment); [provenance] will read
 * `"UNRECONCILED"` on exactly those rows, by the server's own check constraint, so the two fields
 * always agree. **Never fold [unaccountedCents] into any anchor arithmetic** - it is the residual
 * the gate could not explain, not a fact to reconcile against. Every surface rendering a receipt
 * where this is non-null must say so in words (rule 7 condition 3).
 */
data class RemoteReceipt(
    val serverId: String,
    val store: String,
    val purchaseDateEpochMs: Long,
    val currency: String,
    val totalCents: Long,
    val createdAtMs: Long,
    val originGuid: String?,
    val provenance: String,
    val unaccountedCents: Long?,
    val lines: List<RemoteReceiptLine>,
)

/**
 * The Phase 4 pantry seam, mirroring [PlacesBackend]'s shape exactly (see that interface's own
 * doc comment for the reasoning - narrow, no [io.github.jan.supabase.SupabaseClient] in any
 * signature, every function returns [Result] rather than throwing). [com.kevin.legion.pantry.PantryController]
 * is the one production caller.
 *
 * **Read only since ADR 0089** (receipt photos retired): the commit and migration-upload write
 * paths were removed. The engine's gate still guards its own `receipts` tables; nothing on the
 * phone writes them.
 */
interface PantryBackend {
    /** Every gated receipt, header plus lines. No production caller since #514 (its caller was
     * `PantryReconcile`); [fetchChangedReceiptsSince] is the pull. */
    suspend fun fetchActiveReceipts(): Result<List<RemoteReceipt>>

    /**
     * live-sync ticket "pantry and ledger get a pull": every receipt (header plus lines) created
     * on or after [sinceMs] (`created_at >= sinceMs`, inclusive - same boundary-row re-fetch shape
     * every other `fetchChangedXSince` in this codebase has). **No tombstone semantics** - `receipts`
     * has no `deleted_at` column (the immutability trigger blocks UPDATE outright and blocks DELETE
     * except on an `UNRECONCILED` row a rule-7 supersession removes entirely), so
     * [PantryReceiptsSync.pull] is insert-if-absent only, same reasoning as
     * [LedgerBackend.fetchChangedTransactionsSince]'s own doc comment.
     * Defaults to an empty result - every fake/test [PantryBackend] implementation keeps compiling
     * without overriding this, same convention [FleetBackend.fetchChangedVehiclesSince] set.
     */
    suspend fun fetchChangedReceiptsSince(sinceMs: Long): Result<List<RemoteReceipt>> =
        Result.success(emptyList())
}
