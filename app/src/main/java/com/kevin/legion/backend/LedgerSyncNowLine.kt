package com.kevin.legion.backend

import android.content.Context
import com.kevin.legion.backend.engine.guardingForeground

/**
 * #513: with no engine address and sign-in there is no other place ledger data syncs to, so the
 * line says what did NOT happen. Categories, rules, budgets and category choices stay on this
 * phone; bank rows only ever arrive from the engine, so none are pulled.
 */
internal const val LEDGER_NO_ENGINE =
    "Money: not synced. This phone has no engine address and sign-in, and the engine is the " +
        "only place the ledger syncs to. Categories, rules, budgets and category choices stay " +
        "on this phone, and no bank rows are pulled."

/**
 * Money's line in the debug Setup screen's SYNC NOW report: queued category choices first, then
 * the engine mirror, the order `LedgerTransactionsSync.maybeAutoPull` uses. The engine is the only
 * path (#513), so a null [backend] (no usable engine) says what did NOT happen. Lives here, not in
 * `EngineSyncNow`, which is at detekt's function-count limit.
 *
 * The phone has no write path into `ledger_transactions` at all; the gate is the only writer.
 */
internal suspend fun ledgerSyncNowLine(app: Context, backend: LedgerBackend?): String {
    backend ?: return LEDGER_NO_ENGINE
    var failed: String? = null
    val line = guardingForeground(onFailure = { failed = it.message ?: "failed, with no message." }) {
        val drained = LedgerTransactionCategoryOutboxDrain.drain(app, backend)
        val r = LedgerTransactionsSync.runMirror(app, backend)
        val refused = r.unrecognizedProvenance.size
        val removed = when {
            // A refusal is the reason to say, since it is the one the person can act on.
            r.deletionsSkipped && refused > 0 -> "none removed"
            r.deletionsSkipped -> "none removed (the engine's list could not be confirmed complete)"
            else -> "${r.deleted} removed"
        }
        "Money: pulled ${r.inserted} new, ${r.categoriesFilled} categories from the engine, " +
            "$removed; ${r.rulesApplied} categorised by your rules on this phone; " +
            "sent ${drained.succeeded} category choices, ${drained.stillPending} still queued, " +
            "${drained.poisoned} stuck." +
            if (refused == 0) "" else " $refused bank rows need a newer app and were not stored. Update LEGION."
    }
    return line ?: "Money: $failed"
}
