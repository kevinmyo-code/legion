package com.kevin.legion.backend.engine

import com.kevin.legion.backend.PantryBackend
import com.kevin.legion.backend.RemoteReceipt
import com.kevin.legion.backend.RemoteReceiptLine
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

private const val RECEIPTS_PATH = "/api/pantry/receipts/"
private const val LINE_ITEMS_PATH = "/api/pantry/line-items/"

/**
 * One `public.receipts` header as `server/api/pantry.py`'s `ReceiptSerializer` renders it, read off
 * `server/openapi.yaml`'s `Receipt` schema. Every field is `readOnly` in the contract: this is a
 * gated table and its viewset carries `get` and nothing else.
 *
 * [purchaseDate] is a bare DATE, converted at UTC midnight in both directions - the same convention
 * `SupabasePantryBackend`'s own row DTO uses, so a migrated row and a freshly-committed one land on
 * an identical clock whichever transport read them.
 */
@Serializable
private data class DjangoReceiptRow(
    val id: String,
    val store: String,
    @SerialName("purchase_date") val purchaseDate: String,
    val currency: String,
    @SerialName("total_cents") val totalCents: Long,
    @SerialName("created_at") val createdAt: String,
    @SerialName("origin_guid") val originGuid: String? = null,
    val provenance: String,
    @SerialName("unaccounted_cents") val unaccountedCents: Long? = null,
) {
    fun toRemote(lines: List<DjangoReceiptLineRow>) = RemoteReceipt(
        serverId = id,
        store = store,
        purchaseDateEpochMs = ledgerParseDate(purchaseDate),
        currency = currency,
        totalCents = totalCents,
        createdAtMs = ledgerParseTs(createdAt),
        originGuid = originGuid,
        provenance = provenance,
        unaccountedCents = unaccountedCents,
        lines = lines.map { it.toRemote() },
    )
}

/**
 * One `public.receipt_line_items` row.
 *
 * **[quantity] and the four `estimated_*` fields are STRINGS on the wire, and that is the server's
 * deliberate choice rather than an accident to work around.** `api/pantry.py`'s own module doc:
 * those five columns are bare `numeric` in Postgres, are rendered through DRF's `DecimalField`, and
 * `COERCE_DECIMAL_TO_STRING` leaves them as strings because *"a decimal rendered as a JSON number is
 * a decimal handed to a float parser, and these are the fields where '2 for the price of 3'
 * quantities live"*. They are declared `String` here and converted once, at the boundary, because
 * [RemoteReceiptLine] has carried `Double` since the Supabase transport and changing that would be a
 * change to the pantry domain rather than to this transport.
 *
 * The money columns are NOT among them - `unit_price_cents` and `total_price_cents` are `bigint`
 * server-side and JSON integers on the wire, and stay `Long` here (CLAUDE.md section 4 rule 3).
 *
 * The four `estimated_*` values are ESTIMATES a model guessed from the product name, never printed
 * on the receipt and never part of any reconciliation arithmetic (section 4 rule 5). Nothing here
 * rounds or re-derives them; any surface rendering one must say "estimate".
 */
@Serializable
private data class DjangoReceiptLineRow(
    val id: String,
    @SerialName("receipt_id") val receiptId: String,
    val name: String,
    val quantity: String,
    @SerialName("unit_price_cents") val unitPriceCents: Long? = null,
    @SerialName("total_price_cents") val totalPriceCents: Long,
    @SerialName("estimated_calories_kcal") val estimatedCaloriesKcal: String? = null,
    @SerialName("estimated_protein_g") val estimatedProteinG: String? = null,
    @SerialName("estimated_carbs_g") val estimatedCarbsG: String? = null,
    @SerialName("estimated_fat_g") val estimatedFatG: String? = null,
) {
    fun toRemote() = RemoteReceiptLine(
        name = name,
        quantity = quantity.toDouble(),
        unitPriceCents = unitPriceCents,
        totalPriceCents = totalPriceCents,
        estimatedCaloriesKcal = estimatedCaloriesKcal?.toDouble(),
        estimatedProteinG = estimatedProteinG?.toDouble(),
        estimatedCarbsG = estimatedCarbsG?.toDouble(),
        estimatedFatG = estimatedFatG?.toDouble(),
    )
}

/**
 * [PantryBackend] over the household Django engine - the phone's only pantry backend since #514
 * deleted `SupabasePantryBackend` (the history notes below compare against it).
 *
 * **Read only (ADR 0089, receipt photos retired).** `receipts` and `receipt_line_items` are
 * `GatedReadViewSet` tables: their detail routes carry `get` and nothing else. The commit call to
 * `POST /api/ingest/receipt` and the refused migration upload were removed with the capture path.
 */
class DjangoPantryBackend(private val http: EngineHttp) : PantryBackend {

    private val receipts = EngineSyncedTable(
        http = http,
        path = RECEIPTS_PATH,
        rowSerializer = DjangoReceiptRow.serializer(),
        idOf = { it.id },
    )

    private val lineItems = EngineSyncedTable(
        http = http,
        path = LINE_ITEMS_PATH,
        rowSerializer = DjangoReceiptLineRow.serializer(),
        idOf = { it.id },
    )

    /**
     * Every gated receipt, header plus lines.
     *
     * **`?since=` with no value rather than `?active=1`**, for the reason
     * [DjangoLedgerBackend]'s own class doc gives at length: `GatedReadViewSet` sets
     * `has_tombstones = False` because `receipts` has no `deleted_at` column, so there is no active
     * subset to narrow to and the unnarrowed feed already IS it.
     *
     * Two feeds and an in-memory join, the same shape `SupabasePantryBackend.fetchActiveReceipts`
     * uses - `/api/pantry/line-items/` is its own route and there is no nested representation to
     * ask for.
     */
    override suspend fun fetchActiveReceipts(): Result<List<RemoteReceipt>> =
        translatingEngineCall("load your grocery receipts") {
            joinReceipts(receipts.fetchChangedSince(null), lineItems.fetchChangedSince(null))
        }

    /**
     * See [PantryBackend.fetchChangedReceiptsSince]'s own doc comment for the contract.
     * `GatedReadViewSet.cursor_field` is `created_at`, so the engine's `?since=` filters the same
     * column `SupabasePantryBackend` filters with a `gte` - the two transports answer the same
     * question, not merely similar ones.
     *
     * **The LINE feed is deliberately unfiltered**, matching the Supabase implementation's own note:
     * a line item's `created_at` is its parent's, so filtering both would be redundant, and the
     * changed-receipts set is a handful of rows per pull either way.
     */
    override suspend fun fetchChangedReceiptsSince(sinceMs: Long): Result<List<RemoteReceipt>> =
        translatingEngineCall("load changed grocery receipts") {
            joinReceipts(
                receipts.fetchChangedSince(ledgerTs(sinceMs)),
                lineItems.fetchChangedSince(null),
            )
        }

    private fun joinReceipts(
        headers: List<DjangoReceiptRow>,
        lines: List<DjangoReceiptLineRow>,
    ): List<RemoteReceipt> {
        val byReceiptId = lines.groupBy { it.receiptId }
        return headers.map { it.toRemote(byReceiptId[it.id].orEmpty()) }
    }
}
