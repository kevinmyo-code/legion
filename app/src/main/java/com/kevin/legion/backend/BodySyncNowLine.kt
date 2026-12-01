package com.kevin.legion.backend

import android.content.Context
import com.kevin.legion.backend.engine.guardingForeground

/**
 * #511: with no engine address and sign-in there is no other place body data syncs to, so the
 * line says what did NOT happen. Workouts, meals and sleep stay on this phone.
 */
internal const val BODY_NO_ENGINE =
    "Body: not synced. This phone has no engine address and sign-in, and the engine is the " +
        "only place workouts, meals and sleep sync to. They stay on this phone."

/**
 * Body's line in the debug Setup screen's SYNC NOW report: drain the outbox, backfill, then pull,
 * the order `MainActivity.onResume` uses. The engine is the only path (#511), so a null [backend]
 * (no usable engine) says what did NOT happen. Lives here, not in `EngineSyncNow`, which is at
 * detekt's function-count limit.
 */
internal suspend fun bodySyncNowLine(app: Context, backend: BodyBackend?): String {
    backend ?: return BODY_NO_ENGINE
    var failed: String? = null
    val line = guardingForeground(onFailure = { failed = it.message ?: "failed, with no message." }) {
        val drained = BodyOutboxDrain.drain(app, backend)
        val backfilled = BodyBackfill.run(app, backend)
        val pulled = BodySync.pull(app, backend)
        "Body: pulled ${pulled.inserted} new, ${pulled.updated} updated, " +
            "${pulled.tombstoned} removed; sent ${drained.succeeded} queued, " +
            "${drained.stillPending} still queued, ${drained.poisoned} stuck; " +
            "backfilled ${backfilled.pushed}" +
            if (backfilled.failed.isEmpty()) "." else ", ${backfilled.failed.size} failed."
    }
    return line ?: "Body: $failed"
}
