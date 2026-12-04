package com.kevin.legion.service.cascade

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
 *   remark on the hour, on him ("Late one again.") or on the assistant's own day ("Still waking up.").
 *   Never about his absence, a streak or his use of the app (CLAUDE.md sec 7, compulsion test (c);
 *   `FixedLinesTest` lints it). At most one waiting turn in [TOD_EVERY], never two running, and
 *   never on a quick reply.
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

    /** Every wait line, in lines.json's order: the `filler kind=wait` log names a line by its index here. */
    val ALL: List<String> = WaitFillers.LINES + LONG + KIND.values.flatten() + TOD.values.flatten()

    /** His words that make a turn plainly about one kind. Narrow: precision over recall. */
    private val KIND_WORDS: Map<String, Regex> = linkedMapOf(
        CALENDAR to Regex("""\b(calendar|schedule|appointments?|meetings?|agenda)\b"""),
        MONEY to Regex(
            """\b(money|spend|spent|spending|budget|balance|bank|savings|net worth|afford|paycheck|""" +
                """bills?|cash)\b""",
        ),
        WEB to Regex("""\b(search|look up|look it up|google|online|internet|the web|news|wikipedia)\b"""),
        CAR to Regex("""\b(car|cars|truck|oil change|tires?|tyres?|mileage|odometer|recalls?)\b"""),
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
        val w = words?.lowercase()?.trim() ?: return null
        if (quick(w)) return null
        return KIND_WORDS.filterValues { it.containsMatchIn(w) }.keys.singleOrNull()
    }

    /** The time of day at [hour] (0 to 23) on the phone's clock. */
    fun period(hour: Int): String = when {
        hour >= LATE_FROM || hour < MORNING_FROM -> LATE
        hour >= EVENING_FROM -> EVENING
        hour >= AFTERNOON_FROM -> AFTERNOON
        else -> MORNING
    }

    /**
     * A time-of-day line may be this turn's first wait line: the setting [on], not a quick reply, and
     * at least [TOD_EVERY] - 1 waiting turns with another first line since the last one ([sinceLast]).
     */
    fun todDue(on: Boolean, words: String?, sinceLast: Int): Boolean =
        on && !quick(words?.lowercase()?.trim().orEmpty()) && sinceLast >= TOD_EVERY - 1

    /**
     * The pools for wait line number [waitSaid] (0: the first), in order. [kind] from [kindOf];
     * [toolStarted]: a tool of this turn has started; [tod]: the time of day when [todDue], else null.
     */
    fun pools(waitSaid: Int, kind: String?, toolStarted: Boolean, tod: String?): List<Choice> =
        if (waitSaid > 0) {
            listOf(Choice(Pool.LATER, LONG + WaitFillers.LINES))
        } else {
            listOfNotNull(
                KIND[kind]?.takeIf { !toolStarted }?.let { Choice(Pool.KIND, it) },
                TOD[tod]?.let { Choice(Pool.TOD, it) },
                Choice(Pool.NEUTRAL, WaitFillers.LINES),
            )
        }

    private fun quick(words: String): Boolean = words.split(SPACE).count { it.isNotBlank() } < MIN_WORDS
}
