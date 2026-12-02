package com.kevin.legion.backend

import android.content.Context
import com.kevin.legion.backend.engine.guardingForeground

/**
 * #515: with no engine address and sign-in there is no other place the car side syncs to (the
 * Supabase fleet client is deleted), so the line says what did NOT happen. Cars, service history,
 * drives and OBD readings stay on this phone, and nothing is pulled. It does not say "queued":
 * fleet has no outbox, so a row written with no engine is not re-sent by any retry.
 */
internal const val FLEET_NO_ENGINE =
    "Fleet: not synced. This phone has no engine address and sign-in, and the engine is the " +
        "only place cars, service history, drives and OBD readings sync to. They stay on this " +
        "phone, and none are pulled."

/**
 * Fleet's line in the debug Setup screen's SYNC NOW report: the pull `MainActivity.onResume` runs
 * (vehicles first, then the nine child tables, then the windowed OBD samples). The engine is the
 * only path (#515), so a null [backend] (no usable engine) says what did NOT happen. Lives here,
 * not in `EngineSyncNow`, which is at detekt's function-count limit.
 */
internal suspend fun fleetSyncNowLine(app: Context, backend: FleetBackend?): String {
    backend ?: return FLEET_NO_ENGINE
    var failed: String? = null
    val line = guardingForeground(onFailure = { failed = it.message ?: "failed, with no message." }) {
        val r = FleetSync.pull(app, backend)
        val t = r.total
        "Fleet: pulled ${t.inserted} new, ${t.updated} updated, ${t.tombstoned} removed " +
            "(${r.vehiclesReconstructed} cars new to this phone); ${r.obdSamplesPulled} OBD readings " +
            "downloaded of ${r.obdSamplesServerTotal} on the engine."
    }
    return line ?: "Fleet: $failed"
}
