package com.kevin.legion.backend

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/**
 * Coalesces a burst of [trigger] calls into AT MOST one in-flight [pull] execution plus, if more
 * triggers arrived while it was already running, exactly ONE more immediately after it finishes -
 * never a pull per trigger. This is the mechanism every Supabase Realtime binder needs (it began
 * as events', deleted in #508) because a single write on another device can fan out into
 * several `postgres_changes` events in quick succession (an upsert plus a skip-row insert, or
 * a batch import), and [EventsSync.pull] already fetches everything changed
 * since the last successful pull - a second call queued directly behind a
 * first one would see the exact same server state that first call is about to observe anyway, so
 * running it twice back-to-back would add cost with zero additional information.
 *
 * **Deliberately generic over [pull] and independent of any Realtime channel or Supabase client**
 * so this can be exercised in a plain unit test with no Robolectric, no network, and no real
 * `postgres_changes` flow - see `PullCoalescerTest`.
 */
internal class PullCoalescer(
    private val scope: CoroutineScope,
    private val pull: suspend () -> Unit,
) {
    private val mutex = Mutex()

    /** Set by a [trigger] that arrives while a pull is already running, telling that IN-FLIGHT
     *  run to loop once more after it finishes rather than this call starting a second, concurrent
     *  pull of its own. `@Volatile` because [tryLock] failing and this write can race a genuinely
     *  concurrent caller on a different thread; the loop below only ever reads it while holding
     *  the lock, so a plain volatile flag (not a second [Mutex]) is enough for correctness here. */
    @Volatile private var queuedAgain = false

    /** Fire-and-forget - launches at most one coroutine that actually calls [pull], regardless of
     *  how many times this is called while one is already in flight. */
    fun trigger() {
        scope.launch { runOnce() }
    }

    private suspend fun runOnce() {
        if (!mutex.tryLock()) {
            // Another runOnce() already holds the lock and is either inside pull() right now or
            // about to check queuedAgain and loop - either way, THAT call is what will honour this
            // trigger, not a second concurrent pull started here.
            queuedAgain = true
            return
        }
        try {
            do {
                queuedAgain = false
                pull()
            } while (queuedAgain)
        } finally {
            mutex.unlock()
        }
    }
}
