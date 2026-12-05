package com.kevin.legion.service.cascade

import com.kevin.legion.ai.CrisisDetector
import com.kevin.legion.service.TextToolExecutor
import com.kevin.legion.service.tools.LiveSurface
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Locale

/**
 * One read code runs before the model's first round ([RouterReads]): the rule that picked it, and the
 * call as the model would send it ([name] is the declared tool, `day` or `manage_checklist`).
 */
class RouterRead(val rule: String, val name: String, val args: JSONObject) {
    /** `day:read_calendar`, `manage_checklist:read`: the call's tool and action, for the log line. */
    val label: String get() = "$name:${args.optString("action")}"
}

/**
 * Router-run reads on the phone loop (ADR 0097): code runs the ONE read a spoken question plainly
 * asks for before the model's first round, and the loop puts it into the turn as the model's own
 * first call ([GeminiTextLoop.answer]'s `routed`), so a plain read question is answered in one round.
 *
 * The rule is an allow list, not the engine's word search (`router_reads.py`): a read runs only when
 * the whole sentence is one known question, followed by nothing or by one day the code resolves
 * exactly ([pick]). A missed read costs one model round; a wrong one is a wrong answer the model then
 * gives with confidence, so every doubtful sentence reads nothing. The sentences and what each reads
 * are data, `shared/router-reads/phrasings.txt`, run through [pick] here and through the engine's
 * router on the server, which marks the rows it still decides differently.
 *
 * The reads: today's or another day's calendar, "what's due", the reminders, the to-do list, the
 * grocery list (the phone's own rule), and the day follow-up "and tomorrow?" after a calendar read.
 * Not here: the engine's guard (`router_guard.py`; the phone loop keeps every tool), its code-said
 * answers, the time, and the money, fleet and body reads (they need an engine round trip).
 *
 * What may never be a router read (`RouterReadsTest` checks every rule's call): a write, a read of
 * outside text (ADR 0090), a relay (`ask_*`). No read runs ahead of crisis words.
 */
