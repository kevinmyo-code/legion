package com.kevin.legion.service.cascade

/**
 * One turn's filler slots: at most [FillerTiming.MAX_PER_TURN] fillers of every kind (#521 review r2).
 * A filler takes its slot when it is decided, before it is queued, so a wait line and a task line
 * deciding at once cannot both pass the check and make a fifth. A task line queued and then dropped
 * unheard gives its slot back; a slot from a turn that is over is not given back, so a late drop
 * never frees a slot in the next turn. [holding] counts the wait and task lines among them, which
 * space the next one ([FillerTiming.holdingAtMs]).
 */
internal class FillerSlots(private val max: Int = FillerTiming.MAX_PER_TURN) {
    /** A taken slot, tied to the turn it was taken in; [holding]: a wait or task line, not the acknowledgement. */
    class Slot(val turn: Int, val holding: Boolean)

    private var turn = 0
    private var taken = 0
    private var held = 0

    /** Fillers taken this turn. */
    val count: Int
        @Synchronized get() = taken

    /** Holding lines (wait and task lines) taken this turn. */
    val holding: Int
        @Synchronized get() = held

    /** His turn ended: a new turn, no slot taken. */
    @Synchronized
    fun newTurn() {
        turn++
        taken = 0
        held = 0
    }

    /** A slot for one more filler this turn, or null at the cap. The acknowledgement's is not [holding]. */
    @Synchronized
    fun take(holding: Boolean = true): Slot? = if (taken < max) {
        taken++
        if (holding) held++
        Slot(turn, holding)
    } else {
        null
    }

    /** [slot]'s filler never played: the slot is free again, if its turn is still this one. */
    @Synchronized
    fun giveBack(slot: Slot) {
        if (slot.turn != turn || taken == 0) return
        taken--
        if (slot.holding && held > 0) held--
    }
}
