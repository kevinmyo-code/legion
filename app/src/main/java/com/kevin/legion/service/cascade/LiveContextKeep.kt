package com.kevin.legion.service.cascade

import android.content.Context
import com.kevin.legion.ai.AriaBrain
import com.kevin.legion.location.LocationController
import com.kevin.legion.service.LiveLatency
import com.kevin.legion.vehicle.ObdBluetoothManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * The conversation's live context ([AriaBrain.buildLiveContext]: place by reverse geocode, the
 * continuity note and the last chats from the engine, the car notes) built AHEAD of the
 * conversation, so his first turn does not wait for it (2026-12-07: a 9:26 AM first turn spent about
 * 2 s of its 2.9 s "thinking" before round 1 was sent: [CascadeTimings.LIVE_CONTEXT_WAIT_MS]).
 *
 * Built on the same beats as the today snapshot ([TodaySnapshot]): app start, the screen coming on
 * or an unlock, the timer while the screen is on, and a wake word's onset. A conversation opening
 * with a copy that may be used (or one being built, [freshOrRunning]) takes it at once and still
 * builds its own in the background, which replaces it from the next turn: so a kept copy speaks for
 * one turn at most. Dropped when a conversation closes ([invalidate]), because that conversation is
 * the next one's last chat.
 *
 * May be used ([usable]) only while it is under [FRESH_MS] old, the car dongle is as connected as it
 * was (car context is injected only while the dongle is connected), and he has not moved more than
 * [MOVED_M] from where it was built. The clock note it carries is taken off by the session as always.
 */
internal object LiveContextKeep {
    data class Kept(
        val text: String,
        val builtAtMs: Long,
        val obd: Boolean,
        val lat: Double?,
        val lon: Double?,
    )

    /** Older than this, the next conversation builds its own and waits as before. */
    const val FRESH_MS = 5 * 60_000L

    /** A build this recent is not repeated (start, onset and unlock can all ask within seconds). */
    const val REFRESH_GAP_MS = 60_000L

    /** Moved further than this from where it was built: the place in it is wrong, not used. */
    const val MOVED_M = 1_000.0

    @Volatile private var latest: Kept? = null
    @Volatile private var lastStartAtMs = 0L
    @Volatile private var running: Deferred<Kept?>? = null

    /** Bumped by every [invalidate]: a build begun before it is never kept. */
    private val generation = AtomicLong(0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Pure: may [k] be used at [nowMs], with the dongle [obd] and his fix at [lat], [lon] (null: none)? */
    fun usable(k: Kept?, nowMs: Long, obd: Boolean, lat: Double?, lon: Double?): Boolean {
        if (k == null) return false
        val inTime = nowMs >= k.builtAtMs && nowMs - k.builtAtMs < FRESH_MS
        // A fix now and none then (or the other way): the place line differs, so it is not the same context.
        val samePlace = when {
            (k.lat == null) != (lat == null) -> false
            k.lat == null -> true
            else -> metres(k.lat, k.lon ?: 0.0, lat ?: 0.0, lon ?: 0.0) <= MOVED_M
        }
        return inTime && k.obd == obd && samePlace
    }

    /** The kept text if it may be used now, else null. */
    fun fresh(nowMs: Long = System.currentTimeMillis()): String? {
        val k = latest ?: return null
        val (lat, lon) = fix()
        return k.takeIf { usable(it, nowMs, ObdBluetoothManager.isConnected, lat, lon) }?.text
    }

    /** A build begun in generation [gen] is kept, unless a close dropped everything since. */
    internal fun offer(k: Kept, gen: Long) {
        if (generation.get() == gen) latest = k
    }

    /** A conversation closed: it is the next one's last chat, so no copy built before it is used. */
    fun invalidate() {
        generation.incrementAndGet()
        latest = null
        lastStartAtMs = 0L
    }

    /** Starts a background build unless one is running or ran in the last [REFRESH_GAP_MS]. Never throws. */
    fun refresh(context: Context, reason: String) {
        val now = System.currentTimeMillis()
        if (running?.isActive == true || now - lastStartAtMs < REFRESH_GAP_MS) return
        lastStartAtMs = now
        val ctx = context.applicationContext
        running = scope.async {
            val gen = generation.get()
            val t = System.currentTimeMillis()
            runCatching { build(AriaBrain.get(ctx)) }
                .onSuccess {
                    offer(it, gen)
                    val ms = System.currentTimeMillis() - t
                    LiveLatency.log(LiveLatency.TAG, "live_context_refresh_ms=$ms reason=$reason")
                }
                .onFailure {
                    if (it is CancellationException) throw it
                    val error = it.javaClass.simpleName
                    LiveLatency.log(LiveLatency.TAG, "live_context_refresh failed reason=$reason error=$error")
                }
                .getOrNull()
        }
    }

    /**
     * The kept text, waiting for a build already under way when there is none yet (a wake word's onset
     * starts one a second or so before the conversation opens): never slower than starting another.
     * Null when nothing is running or what it built may not be used. The caller bounds the wait.
     */
    @Suppress("TooGenericExceptionCaught", "SwallowedException", "ReturnCount") // a failed build is no kept copy
    suspend fun freshOrRunning(): String? {
        fresh()?.let { return it }
        val r = running?.takeIf { it.isActive } ?: return null
        try {
            r.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        return fresh()
    }

    /** Builds the live context now, with the dongle state and fix it was built for. */
    suspend fun build(brain: AriaBrain): Kept {
        val obd = ObdBluetoothManager.isConnected
        val (lat, lon) = fix()
        val text = brain.buildLiveContext()
        return Kept(text, System.currentTimeMillis(), obd, lat, lon)
    }

    private fun fix(): Pair<Double?, Double?> {
        val l = LocationController.state.value
        return l?.latitude to l?.longitude
    }

    /** Ground distance in metres, flat-earth: exact enough at the kilometre this is used for. */
    internal fun metres(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dy = Math.toRadians(lat2 - lat1)
        val dx = Math.toRadians(lon2 - lon1) * cos(Math.toRadians((lat1 + lat2) / 2))
        return EARTH_M * sqrt(dx * dx + dy * dy)
    }

    private const val EARTH_M = 6_371_000.0
}
