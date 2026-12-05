package com.kevin.legion.service.cascade

import com.kevin.legion.service.LiveToolbox
import com.kevin.legion.service.tools.LiveSurface
import com.kevin.legion.service.tools.ToolReads
import org.json.JSONObject

/**
 * An action the cascade runs, runs once (review 12-05, finding 8: "Next." then "and turn it up" before
 * the reply was audible skipped twice, because the model's own skip was no write and its turn merged
 * with his next words).
 */
internal object ActOnce {
    /**
     * A call that acts: anything but a pure read ([ToolReads], the one read list) or a router asked
     * only to read ([routerRead]), judged on the tool it stands for. Every write acts, a router asked
     * to record among them, and so does an action that is no write (a skip, the volume, a timer, an
     * alarm, a screen, a phone call). It claims its turn before it runs (the session's
     * `writeCalled`), so his next words never carry that turn into a second run of it
     * ([CascadeRules.newSpeech]); a read claims nothing, and his next words join its turn.
     */
    fun acts(name: String, args: JSONObject): Boolean =
        LiveSurface.resolve(name, args).let { !ToolReads.isRead(it.name, it.args) && !routerRead(it.name, it.args) }

    /** What a call that came back left behind, as a cut turn's record says it ([cutNote]). */
    enum class Outcome {
        /** It happened: "Already done and confirmed". */
        DONE,

        /** It was sent and nothing said whether it took (a skip with no read-back, a timeout). */
        SENT,

        /** Nothing to record: a read, a failure, a draft or a question. */
        NOTHING,
    }

    /**
     * Read from the result alone, judged on the tool the call stands for. [Outcome.DONE] only when it
     * came back `success: true` and no field of it says nothing changed yet ([changedNothing]): a
     * draft, a count asked before a delete, a question, a mail draft. [Outcome.SENT] when it failed
     * but was sent ([DISPATCHED]) or timed out ([TIMED_OUT]), so it may have run; never for a router
     * asked only to read ([routerRead]), whose next model simply asks again.
     */
    fun outcome(name: String, args: JSONObject, response: JSONObject): Outcome {
        val (tool, toolArgs) = LiveSurface.resolve(name, args)
        return when {
            ToolReads.isRead(tool, toolArgs) -> Outcome.NOTHING
            response.optBoolean("success", false) ->
                if (changedNothing(tool, response)) Outcome.NOTHING else Outcome.DONE
            routerRead(tool, toolArgs) -> Outcome.NOTHING
            response.optBoolean(DISPATCHED, false) || response.optBoolean(TIMED_OUT, false) -> Outcome.SENT
            else -> Outcome.NOTHING
        }
    }

    /**
     * A successful result that changed nothing yet: a draft (`committed: false`), a question
     * (`needs_confirmation`, `needsConfirmation`), a mail draft (`draft_id`,
     * `sent: false`), an idea read back (`saved: false`), or `changed: false`. A sub-agent's prose
     * answer (a router, [PROSE_PREFIX], or the records clerk, [CLERK]) changed something only when it
     * says `changed: true`; a router's write says so, and the clerk never does. `needs_answer` is not
     * one: a list add that put some lines in and asks about another is done
     * ([com.kevin.legion.service.tools.day.ChecklistAdds.result]).
     */
    private fun changedNothing(tool: String, response: JSONObject): Boolean {
        val asks = QUESTIONS.any { response.optBoolean(it, false) } || response.has("draft_id")
        val prose = tool.startsWith(PROSE_PREFIX) || tool == CLERK
        return asks || NOT_YET.any { !response.optBoolean(it, true) } || !response.optBoolean("changed", !prose)
    }

    /** A router (`ask_engine`, `ask_*`) not asked to record: it acts on nothing, and a timeout leaves nothing. */
    private fun routerRead(tool: String, args: JSONObject): Boolean =
        tool.startsWith(PROSE_PREFIX) && !LiveToolbox.isMutatingCall(tool, args)

    /**
     * What a cut turn's record adds to the words he heard, so the next model neither repeats a call
     * that happened nor says one happened that may not have; null when there is nothing to tell.
     */
    fun cutNote(done: List<String>, sent: List<String>): String? {
        fun names(calls: List<String>) = calls.distinct().takeIf { it.isNotEmpty() }?.joinToString(", ")
        val parts = listOfNotNull(
            names(done)?.let { "Already done and confirmed: $it." },
            names(sent)?.let { "Sent, not confirmed: $it. $SENT_RULE" },
        )
        return if (parts.isEmpty()) null else "(Interrupted. ${parts.joinToString(" ")})"
    }

    /** A sent call's rule for the next model: it may or may not have taken. */
    const val SENT_RULE = "It may not have taken: never say it happened, and do not send it again unless the user asks."

    /** On a result: the action was sent, whatever `success` says (a skip whose read-back said nothing). */
    const val DISPATCHED = "dispatched"

    /** On a result the loop made itself: the call ran out of time, so it may have run. */
    const val TIMED_OUT = "timed_out"

    private val QUESTIONS = listOf("needs_confirmation", "needsConfirmation")
    private val NOT_YET = listOf("committed", "sent", "saved")
    private const val PROSE_PREFIX = "ask_"
    private const val CLERK = "aspect_clerk"
}
