package com.kevin.legion.service.cascade

/**
 * Chained holding lines on a long wait (Kevin, 2026-11-20: another voice client "sometimes two or
 * more" fillers when the answer takes long; he wants that feel). If no answer audio has started
 * [FIRST_GAP_MS] after the backchannel ([Backchannel]) ended, one of these plays; if still nothing
 * [NEXT_GAP_MS] after that one ended, one more. A task line ([ToolFillers]) is a holding line too: the
 * next line of either kind waits [NEXT_GAP_MS] after it ([FillerTiming.holdingAtMs]). At most
 * [MAX_PER_TURN] fillers in a turn, all kinds counted. Every waiting turn, tool or no tool.
 *
 * Holding lines that promise nothing and claim nothing ("Still on it.", never "Almost done."), under
 * about a second, shipped in the APK, played by code from memory or not at all. [LINES] are the
 * neutral ones, two takes each like the backchannels; [WaitLinePools] says which pool a wait line
 * comes from (a time-of-day line, a long-wait line; #521). No line twice in one turn,
 * none of the last [ROTATION] wait lines.
 *
 * When not: the same rules as the backchannel ([Backchannel.decide]: not over Alfred's own audio, not
 * on a call, not in Quiet; Bluetooth too, his audio kept through the line), and the dead-air rule
 * ([DeadAir], 2026-11-21): never once the answer's AUDIO is in hand; after its first clip was asked
 * for, only a line that ends by that clip's expected audio. A line playing when the answer's audio is
 * in finishes if short, else is cut; the answer never plays over it. Pure.
 */
internal object WaitFillers {
    /** The first wait line: this long after the last filler ended (or his end of speech, with none). */
    // Kevin ruled on 2026-11-20 for 1.8 s, then every 2.5 s, at most 6 fillers a turn. From his phone log
    // that day (15 turns): a backchannel at 0.6 s, then 3 to 4 s of silence before the answer (median
    // 4.25 s); the old 3.5 s / 4 s / cap 3 left 10 of 15 turns with a gap over 2 s and one of 6.4 s. Replayed
    // on those turns, 1.8 s / 2.5 s / 6 leaves one gap over 2 s (2.5 s, on the 13.8 s turn) and 14 wait lines.
    // 2026-11-21: the acknowledgement now plays at end of turn ([FillerTiming]); 1.5 s after its end puts
    // the first wait line at about 2.0 s, so nothing doubles up in the first 2 s. 12-04 (#521): the cap is 4.
    // 2026-12-07 (Kevin): 2.5 s after it, about 3 s from eot, so only a really slow turn gets one.
    const val FIRST_GAP_MS = FillerTiming.FIRST_WAIT_GAP_MS

    /** Each further wait line: this long after the one before it ended. */
    const val NEXT_GAP_MS = FillerTiming.NEXT_WAIT_GAP_MS

    /** Fillers of every kind in one turn (backchannel, task line, wait lines): a hard cap. */
    const val MAX_PER_TURN = FillerTiming.MAX_PER_TURN

    /** No wait line again within this many wait lines. */
    const val ROTATION = 5

    /** Renders kept per line, as for the backchannels. */
    const val TAKES = 2

    /** A wait line's measured length must be inside this, or another line is tried. */
    const val MIN_CLIP_MS = 200L
    const val MAX_CLIP_MS = 1_300L

    /** The words live in `assets/fixed_clips/lines.json` (slot wait); `FixedLinesTest` pins this list to it. */
    val LINES = listOf(
        "Still on it.", "Still checking.", "One moment more.", "Bear with me.", "Working on it.",
        // #521 (Kevin 12-04: "it must never feel scripted"): five lines were a loop.
        "Hang on a second.", "Give me a moment.", "Bear with me a second.", "Just thinking.", "Hold on.",
    )

    /**
     * When the next wait line is due ([FillerTiming.holdingAtMs]): [FIRST_GAP_MS] after
     * [lastFillerEndAtMs] when no holding line was said yet, [NEXT_GAP_MS] after a wait line or a task
     * line ([holdingSaid] counts both). Null once [fillersSaid] reached [MAX_PER_TURN] or every line was said.
     */
    fun nextAtMs(lastFillerEndAtMs: Long, holdingSaid: Int, fillersSaid: Int): Long? {
        // Every wait line at most once a turn, and the hard cap on all fillers.
        if (fillersSaid >= MAX_PER_TURN || holdingSaid >= LINES.size) return null
        return FillerTiming.holdingAtMs(lastFillerEndAtMs, holdingSaid, task = false)
    }

