package com.kevin.legion.service.cascade

/**
 * After a write came back failed (or never confirmed) and no later write of the same kind went
 * through this turn, a model sentence that CLAIMS an outcome is not spoken (issue 554: a take said
 * "<Thing> is in for Thursday" right after `manage_item add` returned "Nothing was added"). This is
 * CLAUDE.md section 7's outcome-verb rule enforced in code, because the prompt clause
 * (`CANNOT_CLAUSE`) is only a request. A turn left with no words ends on the failure line
 * ("Nothing was changed"), the same path as any empty reply.
 *
 * A claim is an outcome word ([CLAIM]) in a sentence that is not a question and does not itself
 * say it failed ([DENIAL]): the model apologising or asking is never dropped. Membership in word
 * lists, never a reading of intent, so a rare false drop is the stated cost; the failure line
 * covers it. Sentence by sentence as text streams, cut by the speaker's own splitter; a dropped
 * sentence is counted, never logged as text. Pure.
 */
internal class UndoneClaimFilter : SentenceFilter {
    // The first-clause cut is for speech latency; here a whole sentence is judged at once.
    private val splitter = SentenceSplitter(firstClauseWords = Int.MAX_VALUE)

    override var dropped = 0
        private set

    override fun feed(delta: String): String = keep(splitter.feed(delta))

    override fun flush(): String = keep(listOfNotNull(splitter.flush()))

    private fun keep(sentences: List<String>): String = buildString {
        for (s in sentences) {
            if (claims(s)) dropped++ else append(s).append(' ')
        }
    }

    companion object {
        private val CLAIM = Regex(
            "\b(added|booked|scheduled|saved|logged|created|noted|sent|updated|removed|deleted|marked|moved|" +
                "done|set|put|placed|ticked|completed|finished|cancel(l)?ed|all set|got it)\b|" +
                "\b(is|are|it's|that's|you're|all) (in|on)\b|" +
                "\bon (the|your) (calendar|list|schedule)\b",
            RegexOption.IGNORE_CASE,
        )
        private val DENIAL = Regex(
            "n't\b|\b(not|never|no|nothing|failed|unable|sorry|unfortunately|without|can't|couldn't)\b",
            RegexOption.IGNORE_CASE,
        )

        /** [sentence] says something was done, without saying it was not and without asking. */
        fun claims(sentence: String): Boolean {
            val s = TtsTags.strip(sentence)
            return !s.contains('?') && CLAIM.containsMatchIn(s) && !DENIAL.containsMatchIn(s)
        }

        /** What the model reads on a write result that did not go through. */
        const val NOT_DONE_NOTE = "Nothing was done. Do not say or imply it was done, added, set or sent; " +
            "say it did not go through, or ask him what is missing."
    }
}
