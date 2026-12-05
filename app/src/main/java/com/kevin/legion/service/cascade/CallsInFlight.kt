package com.kevin.legion.service.cascade

/**
 * The calls of one turn that are running right now, each with the moment it started (12-04 review,
 * B1). The task line is built from these when it is about to play, never from the round's first call:
 * in a round that runs its calls one at a time, the first can be refused or done while a later one is
 * still waiting, and "Sending the email." for a send the rules refused is a claim about a call that
 * never ran.
 *
 * A call is named only once it has itself run for [ToolFillers.FAST_DELAY_MS] (an engine call the
 * engine calls slow at once, [ToolFillers.KIND_SLOW]): a write refused by its guard ends within that,
 * so it is never named, even when it started just before the line was asked for. A call is added
 * here only once its guards let it run on the phone ([start]) and leaves the moment it returns
 * ([end]), so a refused or finished call is never in the set. Synchronized: calls start and end on
 * the tool runner's threads while the line is asked for on the session's loop.
 */
internal class CallsInFlight {
    private class Running(val id: Long, val call: ToolFillers.Call, val startedAtMs: Long)

    private val running = mutableListOf<Running>()
    private var seq = 0L

    /**
     * The set at one moment, read once: whether any call runs, and the line for the calls that may be
     * named ([plan], null: none yet, or none with a line).
     */
    data class Now(val running: Boolean, val plan: ToolFillers.Plan?)

    /** [call] starts running at [atMs]; the id [end] takes. */
    @Synchronized
    fun start(call: ToolFillers.Call, atMs: Long): Long {
        val id = ++seq
        running += Running(id, call, atMs)
        return id
    }

    /** The call [start] returned [id] for has returned. */
    @Synchronized
    fun end(id: Long) {
        running.removeAll { it.id == id }
    }

    /** An engine-run call named [name] has ended (the engine reports its end by name only). */
    @Synchronized
    fun endEngine(name: String) {
        running.firstOrNull { it.call.kind != null && it.call.name == name }?.let { running.remove(it) }
    }

    /** A call whose line is keyed [key] ([ToolFillers.keyOf]) is still running: its line is still true. */
    @Synchronized
    fun runs(key: String): Boolean = running.any { ToolFillers.keyOf(it.call.name, it.call.args) == key }

    @Synchronized
    fun now(nowMs: Long): Now {
        val named = running.filter {
            it.call.kind == ToolFillers.KIND_SLOW || nowMs - it.startedAtMs >= ToolFillers.FAST_DELAY_MS
        }
        return Now(running = running.isNotEmpty(), plan = ToolFillers.plan(named.map { it.call }))
    }
}
