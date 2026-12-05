package com.kevin.legion.service.cascade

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
     * A call that acts: anything but a pure read ([ToolReads], the one read list), judged on the tool
     * it stands for. Every write acts, and so does an action that is no write (a skip, the volume, a
     * timer, an alarm, a screen, a phone call). It claims its turn before it runs (the session's
     * `writeCalled`), so his next words never carry that turn into a second run of it
     * ([CascadeRules.newSpeech]).
     */
    fun acts(name: String, args: JSONObject): Boolean =
        LiveSurface.resolve(name, args).let { !ToolReads.isRead(it.name, it.args) }

    /**
     * Whether a call that came back goes in the turn's done list, which a cut turn records as "Already
     * done and confirmed" so the next turn does not repeat it: a write the loop counted done, or an
     * action that is no write that came back `success: true`, as a phone command's is
     * ([PhoneCommands.Marks.done]).
     */
    fun done(name: String, args: JSONObject, response: JSONObject, writeDone: Boolean): Boolean =
        writeDone || (acts(name, args) && !CascadeRules.isWrite(name, args) && response.optBoolean("success", false))
}
