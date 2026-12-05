package com.kevin.legion.service.tools.day

import org.json.JSONArray
import org.json.JSONObject

/**
 * `manage_checklist add` with several lines in one call (12-04: "add chicken wings, peanut butter and
 * eggs" took a model round per item, because the tool took one line). The lines a call names, in the
 * order he said them, and the call's result once each line has been tried: what went in and what did
 * not, each with its reason in words. Nothing claims a line that did not go in. Pure.
 */
internal object ChecklistAdds {
    /** On a result: the lines that did not go in, each `{item, why}`. Code's done line names them. */
    const val NOT_ADDED = "not_added"

    /** Past this many characters the result counts the lines ("5 items") instead of naming them. */
    const val MAX_NAMED_CHARS = 48

    const val NAMES_NOTHING = "names nothing"
    const val NOT_SAVED = "could not be saved"

    /** One line's outcome. [asks]: it named nothing, so the answer is a question for him. */
    sealed interface Outcome {
        val line: String
    }

    data class Added(override val line: String) : Outcome

    data class NotAdded(override val line: String, val why: String, val asks: Boolean = false) : Outcome

    /**
     * The call's lines in order: every entry of `items`, then `text` (or its alias `item`). Blank
     * entries and repeats (case aside) are dropped: neither names a line of its own.
     */
    fun lines(args: JSONObject): List<String> {
        val raw = mutableListOf<String>()
        args.optJSONArray("items")?.let { arr -> for (i in 0 until arr.length()) raw += arr.optString(i) }
        raw += args.optString("text").ifBlank { args.optString("item") }
        val seen = mutableSetOf<String>()
        return raw.map { it.trim() }.filter { it.isNotEmpty() && seen.add(it.lowercase()) }
    }

    /**
     * The result for one add call on [list]. Some line went in: `success` true, `item` the lines that
     * went in (what the phone's done line names, counted past [MAX_NAMED_CHARS]), and [NOT_ADDED]
     * for any that did not. None went in: `success` false and the message says nothing was added.
     */
    fun result(list: String, outcomes: List<Outcome>): JSONObject {
        val added = outcomes.filterIsInstance<Added>().map { it.line }
        val missed = outcomes.filterIsInstance<NotAdded>()
        val single = outcomes.singleOrNull()
        return when {
            single is NotAdded && single.asks ->
                failure("Nothing was added: \"${single.line}\" names nothing. What should I add?")
                    .put("needs_answer", true)
            added.isEmpty() -> failure("Nothing was added to \"$list\": ${missedWords(missed)}.")
                .apply { if (missed.all { it.asks }) put("needs_answer", true) }
            else -> someIn(list, added, missed)
        }
    }

    /** Some line went in: what did, and what did not. */
    private fun someIn(list: String, added: List<String>, missed: List<NotAdded>): JSONObject {
        val out = JSONObject()
            .put("success", true)
            .put("message", "Added ${added.joinToString(", ") { "\"$it\"" }} to \"$list\"." +
                if (missed.isEmpty()) "" else " Not added: ${missedWords(missed)}.")
            .put("item", spoken(added))
            .put("list", list)
            .put("added_count", added.size)
        if (missed.isNotEmpty()) {
            out.put(NOT_ADDED, JSONArray(missed.map { JSONObject().put("item", it.line).put("why", it.why) }))
        }
        return out
    }

    /** [names] as said aloud: "a, b and c", or "N items" when that is too long to say. */
    fun spoken(names: List<String>): String {
        val joined = when (names.size) {
            0 -> ""
            1 -> names[0]
            else -> names.dropLast(1).joinToString(", ") + " and " + names.last()
        }
        return if (names.size > 1 && joined.length > MAX_NAMED_CHARS) "${names.size} items" else joined
    }

    /** A result's lines that did not go in (its [NOT_ADDED]), in order. */
    fun missedOf(response: JSONObject): List<String> {
        val arr = response.optJSONArray(NOT_ADDED) ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.optString("item")?.trim() }
            .filter { it.isNotEmpty() }
    }

    /** What code says for the lines of a call that did not go in: by name, or counted when too long. */
    fun missedLine(missed: List<String>): String {
        val names = spoken(missed)
        return if (missed.size > 1 && names == "${missed.size} items") {
            "${missed.size} of them didn't go in."
        } else {
            "${names.replaceFirstChar { it.uppercase() }} didn't go in."
        }
    }

    private fun missedWords(missed: List<NotAdded>) = missed.joinToString("; ") { "\"${it.line}\" ${it.why}" }

    private fun failure(message: String) = JSONObject().put("success", false).put("message", message)
}
