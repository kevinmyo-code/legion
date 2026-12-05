package com.kevin.legion.service.cascade

import com.kevin.legion.ai.CrisisDetector
import com.kevin.legion.service.TextToolExecutor
import com.kevin.legion.service.tools.LiveSurface
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.Locale

/**
 * One read code runs before the model's first round ([RouterReads]): the rule that picked it, and the
 * call as the model would send it ([name] is the declared tool, `day` or `manage_checklist`).
 */
class RouterRead(val rule: String, val name: String, val args: JSONObject) {
    /** `day:read_calendar`, `manage_checklist:read`: the call's tool and action, for the log line. */
    val label: String get() = "$name:${args.optString("action")}"
}

/** A router rule: its call for these (calmed) words, or null when they do not plainly ask for its read. */
private typealias Rule = (words: String, today: LocalDate) -> RouterRead?

/**
 * Router-run reads on the phone loop (ADR 0097, ported from `server/agents/legion/router_reads.py`
 * and `router.py`): code runs the ONE read a spoken question plainly asks for before the model's
 * first round, and the loop puts it into the turn as the model's own first call
 * ([GeminiTextLoop.answer]'s `routed`), so a plain read question is answered in one model round.
 *
 * Ported as the engine has it, rule for rule: the day rules (the to-do list and reminders, "what's
 * due", a day, this week or a weekday, and the day follow-up "and tomorrow?" after a calendar read),
 * each only when the words name the day ([DAY_TERMS], the engine day spec's own `router.terms`), ask
 * to change nothing ([ACTS]) and name one window. One rule the engine has no table for: the grocery
 * list, asked in so many words (`manage_checklist read list=Groceries`).
 *
 * Not ported, on purpose: the engine's guard (`router_guard.py`). It sends a turn that also asks for
 * another tool to the generalist because a specialist could not serve it; the phone loop keeps every
 * tool, so the model still calls the other one. Nor the code-said answers (`read_words.py`, plan U6),
 * the time (plan U1), or the money, fleet and body reads (they need an engine round trip).
 *
 * What may never be a router read (`RouterReadsTest` checks every rule's call): a write, a read of
 * outside text (ADR 0090), a relay (`ask_*`). No read runs ahead of crisis words.
 */
@Suppress("TooManyFunctions") // the engine's table, one function per rule as it has them, and the turn's decision
object RouterReads {

    private const val DAY = "day"
    private const val CHECKLIST = "manage_checklist"
    private const val ITEMS = "manage_item"

    /** The previous turn's one read that lets "and tomorrow?" read the calendar ([pick]). */
    const val CALENDAR = "read_calendar"

    /**
     * Gemini's documented stand-in for the thought signature of a call it did not produce, on the
     * round's first call only (as `router.py` sets it). Probed 2026-12-04 on gemini-3.5-flash-lite
     * with search on and off: answered; the same call with none is an HTTP 400.
     */
    const val SIGNATURE = "skip_thought_signature_validator"

