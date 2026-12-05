package com.kevin.legion.service.cascade

import org.json.JSONObject

/**
 * The holding line says what is really happening (2026-11-17: it names the work that started, such
 * as asking a specialist). Chosen from
 * the tool call that has STARTED (name, and its action or domain where that is what differs), never
 * guessed before the model picks a tool, and never a result: "Asking the car specialist.", not "The
 * car is fine." (CLAUDE.md sec 7, the honesty clause: no outcome verb).
 *
 * Two timings:
 * - [Plan.slow]: an engine tool the engine itself calls slow ([KIND_SLOW]). Said as the call starts.
 * - every other call, the phone's own tools included: said only if the tool is still running after
 *   [FAST_DELAY_MS]. Timed, never judged by name (12-04: `day` was slow by name, so "what time is it",
 *   a 3 to 6 ms read, was told "Checking your day."). A write can be refused by the guard at once; a
 *   line at its start could describe something that never ran.
 *
 * A call [WorkingLine] can describe from its arguments says that line instead of its tool's lines.
 *
 * Every line is a scripted clip ([ScriptedLines.KEEP], warmed and kept on disk like the fillers), so it
 * plays from memory or not at all. Pure: no clock, no Android.
 */
internal object ToolFillers {
    /**
     * A local tool still running after this long gets its line: the line between an instant call (none)
     * and a real wait (one). 300, not 700 (12-04 review, finding 1): a 300 to 900 ms call never named
     * itself, though one more model round still follows it. The 3 to 6 ms time read stays silent.
     */
    const val FAST_DELAY_MS = 300L

    /** For a tool with no line of its own. */
    val GENERIC = listOf("Working on it.", "On it.")

    /**
     * The engine's `working` event class (contract v2): `slow` is said as the call starts, `local`
     * and `write` only if still running after [FAST_DELAY_MS], `relay` arrives as the phone's own call.
     * Blank (an engine before v2): it sent `working` for its slow tools only.
     */
    const val KIND_SLOW = "slow"
    const val KIND_WRITE = "write"
    const val KIND_RELAY = "relay"

    // Shared by several tools: each line says what is being looked at, never what came back.
    private val CALENDAR = listOf(
        "Checking your calendar.", "Looking at the week.", "Going through your schedule.", "Looking at your calendar.",
    )
    private val DAY = listOf("Checking your day.", "Looking at your day.", "Going through your schedule.")
    private val ACCOUNTS = listOf("Checking the accounts.", "Looking at the accounts.", "Going through the numbers.")
    private val CAR_RECORDS = listOf(
        "Looking at the car's records.", "Checking the car's records.", "Going through the car's history.",
    )
    private val LISTS = listOf("Checking your lists.", "Looking at your lists.", "Going through your lists.")
    private val PURCHASES = listOf(
        "Checking what's been bought.", "Looking through the purchases.", "Going through your purchases.",
    )
    private val RECORDS = listOf("Checking your records.", "Looking at your records.", "Going through your records.")
    private val HEALTH = listOf(
        "Checking your health log.", "Looking at your health log.", "Going through your health log.",
    )
    private val GRADES = listOf("Checking the grades.", "Looking at the grades.", "Going through your grades.")
    private val MEMORY = listOf(
        "Checking what I remember.", "Looking through my notes.", "Going through what I remember.",
    )
    private val MAIL = listOf("Checking your mail.", "Looking through your mail.", "Going through your mail.")
    private val LOOK_BACK = listOf("Looking back at that.", "Going back over that.", "Checking what I said.")