@Suppress("TooManyFunctions") // one function per kind of question, the day, and the turn's decision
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

    // ---- the words: whole sentences only (shared/router-reads/phrasings.txt) -----------------------
    private const val WHATS = """what(?:'s| is|s)"""
    private const val CAL = """(?:calendar|schedule|agenda)"""

    /** What follows a question form: group 1, the day said, when there is one. */
    private const val REST = """(?: (.+))?$"""

    /** A calendar question that may leave the day out (it then means today). Longest form first. */
    private val CALENDAR_ANY = Regex(
        "^(?:$WHATS on my $CAL|(?:is there|do i have) anything on my $CAL" +
            "|(?:can you )?(?:check|read me|read) my $CAL" +
            "|(?:$WHATS my|what does my) (?:day|schedule|calendar|agenda) look(?:ing)? like" +
            "|$WHATS my (?:schedule|agenda))" + REST,
    )

    /** A calendar question that must name its day ("what do I have" alone could be dinner or the pantry). */
    private val CALENDAR_DAY = Regex(
        "^(?:what do i have|what have i got(?: on)?|(?:any|what) (?:meetings|appointments|events)(?: do i have)?" +
            "|do i have any (?:meetings|appointments|events))" + REST,
    )

    /** "What's due": with no day, due today and overdue (the read's own reading). */
    private val DUE_ANY = Regex("^(?:$WHATS due|what do i have due|(?:is )?anything due)$REST")

    /** School work due: the day must be named (no day could mean this week as much as today). */
    private val DUE_DAY = Regex("""^(?:what homework is due|any (?:assignments|homework) due)""" + REST)

    /** Overdue work, and nothing after it. */
    private val OVERDUE = Regex("^(?:(?:is )?anything overdue|$WHATS overdue|what homework is overdue)$")

    /** A question form, and how it reads: as "what's due" ([due]), and whether the day may be left out. */
    private class Ask(val pattern: Regex, val due: Boolean, val dayOptional: Boolean)

    /** In this order: the first form that matches the whole sentence decides, and a no from it is final. */
    private val ASKS = listOf(
        Ask(OVERDUE, due = true, dayOptional = true),
        Ask(DUE_ANY, due = true, dayOptional = true),
        Ask(DUE_DAY, due = true, dayOptional = false),
        Ask(CALENDAR_ANY, due = false, dayOptional = true),
        Ask(CALENDAR_DAY, due = false, dayOptional = false),
    )

    private val LIST = Regex(
        """^(?:what reminders do i have|do i have any reminders|""" +
            """(?:what(?:'s| is| are)|read(?: me)?) (?:on )?my (?:reminders|to-?do list|to do list|todo list))$""",
    )

    /** The phone's own rule: the grocery list, asked for in so many words and nothing else. */
    private val GROCERIES = Regex(
        """^(?:what(?:'s| is| are)|read(?: me)?) (?:on )?(?:my|the|our) (?:grocery|groceries|shopping) list$""",
    )

    /** A list named in any other words (a day, a second clause, someone else's list): no read at all. */
    private val LIST_WORDS = Regex("""\b(?:list|lists|reminder|reminders|to-?do|todo)\b""")

    private val FOLLOW_UP = Regex("^(?:and|what about|how about)$REST")

    private val WEEKDAYS = listOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")
    private val TODAY_WORDS = setOf("today", "this morning", "this afternoon", "this evening")
    private val TOMORROW_WORDS =
        setOf("tomorrow", "tomorrow morning", "tomorrow afternoon", "tomorrow evening", "tomorrow night")
    private val DAY_LEAD = Regex("^(?:for|on) ")
    private val SPACES = Regex("""\s+""")
    private val END = Regex("""[?.!]+$""")

    /** Lower case, a curly apostrophe made straight, runs of space made one, end marks dropped. */
    private fun calm(text: String): String = text.lowercase(Locale.US).replace(RIGHT_QUOTE, '\'')
        .split(SPACES).filter { it.isNotEmpty() }.joinToString(" ").replace(END, "").trim()

    private fun calendar(rule: String, from: LocalDate, to: LocalDate) = RouterRead(
        rule, DAY, JSONObject().put("action", CALENDAR).put("from", from.toString()).put("to", to.toString()),
    )

    /** One day as the code resolves it, and the rule it reads under ([DAY_RULE] or [WINDOW_RULE]). */
    private class Window(val from: LocalDate, val to: LocalDate, val rule: String)

    /**
     * The one day [said] names, resolved exactly, or null: today (or a part of it), tonight, tomorrow
     * (or a part of it), this week (today and the six days after it), or a weekday that is not
     * today's (the next one). After midnight and before five, "tonight" and "tomorrow" may mean the
     * day already begun, so they resolve to nothing ([RelativeDay.saidDay] refuses "tonight" then too).
     */
    private fun window(said: String, today: LocalDate, at: LocalTime): Window? {
        val day = said.replaceFirst(DAY_LEAD, "")
        val smallHours = at.hour < SMALL_HOURS_END
        val weekday = WEEKDAYS.indexOf(day)
        val ahead = Math.floorMod(weekday - (today.dayOfWeek.value - 1), DAYS_IN_WEEK).toLong()
        val tomorrow = today.plusDays(1)
        return when {
            day in TODAY_WORDS -> Window(today, today, DAY_RULE)
            day == "tonight" && !smallHours -> Window(today, today, DAY_RULE)
            day in TOMORROW_WORDS && !smallHours -> Window(tomorrow, tomorrow, DAY_RULE)
            day == "this week" -> Window(today, today.plusDays(DAYS_AFTER_TODAY_IN_WEEK), WINDOW_RULE)
            weekday >= 0 && ahead > 0 -> today.plusDays(ahead).let { Window(it, it, WINDOW_RULE) }
            else -> null
        }
    }

    /** A calendar or due question ([ASKS]): the first whole-sentence form decides, with one day or none. */
    private fun asked(words: String, today: LocalDate, at: LocalTime): RouterRead? {
        val (ask, said) = ASKS.firstNotNullOfOrNull { ask ->
            ask.pattern.matchEntire(words)?.let { ask to it.groupValues.getOrNull(1).orEmpty() }
        } ?: return null
        val w = when {
            said.isNotEmpty() -> window(said, today, at)
            ask.dayOptional -> Window(today, today, DAY_RULE)
            else -> null
        }
        return w?.let { calendar(if (ask.due) DUE_RULE else it.rule, it.from, it.to) }
    }

    /** The reminders or the to-do list, asked for whole, with no day. */
    private fun lists(words: String): RouterRead? = when {
        !LIST.matches(words) -> null
        // Reminders are `manage_item read_list`, the to-do list the Todo checklist; each carries the other.
        "reminder" in words -> RouterRead("reminders", ITEMS, JSONObject().put("action", "read_list"))
        else -> RouterRead("todo", CHECKLIST, JSONObject().put("action", "read").put("list", "Todo"))
    }

    private fun groceries(words: String): RouterRead? = if (GROCERIES.matches(words)) {
        RouterRead("groceries", CHECKLIST, JSONObject().put("action", "read").put("list", "Groceries"))
    } else {
        null
    }

    /** "And tomorrow?", only after a turn of his whose one call was the calendar read ([previousReads]). */
    private fun followUp(words: String, today: LocalDate, at: LocalTime, previousReads: List<String>): RouterRead? {
        val said = FOLLOW_UP.matchEntire(words)?.groupValues?.getOrNull(1).orEmpty()
        if (previousReads != listOf(CALENDAR) || said.isEmpty()) return null
        return window(said, today, at)?.let { calendar(FOLLOW_UP_RULE, it.from, it.to) }
    }

    /**
     * The one read [heard] plainly asks for on [today] at [at] (his clock), or null. A read runs only
     * when the whole sentence is one known question, followed by nothing or by one day [window]
     * resolves; anything else left over (a name, a past tense, a number, a month, a holiday, another
     * domain's word, a second clause) means no read, and a list or due question that is not whole
     * reads nothing at all. [previousReads]: the calls his last turn made. Never a read for crisis words.
     */
    fun pick(
        heard: String,
        today: LocalDate,
        previousReads: List<String> = emptyList(),
        at: LocalTime = LocalTime.NOON,
    ): RouterRead? {
        if (CrisisDetector.detect(heard)) return null
        val words = calm(heard)
        val list = groceries(words) ?: lists(words)
        return when {
            list != null -> list
            LIST_WORDS.containsMatchIn(words) -> null
            else -> asked(words, today, at) ?: followUp(words, today, at, previousReads)
        }
    }

    /** The calendar read of [day] alone: what today's agenda block already holds. */
    private fun RouterRead.readsOnly(day: LocalDate): Boolean = name == DAY &&
        args.optString("action") == CALENDAR && args.optString("from") == "$day" && args.optString("to") == "$day"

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
        /** The day the model was told it is (the prompt's date); a read runs only on the turn's own day. */
        val promptDay: LocalDate,
        /** Today's agenda block rides in this turn, as read and in date: it already holds today's calendar. */
        val agendaToday: Boolean = false,
    )

    sealed interface Decision {
        data class Run(val read: RouterRead) : Decision
        data class Skip(val why: String) : Decision
    }

    /**
     * Whether code runs a read for this turn of his on the phone loop, and which. [now]: his clock as
     * his turn's stamp reads it. Not when the stamp's day is not the prompt's (just past midnight the
     * date fix still resolves "tomorrow" on the prompt's day), nor for a read of today's calendar
     * alone while today's agenda block is in the turn (the model answers from the block, as it is told).
     */
    fun decide(heard: String, now: LocalDateTime, previousReads: List<String>, gate: Gate): Decision {
        val today = now.toLocalDate()
        val read = pick(heard, today, previousReads, now.toLocalTime())
        return when {
            !gate.on -> Decision.Skip("off")
            read == null -> Decision.Skip("no_rule")
            today != gate.promptDay -> Decision.Skip("clock")
            gate.agendaToday && read.readsOnly(today) -> Decision.Skip("agenda")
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
            // The read is first in [toolsRan] only when it was put in the turn ([Outcome.seeded]).
            val after = if (outcome?.seeded == true) toolsRan.drop(1) else toolsRan
            "router_read rule=${decision.read.rule} read=${decision.read.label} ms=${outcome?.ms ?: -1} " +
                "ok=${outcome?.ok ?: false} seeded=${outcome?.seeded ?: false} refused=${outcome?.refused ?: false} " +
                "model_called=${after.ifEmpty { listOf("none") }.joinToString(",")}"
        }
    }

    private const val RIGHT_QUOTE = '’'
    private const val DAYS_IN_WEEK = 7
    private const val DAYS_AFTER_TODAY_IN_WEEK = 6L
    private const val SMALL_HOURS_END = 5
    private const val DAY_RULE = "day"
    private const val WINDOW_RULE = "window"
    private const val DUE_RULE = "due"
    private const val FOLLOW_UP_RULE = "follow_up"
}

