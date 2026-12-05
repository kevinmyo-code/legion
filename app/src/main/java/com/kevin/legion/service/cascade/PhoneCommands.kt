package com.kevin.legion.service.cascade

import com.kevin.legion.service.ReadThroughLedger
import com.kevin.legion.service.ReadThroughWriteGuard
import com.kevin.legion.service.TextToolExecutor
import com.kevin.legion.service.local.LocalAction
import com.kevin.legion.service.local.LocalCommand
import com.kevin.legion.service.local.LocalCommandMatcher
import com.kevin.legion.service.local.LocalCommandPlan
import com.kevin.legion.service.local.LocalCommandRunner
import com.kevin.legion.service.local.LocalMatch
import com.kevin.legion.service.local.Utterance
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * ADR 0088's simple commands on the cascade (2026-12-05): a timer, an alarm, pause/resume/next/
 * previous, volume or clearing ticked lines is done by the phone with no model round, before the
 * router's read (ADR 0097) and before the model. A miss changes nothing: the same words go to the
 * model exactly as before.
 *
 * The words are the cascade's own final transcript, the one the model would act on, read by
 * [LocalCommandMatcher] and then by [PhoneCommandDoubts]: every word accounted for by one command
 * and nothing that makes the reading doubtful, or a miss. Vosk's per-word confidence floor does not
 * apply (there is none to read); what stands in for it is the gate every transcript already passes
 * before the model ([SttGuard]: noise and other languages dropped), plus a voiced clip for a
 * one-word command, so a burst read as "Pause." is never acted on.
 *
 * Only his first turn of a conversation he opened by a tap or the wake word, with nothing said to
 * him before it ([PhoneCommandConversation]). A later turn may answer what was just said ("Next."
 * after the first of three events), which this matcher cannot see.
 */
internal object PhoneCommands {

    /** What the session knows of his turn once its final words are in hand, before routing. */
    data class Turn(
        /** The "Simple commands on the phone" switch, read when the conversation opened. */
        val on: Boolean,
        /** His first turn of a conversation he opened, with nothing said to him first ([PhoneCommandConversation]). */
        val first: Boolean,
        /** These words are this clip's own transcript: no words carried from before, none recovered. */
        val ownWords: Boolean,
        /** The clip's voiced time ([SttGuard.voicedMs]); null when not measured. */
        val voicedMs: Long?,
        /** The phone's loop answers: no engine brain, and the engine did not hear this clip. */
        val phoneBrain: Boolean,
        /** A draft already asked the model on these words ([SpeculativeAnswer]). */
        val drafted: Boolean,
        /** The turn starts marked read-through (ADR 0090's one-turn carry, [ReadThroughCarry]). */
        val startMarked: Boolean,
        /** His turn on the shared [ReadThroughLedger]. */
        val ledgerTurn: Long,
        /** An alarm or timer is ringing: a pause or a volume change may be meant for it ([PhoneCommandDoubts]). */
        val ringing: Boolean,
    )

    sealed interface Decision {
        /** Done on the phone: [action] is the same call the model would make ([LocalCommandPlan]). */
        data class Hit(val command: LocalCommand, val action: LocalAction.Tool) : Decision

        /** The model answers; [reason] is a log token, never his words. */
        data class Miss(val reason: String) : Decision
    }

    /** One tool call a hit made, as it came back. */
    class Call(val name: String, val args: JSONObject, val response: JSONObject, val ms: Long)

    /** What a hit did: its call and the words to say, the tool's own. */
    class Ran(val call: Call, val words: String)

    /**
     * The turn's record as a hit tells it, in the model loop's order: its call is marked before it
     * runs ([GeminiTextLoop] tells `onToolCalls` first), so his next words, during the run or after it,
     * are his next turn and never carry the action into a second run ([CascadeRules.newSpeech]).
     */
    interface Marks {
        /** Before the tool runs. False when his next words already took the turn over: it does not run. */
        fun starting(name: String): Boolean

        /** A refusal ran nothing: the turn called no tool after all, and the model answers it. */
        fun unrun(name: String)

        /**
         * An action that is no write came back done: a cut turn's record says it was already done, as it
         * says of a write. A write's own result tells the record ([answer]).
         */
        fun done(name: String)
    }

    /** Whether [heard], on [turn], is done on the phone. Pure: [ledger] is only read. */
    fun decide(
        heard: String,
        turn: Turn,
        companionName: String,
        ledger: ReadThroughLedger = ReadThroughLedger.shared,
    ): Decision {
        val gate = gate(turn)
        val matched = if (gate == null) command(heard, companionName, turn.ringing) else null
        // Every command the cascade takes is a tool call: a screen or a dismissal never reaches here.
        val action = matched?.let { LocalCommandPlan.of(it) as? LocalAction.Tool }
        if (matched == null || action == null) return Decision.Miss(gate ?: "not_a_command")
        val unvoiced = oneWord(heard) && (turn.voicedMs ?: 0L) < SttGuard.MIN_VOICED_MS
        val refused = when {
            unvoiced -> "unvoiced"
            refusedByGuard(action, heard, companionName, turn, ledger) -> "guard"
            else -> null
        }
        return refused?.let { Decision.Miss(it) } ?: Decision.Hit(matched, action)
    }

