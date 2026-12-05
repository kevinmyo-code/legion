package com.kevin.legion.service.cascade

import com.kevin.legion.service.tools.LiveSurface
import com.kevin.legion.service.tools.day.ChecklistAdds
import com.kevin.legion.service.tools.day.ListRouting
import org.json.JSONObject

/**
 * The working line (12-04): a call that is still running once the wait is real gets one short line
 * saying what is being done, built by code from the call's own name and arguments, so a two-round
 * turn is not dead air. "Adding three to your grocery list.", "Sending that change to the engine."
 *
 * Present tense, never an outcome ("Adding", never "Added"): the call has not come back. It names a
 * count, "that" or the list the call itself names, never an item, so it can never name one the call
 * does not contain. A closed set ([ALL]), kept in memory like every tool line ([ScriptedLines.KEEP]).
 *
 * When it plays is the task line's rule ([FillerTiming.taskStep]), not this file's: only for a call
 * still running [ToolFillers.FAST_DELAY_MS] after it started, and built from that call, the one in
 * flight when the line plays ([CallsInFlight]), so a Room insert that is done in a few ms gets none
 * (code's done line is next), a write the rules refused is never named, and a write that waits on the
 * network gets this. Null for a call it cannot describe: the tool's own lines ([ToolFillers.LINES])
 * stand. Pure.
 */
internal object WorkingLine {
    /** The line for this call, or null when there is none of its own. */
    fun of(name: String, args: JSONObject): String? {
        val call = LiveSurface.resolve(name, args)
        val list = listPhrase(call.args.optString("list"))
        return when ("${call.name}/${call.args.optString("action")}") {
            "manage_checklist/add" -> adding(call.args, list)
            "manage_checklist/remove" -> "Taking that off $list."
            "manage_checklist/tick" -> TICKING
            "email/draft" -> DRAFTING
            "email/send" -> SENDING
            else -> ENGINE_CHANGE.takeIf { call.name == "ask_engine" && call.args.optString("intent") == "record" }
        }
    }

    private const val TICKING = "Ticking that off."
    private const val DRAFTING = "Drafting the email."
    private const val SENDING = "Sending the email."
    private const val ENGINE_CHANGE = "Sending that change to the engine."

    /** How many lines an add carries, as said: "that" for one, a word to five, "those" past it. */
    private val COUNTS = listOf("that", "two", "three", "four", "five")
    private const val MANY = "those"

    private fun count(n: Int): String = COUNTS.getOrNull(n - 1) ?: MANY

    /**
     * The add's line, counting only the lines that can go in (12-04 review, N1): "add milk and it" says
     * "Adding that", never "Adding two". None that can go in: no line of its own.
     */
    private fun adding(args: JSONObject, list: String): String? {
        val canGoIn = ChecklistAdds.lines(args).count { !ChecklistAdds.namesNothing(it) }
        return if (canGoIn == 0) null else "Adding ${count(canGoIn)} to $list."
    }

    /** The two built-in lists by name; any other as "the list", so no line is ever made of his words. */
    private fun listPhrase(list: String): String = when {
        list.trim().equals("Groceries", ignoreCase = true) -> "your grocery list"
        ListRouting.isTodoName(list) -> "your to-do list"
        else -> "the list"
    }

    private val LISTS = listOf("your grocery list", "your to-do list", "the list")

    /** Every line this can say, for keeping ([ToolFillers.ALL]). */
    val ALL: List<String> =
        LISTS.flatMap { l -> (COUNTS + MANY).map { "Adding $it to $l." } + "Taking that off $l." } +
            listOf(TICKING, DRAFTING, SENDING, ENGINE_CHANGE)
}
