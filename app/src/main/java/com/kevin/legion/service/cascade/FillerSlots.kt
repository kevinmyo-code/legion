package com.kevin.legion.service.cascade

/**
 * One turn's filler slots: at most [FillerTiming.MAX_PER_TURN] fillers of every kind (#521 review r2).
 * A filler takes its slot when it is decided, before it is queued, so a wait line and a task line
 * deciding at once cannot both pass the check and make a fifth. A task line queued and then dropped
 * unheard gives its slot back; a slot from a turn that is over is not given back, so a late drop
 * never frees a slot in the next turn.
 */
internal class FillerSlots(private val max: Int = FillerTiming.MAX_PER_TURN) {
    /** A taken slot, tied to the turn it was taken in. */
    @JvmInline
    value class Slot(val turn: Int)

    private var turn = 0
    private var taken = 0

    /** Fillers taken this turn. */
    val count: Int
        @Synchronized get() = taken

    /** His turn ended: a new turn, no slot taken. */
    @Synchronized
    fun newTurn() {
        turn++
        taken = 0
    }

    /** A slot for one more filler this turn, or null at the cap. */
    @Synchronized
    fun take(): Slot? = if (taken < max) Slot(turn).also { taken++ } else null

    /** [slot]'s filler never played: the slot is free again, if its turn is still this one. */
    @Synchronized
    fun giveBack(slot: Slot) {
        if (slot.turn == turn && taken > 0) taken--
    }
}