    /**
     * Key (`tool` or `tool:action`) to its lines, three or four each so the same words are not heard
     * on every call ([pick] never says one twice running). Each is under about 1.2 s spoken. The
     * phone's own tools first, then the engine's by the name its `working` event carries (#521:
     * those fell to [GENERIC]); `ToolFillersTest` reads the engine's specs, so a new engine tool
     * is a decision here.
     */
    val LINES: Map<String, List<String>> = mapOf(
        "ask:ask_fleet" to listOf(
            "Asking the car specialist.", "Checking with the car specialist.", "Looking at the car's records.",
        ),
        "ask:ask_body" to listOf(
            "Asking the health specialist.", "Checking your health log.", "Looking at your health log.",
        ),
        "ask:ask_goals" to listOf("Checking your goals.", "Looking at your goals.", "Going through your goals."),
        "ask:ask_pantry" to listOf("Checking the pantry.", "Looking in the pantry.", "Going through the pantry."),
        "ask" to listOf("Asking the specialist.", "Checking with the specialist.", "Passing that to the specialist."),
        "look_up:ask_mail" to MAIL,
        "look_up:ask_money" to listOf(
            "Checking the bank feed.", "Looking at your accounts.", "Going through the numbers.",
        ),
        "look_up:ask_area" to listOf(
            "Checking reports around you.", "Looking at local reports.", "Going through local reports.",
        ),
        "look_up" to listOf("Looking that up.", "Checking on that.", "Searching for that."),
        "ask_mail" to MAIL,
        "search_mail" to MAIL,
        "day:read_calendar" to CALENDAR,
        "day:get_sitrep" to listOf(
            "Pulling your brief together.", "Getting your brief.", "Putting your brief together.",
        ),
        "day" to DAY,
        "ask_engine" to listOf("Checking with the engine.", "Asking the engine.", "Passing that to the engine."),
        "claude_session" to listOf("Handing that to Claude.", "Passing that to Claude.", "Sending that to Claude."),
        "browser" to listOf("Opening that page.", "Pulling up that page.", "Loading that page."),
        "car" to listOf("Talking to the car.", "Reading the car.", "Asking the car."),
        "records" to RECORDS,
        "manage_item" to listOf(
            "Checking your reminders.", "Looking at your reminders.", "Going through your reminders.",
        ),
        "manage_checklist" to LISTS,
        // The engine's reads.
        "list_events" to CALENDAR,
        "read_calendar" to CALENDAR,
        "greeting_facts" to DAY,
        "monthly_spend" to ACCOUNTS,
        "safe_to_spend" to ACCOUNTS,
        "net_worth" to ACCOUNTS,
        "cash_flow" to ACCOUNTS,
        "runway" to ACCOUNTS,
        "budgets" to ACCOUNTS,
        "account_balances" to ACCOUNTS,
        "grocery_spend" to ACCOUNTS,
        "list_pending_transactions" to ACCOUNTS,
        "web_search" to listOf("Searching for that.", "Looking that up.", "Searching the web."),
        "check_conditions" to listOf("Checking the conditions.", "Looking at the weather feeds.", "Looking that up."),
        "github_status" to listOf("Checking GitHub.", "Looking at the builds.", "Looking that up."),
        "vehicle_recalls" to listOf(
            "Checking the recall list.", "Looking up recalls for the car.", "Searching for recalls.",
        ),
        "next_service" to CAR_RECORDS,
        "get_code_history" to CAR_RECORDS,
        "get_trend" to CAR_RECORDS,
        "get_mpg" to CAR_RECORDS,
        "check_cold_start" to CAR_RECORDS,
        "list_checklists" to LISTS,
        "read_list" to LISTS,
        "last_ticked" to LISTS,
        "last_bought" to PURCHASES,
        "list_purchases" to PURCHASES,
        "read_records" to RECORDS,
        "list_tables" to RECORDS,
        "get_energy_estimate" to HEALTH,
        "get_weight_trend" to HEALTH,
        "list_saved_meals" to HEALTH,
        "get_todays_workout" to HEALTH,
        "get_exercise_alternatives" to HEALTH,
        "get_body_plan" to HEALTH,
        "suggest_meal" to listOf("Thinking about meals.", "Looking at meal options.", "Going through meal options."),
        "canvas_grades" to GRADES,
        "what_i_need" to GRADES,
        "list_goals" to listOf("Checking your goals.", "Looking at your goals.", "Going through your goals."),
        "recall_memory" to MEMORY,
        "list_memories" to MEMORY,
        "search_past_chats" to listOf(
            "Looking through past chats.", "Going through our past chats.", "Checking past conversations.",
        ),
        "recent_advice" to LOOK_BACK,
        "why_did_you_say_that" to LOOK_BACK,
        "brief_latest" to listOf("Pulling up the brief.", "Checking the brief.", "Getting your brief."),
        "legion_docs" to listOf("Looking through the design docs.", "Checking the docs.", "Going through the docs."),
        "show_diagram" to listOf("Bringing up the diagram.", "Pulling up the diagram.", "Getting the diagram."),
        "run_procedure" to listOf(
            "Working through the steps.", "Going through the steps.", "Running through the steps.",
        ),
        "board_status" to listOf("Checking the board.", "Looking at what's in flight.", "Going through the board."),
        "lab_status" to listOf("Checking the lab.", "Looking at the projects.", "Going through the lab."),
        "add_backlog_idea" to listOf("Scoring the idea.", "Weighing that one up.", "Thinking that one over."),
        "list_watches" to listOf("Checking your watches.", "Looking at your watches.", "Going through your watches."),
        "claude_check" to listOf("Checking with Claude.", "Asking Claude.", "Looking at Claude's work."),
        "read_mail" to MAIL,
    )

    /** Tools that never get a line: ending the conversation is itself the last thing said. */
    val SILENT: Set<String> = setOf("end_conversation")

