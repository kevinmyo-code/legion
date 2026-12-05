package com.kevin.legion.service.cascade

import com.kevin.legion.ai.CrisisDetector
import com.kevin.legion.memory.MemoryScore
import com.kevin.legion.service.PurchaseToolbox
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
 * call as the model would send it ([name] is the declared tool: `day`, `manage_checklist`, `look_up`...).
 * [slot]: the name, item or subject his words gave the read, when its rule takes one. [found]: for a
 * read that searches his words, the result's field counting what it found ([RouterReads.found]).
 */
class RouterRead(
    val rule: String,
    val name: String,
    val args: JSONObject,
    val slot: String? = null,
    val found: String? = null,
) {
    /** `day:read_calendar`, `look_up:ask_money`: the call's tool and its action or domain, for the log line. */
    val label: String get() = "$name:${args.optString("action").ifEmpty { args.optString("domain") }}"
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
 * grocery list, a checklist by its name, the daily brief, what is remembered, when something was last
 * bought, the budget names, and the day follow-up "and tomorrow?" after a calendar read. Balances,
 * what is left in the budgets and a month's spend have no direct read on the phone: their read is the
 * money helper the model would ask (`look_up` `ask_money`), asked in his own words, to read only. A
 * list's name is one to three bare words ([slot]), and a list that does not exist fails its read; a
 * failed read is never put in the turn. An item or a subject is searched for, so it reads only when
 * it is one clean word ([word]): the one case where his words are the words the model's own call
 * would search. Any more and the model would search a cleaned-up subject his words need not find, so
 * nothing is read. Nor is a search that found nothing put in the turn ([found]): "no record" is never
 * the model's first round. A sentence that names the companion has a word left over, so it reads
 * nothing. Not here: the engine's guard
 * (`router_guard.py`), its code-said answers, the time.
 *
 * What may never be a router read (`RouterReadsTest` checks every rule's call): a write, mail, web
 * search or news, a helper outside [SPECIALISTS], the ID vault. The brief carries outside text, so its
 * read marks the turn read-through as the model's own call of it would. No read runs ahead of crisis
 * words.
 */
@Suppress("TooManyFunctions") // one function per kind of question, the day, and the turn's decision
object RouterReads {

    private const val DAY = "day"
    private const val CHECKLIST = "manage_checklist"
    private const val ITEMS = "manage_item"
    private const val MEMORY = "memory"
    private const val MONEY = "money"
    private const val LOOK_UP = "look_up"

    /**
     * The helpers a router read may ask, to read only ([specialist] refuses any other): the money
     * helper alone. Not the car's (its VIN lookup refreshes a stored row) nor the body's (its energy
     * estimate can store a proposal, ADR 0097), and never mail, the area or the engine.
     */
    val SPECIALISTS: Set<String> = setOf("ask_money")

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

    /**
     * A calendar question that must name its day ("what do I have" alone could be dinner or the pantry,
     * "am I free" alone could be now).
     */
    private val CALENDAR_DAY = Regex(
        "^(?:what do i have|what have i got(?: on)?|(?:any|what) (?:meetings|appointments|events)(?: do i have)?" +
            "|do i have any (?:meetings|appointments|events)|do i have anything(?: on)?|am i (?:free|busy))" + REST,
    )

    /** His week as a whole, and nothing after it: today and the six days after it, as "this week" reads. */
    private val CALENDAR_WEEK = Regex("^(?:$WHATS|what does) my week look(?:ing)? like$")

    /** "What's due": with no day, due today and overdue (the read's own reading). */
    private val DUE_ANY = Regex("^(?:$WHATS due|what do i have due|(?:is |do i have )?anything due)$REST")

    /** School work due: the day must be named (no day could mean this week as much as today). */
    private val DUE_DAY = Regex("""^(?:what homework is due|any (?:assignments|homework) due)""" + REST)

    /** Overdue work, and nothing after it. */
    private val OVERDUE = Regex("^(?:(?:is )?anything overdue|$WHATS overdue|what homework is overdue)$")

    /** A question form, and how it reads: as "what's due" ([due]), and the day a bare form means (null: none). */
    private class Ask(val pattern: Regex, val due: Boolean, val bare: String?)

    /** In this order: the first form that matches the whole sentence decides, and a no from it is final. */
    private val ASKS = listOf(
        Ask(OVERDUE, due = true, bare = TODAY),
        Ask(DUE_ANY, due = true, bare = TODAY),
        Ask(DUE_DAY, due = true, bare = null),
        Ask(CALENDAR_ANY, due = false, bare = TODAY),
        Ask(CALENDAR_DAY, due = false, bare = null),
        Ask(CALENDAR_WEEK, due = false, bare = THIS_WEEK),
    )

    // ---- the other reads: whole sentences, each with the one read it runs ---------------------------
    private const val ON_MY = """(?:what(?:'s| is| are)|read(?: me)?) (?:on )?"""
    private const val WE = """(?:i|we)"""
    private const val OURS = """(?:my|our)"""

    /** A whole sentence ([pattern]) and its read, given group 1 (the slot, or "") and his words as heard. */
    private class Plain(val pattern: Regex, val read: (slot: String, heard: String) -> RouterRead?)

    /** A helper's question, read only, in his own words: the call the model makes for these. */
    private fun specialist(rule: String, pattern: String, domain: String): Plain {
        require(domain in SPECIALISTS) { "$domain is not a helper a router read may ask" }
        return Plain(Regex("^(?:$pattern)$")) { _, heard ->
            // `ask_money` sits in `look_up` (LiveSurface).
            val args = JSONObject().put("domain", domain).put("question", heard.trim()).put("intent", "ask")
            RouterRead(rule, LOOK_UP, args)
        }
    }

    private fun checklist(rule: String, list: String, slot: String? = null) =
        RouterRead(rule, CHECKLIST, JSONObject().put("action", "read").put("list", list), slot)

    /** In this order: the first sentence that matches whole decides, and a no from it (a bad slot) is final. */
    private val PLAIN: List<Plain> = listOf(
        // Reminders are `manage_item read_list`, the to-do list the Todo checklist; each carries the other.
        Plain(Regex("^(?:what reminders do i have|do i have any reminders|${ON_MY}my reminders)$")) { _, _ ->
            RouterRead("reminders", ITEMS, JSONObject().put("action", "read_list"))
        },
        Plain(Regex("^${ON_MY}my (?:to-?do|to do|todo) list$")) { _, _ -> checklist("todo", "Todo") },
        // The phone's own rule: the grocery list, asked for in so many words and nothing else.
        Plain(
            Regex(
                "^(?:$ON_MY(?:my|the|our) (?:grocery|groceries|shopping) list" +
                    "|what groceries do $WE need|what do $WE need (?:from|at) the grocery store)$",
            ),
        ) { _, _ -> checklist("groceries", "Groceries") },
        // Any other checklist by its name: a name no list has fails the read, and nothing is put in the turn.
        Plain(Regex("^$ON_MY(?:my|the|our) (.+) (?:list|checklist)$")) { said, _ ->
            slot(said)?.let { checklist("list", it, it) }
        },
        // The daily brief, by name only; "what's the news" is a news read and never runs here. "A brief"
        // only after a form that asks for one: "what's a brief" asks what one is.
        Plain(
            Regex(
                "^(?:(?:(?:$WHATS|read) (?:my|the|today's)|(?:read me|give me|can i (?:get|have)) " +
                    "(?:my|the|today's|a)) (?:daily |morning )?(?:brief|briefing|sitrep)|brief me|sitrep)$",
            ),
        ) { _, _ -> RouterRead("brief", DAY, JSONObject().put("action", "get_sitrep")) },
        Plain(
            Regex("^(?:what do you (?:remember|know) about me|what do you remember|what(?:'s| is) in your memory)$"),
        ) { _, _ -> RouterRead("memories", MEMORY, JSONObject().put("action", "list")) },
        // One word, and the one word a recall scores: a pronoun or a two-letter name scores none and would
        // read the newest memories, a possessive scores another word.
        Plain(Regex("^what do you remember about (.+)$")) { said, _ ->
            word(said)?.takeIf { MemoryScore.terms(it) == listOf(it) }?.let {
                RouterRead("recall", MEMORY, JSONObject().put("action", "recall").put("query", it), it, "count")
            }
        },
        Plain(Regex("^(?:when did $WE last buy|when was the last time $WE bought) (.+)$")) { said, _ ->
            word(said)?.let {
                val args = JSONObject().put("action", "last_bought").put("item", it)
                RouterRead("last_bought", MONEY, args, it, PurchaseToolbox.MATCHES)
            }
        },
        Plain(Regex("^what budgets do $WE have$")) { _, _ ->
            RouterRead("budget_names", MONEY, JSONObject().put("action", "list_budget_categories"))
        },
        specialist(
            "balance",
            "$WHATS $OURS (?:bank |account |checking |savings )?balance|what are $OURS (?:bank |account )?balances" +
                "|how much money do $WE have|(?:how much (?:money )?(?:do $WE have |is )?|what do $WE have )in " +
                "(?:$OURS )?(?:checking|savings)(?: account)?",
            "ask_money",
        ),
        specialist(
            "left",
            "$WHATS left to spend(?: this month)?|how much do $WE have left to spend(?: this month)?",
            "ask_money",
        ),
        specialist(
            "spend",
            "(?:how much|what) (?:have $WE spent|did $WE spend)(?: this month| last month)" +
                "|$WHATS $OURS spending (?:this|last) month",
            "ask_money",
        ),
        specialist(
            "budget",
            "how(?:'s| is) $OURS budget|how are $OURS budgets|how am i doing on (?:my )?budgets?" +
                "|(?:$WHATS|how much is) left in $OURS budgets?|what do $WE have left in $OURS budgets?",
            "ask_money",
        ),
    )

    /** A list named in any other words (a day, a second clause, someone else's list): no read at all. */
    private val LIST_WORDS = Regex("""\b(?:list|lists|reminder|reminders|to-?do|todo)\b""")

    // Before [NOT_A_SLOT]: an object's values are set in the order they are written.
    private val WEEKDAYS = listOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")

    /** A slot word: letters, an apostrophe or a hyphen, nothing else. */
    private val SLOT_WORD = Regex("[a-z][a-z'-]*")

    /** A searched slot ([word]): letters only, nothing else. */
    private val CLEAN_WORD = Regex("[a-z]+")
    private val ARTICLE = Regex("^(?:a|an|the|some) ")

    /**
     * Words a slot never holds: a joint or a second clause, a pronoun or a vague thing, a time, a
     * change, another list's word, a filler said after the item ("again", "thanks"), and some of the
     * ID vault's words. That last part is spelling, not the vault's boundary: a recall reads only what
     * was remembered, and the vault is never a memory (ADR 0076).
     */
    private val NOT_A_SLOT = setOf(
        "and", "or", "also", "then", "but", "plus", "with", "without", "for", "from", "at", "to", "on", "in",
        "into", "of", "by", "about", "after", "before", "until", "since", "do", "it", "that", "this", "these",
        "those", "them", "they", "me", "you", "something", "anything", "everything", "nothing", "stuff",
        "thing", "things", "what", "when", "where", "why", "how", "which", "who", "today", "tonight",
        "tomorrow", "yesterday", "week", "month", "year", "morning", "evening", "night", "weekend", "last",
        "next", "ago", "add", "remove", "delete", "forget", "remember", "tick", "untick", "buy", "bought",
        "log", "set", "clear", "mark", "cancel", "put", "change", "update", "please", "list", "lists",
        "checklist", "to-do", "todo", "reminder", "reminders", "grocery", "groceries", "shopping",
        "passport", "ssn", "nric", "a-number", "password", "pin", "account", "number", "routing", "visa",
        "license", "licence", "social", "security", "again", "anyway", "anyways", "actually", "exactly",
        "thanks", "thank", "ever", "now", "just", "already", "yet", "lately", "recently", "ok", "okay",
        "too", "so", "if",
    ) + WEEKDAYS

    /** [said] as a slot (a leading article dropped), when it is one to three bare words and none of [NOT_A_SLOT]. */
    private fun slot(said: String): String? {
        val bare = said.replaceFirst(ARTICLE, "")
        val words = bare.split(' ')
        return bare.takeIf { words.size <= MAX_SLOT_WORDS && words.all { SLOT_WORD.matches(it) && it !in NOT_A_SLOT } }
    }

    /**
     * [said] as a searched slot (an item, a subject): one word of letters, a leading article dropped, and
     * none of [NOT_A_SLOT]. Only then is it what the model's own search would send.
     */
    private fun word(said: String): String? =
        said.replaceFirst(ARTICLE, "").takeIf { CLEAN_WORD.matches(it) && it !in NOT_A_SLOT }

    private val FOLLOW_UP = Regex("^(?:and|what about|how about)$REST")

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
            ask.bare != null -> window(ask.bare, today, at)
            else -> null
        }
        return w?.let { calendar(if (ask.due) DUE_RULE else it.rule, it.from, it.to) }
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
     * reads nothing at all. A sentence of [PLAIN] decides alone: its slot is [slot]'s or no read.
     * [previousReads]: the calls his last turn made. [companion]: the name he calls the companion
     * (`AssistantIdentity.name`); a sentence that says it reads nothing. Never a read for crisis words.
     */
    fun pick(
        heard: String,
        today: LocalDate,
        previousReads: List<String> = emptyList(),
        at: LocalTime = LocalTime.NOON,
        companion: String = "",
    ): RouterRead? {
        val words = calm(heard)
        if (CrisisDetector.detect(heard) || names(words, companion)) return null
        val plain = PLAIN.firstNotNullOfOrNull { p -> p.pattern.matchEntire(words)?.let { p to it } }
        return when {
            plain != null -> plain.first.read(plain.second.groupValues.getOrNull(1).orEmpty(), heard)
            LIST_WORDS.containsMatchIn(words) -> null
            else -> asked(words, today, at) ?: followUp(words, today, at, previousReads)
        }
    }

    /** [words] say [companion], whatever name he gave it, as words of their own: an address, not an item. */
    private fun names(words: String, companion: String): Boolean {
        val name = calm(companion)
        return name.isNotEmpty() && Regex("""\b${Regex.escape(name)}\b""").containsMatchIn(words)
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
     * [companion]: as [pick] takes it.
     */
    fun decide(
        heard: String,
        now: LocalDateTime,
        previousReads: List<String>,
        gate: Gate,
        companion: String = "",
    ): Decision {
        val today = now.toLocalDate()
        val read = pick(heard, today, previousReads, now.toLocalTime(), companion)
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

    /**
     * A read that searches his words ([RouterRead.found]) found something: its count is above zero. A
     * search that found nothing, or a result with no count, is not put in the turn: his words may carry
     * a word the item or the memory does not, and the model, as with no read, may search cleaner words.
     */
    fun found(read: RouterRead, response: JSONObject): Boolean =
        read.found == null || response.optInt(read.found, 0) > 0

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
        /** It came back ([cameBack]); a search that found nothing came back and was not put in the turn. */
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
    private const val MAX_SLOT_WORDS = 3
    private const val TODAY = "today"
    private const val THIS_WEEK = "this week"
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

    /** That turn's calendar read was skipped for today's agenda block, which answered it instead. */
    @Volatile private var agenda = false

    /** [executor], with every call it runs noted (resolved) as this turn's. */
    fun watch(executor: TextToolExecutor) = TextToolExecutor { name, args, readThrough ->
        synchronized(ran) { ran += LiveSurface.resolve(name, args).name }
        executor.run(name, args, readThrough)
    }

    /**
     * A turn of his starts on the phone loop: decided with his last turn's calls, if that turn was his.
     * A turn of his that called nothing because today's agenda block held the calendar read it asked
     * for counts as that one read, so "and tomorrow?" after it reads tomorrow. [companion]: as
     * [RouterReads.pick] takes it.
     */
    fun decide(
        heard: String,
        now: LocalDateTime,
        gate: RouterReads.Gate,
        companion: String = "",
    ): RouterReads.Decision {
        val calls = synchronized(ran) { (if (his) ran.toList() else emptyList()).also { ran.clear() } }
        val previous = calls.ifEmpty { if (his && agenda) listOf(RouterReads.CALENDAR) else emptyList() }
        his = true
        val decision = if (latched) {
            RouterReads.Decision.Skip("latched")
        } else {
            RouterReads.decide(heard, now, previous, gate, companion)
        }
        agenda = decision == RouterReads.Decision.Skip("agenda")
        return decision
    }

    /**
     * A turn the router did not decide: the engine's (its calls are not seen here), a prompt's, or a
     * check-in line. No "and tomorrow?" follows it.
     */
    fun elsewhere() {
        his = false
        agenda = false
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
