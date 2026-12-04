package com.kevin.legion.service.cascade

import android.content.Context
import android.content.SharedPreferences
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
 * carried to the next in their own prefs file ([PREFS]). Every conversation is a new [CascadeSession],
 * and while this lived there each one opened on the same wait line (`spread(0, n)` is 0) with a
 * time-of-day line due on its first turn (#521 review r1). Read when the conversation opens, written
 * as each line is said.
 *
 * The file says when he spoke late, so it stays on the phone: `backup_rules.xml` and
 * `data_extraction_rules.xml` exclude it (review r2). With [persist] false (a test session, whose
 * turns are not his) nothing is read, kept or put on record.
 */
internal class WaitLineState(
    context: Context,
    private val persist: Boolean = true,
    private val clock: () -> LocalDateTime = LocalDateTime::now,
) {
    private val ctx = context.applicationContext
    private val opened = if (persist) load(ctx) else WaitLineMemory()

    /** Settings > Assistant's switch for the time-of-day lines, read once a conversation. */
    private val todOn = VoiceEngineSettings.timeOfDayLines(ctx)
    private val index = AtomicInteger(opened.index)
    private val recent = RecentLines(WaitFillers.ROTATION, opened.recent)
    private val recentFlavour = RecentLines(WaitLinePools.FLAVOUR_ROTATION, opened.recentFlavour)

    @Volatile private var sinceTod = opened.sinceTod

    @Volatile private var lateNights = opened.lateNights

    /**
     * One wait line to choose: wait line number [said] of the turn (0: the first), his [words] so
     * far, and the lines said this turn ([saidThisTurn]).
     */
    data class Ask(val said: Int, val words: String?, val saidThisTurn: Set<String>)

    /**
     * A turn of his ended with [words]: a late one goes on record, for the next night's "again". Nothing
     * for a turn with no words (a noise is not him up late, review r3), nothing with the time-of-day
     * lines off (no line would use it), and nothing in a test session.
     */
    fun heard(words: String) {
        val night = WaitLinePools.nightOf(clock())
            ?.takeIf { words.isNotBlank() && persist && todOn && lateNights.lastOrNull() != it } ?: return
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
        for (pool in WaitLinePools.pools(ask.said, tod, again)) {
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

    private fun save() {
        if (!persist) return
        prefs(ctx).edit()
            .putInt(KEY_INDEX, index.get())
            .putInt(KEY_SINCE_TOD, sinceTod)
            .putString(KEY_RECENT, recent.toList().joinToString("\n"))
            .putString(KEY_RECENT_FLAVOUR, recentFlavour.toList().joinToString("\n"))
            .putString(KEY_LATE_NIGHTS, lateNights.joinToString("\n"))
            .apply()
    }

    internal companion object {
        /** The prefs file, kept out of every backup. */
        const val PREFS = "wait_lines"

        /** Tonight and the night before: enough for "again". */
        private const val KEEP_NIGHTS = 2

        private const val KEY_INDEX = "index"
        private const val KEY_SINCE_TOD = "since_tod"
        private const val KEY_RECENT = "recent"
        private const val KEY_RECENT_FLAVOUR = "recent_flavour"
        private const val KEY_LATE_NIGHTS = "late_nights"

        /** Where a build of this branch before review r2 kept the same state: in a file that is backed up. */
        private const val OLD_PREFS = "voice_engine"
        private val OLD_KEYS =
            listOf("wait_index", "wait_since_tod", "wait_recent", "wait_recent_flavour", "late_nights")

        private fun prefs(ctx: Context): SharedPreferences = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        /** What the last conversation left, or a fresh install's defaults; the old keys are dropped. */
        private fun load(ctx: Context): WaitLineMemory {
            val old = ctx.getSharedPreferences(OLD_PREFS, Context.MODE_PRIVATE)
            if (OLD_KEYS.any(old::contains)) old.edit().also { e -> OLD_KEYS.forEach { e.remove(it) } }.apply()
            val p = prefs(ctx)
            return WaitLineMemory(
                index = p.getInt(KEY_INDEX, 0),
                sinceTod = p.getInt(KEY_SINCE_TOD, WaitLinePools.TOD_EVERY),
                recent = lines(p.getString(KEY_RECENT, null)),
                recentFlavour = lines(p.getString(KEY_RECENT_FLAVOUR, null)),
                lateNights = lines(p.getString(KEY_LATE_NIGHTS, null))
                    .mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() },
            )
        }

        private fun lines(stored: String?): List<String> = stored?.split('\n')?.filter { it.isNotBlank() }.orEmpty()
    }
}