    /** Why [turn] is not one the phone may take, before any word is read; null when it may. */
    private fun gate(turn: Turn): String? = when {
        !turn.on -> "off"
        !turn.first -> "not_first_turn"
        !turn.phoneBrain -> "engine"
        turn.drafted -> "drafted"
        !turn.ownWords -> "carried_words"
        else -> null
    }

    /**
     * The command [heard] is, on the cascade's stricter reading, or null. Also asked before a draft
     * starts: a turn that would be a hit is never drafted, so no model round runs for it.
     */
    fun command(heard: String, companionName: String, ringing: Boolean): LocalCommand? {
        val hit = LocalCommandMatcher(companionName).match(Utterance(heard)) as? LocalMatch.Hit ?: return null
        return hit.command.takeUnless { PhoneCommandDoubts.doubtful(it, heard, companionName, ringing) }
    }

    /**
     * Runs a hit's tool through [tools], the turn's own executor, so every guard, audit row and the
     * write guard apply exactly as to the model's call. Told to [marks] before it runs and as it comes
     * back, and never cut in half, as the loop runs every call: a cut waits for it. Null when a guard
     * refused the call and nothing ran: the model answers, and says so in its own words.
     */
    suspend fun run(
        hit: Decision.Hit,
        tools: TextToolExecutor,
        marks: Marks,
        now: () -> Long = System::currentTimeMillis,
    ): Ran? {
        val name = hit.action.name
        val args = JSONObject(hit.action.args)
        if (!marks.starting(name)) return null
        val startedAt = now()
        val response = withContext(NonCancellable) {
            tools.run(name, args, false).also {
                if (unrun(it)) {
                    marks.unrun(name)
                } else if (!CascadeRules.isWrite(name, args) && it.optBoolean("success", false)) {
                    marks.done(name)
                }
            }
        }
        val call = Call(name, args, response, now() - startedAt)
        return if (unrun(response)) null else Ran(call, LocalCommandRunner.spoken(response))
    }

    /**
     * The turn's answer from [ran], told to [listener] as the loop tells it a model turn: the call's
     * result (the timing readout's tool row, a write counted done), then the words. No model round.
     * The call itself was marked before it ran ([Marks.starting]), so it is not told again here.
     * A write that went through is told as the loop tells one ([ScriptedLines.factOf], then a code
     * line): its words are the write's line, heard only once they play whole, and owed otherwise.
     */
    fun answer(ran: Ran, listener: GeminiTextLoop.Listener): GeminiTextLoop.Result {
        val call = ran.call
        val write = CascadeRules.isWrite(call.name, call.args)
        val writeDone = write && call.response.optBoolean("success", false)
        listener.onToolResult(call.name, call.args, call.response, call.ms, writeDone)
        val fact = if (write) ScriptedLines.factOf(call.name, call.args, call.response, writeDone, true) else null
        fact?.let { listener.onWriteFact(it) }
        val codeLine = fact?.takeIf { it.said } != null
        if (codeLine) listener.onCodeLine(ran.words, listOfNotNull(fact)) else listener.onText(ran.words)
        return GeminiTextLoop.Result(
            text = ran.words,
            failure = null,
            failureWords = null,
            writesDone = listOfNotNull(call.name.takeIf { writeDone }),
            toolsRan = listOf(call.name),
            readThrough = false,
            usage = GeminiTextLoop.Usage(),
            codeLines = if (codeLine) 1 else 0,
        )
    }

    /** `hit=<command>` or `miss=<reason>`: tokens only, never his words. */
    fun line(d: Decision): String = when (d) {
        is Decision.Hit -> "phone_command hit=${d.command::class.simpleName?.lowercase()}"
        is Decision.Miss -> "phone_command miss=${d.reason}"
    }

    /**
     * The model's own call would be refused before it ran: a one-word write ([LoneWordWriteGuard]),
     * or a write after outside text in this turn or the one before ([ReadThroughWriteGuard], ADR
     * 0090). Asked without the side effect of [ReadThroughWriteGuard.check]: [ReadThroughLedger.mayWrite]
     * lifts a carry only when told his words asked, and here it is told they did not.
     */
    private fun refusedByGuard(
        action: LocalAction.Tool,
        heard: String,
        companionName: String,
        turn: Turn,
        ledger: ReadThroughLedger,
    ): Boolean {
        val args = JSONObject(action.args)
        val loneWord = LoneWordWriteGuard.refusal(action.name, args, heard, companionName, false) != null
        val marked = turn.startMarked || !ledger.mayWrite(turn.ledgerTurn, false)
        return loneWord || (marked && !ReadThroughWriteGuard.runsAfterRead(action.name, args))
    }

    /**
     * A refusal that ran nothing and whose words are written for the model, never to be said: the
     * read-through guard, a held lone word, or a write his next words took over ([SUPERSEDED]).
     */
    private fun unrun(response: JSONObject): Boolean =
        response.optBoolean("read_through", false) || response.optBoolean("needs_yes", false) ||
            response.optBoolean(SUPERSEDED, false)

    private fun oneWord(heard: String): Boolean = LocalCommandMatcher.tokens(heard).size <= 1

    /**
     * On a write the executor did not run because his next words took the turn over. Without it, a
     * clear-ticked hit taken over that way would come back as a failed result whose message is written
     * for the model ("Say nothing about it."), and the phone would say that aloud.
     */
    const val SUPERSEDED = "superseded"
}
