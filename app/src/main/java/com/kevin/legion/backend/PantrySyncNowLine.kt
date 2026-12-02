package com.kevin.legion.backend

import android.content.Context
import com.kevin.legion.backend.engine.guardingForeground

/**
 * #514: with no engine address and sign-in there is no other place grocery receipts sync to, so the
 * line says what did NOT happen.
 */
internal const val PANTRY_NO_ENGINE =
    "Pantry: not synced. This phone has no engine address and sign-in, and the engine is the " +
        "only place grocery receipts sync to. Receipts stay on this phone, and none are pulled."

/**
 * Pantry's line in the debug Setup screen's SYNC NOW report: the receipts pull, the one sync pantry
 * has (a receipt commit is synchronous, never queued). The engine is the only path (#514), so a
 * null [backend] (no usable engine) says what did NOT happen. Lives here, not in `EngineSyncNow`,
 * which is at detekt's function-count limit.
 */
internal suspend fun pantrySyncNowLine(app: Context, backend: PantryBackend?): String {
    backend ?: return PANTRY_NO_ENGINE
    var failed: String? = null
    val line = guardingForeground(onFailure = { failed = it.message ?: "failed, with no message." }) {
        val r = PantryReceiptsSync.pull(app, backend)
        val refused = r.unrecognizedProvenance.size
        "Pantry: pulled ${r.inserted} new receipts (${r.linesInserted} lines), " +
            "${r.alreadyPresent} already on this phone." +
            if (refused == 0) "" else " $refused receipts need a newer app and were not stored. Update LEGION."
    }
    return line ?: "Pantry: $failed"
}
