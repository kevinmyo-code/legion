package com.kevin.legion.service.cascade

import com.kevin.legion.service.tools.day.ChecklistAdds
import org.json.JSONObject

/**
 * The writes of one turn that failed (or never confirmed) and that nothing has since redone, kept by
 * tool, action and ITEM (issue 554 review): a later success for item B must not lift the hold that
 * item A's failure put on outcome words. A success for the same item clears it. A failure that had
 * no item at all (the "add what?" case) is cleared only by a later success of that tool and action
 * that carries one; a success with no item clears nothing, so the hold stays.
 *
 * Shared between the tool runner (which records) and [UndoneClaimFilter] (which asks), possibly from
 * parallel calls, hence synchronized.
 */
internal class UndoneWrites {
    private val failed = linkedMapOf<String, String>()

    // Keys of [failed] whose outcome is UNKNOWN (timed out, no result): the write may have landed, so
    // the words say "could not confirm", never "didn't go through" (section 7: no unobserved outcome).
    private val unsure = mutableSetOf<String>()

    // The items that went through this turn and have not failed since, as [normal] words ([vouches]).
    private val landed = mutableSetOf<String>()

    /** An unredone failure stands: model sentences that claim an outcome are not spoken. */
    @get:Synchronized
    val blocking: Boolean get() = failed.isNotEmpty()

    /**
     * [sentence] names an item that went through this turn and none that stands failed, by whole
     * words: its claim is about the item that went in, so it is true and kept (12-05 review, F5:
     * "Milk is on your list" after "add milk and it", whose "it" was not understood).
     */
    @Synchronized
    fun vouches(sentence: String): Boolean {
        val words = " " + normal(TtsTags.strip(sentence)) + " "
        fun named(item: String) = item.isNotBlank() && " $item " in words
        return landed.any(::named) && failed.values.none { named(normal(it)) }
    }

    /**
     * One write's outcome, item by item (12-04 review, N3): a call that names several lines (`items`)
     * records each, and [missed] (the lines of a call that went through that did not go in) are
     * failures of their own. A line not understood is held under no name, as the "add what?" case is.
     * Successes first, so a line that went in never clears the hold a line beside it put there.
     */
    @Synchronized
    fun record(
        tool: String,
        args: JSONObject,
        done: Boolean,
        confirmed: Boolean = true,
        missed: ChecklistAdds.Missed = ChecklistAdds.Missed.NONE,
    ) {
        val base = tool + "/" + args.optString("action") + "/"
        val named = missed.named.map { normal(it) }.toSet()
        val unclear = missed.unclear.map { normal(it) }.toSet()
        val labels = itemsOf(args).filter { normal(it) !in unclear }.ifEmpty { listOf("") }
        val (went, stands) = labels.partition { done && normal(it) !in named }
        went.forEach { one(base, it, true, confirmed) }
        stands.forEach { one(base, it, false, confirmed) }
        if (missed.unclear.isNotEmpty()) one(base, "", false, confirmed)
    }

    private fun one(base: String, label: String, done: Boolean, confirmed: Boolean) {
        val key = base + normal(label)
        if (!done) {
            failed[key] = label
            landed.remove(normal(label))
            if (confirmed) unsure.remove(key) else unsure.add(key)
        } else if (label.isNotBlank()) {
            landed.add(normal(label))
            failed.remove(key)
            failed.remove(base)
            unsure.remove(key)
            unsure.remove(base)
        }
    }

    /**
     * What a turn says when every sentence of its text was dropped yet some other write did go
     * through, so "Nothing was changed" would be false. Names only what did not go through. Null
     * when no failure stands.
     */
    @Synchronized
    fun notDoneWords(): String? {
        if (failed.isEmpty()) return null
        fun names(unsureOnes: Boolean): String {
            val items = failed.filterKeys { (it in unsure) == unsureOnes }.values.filter { it.isNotBlank() }.distinct()
            return if (items.isEmpty()) "" else ": " + items.joinToString(", ")
        }
        return listOfNotNull(
            "That didn't go through${names(false)}.".takeIf { failed.keys.any { it !in unsure } },
            "I couldn't confirm that went through${names(true)}.".takeIf { failed.keys.any { it in unsure } },
        ).joinToString(" ")
    }

