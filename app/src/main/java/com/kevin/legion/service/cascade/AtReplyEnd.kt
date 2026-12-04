package com.kevin.legion.service.cascade

/**
 * Work owed to the end of the reply now playing (review r2 L1). A self-interrupt verdict can turn
 * barge-in off while a reply plays on after a held fire ([BargeHold]): leaving call audio then
 * rebuilds the player, which would drop the rest of that reply unsaid. So that work runs at once when
 * no reply plays, and otherwise when the reply ends, drained or cut ([ended]).
 *
 * [playing] is the session's own "a reply is audible". [run] and [ended] come from the session's loop.
 */
internal class AtReplyEnd(private val playing: () -> Boolean) {
    private var owed: (() -> Unit)? = null

    /** [work] now when no reply plays; otherwise at [ended]. A later ask replaces one still owed. */
    fun run(work: () -> Unit) {
        val later = synchronized(this) {
            val p = playing()
            owed = if (p) work else null
            p
        }
        if (!later) work()
    }

    /** The reply ended, drained or cut: what was owed runs now, once. */
    fun ended() {
        val work = synchronized(this) { owed.also { owed = null } }
        work?.invoke()
    }
}