    // ---- the words (router_reads.py, same patterns) ----------------------------------------------
    private val ACTS = Regex(
        """\b(add|remind me|reminder to|set|cancel|delete|remove|move|mark|tick|put|create|log|""" +
            """reschedule|update|save|book|(change|schedule) (a|an|my|the|it|that|this))\b""",
    )
    private val ASKS_DAY = Regex(
        """\b(what do i have|what have i got|what('s| is) due|whats due|anything due|due today|""" +
            """due tomorrow|overdue|what('s| is) on|what('s| is) (my )?(calendar|schedule|agenda)|""" +
            """my (day|schedule|calendar|agenda))\b""",
    )
    private val TOMORROW = Regex("""\btomorrow\b""")
    private val TODAY = Regex("""\b(today|tonight)\b""")
    private val OTHER_DAY = Regex(
        """\b(yesterday|monday|tuesday|wednesday|thursday|friday|saturday|sunday|week|weekend|month|""" +
            """next|last|later)\b|\d""",
    )
    private val WEEKDAYS = listOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")
    private val ASKS_LIST = Regex(
        """^\W*(what reminders do i have|do i have any reminders|""" +
            """(what('s| is| are)|read( me)?) (on )?my (reminders|to-?do list|to do list|todo list))\W*$""",
    )
    private const val DUE_OPENERS =
        """what('s| is) due|whats due|what do i have due|(is )?anything (due|overdue)|what('s| is) overdue"""
    private const val SCHOOL_OPENERS = """what homework is (due|overdue)|any (assignments|homework) due"""
    private val ASKS_DUE = Regex("""^\W*($DUE_OPENERS|$SCHOOL_OPENERS)\b""")
    private val ASKS_WINDOW = Regex(ASKS_DAY.pattern + """|\b(any|what) (meetings|appointments|events)\b""")
    private val THIS_WEEK = Regex("""\bthis week\b""")
    private val WEEKDAY = Regex("""\b(${WEEKDAYS.joinToString("|")})\b""")
    private val NOT_A_WINDOW = Regex(
        """\b(yesterday|next|last|later|weekend|week|weeks|month|year|before|after|until|till|by)\b|\d""",
    )
    private val FOLLOW_UP_DAY = Regex(
        """^\W*(and|what about|how about)( for| on)? (today|tonight|tomorrow|this week|""" +
            WEEKDAYS.joinToString("|") + """)\W*$""",
    )

    /** The phone's own rule: the grocery list, asked for in so many words and nothing else. */
    private val ASKS_GROCERIES = Regex(
        """^\W*(what('s| is| are)|read( me)?) (on )?(my|the|our) (grocery|groceries|shopping) list\W*$""",
    )

    /**
     * The engine's day lexicon (`server/agents/specs/day.yaml` `router.terms`): a day rule runs only
     * when the words name the day, as the engine routes a turn to its day specialist only then.
     * "What's on TV tonight" holds "what's on" and is not a calendar ask.
     */
    private val DAY_TERMS = Regex(
        """\b(calendar|my schedule|today's schedule|agenda|appointment|appointments|meeting|meetings|""" +
            """reminder|reminders|remind me|what do i have|what's due|whats due|what is due|due today|""" +
            """due tomorrow|overdue|homework|assignment|assignments|deadline|deadlines|to-do|todo|""" +
            """checklist|event|events|grades)\b""",
    )

    private val SPACES = Regex("""\s+""")

    /** Lower case, a curly apostrophe made straight, runs of space made one. */
    private fun calm(text: String): String = text.lowercase(Locale.US).replace(RIGHT_QUOTE, '\'')
        .split(SPACES).filter { it.isNotEmpty() }.joinToString(" ")

    private fun calendar(rule: String, from: LocalDate, to: LocalDate) = RouterRead(
        rule, DAY, JSONObject().put("action", CALENDAR).put("from", from.toString()).put("to", to.toString()),
    )

    /** `_day`: today or tomorrow, and no other day said. */
    private fun day(words: String, today: LocalDate): RouterRead? {
        val asks = ASKS_DAY.containsMatchIn(words) && !ACTS.containsMatchIn(words)
        val tomorrow = TOMORROW.containsMatchIn(words)
        val oneDay = !OTHER_DAY.containsMatchIn(words) && !(tomorrow && TODAY.containsMatchIn(words))
        val d = if (tomorrow) today.plusDays(1) else today
        return if (asks && oneDay) calendar("day", d, d) else null
    }

    /**
     * `_window`: the one window [words] name: today (the default), tomorrow, this week (today and the
     * six days after it) or a weekday (the next one, today when it is today). Null for two of them, or
     * any other day ("next Friday", "the 3rd").
     */
    @Suppress("ReturnCount")
    private fun window(words: String, today: LocalDate): Pair<LocalDate, LocalDate>? {
        if (NOT_A_WINDOW.containsMatchIn(THIS_WEEK.replace(words, " "))) return null
        val found = mutableListOf<Pair<LocalDate, LocalDate>>()
        if (TODAY.containsMatchIn(words)) found += today to today
        if (TOMORROW.containsMatchIn(words)) found += today.plusDays(1) to today.plusDays(1)
        if (THIS_WEEK.containsMatchIn(words)) found += today to today.plusDays(DAYS_AFTER_TODAY_IN_WEEK)
        for (name in WEEKDAY.findAll(words).map { it.value }.toSet()) {
            val ahead = Math.floorMod(WEEKDAYS.indexOf(name) - (today.dayOfWeek.value - 1), DAYS_IN_WEEK)
            val d = today.plusDays(ahead.toLong())
            found += d to d
        }
        if (found.size > 1) return null
        return found.firstOrNull() ?: (today to today)
    }

