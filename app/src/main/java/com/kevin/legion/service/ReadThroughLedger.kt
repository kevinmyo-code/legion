package com.kevin.legion.service

/**
 * ADR 0090's one-turn carry on the phone, as ONE state (#558): which of the person's turns read
 * outside text, whatever door read it (typed chat, the spoken cascade, Live, an engine relay) and
 * whatever door writes next. Before this, each door kept its own flag (a panel flag for a spoken read
 * in flight, an epoch, a typed carry) and every review found the next hole between two doors.
 *
 * **The turn number is the person's turn, shared by every door, and it advances only when a turn
 * is ANSWERED** ([answered]). So a turn that fails or is cut off has no successor number and its
 * carry stands (ADR 0090: a failed turn adds no answer), and two doors that overlap in time share a
 * number until one answers. A door takes [current] when its turn starts and hands that number back
 * to [mayWrite] and [answered]; [readOutside] marks whatever number is current when the read
 * happens, so a spoken read that starts and ends inside a typed turn lands on the typed turn's number.
 *
 * A write at turn `t` is refused when a read was recorded at `t` (same turn) or at `t - 1` (the
 * carry), or at a later number (an overlapping turn read: fail closed). The one exception is
 * ADR 0090's lift: a turn that refused, in its own read, a change the person's own words asked for
 * told them to ask again, so it does not carry. [mayWrite] takes only whether HIS words asked
 * ([WriteIntent]); a write the page or the model asked for never lifts.
 *
 * In process memory only: a process restart clears it, and with it the panel the text model reads
 * as history, so there is nothing left to repeat. Thread-safe: doors call from main and tool threads.
 */
class ReadThroughLedger {
    private var turn = 0L
    private var lastRead = NONE
    private var lifted = NONE

    /** The number of the person's turn now open: what a door takes when its turn starts. */
    @Synchronized
    fun current(): Long = turn

    /**
     * Outside text (a read-through tool, a web page behind a tool, the engine's own read, a spoken
     * opener's news) is about to reach the model. Marks the current turn; a later read in a turn
     * whose carry was lifted takes the lift back, since new outside text arrived after he was told.
     */
    @Synchronized
    fun readOutside() {
        lastRead = turn
        if (lifted == turn) lifted = NONE
    }

    /**
     * Whether a write may run in [turn]. When it may not, and [askedByPersonWords] and this turn's
     * own read is what refuses it, the turn's carry is lifted (the person was told to ask again).
     */
    @Synchronized
    fun mayWrite(turn: Long, askedByPersonWords: Boolean): Boolean {
        val blocked = blockedAt(turn)
        if (blocked && askedByPersonWords && lastRead == turn) lifted = turn
        return !blocked
    }

    /** True when only the turn BEFORE [turn] read (the carry), so refusal words can say which turn. */
    @Synchronized
    fun carriedInto(turn: Long): Boolean = lastRead != NONE && lastRead == turn - 1 && lifted != lastRead

    /** [turn] was answered: the next number opens. Never moves backwards, so overlapping doors add one. */
    @Synchronized
    fun answered(turn: Long) {
        this.turn = maxOf(this.turn, turn + 1)
    }

    /** Forgets everything. Tests only: nothing in the app clears the carry but an answered turn. */
    @Synchronized
    internal fun reset() {
        turn = 0L
        lastRead = NONE
        lifted = NONE
    }

    private fun blockedAt(turn: Long): Boolean =
        lastRead != NONE && (lastRead >= turn || (lastRead == turn - 1 && lifted != lastRead))

    companion object {
        private const val NONE = -1L

        /** The one ledger of the running app, shared by every door. */
        val shared = ReadThroughLedger()
    }
}