    /**
     * Tools that use [GENERIC] on purpose, always late: a line only if one is still running after
     * [FAST_DELAY_MS]. The phone's local tools, and every engine write: a line naming a write before
     * its result would read as a claim, and the guard may refuse it at once. Every tool the model can
     * call is in [LINES], here, or in [SILENT] (`ToolFillersTest`), so a new tool is a decision, not
     * a silent default.
     */
    val GENERIC_TOOLS: Set<String> = setOf(
        "body_log", "clock", "control_music", "email", "goal", "memory", "money", "navigate", "phone", "place",
        "play_music", "trip", "voice_note",
        // The engine's writes.
        "write_record", "delete_record", "add_event", "update_event", "delete_event", "skip_event_occurrence",
        "add_checklist_item", "tick_checklist_item", "untick_checklist_item", "remove_checklist_item",
        "create_checklist", "archive_checklist", "rename_place", "log_purchase", "delete_purchase",
        "remember", "forget_memory", "set_body_profile", "log_waist", "save_meal", "delete_saved_meal",
        "log_saved_meal", "log_meal_option", "accept_energy_proposal", "dismiss_energy_proposal",
        "start_workout", "tick_workout_set", "swap_exercise", "finish_workout", "propose_programme_change",
        "accept_programme_change", "dismiss_programme_change", "draft_body_plan", "lock_body_plan",
        "discard_body_plan", "set_goal", "close_goal", "log_pending_transaction", "clear_pending_transaction",
        "set_watch", "pause_watch", "remove_watch", "claude_send", "claude_answer", "claude_assign",
        "draft_mail", "send_mail",
    )

    /** Every line any tool may say, for warming and keeping ([ScriptedLines.KEEP]). */
    val ALL: List<String> = (LINES.values.flatten() + GENERIC + WorkingLine.ALL).distinct()

    /** One started call as the filler needs it; [kind] is the engine's class for its own tools, else null. */
    data class Call(val name: String, val args: JSONObject, val write: Boolean, val kind: String? = null)

    /** What to say for a round's calls, and when; null: nothing. */
    data class Plan(val key: String, val lines: List<String>, val slow: Boolean)

    fun keyOf(name: String, args: JSONObject): String? {
        if (name in SILENT) return null
        val sub = args.optString("action").ifBlank { args.optString("domain") }
        val specific = "$name:$sub"
        return when {
            sub.isNotBlank() && specific in LINES -> specific
            name in LINES -> name
            else -> name
        }
    }

    /** The bench's name for a tool's lines ([TurnFacts]): its key when it has lines of its own. */
    fun lineKey(name: String, args: JSONObject): String =
        keyOf(name, args)?.let { if (it in LINES) it else GENERIC_KEY } ?: SILENT_KEY

    const val GENERIC_KEY = "generic"
    const val SILENT_KEY = "silent"

    /**
     * The line for these calls: an engine-slow read first (the one the wait is for), else the first
     * other call, said late. A write is never slow (the guard may refuse it at once). The session asks
     * it of the calls running when the line plays ([CallsInFlight]), never of a round's first call.
     */
    fun plan(calls: List<Call>): Plan? {
        val keyed = calls.mapNotNull { c -> keyOf(c.name, c.args)?.let { it to c } }
        if (keyed.isEmpty()) return null
        val slow = keyed.firstOrNull { (_, c) -> !c.write && isSlow(c) }
        val (key, call) = slow ?: keyed.first()
        val lines = WorkingLine.of(call.name, call.args)?.let(::listOf) ?: LINES[key] ?: GENERIC
        return Plan(key, lines, slow = slow != null)
    }

    /** Said as it starts: only what the engine calls slow. A phone tool earns its line by running long. */
    private fun isSlow(c: Call): Boolean = c.kind == KIND_SLOW

    /**
     * What to say now and what to fetch for next time: the tool's own line when its audio is in
     * memory ([inHand]); else a [GENERIC] line that is, so a due filler is never silence (2026-11-18
     * review B7: after a voice change every tool's first use was silent), and the tool's own line is
     * fetched. Nothing to say only when no line at all is in memory.
     */
    fun choose(plan: Plan, last: String?, index: Int, inHand: (String) -> Boolean): Choice {
        val own = pick(plan.lines, last, index)
        if (inHand(own)) return Choice(say = own, fetch = null)
        val ready = GENERIC.filter(inHand)
        return Choice(say = if (ready.isEmpty()) null else pick(ready, last, index), fetch = own)
    }

    /** [say] now (null: nothing in memory), [fetch] for next time (null: nothing to fetch). */
    data class Choice(val say: String?, val fetch: String?)

    /**
     * Whether the planned line still plays once its wait is over. A slow tool's line is said as the
     * call starts, so "still running" is not asked of it: its call may not have reached the executor
     * yet when this runs (the same single-thread loop queues both). A late line plays only while a
     * tool is still running. Never after the answer's text, never twice a turn, never for an old turn.
     */
    fun stillDue(
        slow: Boolean,
        sameTurn: Boolean,
        toolsRunning: Boolean,
        answerStarted: Boolean,
        played: Boolean,
    ): Boolean = sameTurn && !answerStarted && !played && (slow || toolsRunning)

    /** One of [lines], never [last] when there is another. */
    fun pick(lines: List<String>, last: String?, index: Int): String {
        val options = lines.filter { it != last }.ifEmpty { lines }
        return options[Math.floorMod(index, options.size)]
    }
}
