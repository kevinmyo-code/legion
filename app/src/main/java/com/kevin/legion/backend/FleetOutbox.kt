package com.kevin.legion.backend

import android.content.Context
import android.util.Log
import com.kevin.legion.backend.engine.EngineFailure
import com.kevin.legion.backend.engine.EngineHttpException
import com.kevin.legion.data.local.CarDatabase
import com.kevin.legion.data.local.OutboxEntry
import com.kevin.legion.data.local.OutboxOperation
import com.kevin.legion.data.local.OutboxTarget
import com.kevin.legion.vehicle.FleetEngineStore

/** The car was changed with no usable engine (no address or sign-in), so nothing was sent. */
class FleetNoEngineException : Exception(
    "This phone has no engine address and sign-in, so the car change was not sent.",
)

/**
 * #556: the outbox for a car added or edited while the engine could not be reached, in the same
 * `sync_outbox` table the other aspects use (no schema change: [OutboxEntry.targetTable] is TEXT).
 *
 * **The entry is a marker, not a snapshot.** [OutboxEntry.payload] is the car's local `obdMac`
 * and nothing else. The engine's `PUT fleet/vehicles/<guid>/` is whole-row, so replaying an old
 * snapshot would overwrite a newer edit; the drain instead re-reads the Room row and sends what it
 * holds NOW ([FleetEngineStore.pushVehicle]). A second change to a car already queued is the same
 * marker, so it is deduped rather than stacked.
 *
 * **Which failures queue.** Only the ones a later try can fix: no engine configured, unreachable,
 * a dead token, a 5xx. A 4xx refusal (the engine said no, in words) is never queued: a retry
 * would be refused the same way, and the line below must not call a refused change "waiting".
 *
 * **Retry bound.** [FleetOutboxDrain] never counts a transient failure against
 * [EventsOutboxDrain.MAX_ATTEMPTS]: a week of the engine being down must not strand a car (the
 * shared template poisons after five opens, which would defeat the point here). A failure that is
 * NOT transient at drain time poisons the entry at once, so it stops retrying and stops being
 * reported as waiting.
 */
object FleetOutbox {
    /** True when a later attempt could succeed where this one failed. */
    internal fun isTransient(e: Throwable): Boolean = when (e) {
        is FleetNoEngineException -> true
        is EngineHttpException -> when (val f = e.failure) {
            is EngineFailure.Unreachable, is EngineFailure.Unauthorized -> true
            is EngineFailure.Refused -> f.status >= SERVER_ERROR
            is EngineFailure.Malformed -> false
        }
        else -> true
    }

    /** Queue (or refresh) the marker for [mac]. One pending entry per car. */
    internal suspend fun enqueueVehicle(db: CarDatabase, mac: String, reason: String?) {
        val dao = db.outboxDao()
        val existing = dao.pendingForTable(OutboxTarget.FLEET_VEHICLES, Int.MAX_VALUE)
            .firstOrNull { it.payload == mac }
        if (existing != null) {
            dao.recordAttempt(existing.id, existing.attempts, reason)
            return
        }
        dao.insert(
            OutboxEntry(
                targetTable = OutboxTarget.FLEET_VEHICLES,
                operation = OutboxOperation.UPSERT,
                localId = 0,
                payload = mac,
                createdAt = System.currentTimeMillis(),
                attempts = 0,
                lastError = reason,
            ),
        )
    }

    /** A fresh send of [mac] just succeeded, so any marker for it is now stale. */
    internal suspend fun clearVehicle(db: CarDatabase, mac: String) {
        val dao = db.outboxDao()
        dao.pendingForTable(OutboxTarget.FLEET_VEHICLES, Int.MAX_VALUE)
            .filter { it.payload == mac }
            .forEach { dao.delete(it.id) }
    }

    /** Cars whose change is queued and still retryable (poisoned entries are not counted). */
    suspend fun waitingCount(context: Context): Int =
        CarDatabase.getDatabase(context).outboxDao()
            .pendingForTable(OutboxTarget.FLEET_VEHICLES, EventsOutboxDrain.MAX_ATTEMPTS).size

    /** Cars whose change the engine refused on a retry, so it stopped and will not be re-sent. */
    suspend fun stuckCount(context: Context): Int =
        CarDatabase.getDatabase(context).outboxDao().getAll()
            .count { it.targetTable == OutboxTarget.FLEET_VEHICLES && it.attempts >= EventsOutboxDrain.MAX_ATTEMPTS }

    /** What the Cars screen and the sync report say, in words; null when nothing is queued. */
    fun waitingLine(waiting: Int, stuck: Int): String? {
        val parts = buildList {
            if (waiting > 0) {
                add(
                    "${carsWord(waiting)} changed on this phone ${if (waiting == 1) "is" else "are"} " +
                        "waiting to sync to the engine. They are sent when it can be reached.",
                )
            }
            if (stuck > 0) {
                add("${carsWord(stuck)} the engine refused and will not be re-sent.")
            }
        }
        return parts.joinToString(" ").ifEmpty { null }
    }

    private fun carsWord(n: Int) = if (n == 1) "1 car" else "$n cars"

    private const val SERVER_ERROR = 500
}

/** Re-sends queued car changes. Run before the fleet pull so the pull sees the car it just created. */
object FleetOutboxDrain {
    data class DrainReport(val succeeded: Int, val stillWaiting: Int, val stuck: Int)

    suspend fun drain(context: Context): DrainReport {
        val db = CarDatabase.getDatabase(context)
        val dao = db.outboxDao()
        var succeeded = 0
        var waiting = 0
        var stuck = 0
        for (entry in dao.pendingForTable(OutboxTarget.FLEET_VEHICLES, EventsOutboxDrain.MAX_ATTEMPTS)) {
            val failure = FleetEngineStore.pushVehicle(context, entry.payload).exceptionOrNull()
            when {
                failure == null -> {
                    dao.delete(entry.id)
                    succeeded++
                }
                FleetOutbox.isTransient(failure) -> {
                    dao.recordAttempt(entry.id, entry.attempts, failure.message)
                    waiting++
                }
                else -> {
                    dao.recordAttempt(entry.id, EventsOutboxDrain.MAX_ATTEMPTS, failure.message)
                    stuck++
                }
            }
        }
        return DrainReport(succeeded, waiting, stuck)
    }

    private const val TAG = "FleetOutbox"

    /** `FleetSync.maybeAutoPull`'s hook. Never throws: a failed drain only means "still waiting". */
    @Suppress("TooGenericExceptionCaught") // a drain failure (Room, engine) must never reach the pull's caller
    suspend fun maybeDrain(context: Context) {
        try {
            val report = drain(context)
            if (report.succeeded + report.stillWaiting + report.stuck > 0) {
                Log.d(
                    TAG,
                    "fleet_outbox_drain succeeded=${report.succeeded} waiting=${report.stillWaiting} " +
                        "stuck=${report.stuck}",
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "fleet_outbox_drain_failed ${e.javaClass.simpleName}: ${e.message}", e)
        }
    }
}
