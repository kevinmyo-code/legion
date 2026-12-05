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
    const val NOT_TEXT = "is not text"

    /** On a [NOT_ADDED] entry: the line was not understood (named nothing, or not text), never said by name. */
    const val UNCLEAR = "unclear"

    /** One line's outcome. [asks]: it was not understood, so the answer is a question for him. */
    sealed interface Outcome {
        val line: String
    }

    data class Added(override val line: String) : Outcome

    data class NotAdded(override val line: String, val why: String, val asks: Boolean = false) : Outcome

    /**
     * The call's lines in order: every text entry of `items`, then `text` (or its alias `item`). Blank
     * entries and repeats (case aside) are dropped: neither names a line of its own. An entry that is
     * not text is not a line ([notText]).
     */
    fun lines(args: JSONObject): List<String> {
        val raw = mutableListOf<String>()
        args.optJSONArray("items")?.let { arr -> (0 until arr.length()).mapNotNullTo(raw) { arr.opt(it) as? String } }
        raw += args.optString("text").ifBlank { args.optString("item") }
        val seen = mutableSetOf<String>()
        return raw.map { it.trim() }.filter { it.isNotEmpty() && seen.add(it.lowercase()) }
    }

    /** The entries of `items` that are not text (a number, an object, null): each refused as it is, never stored. */
    fun notText(args: JSONObject): List<NotAdded> {
        val arr = args.optJSONArray("items") ?: return emptyList()
        return (0 until arr.length()).map { arr.opt(it) }.filter { it !is String }
            .map { NotAdded(it.toString(), NOT_TEXT, asks = true) }
    }

    /** Whole lines that point at something without naming it: never a checklist line on their own. */
    private val BARE_REFERENCES = setOf(
        "it", "that", "this", "them", "those", "these", "something", "that one", "this one", "it all", "all of it",
    )

    /**
     * [line] points at something without naming it ("it", "that one"): it cannot go in (phone audit
     * 2026-11-19: a line literally named "it" was added). A closed word list, matched on the whole line
     * only, never a reading of what he meant. The one test for the toolbox and the working line.
     */
    fun namesNothing(line: String): Boolean =
        line.lowercase().replace(NOT_LETTER, " ").trim().replace(SPACES, " ") in BARE_REFERENCES

    private val NOT_LETTER = Regex("[^\\p{L}' ]")
    private val SPACES = Regex("\\s+")

    /**
     * The result for one add call on [list]. Some line went in: `success` true, `item` the lines that
     * went in (what the phone's done line names, counted past [MAX_NAMED_CHARS]). None went in:
     * `success` false and the message says nothing was added. Either way [NOT_ADDED] lists the lines
     * that did not go in, and a line not understood asks him (`needs_answer`), so the model's question
     * for it is kept ([ClosingRound]).
     */
    fun result(list: String, outcomes: List<Outcome>): JSONObject {
        val added = outcomes.filterIsInstance<Added>().map { it.line }
        val missed = outcomes.filterIsInstance<NotAdded>()
        val single = outcomes.singleOrNull()
        val out = when {
            single is NotAdded && single.asks ->
                failure("Nothing was added: \"${single.line}\" ${single.why}. What should I add?")
            added.isEmpty() -> failure("Nothing was added to \"$list\": ${missedWords(missed)}.")
            else -> someIn(list, added, missed)
        }
        if (missed.isNotEmpty()) {
            val entries = missed.map { m ->
                JSONObject().put("item", m.line).put("why", m.why).apply { if (m.asks) put(UNCLEAR, true) }
            }
            out.put(NOT_ADDED, JSONArray(entries))
        }
        val asks = if (added.isEmpty()) missed.all { it.asks } else missed.any { it.asks }
        if (missed.isNotEmpty() && asks) out.put(NEEDS_ANSWER, true)
        return out
    }

    /** Some line went in: what did, and what did not. */
    private fun someIn(list: String, added: List<String>, missed: List<NotAdded>): JSONObject = JSONObject()
        .put("success", true)
        .put("message", "Added ${added.joinToString(", ") { "\"$it\"" }} to \"$list\"." +
            if (missed.isEmpty()) "" else " Not added: ${missedWords(missed)}.")
        .put("item", spoken(added))
        .put("list", list)
        .put("added_count", added.size)

    /** [names] as said aloud: "a, b and c", or "N items" when that is too long to say. */
    fun spoken(names: List<String>): String {
        val joined = when (names.size) {
            0 -> ""
            1 -> names[0]
            else -> names.dropLast(1).joinToString(", ") + " and " + names.last()
        }
        return if (names.size > 1 && joined.length > MAX_NAMED_CHARS) "${names.size} items" else joined
    }

    /**
     * A result's lines that did not go in (its [NOT_ADDED]), in order: [named] said by name, [unclear]
     * (not understood) only counted, since their words name nothing he would recognise.
     */
    data class Missed(val named: List<String>, val unclear: List<String>) {
        /** What code says for them: the named ones by name, the unclear ones counted. Null: none. */
        fun line(): String? {
            val byName = named.takeIf { it.isNotEmpty() }?.let { ChecklistAdds.missedLine(it) }
            return listOfNotNull(byName, unclearLine()).joinToString(" ").ifEmpty { null }
        }

        private fun unclearLine(): String? = when (unclear.size) {
            0 -> null
            1 -> "One thing wasn't clear, so it didn't go in."
            else -> "${unclear.size} things weren't clear, so they didn't go in."
        }

        companion object {
            val NONE = Missed(emptyList(), emptyList())
        }
    }

    fun missedOf(response: JSONObject): Missed {
        val arr = response.optJSONArray(NOT_ADDED) ?: return Missed.NONE
        val entries = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
            .filter { it.optString("item").isNotBlank() }
        val (unclear, named) = entries.partition { it.optBoolean(UNCLEAR, false) }
        return Missed(named.map { it.optString("item").trim() }, unclear.map { it.optString("item").trim() })
    }

    /** What code says for the lines of a call that did not go in: by name, or counted when too long. */
    private fun missedLine(missed: List<String>): String {
        val names = spoken(missed)
        return if (missed.size > 1 && names == "${missed.size} items") {
            "${missed.size} of them didn't go in."
        } else {
            "${names.replaceFirstChar { it.uppercase() }} didn't go in."
        }
    }

    private fun missedWords(missed: List<NotAdded>) = missed.joinToString("; ") { "\"${it.line}\" ${it.why}" }

    private const val NEEDS_ANSWER = "needs_answer"

    private fun failure(message: String) = JSONObject().put("success", false).put("message", message)
}
