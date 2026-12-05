package com.kevin.legion.service.cascade

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/**
 * How one model round's calls run (12-04). Every call the model asked for in the round runs, and the
 * results come back together in the order it asked, so a request that changes several things costs
 * one round of calls, not one round each.
 *
 * - **Reads before the first write**: all at once. Nothing they do depends on another, and every one
 *   of them has finished, its read-through mark included, before the first write starts, so a write
 *   after a read of outside text is still refused (ADR 0090).
 * - **From the first write on**: one call at a time, in the model's order. Two adds to one list must
 *   not race for its next position, and a read after a write sees the write. Each call passes its own
 *   guards as before (the executor runs it). Cancelled between calls, a call already started finishes
 *   and is reported (the runner's own rule); the ones after it never start, so none of them is claimed.
 */
internal object RoundCalls {
    suspend fun <C, R> run(calls: List<C>, isWrite: (C) -> Boolean, one: suspend (C) -> R): List<R> {
        val firstWrite = calls.indexOfFirst(isWrite).let { if (it < 0) calls.size else it }
        val reads = coroutineScope { calls.take(firstWrite).map { async { one(it) } }.awaitAll() }
        return reads + calls.drop(firstWrite).map { call ->
            coroutineContext.ensureActive()
            one(call)
        }
    }
}