    /**
     * A wait line may start now (checked under the play lock, review of 546cce67 F5): no filler is
     * playing ([fillerPlaying], a task line queued or running) and its gap from the last filler's END has
     * passed ([nextAtMs]).
     */
    fun dueNow(
        nowMs: Long,
        lastFillerEndAtMs: Long,
        holdingSaid: Int,
        fillersSaid: Int,
        fillerPlaying: Boolean,
    ): Boolean = !fillerPlaying && nextAtMs(lastFillerEndAtMs, holdingSaid, fillersSaid)?.let { nowMs >= it } == true

    fun clipFits(ms: Long): Boolean = ms in MIN_CLIP_MS..MAX_CLIP_MS

    /** A wait line that passed the length gate: line, take, measured length, lines that failed first. */
    data class Chosen(val line: String, val take: Int, val ms: Long, val rejected: Int)

    /**
     * The line of [lines] (a [WaitLinePools] pool, the neutral [LINES] by default) to say: none said
     * this turn ([saidThisTurn], the task line's words included), none in [recent] (falling back to
     * anything but the last), only what is in memory (a one-take line has take 0 only), and when its
     * clip fails the length gate another line. Null: nothing fits.
     */
    @Suppress("LongParameterList") // the pool is the one optional input; the rest are the session's
    suspend fun choose(
        recent: RecentLines,
        saidThisTurn: Set<String>,
        index: Int,
        inHand: (String, Int) -> Boolean,
        lines: List<String> = LINES,
        measure: suspend (String, Int) -> Long,
    ): Chosen? {
        val tried = mutableSetOf<String>()
        while (true) {
            val ready = lines.filter { line ->
                line !in saidThisTurn && line !in tried && (0 until TAKES).any { t -> inHand(line, t) }
            }
            // Not an echo of a line already said this turn, unless nothing else is left.
            val apart = ready.filterNot { line -> saidThisTurn.any { nearDuplicate(it, line) } }.ifEmpty { ready }
            val options = apart.filterNot { recent.contains(it) }.ifEmpty { apart.filter { it != recent.last() } }
            if (options.isEmpty()) return null
            val line = options[spread(index, options.size)]
            val takes = (0 until TAKES).filter { inHand(line, it) }
            val take = takes[Math.floorMod(index, takes.size)]
            val ms = measure(line, take)
            if (clipFits(ms)) return Chosen(line, take, ms, tried.size)
            tried += line
        }
    }

    /**
     * Two lines that sound alike in one turn (review r1): the same first word ("Bear with me." then
     * "Bear with me a second."), or a longer word in common, its -ing or plural dropped ("Checking
     * your calendar." then "Still checking.", "Give me a moment." then "One moment more.").
     */
    fun nearDuplicate(a: String, b: String): Boolean = stems(a).any { it in stems(b) }

    private fun stems(line: String): Set<String> {
        val words = WORD.findAll(line.lowercase()).map { it.value }.toList()
        return words.filter { it.length >= STEM_MIN }.map { it.removeSuffix("ing").removeSuffix("s") }.toSet() +
            listOfNotNull(words.firstOrNull()?.let { "^$it" })
    }

    private val WORD = Regex("""[a-z']+""")
    private const val STEM_MIN = 5

    /**
     * [index] spread over [size] places (murmur3's finaliser): the pool's fixed order no longer decides
     * which line comes next. #521: `index mod size` settled into a loop that said 13 of 14 lines over
     * forty turns and never the 14th (`WaitLinePoolsTest`).
     */
    fun spread(index: Int, size: Int): Int {
        var h = index
        h = h xor (h ushr SHIFT_A)
        h *= MIX_1
        h = h xor (h ushr SHIFT_B)
        h *= MIX_2
        h = h xor (h ushr SHIFT_A)
        return Math.floorMod(h, size)
    }

    private const val SHIFT_A = 16
    private const val SHIFT_B = 13
    private const val MIX_1 = -0x7a143595 // 0x85ebca6b
    private const val MIX_2 = -0x3d4d51cb // 0xc2b2ae35

    /**
     * When each wait line would start in a turn whose answer audio is ready at [answerAtMs], each
     * line [clipMs] long, after [fillersBefore] fillers that ended at [lastFillerEndAtMs]. The same
     * rule the session runs ([nextAtMs]), as a timeline: what a test and a reader can check.
     */
    fun timeline(lastFillerEndAtMs: Long, fillersBefore: Int, answerAtMs: Long, clipMs: Long): List<Long> {
        val starts = mutableListOf<Long>()
        var at = nextAtMs(lastFillerEndAtMs, 0, fillersBefore)
        while (at != null && at < answerAtMs) {
            starts += at
            at = nextAtMs(at + clipMs, starts.size, fillersBefore + starts.size)
        }
        return starts
    }
}
