package com.kevin.legion.service.cascade

import com.kevin.legion.service.tools.day.ChecklistAdds

/** What one answered turn of [GeminiTextLoop] has seen so far: its text, its writes and its filter counts. */
internal class TurnState {
    val text = StringBuilder()

    /** The reply's mood tag, taken off its text before anything reads it. */
    val mood = MoodHold()
    val writesDone = mutableListOf<String>()
    val writesUnconfirmed = mutableListOf<String>()
    val toolsRan = mutableListOf<String>()
    var readThrough = false
    var usage = GeminiTextLoop.Usage()
    var fillerContinued = 0
    var fillerAgain = false
    var verbatim = false
    var verbatimFrom: String? = null

    /** The words the phone said itself this turn ([speakVerbatim]), for [DiagFilter]'s repeat check. */
    var verbatimLine: String? = null
    var moneyDropped = 0
    var diagDropped = 0
    var trailingFillerDropped = 0

    /** The calls whose write code already said ([Listener.onCodeLine]), and how many lines. */
    val writesSaid = mutableListOf<String>()
    var codeLines = 0

    /** What the last code line named ([ScriptedLines.namesIn]), for the next round only; sentences dropped. */
    val saidNames = mutableListOf<String>()
    var saidDropped = 0

    /** Writes that failed and nothing has redone this turn, and sentences dropped ([UndoneClaimFilter]). */
    val undone = UndoneWrites()
    var undoneDropped = 0

    /** Files one write's result under done, unconfirmed or failed; true when it went through. */
    fun noteWrite(tool: String, args: org.json.JSONObject, response: org.json.JSONObject, confirmed: Boolean): Boolean {
        val done = confirmed && response.optBoolean("success", false)
        when {
            done -> writesDone.add(tool)
            !confirmed -> writesUnconfirmed.add(tool)
        }
        // A several-line add that went in only in part: its lines that did not go in still hold claims back.
        undone.record(tool, args, done, confirmed, ChecklistAdds.missedOf(response))
        return done
    }

    /** The next round's text is held: the round before was confirmed writes alone ([ClosingRound]). */
    var closingMayDrop = false

    /** A closing round's text was not spoken: it followed confirmed writes alone ([ClosingRound]). */
    var closingDropped = false

    /** Code's read ahead of round 1 ([GeminiTextLoop.answer]'s `routed`), and where it sits in the contents. */
    var router: RouterReads.Outcome? = null
    var seedAt = -1
    val seeded: Boolean get() = router?.seeded == true
}
