package com.kevin.legion.service.cascade

import android.content.Context
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.concurrent.atomic.AtomicInteger

/**
 * What the wait lines carry from one conversation to the next ([WaitLineState]): the rotation's
 * [index], waiting turns since the last time-of-day line ([sinceTod]), the last wait lines of each
 * window ([recent], [recentFlavour]), and the nights he spoke late ([lateNights], newest last, two
 * at most: what a late line's "again" stands on).
 */
internal data class WaitLineMemory(
    val index: Int = 0,
    val sinceTod: Int = WaitLinePools.TOD_EVERY,
    val recent: List<String> = emptyList(),
    val recentFlavour: List<String> = emptyList(),
    val lateNights: List<LocalDate> = emptyList(),
)

/**
 * One conversation's wait-line choices ([WaitLinePools] says which pools, [WaitFillers] which line),
 * carried to the next in [VoiceEngineSettings] as the last backchannel is. Every conversation is a new
 * [CascadeSession], and while this lived there each one opened on the same wait line (`spread(0, n)`
 * is 0) with a time-of-day line due on its first turn (#521 review r1). Read when the conversation
 * opens, written as each line is said.
 */
internal class WaitLineState(context: Context, private val clock: () -> LocalDateTime = LocalDateTime::now) {
    private val ctx = context.applicationContext
    private val opened = VoiceEngineSettings.waitLines(ctx)

    /** Settings > Assistant's switch for the time-of-day lines, read once a conversation. */
    private val todOn = VoiceEngineSettings.timeOfDayLines(ctx)
    private val index = AtomicInteger(opened.index)
    private val recent = RecentLines(WaitFillers.ROTATION, opened.recent)
    private val recentFlavour = RecentLines(WaitLinePools.FLAVOUR_ROTATION, opened.recentFlavour)

    @Volatile private var sinceTod = opened.sinceTod

    @Volatile private var lateNights = opened.lateNights

    /**
     * One wait line to choose: wait line number [said] of the turn (0: the first), his [words] so
     * far, whether a tool of the turn [toolStarted], and the lines said this turn ([saidThisTurn]).
     */
    data class Ask(val said: Int, val words: String?, val toolStarted: Boolean, val saidThisTurn: Set<String>)

    /** A turn of his ended: a late one goes on record, for the next night's "again". */
    fun heard() {
        val night = WaitLinePools.nightOf(clock()) ?: return
        if (lateNights.lastOrNull() == night) return
        lateNights = (lateNights + night).takeLast(KEEP_NIGHTS)
        save()
    }

    /**
     * The first pool with a line in hand ([inHand]) whose clip passes the length gate ([measure]),
     * and that line. Null: nothing fits.
     */
    suspend fun choose(
        ask: Ask,
        inHand: (String, Int) -> Boolean,
        measure: suspend (String, Int) -> Long,
    ): Pair<WaitLinePools.Choice, WaitFillers.Chosen>? {
        val now = clock()
        val tod = WaitLinePools.period(now.hour)
            .takeIf { ask.said == 0 && WaitLinePools.todDue(todOn, ask.words, sinceTod) }
        val again = WaitLinePools.againTonight(now, lateNights)
        val pools = WaitLinePools.pools(ask.said, WaitLinePools.kindOf(ask.words), ask.toolStarted, tod, again)
        for (pool in pools) {
            val chosen = WaitFillers.choose(
                window(pool),
                ask.saidThisTurn,
                index.getAndIncrement(),
                inHand,
                lines = pool.lines,
                measure = measure,
            ) ?: continue
            return pool to chosen
        }
        return null
    }

    /** A wait line is said: its window and, for a turn's first, the time-of-day count; all kept. */
    fun said(pool: WaitLinePools.Choice, line: String, waitSaid: Int) {
        window(pool).add(line)
        if (waitSaid == 0) sinceTod = if (pool.pool == WaitLinePools.Pool.TOD) 0 else sinceTod + 1
        save()
    }

    private fun window(pool: WaitLinePools.Choice) = if (pool.flavour) recentFlavour else recent

    private fun save() = VoiceEngineSettings.setWaitLines(
        ctx,
        WaitLineMemory(index.get(), sinceTod, recent.toList(), recentFlavour.toList(), lateNights),
    )

    private companion object {
        /** Tonight and the night before: enough for "again". */
        const val KEEP_NIGHTS = 2
    }
}