    companion object {
        // The argument that names the thing written, first found wins; the date only when nothing else does.
        private val ITEM_KEYS = listOf("item", "title", "subject", "name", "summary", "text", "date")
        private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")

        /** The item a call is about, as the caller wrote it; blank when it names none. */
        fun itemOf(args: JSONObject): String =
            ITEM_KEYS.map { args.optString(it).trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()

        // A call that names several things (a several-line add): an array, so read entry by entry.
        private const val ITEMS = "items"

        /** Every item a call is about: each text entry of `items`, then [itemOf]; repeats dropped. */
        fun itemsOf(args: JSONObject): List<String> {
            val listed = args.optJSONArray(ITEMS)?.let { arr ->
                (0 until arr.length()).mapNotNull { (arr.opt(it) as? String)?.trim() }
            }.orEmpty()
            return (listed + itemOf(args)).filter { it.isNotEmpty() }.distinctBy { normal(it) }
        }

        private fun normal(s: String) = s.lowercase().replace(NOT_WORD, " ").trim()
    }
}

/**
 * After a write came back failed (or never confirmed) and nothing redid that same item this turn,
 * a model sentence that CLAIMS an outcome is not spoken (issue 554: a take said "<Thing> is in for
 * Thursday" right after `manage_item add` returned "Nothing was added"). This is CLAUDE.md section
 * 7's outcome-verb rule enforced in code, because the prompt clause (`CANNOT_CLAUSE`) is only a
 * request. A turn left with no words ends on the failure line, [UndoneWrites.notDoneWords] when
 * another write did go through.
 *
 * A claim is an outcome phrase ([CLAIM]) in a sentence that is not a question and does not itself
 * say it failed ([DENIAL]): the model apologising or asking is never dropped. Membership in word
 * lists, never a reading of intent, so a rare false drop is the stated cost; the failure line
 * covers it. Judged sentence by sentence as text streams, on the assembled sentence.
 *
 * Text of the SAME round as the failing call is covered too: the call runs after the round's text
 * streamed, so from the first claim-like sentence on, the rest of the round is held, and
 * [settle] releases or drops it once the round's calls have run. A round with no claim-like
 * sentence streams untouched, byte for byte. The cost is that a round whose first claim-like
 * sentence comes early speaks nothing from there until its stream ends. Pure.
 */
internal class UndoneClaimFilter(private val pending: UndoneWrites) : SentenceFilter {
    private val buf = StringBuilder()
    private val held = mutableListOf<String>()

    override var dropped = 0
        private set

    /** Text is being held for [settle]: the round must not close before its calls have run. */
    val holding: Boolean get() = held.isNotEmpty()

    override fun feed(delta: String): String {
        buf.append(delta)
        return route(end = false)
    }

    override fun flush(): String = route(end = true)

    /** The held text once the round's calls have run: claims dropped when a failure now stands. */
    fun settle(): String = buildString {
        for (s in held) if (drops(s)) dropped++ else append(s)
        held.clear()
    }

    /** A claim while a failure stands, unless it is about an item that went in ([UndoneWrites.vouches]). */
    private fun drops(sentence: String): Boolean = pending.blocking && claims(sentence) && !pending.vouches(sentence)

    private fun route(end: Boolean): String = buildString {
        while (true) {
            val cut = MoneyFilter.sentenceEnd(buf) ?: break
            take(buf.substring(0, cut), this)
            buf.delete(0, cut)
        }
        if (end && buf.isNotEmpty()) {
            take(buf.toString(), this)
            buf.setLength(0)
        }
    }

    private fun take(sentence: String, out: StringBuilder) {
        when {
            pending.blocking -> if (drops(sentence)) dropped++ else out.append(sentence)
            held.isNotEmpty() || claims(sentence) -> held.add(sentence)
            else -> out.append(sentence)
        }
    }

    companion object {
        // Raw strings: in an ordinary Kotlin string "\b" is a backspace, not a word boundary (the
        // 554 review: the first cut could never match anything).
        private val CLAIM = Regex(
            """\b(added|booked|scheduled|saved|logged|created|noted|sent|updated|removed|deleted|marked|""" +
                """moved|done|placed|ticked|completed|finished|cancel(l)?ed|all set|got it|sorted|handled|""" +
                """taken care of|locked in|good to go|you're good|you are good)\b|""" +
                """\b(i've|i have|i'll|has|have|been|it's|is|all) (set|put|placed)\b|""" +
                """\b(is|are|it's|that's|you're|all|it is|that is) (in|on)\b|""" +
                """\b((it's|that's|it is|that is|reminder|alarm|timer) set|set for)\b|\b[a-z]+'s in\b|""" +
                """\b(it's|that's|it is|that is) (for|at|tomorrow|tonight|today|monday|tuesday|wednesday|""" +
                """thursday|friday|saturday|sunday)\b|""" +
                """\bon (the|your) (calendar|list|schedule)\b""",
            RegexOption.IGNORE_CASE,
        )
        private val DENIAL = Regex(
            """n't\b|\b(not|never|no|nothing|failed|unable|sorry|unfortunately|without|can't|couldn't)\b""",
            RegexOption.IGNORE_CASE,
        )

        /** [sentence] says something was done, without saying it was not and without asking. */
        fun claims(sentence: String): Boolean {
            val s = TtsTags.strip(sentence)
            return !s.contains('?') && CLAIM.containsMatchIn(s) && !DENIAL.containsMatchIn(s)
        }

        /** What the model reads on a write that timed out: it may have landed, so it is not "failed". */
        const val UNCONFIRMED_NOTE = "No result came back, so it is not known whether this was done. Do not say it " +
            "was done, and do not say it failed; say you could not confirm it."

        /** What the model reads on a write result that did not go through. */
        const val NOT_DONE_NOTE = "Nothing was done. Do not say or imply it was done, added, set or sent; " +
            "say it did not go through, or ask him what is missing."
    }
}
