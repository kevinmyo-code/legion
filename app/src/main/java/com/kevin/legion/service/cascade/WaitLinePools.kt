package com.kevin.legion.service.cascade

import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Which wait lines a wait may draw on (#521, Kevin's picks 12-04: "it must never feel scripted").
 * [WaitFillers] times the wait lines and picks one from a pool; this says which pools, in order.
 *
 * The first pool with a clip in hand wins:
 * - **First wait line:** a time-of-day line when one is due ([todDue]); else a neutral line.
 * - **Later wait lines:** the long-wait lines and the neutral lines together.
 *
 * - **No wait line names his subject** (review r2). Two rounds of word lists guessed it from his
 *   words before any tool ran, and each was fooled ("what's a good playlist for my car" is not about
 *   the car). The lines that name a subject are [ToolFillers]' task lines, said once a tool started.
 * - **Time-of-day lines** (on by default, Kevin 12-04; Settings > Assistant turns them off) may
 *   remark on the hour, on him ("Up late, then.") or on the assistant's own day ("Still waking up.").
 *   Never about his absence, a streak or his use of the app (CLAUDE.md sec 7, compulsion test (c);
 *   `FixedLinesTest` lints it). At most one waiting turn in [TOD_EVERY], never two running, across
 *   conversations ([WaitLineState]), and never on a quick reply. A line that says "again" ([AGAIN])
 *   claims history, so it plays only when the history is on record: he spoke late the night before
 *   ([againTonight]).
 * - **Long-wait lines** admit the wait ("Slower than usual.") and promise nothing ("almost there"
 *   is not one of them). Kevin dropped the "Sorry" line (12-04).
 *
 * Every line here is in `assets/fixed_clips/lines.json` and shipped in the APK, one take each;
 * `FixedLinesTest` pins these lists to it. Pure.
 */
internal object WaitLinePools {
    const val MORNING = "morning"
    const val AFTERNOON = "afternoon"
    const val EVENING = "evening"
    const val LATE = "late"

    /** A time-of-day line at most one waiting turn in this many. */
    const val TOD_EVERY = 3

    /** Fewer words than this is a quick reply ("yes", "stop that"): no time-of-day line. */
    const val MIN_WORDS = 3

    /** No time-of-day line again within this many of them (a pool holds two or three). */
    const val FLAVOUR_ROTATION = 1

    // The hours each time of day starts, on the phone's own clock (lines.json's tod field).
    private const val MORNING_FROM = 5
    private const val AFTERNOON_FROM = 12
    private const val EVENING_FROM = 17
    private const val LATE_FROM = 22

    /** A later wait line on a long wait (slot long). */
    val LONG = listOf("This one needs a moment.", "Slower than usual.", "Taking a while.", "Still with you.")

    /** The first wait line at its time of day (slot tod). */
    val TOD: Map<String, List<String>> = linkedMapOf(
        MORNING to listOf("Morning brain.", "Still waking up."),
        AFTERNOON to listOf("Afternoon slump.", "Long day."),
        EVENING to listOf("Evening pace.", "No rush tonight."),
        LATE to listOf("Late one again.", "Slow at this hour.", "Up late, then."),
    )

    /** Time-of-day lines that claim he did it before: said only when [againTonight]. */
    val AGAIN: Set<String> = setOf("Late one again.")

    /** Every wait line, in lines.json's order: the `filler kind=wait` log names a line by its index here. */
    val ALL: List<String> = WaitFillers.LINES + LONG + TOD.values.flatten()

    private val SPACE = Regex("""\s+""")

    enum class Pool(val token: String) { TOD("tod"), NEUTRAL("neutral"), LATER("later") }

    /** A pool to try: which, and its lines. */
    data class Choice(val pool: Pool, val lines: List<String>) {
        /** Time-of-day lines rotate on their own window ([FLAVOUR_ROTATION]). */
        val flavour: Boolean get() = pool == Pool.TOD
    }

    /** The time of day at [hour] (0 to 23) on the phone's clock. */
    fun period(hour: Int): String = when {
        hour >= LATE_FROM || hour < MORNING_FROM -> LATE
        hour >= EVENING_FROM -> EVENING
        hour >= AFTERNOON_FROM -> AFTERNOON
        else -> MORNING
    }

    /** The night [now] is part of, named by its evening's date (01:00 is the night before); null if not late. */
    fun nightOf(now: LocalDateTime): LocalDate? =
        now.minusHours(MORNING_FROM.toLong()).toLocalDate().takeIf { period(now.hour) == LATE }

    /**
     * Whether a late line may say "again" at [now]: he spoke late the night before, on record in
     * [lateNights] (the nights he spoke late, newest last; [WaitLineState] keeps them).
     */
    fun againTonight(now: LocalDateTime, lateNights: List<LocalDate>): Boolean =
        nightOf(now)?.minusDays(1)?.let { it in lateNights } == true

    /**
     * A time-of-day line may be this turn's first wait line: the setting [on], not a quick reply, and
     * at least [TOD_EVERY] - 1 waiting turns with another first line since the last one ([sinceLast]).
     */
    fun todDue(on: Boolean, words: String?, sinceLast: Int): Boolean =
        on && !quick(words?.lowercase()?.trim().orEmpty()) && sinceLast >= TOD_EVERY - 1

    /**
     * The pools for wait line number [waitSaid] (0: the first), in order. [tod]: the time of day when
     * [todDue], else null; [again]: [againTonight], else no [AGAIN] line.
     */
    fun pools(waitSaid: Int, tod: String?, again: Boolean): List<Choice> =
        if (waitSaid > 0) {
            listOf(Choice(Pool.LATER, LONG + WaitFillers.LINES))
        } else {
            listOfNotNull(
                TOD[tod]?.filter { again || it !in AGAIN }?.let { Choice(Pool.TOD, it) },
                Choice(Pool.NEUTRAL, WaitFillers.LINES),
            )
        }

    private fun quick(words: String): Boolean = words.split(SPACE).count { it.isNotBlank() } < MIN_WORDS
}