/**
 * The phone loop's router state for one conversation: the calls of his last turn (for "and
 * tomorrow?" after a calendar read), and the latch a refused seeded request sets.
 */
internal class RouterTurns {
    /** The resolved calls of the turn being answered, in order. */
    private val ran = mutableListOf<String>()

    /** That turn was his and decided here; any other turn ([elsewhere]) arms no follow-up. */
    @Volatile private var his = false
    @Volatile private var latched = false

    /** [executor], with every call it runs noted (resolved) as this turn's. */
    fun watch(executor: TextToolExecutor) = TextToolExecutor { name, args, readThrough ->
        synchronized(ran) { ran += LiveSurface.resolve(name, args).name }
        executor.run(name, args, readThrough)
    }

    /** A turn of his starts on the phone loop: decided with his last turn's calls, if that turn was his. */
    fun decide(heard: String, now: LocalDateTime, gate: RouterReads.Gate): RouterReads.Decision {
        val previous = synchronized(ran) { (if (his) ran.toList() else emptyList()).also { ran.clear() } }
        his = true
        if (latched) return RouterReads.Decision.Skip("latched")
        return RouterReads.decide(heard, now, previous, gate)
    }

    /**
     * A turn the router did not decide: the engine's (its calls are not seen here), a prompt's, or a
     * check-in line. No "and tomorrow?" follows it.
     */
    fun elsewhere() {
        his = false
        synchronized(ran) { ran.clear() }
    }

    /**
     * The turn's read is done: a refused request latches the router off for the conversation, and a
     * read not put in the turn is not one of his turn's calls (the model's own calls still are).
     */
    fun settled(outcome: RouterReads.Outcome?) {
        if (outcome?.refused == true) latched = true
        if (outcome == null || outcome.seeded) return
        val read = LiveSurface.resolve(outcome.read.name, outcome.read.args).name
        synchronized(ran) { ran.remove(read) }
    }
}
