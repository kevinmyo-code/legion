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
 * holds NOW ([FleetEngineStore.pushVehicle]). One entry per car: a later change replaces it.
 *
 * **Every failure leaves a marker that says where the car stands**, kept in
 * [OutboxEntry.operation] and [OutboxEntry.lastError] (the reason, in words):
 * - waiting: no engine configured or unreachable. Never counted, so a week offline strands nothing.
 * - sign in: the token is dead. Never counted; the line repeats the engine's own "Sign in again".
 * - retrying: a 5xx, a malformed reply or a non-engine error. Counted, and after [EventsOutboxDrain.MAX_ATTEMPTS]
 *   tries the entry becomes gave-up, so the line says "couldn't sync" instead of "waiting" forever.
 * - refused: the engine said no (a 4xx). Stored at once at the attempt cap, so the drain skips it.
 * Refused and gave-up entries are stuck: not re-sent until the car is edited again, and that edit
 * REPLACES the stuck marker (a dead marker must never swallow a later change).
 *
 * **Back-off.** Only a DRAIN's failed try counts toward the cap, never a live edit's: five quick
 * edits during a 5xx blip are five changes, not five retries. A retrying marker is also spaced:
 * [OutboxEntry.createdAt] holds the time of the latest failure, and the drain skips the marker until
 * [BACKOFF_MS] times its counted tries have passed since then, however often the drain is called
 * (an app restart or the manual Sync Now included). The cap is therefore reached after at
 * least 5 + 10 + 15 + 20 = 50 minutes of retrying, not five back-to-back calls.
 *
 * **What this KDoc used to claim**, replaced in the #556 review: a 4xx was "never queued" (it is
 * now queued as a visible refused marker) and only a drain-time refusal could poison an entry
 * (now a live refusal does too, and a 5xx or non-engine error gives up after the cap). A malformed
 * reply used to be refused at once; it now retries with back-off, since the engine never said no.
 */
object FleetOutbox {
    /** What a failure means for the car's marker. */
    internal enum class Outcome { WAIT, SIGN_IN, RETRY, REFUSED }

    internal fun classify(e: Throwable): Outcome = when (e) {
        is FleetNoEngineException -> Outcome.WAIT
        is EngineHttpException -> when (val f = e.failure) {
            is EngineFailure.Unreachable -> Outcome.WAIT
            is EngineFailure.Unauthorized -> Outcome.SIGN_IN
            is EngineFailure.Refused -> if (f.status >= SERVER_ERROR) Outcome.RETRY else Outcome.REFUSED
            // The engine did not say no; its reply (or our request) was malformed, so a retry may work.
            is EngineFailure.Malformed -> Outcome.RETRY
        }
        else -> Outcome.RETRY
    }

    private const val SIGN_IN = "sign_in"
    private const val RETRYING = "retrying"
    private const val REFUSED = "refused"
    private const val GAVE_UP = "gave_up"

    private fun isStuck(e: OutboxEntry) = e.operation == REFUSED || e.operation == GAVE_UP

    /**
     * Record that sending [mac] just failed with [failure] and return the new entry. Replaces
     * whatever marker the car had, stuck or not, so the newest change is always the one retried.
     * [counted] is true only for a drain's retry: it alone moves a 5xx toward the give-up cap.
     */
    internal suspend fun recordFailure(
        db: CarDatabase,
        mac: String,
        failure: Throwable,
        counted: Boolean = false,
        now: Long = System.currentTimeMillis(),
    ): OutboxEntry {
        val dao = db.outboxDao()
        val prior = dao.pendingForTable(OutboxTarget.FLEET_VEHICLES, Int.MAX_VALUE).filter { it.payload == mac }
        // Counted tries carry over only from a marker still retrying, never from a stuck one.
        val priorAttempts = prior.firstOrNull { !isStuck(it) }?.attempts ?: 0
        val outcome = classify(failure)
        val attempts = when (outcome) {
            Outcome.REFUSED -> EventsOutboxDrain.MAX_ATTEMPTS
            Outcome.RETRY -> priorAttempts + if (counted) 1 else 0
            else -> priorAttempts
        }
        val state = when {
            outcome == Outcome.REFUSED -> REFUSED
            outcome == Outcome.RETRY && attempts >= EventsOutboxDrain.MAX_ATTEMPTS -> GAVE_UP
            outcome == Outcome.RETRY -> RETRYING
            outcome == Outcome.SIGN_IN -> SIGN_IN
            else -> OutboxOperation.UPSERT
        }
        prior.forEach { dao.delete(it.id) }
        val entry = OutboxEntry(
            targetTable = OutboxTarget.FLEET_VEHICLES,
            operation = state,
            localId = 0,
            payload = mac,
            createdAt = now, // the latest failure: the drain's back-off counts from it
            attempts = attempts,
            lastError = failure.message,
        )
        return entry.copy(id = dao.insert(entry))
    }

