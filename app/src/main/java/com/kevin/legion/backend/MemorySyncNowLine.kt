package com.kevin.legion.backend

import android.content.Context
import com.kevin.legion.backend.engine.guardingForeground

/**
 * #512: with no engine address and sign-in there is no other place the older memory rows sync to,
 * so the line says what did NOT happen. The rows, and any forget made meanwhile, wait on this phone.
 */
internal const val MEMORY_NO_ENGINE =
    "Memory: not synced. This phone has no engine address and sign-in, and the engine is the " +
        "only place its older memory rows and forgets sync to. They wait on this phone."

/**
 * Memory's line in the debug Setup screen's SYNC NOW report: drain the queued forgets, then
 * backfill the older rows and the audit trail, the order `MainActivity.onResume` uses. Nothing is
 * pulled: memory v2 reads its own engine list. Lives here, not in `EngineSyncNow`, which is at
 * detekt's function-count limit.
 */
internal suspend fun memorySyncNowLine(app: Context, backend: MemoryBackend?): String {
    backend ?: return MEMORY_NO_ENGINE
    var failed: String? = null
    val line = guardingForeground(onFailure = { failed = it.message ?: "failed, with no message." }) {
        val drained = MemoryOutboxDrain.drain(app, backend)
        val backfilled = MemoryBackfill.run(app, backend)
        "Memory: sent ${drained.succeeded} queued, ${drained.stillPending} still queued, " +
            "${drained.poisoned} stuck; backfilled ${backfilled.pushed}" +
            if (backfilled.failed.isEmpty()) "." else ", ${backfilled.failed.size} failed."
    }
    return line ?: "Memory: $failed"
}