    /** `_asked`: [pattern] plainly asks, nothing to change, one window; [weekly]: only this week or a weekday. */
    private fun asked(id: String, pattern: Regex, weekly: Boolean): Rule = { words, today ->
        val plain = pattern.containsMatchIn(words) && !ACTS.containsMatchIn(words)
        val named = !weekly || THIS_WEEK.containsMatchIn(words) || WEEKDAY.containsMatchIn(words)
        if (plain && named) window(words, today)?.let { (from, to) -> calendar(id, from, to) } else null
    }

    /** `_not_dated(_ASKS_LIST)`: the list, with no day in the words ("any reminders today" is the model's). */
    private fun lists(words: String): RouterRead? {
        val dated = TODAY.containsMatchIn(words) || TOMORROW.containsMatchIn(words) || OTHER_DAY.containsMatchIn(words)
        if (dated || !ASKS_LIST.containsMatchIn(words) || ACTS.containsMatchIn(words)) return null
        // The engine reads both with one tool. Here reminders are `manage_item read_list`, the to-do
        // list the Todo checklist; each result carries the other (`ListRouting`).
        return if ("reminder" in words) {
            RouterRead("reminders", ITEMS, JSONObject().put("action", "read_list"))
        } else {
            RouterRead("todo", CHECKLIST, JSONObject().put("action", "read").put("list", "Todo"))
        }
    }

    /** The engine's wide day table, in its order: the list before "what's due" before the day. */
    private val DAY_RULES: List<Rule> = listOf(
        { words, _ -> lists(words) },
        asked("due", ASKS_DUE, weekly = false),
        { words, today -> day(words, today) },
        asked("window", ASKS_WINDOW, weekly = true),
    )

    private fun groceries(words: String): RouterRead? =
        if (ASKS_GROCERIES.containsMatchIn(words) && !ACTS.containsMatchIn(words)) {
            RouterRead("groceries", CHECKLIST, JSONObject().put("action", "read").put("list", "Groceries"))
        } else {
            null
        }

    /** `follow_up_day`, only after a turn whose one read was the calendar ([previousReads]). */
    private fun followUp(words: String, today: LocalDate, previousReads: Set<String>): RouterRead? {
        if (previousReads != setOf(CALENDAR) || !FOLLOW_UP_DAY.containsMatchIn(words)) return null
        return window(words, today)?.let { (from, to) -> calendar("follow_up", from, to) }
    }

    /**
     * The one read [heard] plainly asks for, on [today] (the day the model was given), or null.
     * [previousReads]: the resolved tools the last turn of his ran. Never a read for crisis words.
     */
    fun pick(heard: String, today: LocalDate, previousReads: Set<String> = emptySet()): RouterRead? {
        if (CrisisDetector.detect(heard)) return null
        val words = calm(heard)
        return groceries(words) ?: if (DAY_TERMS.containsMatchIn(words)) {
            DAY_RULES.firstNotNullOfOrNull { it(words, today) }
        } else {
            followUp(words, today, previousReads)
        }
    }

    // ---- the turn's decision ----------------------------------------------------------------------

    /** What is true of this turn besides his words, for [decide]. */
    class Gate(
        /** The switch ([RouterReadSettings]). */
        val on: Boolean,
        /** His last turn asked him something (a write may wait on his yes): the engine's pending confirm. */
        val asked: Boolean,
        /** A speculative draft is this turn's answer: it already asked the model, so no read is put ahead. */
        val drafted: Boolean,
        /** The tool names this turn is sent; a read the turn was not sent cannot be its call. */
        val offered: Set<String>,
    )