    /** False while a retrying marker is still backing off from its last failure. */
    internal fun isDue(e: OutboxEntry, now: Long): Boolean =
        e.operation != RETRYING || now >= e.createdAt + BACKOFF_MS * e.attempts

    /** A fresh send of [mac] just succeeded, so any marker for it is now stale. */
    internal suspend fun clearVehicle(db: CarDatabase, mac: String) {
        val dao = db.outboxDao()
        dao.pendingForTable(OutboxTarget.FLEET_VEHICLES, Int.MAX_VALUE)
            .filter { it.payload == mac }
            .forEach { dao.delete(it.id) }
    }

    /**
     * True when [mac] has a marker the drain will still send: the pull must not overwrite that car
     * (pending local wins until drained). A stuck marker does not hold the car back, or a refused
     * edit would freeze it against every later change from the engine.
     */
    internal suspend fun hasPendingEdit(db: CarDatabase, mac: String): Boolean =
        db.outboxDao().pendingForTable(OutboxTarget.FLEET_VEHICLES, EventsOutboxDrain.MAX_ATTEMPTS)
            .any { it.payload == mac }

    /** Markers for cars no longer in Room go: nothing is left to send, and they would show forever. */
    internal suspend fun pruneDeleted(db: CarDatabase) {
        val dao = db.outboxDao()
        dao.pendingForTable(OutboxTarget.FLEET_VEHICLES, Int.MAX_VALUE)
            .filter { db.vehicleDao().getByMac(it.payload) == null }
            .forEach { dao.delete(it.id) }
    }

    /** What the Cars screen says, in words; null when no car change is queued or stuck. */
    suspend fun statusLine(context: Context): String? {
        val db = CarDatabase.getDatabase(context)
        pruneDeleted(db)
        val entries = db.outboxDao().pendingForTable(OutboxTarget.FLEET_VEHICLES, Int.MAX_VALUE)
        val names = entries.associate { it.payload to (db.vehicleDao().getByMac(it.payload)?.name) }
        return describe(entries) { mac -> names[mac]?.ifBlank { null } ?: "a car" }
    }

    /** The words for [entries]; [nameOf] maps a marker's car id to what the person calls it. */
    internal fun describe(entries: List<OutboxEntry>, nameOf: (String) -> String): String? {
        val parts = buildList {
            val waiting = entries.count { it.operation == OutboxOperation.UPSERT || it.operation == RETRYING }
            if (waiting > 0) {
                add(
                    "${carsWord(waiting)} changed on this phone ${if (waiting == 1) "is" else "are"} " +
                        "waiting to sync to the engine. They are sent when it can be reached.",
                )
            }
            for (e in entries) {
                val name = nameOf(e.payload)
                val why = e.lastError?.trim()?.take(REASON_CHARS).orEmpty()
                when (e.operation) {
                    SIGN_IN -> add("$name is waiting to sync: $why")
                    REFUSED -> add("The engine refused the change to $name and it will not be re-sent: $why")
                    GAVE_UP -> add("Couldn't sync $name after ${e.attempts} tries: $why")
                }
            }
        }
        return parts.joinToString(" ").ifEmpty { null }
    }

    private fun carsWord(n: Int) = if (n == 1) "1 car" else "$n cars"

    private const val SERVER_ERROR = 500
    internal const val BACKOFF_MS = 5 * 60 * 1000L
    private const val REASON_CHARS = 160
}

/** Re-sends queued car changes. Run before the fleet pull so the pull sees the car it just created. */
object FleetOutboxDrain {
    /** [stuck] counts entries left refused or given up on, not only refusals. */
    data class DrainReport(val succeeded: Int, val stillWaiting: Int, val stuck: Int)

    suspend fun drain(context: Context, now: Long = System.currentTimeMillis()): DrainReport {
        val db = CarDatabase.getDatabase(context)
        val dao = db.outboxDao()
        FleetOutbox.pruneDeleted(db)
        var succeeded = 0
        var waiting = 0
        var stuck = 0
        for (entry in dao.pendingForTable(OutboxTarget.FLEET_VEHICLES, EventsOutboxDrain.MAX_ATTEMPTS)) {
            if (!FleetOutbox.isDue(entry, now)) {
                waiting++
                continue
            }
            val failure = FleetEngineStore.pushVehicle(context, entry.payload).exceptionOrNull()
            if (failure == null) {
                dao.delete(entry.id)
                succeeded++
            } else if (FleetOutbox.recordFailure(db, entry.payload, failure, counted = true, now = now).attempts >=
                EventsOutboxDrain.MAX_ATTEMPTS
            ) {
                stuck++
            } else {
                waiting++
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
