package com.kevin.legion.service.cascade

import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Which wait lines a wait may draw on (#521, Kevin's picks 12-04: "it must never feel scripted").
 * [WaitFillers] times the wait lines and picks one from a pool; this says which pools, in order.
 *
 * The first pool with a clip in hand wins:
 * - **First wait line:** a kind line when his words are plainly about one kind and no tool has
 *   started yet; else a time-of-day line when one is due ([todDue]); else a neutral line.
 * - **Later wait lines:** the long-wait lines and the neutral lines together.
 *
 * - **Kind lines** name his subject ("Calendar. Hold on.") and claim nothing: they play before any
 *   tool started, so no line says it is looking or checking (those are [ToolFillers]' task lines,
 *   said once a tool did start, and a started tool's own line says more, so a kind line then is not
 *   offered). The word lists are narrow on purpose: words that match two kinds, or fewer than
 *   [MIN_WORDS] words, get no kind line. A wrong subject is worse than a neutral line.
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
    const val CALENDAR = "calendar"
    const val MONEY = "money"
    const val WEB = "web"
    const val CAR = "car"

    const val MORNING = "morning"
    const val AFTERNOON = "afternoon"
    const val EVENING = "evening"
    const val LATE = "late"

    /** A time-of-day line at most one waiting turn in this many. */
    const val TOD_EVERY = 3

    /** Fewer words than this is a quick reply ("yes", "stop that"): no kind or time-of-day line. */
    const val MIN_WORDS = 3

    /** No kind or time-of-day line again within this many of them (a pool holds two to four). */
    const val FLAVOUR_ROTATION = 1

    // The hours each time of day starts, on the phone's own clock (lines.json's tod field).
    private const val MORNING_FROM = 5
    private const val AFTERNOON_FROM = 12
    private const val EVENING_FROM = 17
    private const val LATE_FROM = 22

    /** A later wait line on a long wait (slot long). */
    val LONG = listOf("This one needs a moment.", "Slower than usual.", "Taking a while.", "Still with you.")

    /** The first wait line on a turn plainly about one kind (slot kind). */
    val KIND: Map<String, List<String>> = linkedMapOf(
        CALENDAR to listOf("The week, one second.", "Calendar. Hold on.", "Your day, one moment."),
        MONEY to listOf("The numbers, hold on.", "Give me a second on that.", "Accounts. One moment."),
        WEB to listOf("Let me think about that one.", "Hold on, I'll need a moment."),
        CAR to listOf("One second on the car.", "Hang on, the car."),
    )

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
    val ALL: List<String> = WaitFillers.LINES + LONG + KIND.values.flatten() + TOD.values.flatten()

    /**
     * His words that make a turn plainly about one kind. Narrow: precision over recall. A phrase, not
     * a bare word: "call Bill", "spend the evening", "recall what she said" and "I'm in the car" are
     * not money or the car (review r1).
     */
    private val KIND_WORDS: Map<String, Regex> = linkedMapOf(
        CALENDAR to Regex("""\b(calendar|schedule|appointments?|meetings?|agenda)\b"""),
        MONEY to Regex(
            """\b(how much (did|do|have|has|will) (i|we) (spend|spent|owe|have left)|how much (money|cash)|""" +
                """(my|our|the) (budgets?|balances?|bank account|bank|savings|accounts|bills|spending|paycheck|""" +
                """finances)|net worth|can (i|we) afford|(spend|spent) on|""" +
                """(spend|spent|spending) (last|this) (week|month|year))\b""",
        ),
        WEB to Regex("""\b(search|look up|look it up|google|online|internet|the web|news|wikipedia)\b"""),
        CAR to Regex(
            """\b((my|our|the) (car|truck)'s|oil change|(tire|tyre) pressure|mileage|odometer|mpg|""" +
                """fuel economy|check engine|(car|truck) (recalls?|service|servicing|due|battery|insurance|""" +
                """registration)|recalls? (on|for) (my|our|the) (car|truck))\b""",
        ),
    )
    private val SPACE = Regex("""\s+""")

    enum class Pool(val token: String) { KIND("kind"), TOD("tod"), NEUTRAL("neutral"), LATER("later") }

    /** A pool to try: which, and its lines. */
    data class Choice(val pool: Pool, val lines: List<String>) {
        /** Kind and time-of-day lines rotate on their own window ([FLAVOUR_ROTATION]). */
        val flavour: Boolean get() = pool == Pool.KIND || pool == Pool.TOD
    }

    /** The kind his [words] are plainly about, or null when unsure (none, two, or a quick reply). */
    fun kindOf(words: String?): String? {
        // A curly apostrophe reads as a straight one ("the car's").
        val w = words?.lowercase()?.replace('\u2019', '\'')?.trim().orEmpty()
        return if (quick(w)) null else KIND_WORDS.filterValues { it.containsMatchIn(w) }.keys.singleOrNull()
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
     * The pools for wait line number [waitSaid] (0: the first), in order. [kind] from [kindOf];
     * [toolStarted]: a tool of this turn has started; [tod]: the time of day when [todDue], else null;
     * [again]: [againTonight], else no [AGAIN] line.
     */
    fun pools(waitSaid: Int, kind: String?, toolStarted: Boolean, tod: String?, again: Boolean): List<Choice> =
        if (waitSaid > 0) {
            listOf(Choice(Pool.LATER, LONG + WaitFillers.LINES))
        } else {
            listOfNotNull(
                KIND[kind]?.takeIf { !toolStarted }?.let { Choice(Pool.KIND, it) },
                TOD[tod]?.filter { again || it !in AGAIN }?.let { Choice(Pool.TOD, it) },
                Choice(Pool.NEUTRAL, WaitFillers.LINES),
            )
        }

    private fun quick(words: String): Boolean = words.split(SPACE).count { it.isNotBlank() } < MIN_WORDS
}