    sealed interface Decision {
        data class Run(val read: RouterRead) : Decision
        data class Skip(val why: String) : Decision
    }

    /** Whether code runs a read for this turn of his on the phone loop, and which. */
    fun decide(heard: String, today: LocalDate, previousReads: Set<String>, gate: Gate): Decision {
        val read = pick(heard, today, previousReads)
        return when {
            !gate.on -> Decision.Skip("off")
            read == null -> Decision.Skip("no_rule")
            gate.asked -> Decision.Skip("asked")
            gate.drafted -> Decision.Skip("draft")
            read.name !in gate.offered -> Decision.Skip("not_offered")
            else -> Decision.Run(read)
        }
    }

    // ---- the read's outcome ----------------------------------------------------------------------

    /**
     * A read the model may be handed as its own first call: one that came back. A failed one, one
     * that timed out or threw, is not put in the turn: the model decides, as it does today.
     */
    fun cameBack(response: JSONObject): Boolean = response.optBoolean("success", !response.has("error"))

    /** The model turn that stands for the read: its call, with the stand-in signature and no id. */
    fun modelContent(read: RouterRead): JSONObject = JSONObject().put("role", "model").put(
        "parts",
        JSONArray().put(
            JSONObject()
                .put("functionCall", JSONObject().put("name", read.name).put("args", read.args))
                .put("thoughtSignature", SIGNATURE),
        ),
    )

    /** How the read went, for the turn's log line ([line]). */
    data class Outcome(
        val read: RouterRead,
        val ms: Long,
        val ok: Boolean,
        /** It was put into the turn as the model's first call. */
        val seeded: Boolean,
        /** Google refused the seeded request; the turn was asked again without it. */
        val refused: Boolean = false,
    )

    /**
     * The turn's one router line: which rule matched, the read it ran, its ms, and what the model
     * called after it ([toolsRan] is the turn's, the read first).
     */
    fun line(decision: Decision, outcome: Outcome?, toolsRan: List<String>): String = when (decision) {
        is Decision.Skip -> "router_read rule=none why=${decision.why}"
        is Decision.Run -> {
            val after = if (outcome != null) toolsRan.drop(1) else toolsRan
            "router_read rule=${decision.read.rule} read=${decision.read.label} ms=${outcome?.ms ?: -1} " +
                "ok=${outcome?.ok ?: false} seeded=${outcome?.seeded ?: false} refused=${outcome?.refused ?: false} " +
                "model_called=${after.ifEmpty { listOf("none") }.joinToString(",")}"
        }
    }

    private const val RIGHT_QUOTE = '’'
    private const val DAYS_IN_WEEK = 7
    private const val DAYS_AFTER_TODAY_IN_WEEK = 6L
}

/**
 * The phone loop's router state for one conversation: the tools his last turn ran (for "and
 * tomorrow?" after a calendar read), and the latch a refused seeded request sets.
 */
internal class RouterTurns {
    @Volatile private var previous: Set<String> = emptySet()
    private val current = mutableSetOf<String>()
    @Volatile private var latched = false

    /** [executor], with every call it runs noted (resolved) as this turn's. */
    fun watch(executor: TextToolExecutor) = TextToolExecutor { name, args, readThrough ->
        synchronized(current) { current += LiveSurface.resolve(name, args).name }
        executor.run(name, args, readThrough)
    }

    /** A turn of his starts on the phone loop: the last one's tools become [previous], and it is decided. */
    fun decide(heard: String, today: LocalDate, gate: RouterReads.Gate): RouterReads.Decision {
        previous = synchronized(current) { current.toSet().also { current.clear() } }
        if (latched) return RouterReads.Decision.Skip("latched")
        return RouterReads.decide(heard, today, previous, gate)
    }

    /**
     * A turn of his the phone loop did not answer (the engine did): its tools are not seen here, so
     * no "and tomorrow?" follows the turn before it.
     */
    fun elsewhere() {
        previous = emptySet()
        synchronized(current) { current.clear() }
    }

    /** Google refused a seeded request: no more router reads this conversation. */
    fun latch() {
        latched = true
    }
}
