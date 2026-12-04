package com.kevin.legion.service.cascade

import android.content.Context
import com.kevin.legion.service.TextChatEngine
import com.kevin.legion.service.TextFailure
import com.kevin.legion.service.TextTurnResult
import com.kevin.legion.service.TypedTurnCall
import com.kevin.legion.service.TypedTurns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.json.JSONObject

/**
 * Typed chat answered by the engine (sprint 3b T5 PR3): a typed message is an ordinary `user` turn on
 * the engine's text route, the same route, the same relayed tools through the phone's one runner, the
 * same taint and confirm rules as a spoken turn (`docs/contracts/voice-wire-v1.md` section 6a, "Typed
 * chat"). Both doors call the same controller (ADR 0035): this builds no wire client of its own, it
 * drives an [EngineBrain] as a voice conversation does.
 *
 * **One brain per typed conversation, not per message.** The engine's carry (ADR 0090), its confirm
 * window and its follow-up spec live on the conversation id, which the brain keeps; a fresh brain per
 * message would make a typed "yes" an orphan. [newConversation] drops it. A typed conversation is
 * separate from a spoken one: a voice conversation in progress is left exactly as it is.
 *
 * **Crisis order, as for speech:** [com.kevin.legion.service.TypedChat] runs the phone's own check
 * first (the engine is never asked), and the engine's check still applies to what reaches it: its
 * `crisis` event ends the turn as [TextTurnResult.Crisis], and the panel shows the crisis card.
 *
 * **When the engine is not this phone's brain** (the switch off, not signed in, `brain: phone`, an attach
 * that got no answer) [phone] answers, as the phone loop does for a spoken turn: K3 is untouched here.
 * Once the engine has taken a turn of a typed conversation, a failure, or the engine not being the brain any
 * more on the next message, is said in words and never answered by the phone ([EngineBrainRules.UNREACHABLE_LINE]).
 */
internal class EngineTypedTurns(
    private val phone: TypedTurns,
    private val switchedOn: () -> Boolean,
    private val open: () -> EngineBrain?,
    /** A read-through mark the engine's turn made (a tool's name, or `engine`): for the audit and the ledger. */
    private val readThroughMark: (String) -> Unit = {},
    /**
     * This message is the engine brain's (answered, failed or refused), never the phone loop's: its remember
     * asks are the engine's to save, so the phone keeps none of them (one memory per ask).
     */
    private val engineTurn: () -> Unit = {},
    /** The engine's `done` for a message it answered: its status, and whether his save ask went unkept. */
    private val engineDone: (status: String, saveAskUnsaved: Boolean) -> Unit = { _, _ -> },
) : TypedTurns {
    /** One typed conversation: its brain, and whether the engine has taken a turn of it ([took]). */
    private class Conversation(val brain: EngineBrain) {
        @Volatile var took = false
    }

    @Volatile private var current: Conversation? = null

    constructor(
        context: Context,
        phone: TypedTurns,
        readThroughMark: (String) -> Unit,
        engineTurn: () -> Unit,
        engineDone: (status: String, saveAskUnsaved: Boolean) -> Unit,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    ) : this(
        phone,
        switchedOn = { EngineBrainSettings.on(context) },
        open = { EngineBrainOpen.open(context, scope) },
        readThroughMark = readThroughMark,
        engineTurn = engineTurn,
        engineDone = engineDone,
    )

    override fun needsKey(): Boolean = current == null && !switchedOn()

    override fun newConversation() {
        current = null
        phone.newConversation()
    }

    @Suppress("ReturnCount") // one exit per way a typed turn ends
    override suspend fun answer(call: TypedTurnCall): TextTurnResult {
        if (call.text.length > MAX_CHARS && switchedOn()) return failed(TOO_LONG).also { engineTurn() }
        val conversation = current ?: open()?.let { Conversation(it) }?.also { current = it }
            ?: return phone.answer(call)
        val engine = conversation.brain
        val start = engine.route(null, call.text, EngineBrain.RouteFacts(false, TurnKind.User, engineHeard = false))
        if (start == null) {
            // Once the engine has taken a turn of this conversation, the phone loop never answers the
            // next one (no fallback brain, ADR 0095): it is said in words and a new conversation starts
            // clean. Before that the engine was never the brain: the next message tries the attach again.
            if (conversation.took) return failed(EngineBrainRules.UNREACHABLE_LINE).also { engineTurn() }
            // Only if a New conversation has not already replaced it (the panel can start one mid-turn).
            if (current === conversation) current = null
            return phone.answer(call)
        }
        conversation.took = true
        engineTurn()
        return ask(engine, start, call)
    }

    /** The engine's turn [start] opened, as a typed result: its sentences, or crisis, or its failure in words. */
    private suspend fun ask(engine: EngineBrain, start: suspend () -> WireReply, call: TypedTurnCall): TextTurnResult {
        val listener = Marking(call)
        val result = try {
            engine.answer(start, null, call.executor, listener)
        } catch (e: CancellationException) {
            throw e
        } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") e: Exception) {
            // A malformed stream must end as a worded failure, never a crash in the panel's scope.
            return failed(TextChatEngine.failureWords(TextFailure.MODEL_ERROR, emptyList(), emptyList()))
        }
        // This turn's end: set by the answer that just returned (a cancel throws before it).
        engine.lastEnd?.let { engineDone(it.status, it.saveAskUnsaved) }
        return if (engine.takeCrisis()) TextTurnResult.Crisis else resultOf(result, listener.marked)
    }

    private fun resultOf(result: GeminiTextLoop.Result, marked: Boolean): TextTurnResult {
        val words = result.failureWords
        val outside = result.readThrough || marked
        return if (words != null || result.text.isBlank()) {
            TextTurnResult.Failed(result.failure ?: TextFailure.NO_TEXT, words ?: TextFailure.NO_TEXT.lead,
                result.writesDone, outside)
        } else {
            TextTurnResult.Reply(result.text, result.writesDone, outside)
        }
    }

    /** One turn's listener: the panel's tool lines, the engine's own tools, and whether outside text was read. */
    private inner class Marking(private val call: TypedTurnCall) : GeminiTextLoop.Listener {
        @Volatile var marked = false
            private set

        override fun onToolResult(name: String, args: JSONObject, response: JSONObject, ms: Long, writeDone: Boolean) =
            call.onToolResult(name, response)

        override fun onEngineTool(name: String, ok: Boolean, outcome: String) =
            call.onEngineTool(name, ok, outcome.take(MAX_OUTCOME_CHARS))

        override fun onReadThrough(source: String) {
            marked = true
            readThroughMark(source)
        }
    }

    private fun failed(words: String) =
        TextTurnResult.Failed(TextFailure.MODEL_ERROR, words, writesDone = emptyList(), readThroughTouched = false)

    companion object {
        /** The engine's `transcript` limit (`TurnRequestSerializer`). */
        const val MAX_CHARS = 4_000

        /** The engine's outcome token, kept short in the panel's audit line. */
        private const val MAX_OUTCOME_CHARS = 40
        const val TOO_LONG = "Not sent: the engine takes at most 4000 characters in one message."
    }
}
