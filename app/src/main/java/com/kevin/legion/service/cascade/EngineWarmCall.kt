package com.kevin.legion.service.cascade

import android.content.Context
import com.kevin.legion.backend.engine.EngineConfig
import com.kevin.legion.backend.engine.EngineHttp
import com.kevin.legion.service.LiveLatency
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The warm call (issue 10, Kevin 2026-12-01): `HEAD /api/agents/warm`, sent the moment a
 * conversation opens (wake word, a tap on the voice button, a Call), so Cloud Run has an instance
 * up by the time he finishes his first sentence. Measured before this: instance ready p50 12 s, so
 * the first turn after a quiet spell paid for a cold start.
 *
 * Fire-and-forget on its own scope: the open never waits on it, a failure is a log line and
 * nothing else (no notice, no state, no retry), and a phone with no engine address or token sends
 * nothing. At most one call per [MIN_GAP_MS]: a warm instance stays up for minutes, so a second
 * call inside a minute buys nothing, and a wake that fires twice (re-wake, a Call after a tap)
 * must not become two requests. The gap is counted from the attempt, not the answer: a failing
 * engine is not hit again on every wake.
 */
internal class EngineWarmCall(
    private val clock: () -> Long = System::currentTimeMillis,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private var lastAttemptAtMs = 0L

    /** Sends the call unless one went out inside [MIN_GAP_MS]. Null when nothing was sent. */
    fun fire(http: EngineHttp, reason: String): Job? {
        if (!http.isUsable() || !claim()) return null
        return scope.launch {
            // Why a blanket catch: this runs on its own scope with no exception handler, so anything
            // that escapes reaches the thread's uncaught handler and kills the app over a courtesy
            // request. EngineHttp catches only IOException by design. Cancellation is rethrown.
            val outcome = try {
                // The call timeout belongs to this request alone: the shared client keeps its own.
                // Longer than the ~12 s cold start, so ok=false means a failure, not a slow start.
                withTimeoutOrNull(CALL_TIMEOUT_MS) { http.head(PATH).isSuccess }?.toString() ?: "timeout"
            } catch (e: CancellationException) {
                throw e
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                // The class only: a message can carry the URL.
                "error:${e.javaClass.simpleName}"
            }
            LiveLatency.log(LiveLatency.TAG, "warm_call reason=$reason ok=$outcome")
        }
    }

    @Synchronized
    private fun claim(): Boolean {
        val now = clock()
        if (lastAttemptAtMs != 0L && now - lastAttemptAtMs < MIN_GAP_MS) return false
        lastAttemptAtMs = now
        return true
    }

    companion object {
        const val PATH = "/api/agents/warm"
        const val MIN_GAP_MS = 60_000L
        const val CALL_TIMEOUT_MS = 15_000L

        private val shared = EngineWarmCall()

        /** The session's one call site: a conversation is opening. Never throws, never waits. */
        fun atOpen(context: Context, reason: String) {
            runCatching { shared.fire(EngineHttp(EngineConfig(context.applicationContext)), reason) }
        }
    }
}
