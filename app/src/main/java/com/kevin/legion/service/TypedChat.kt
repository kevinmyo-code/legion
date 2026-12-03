package com.kevin.legion.service

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONObject

/** One finished typed exchange, handed to the recorder (episodic memory and the audit trail). */
data class TypedTurnRecord(
    val turnSeq: Long,
    val userText: String,
    /** The reply shown, or blank when the turn failed. */
    val replyText: String,
    /** A read-through tool ran this turn: keep it out of episodic memory and redact the reply. */
    val readThrough: Boolean,
)

/**
 * Typed chat, end to end (Kevin, 2026-10-27: typed chat goes to a normal text model, voice stays on
 * Gemini Live). Owned by [LiveSessionController], which supplies the shared pieces - the same tool
 * runner, and [turns] (what answers: the engine when it is the brain, the phone's own text loop
 * otherwise, sprint 3b T5 PR3) - and never hands this class the Live session at all. That absence is
 * the guarantee: a typed message cannot open a
 * socket, claim the microphone, deafen the wake word or touch the follow-up window, because nothing
 * here can reach any of them.
 *
 * The panel ([AssistantChatStore]) is both what the person sees and the text model's history, so a
 * typed follow-up to something just said aloud has that spoken exchange in front of it.
 *
 * Every dependency is a constructor parameter so `TypedChatTest` drives it with a fake transport
 * and no Context.
 */
@Suppress("LongParameterList")
class TypedChat(
    private val scope: CoroutineScope,
    private val turns: TypedTurns,
    private val hasKey: () -> Boolean,
    private val isOnline: () -> Boolean,
    private val isCrisis: (String) -> Boolean,
    /** [userText] is the typed message of the turn - `clear_codes`' yes-check reads it. */
    private val runTool: suspend (
        name: String,
        args: JSONObject,
        readThrough: Boolean,
        turnSeq: Long,
        userText: String,
        /** The person's turn number on [ReadThroughLedger], for the one write guard (#558). */
        ledgerTurn: Long,
    ) -> JSONObject,
    private val speakerName: () -> String?,
    private val onCrisis: () -> Unit,
    /** A tool the engine ran on its own side, for the audit (the panel line is drawn here). */
    private val onEngineTool: (name: String, ok: Boolean, outcome: String) -> Unit = { _, _, _ -> },
    /** True when a typed turn starts, false when it ends: the controller's phase hook. */
    private val onInFlightChanged: (Boolean) -> Unit = {},
    private val record: (TypedTurnRecord) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    private val readPanel: () -> ChatTranscript = { AssistantChatStore.transcript.value },
    private val updatePanel: ((ChatTranscript) -> ChatTranscript) -> Unit = { AssistantChatStore.update(it) },
    private val ledger: ReadThroughLedger = ReadThroughLedger.shared,
) {
    /** A typed turn is being answered. Main-thread confined, like the controller that owns this. */
    var inFlight: Boolean = false
        private set

    /** Routes one typed message. Returns the decision taken, for the caller's logging and tests. */
    fun onTyped(text: String): TypedTurnPolicy.Decision {
        val typed = text.trim()
        val decision = TypedTurnPolicy.decide(
            hasText = typed.isNotEmpty(),
            crisis = typed.isNotEmpty() && isCrisis(typed),
            // The engine answers on its own key: the phone's Gemini key matters only to the phone loop.
            hasKey = hasKey() || !turns.needsKey(),
            online = isOnline(),
            textTurnInFlight = inFlight,
        )
        when (decision) {
            TypedTurnPolicy.Decision.Ignore -> Unit
            // The crisis card is the whole response; the message is not sent and not recorded as sent.
            TypedTurnPolicy.Decision.Crisis -> onCrisis()
            is TypedTurnPolicy.Decision.Refuse -> updatePanel { it.notSent(typed, decision.reason.words) }
            TypedTurnPolicy.Decision.Send -> send(typed)
        }
        return decision
    }

    private fun send(typed: String) {
        // History is read BEFORE this message joins the panel, so it is not sent twice.
        val panelNow = readPanel()
        val history = TextChatEngine.capHistory(panelNow.textHistory())
        // A spoken mail or web reply in the panel is in the model's history: this turn may repeat it.
        val heldRead = panelNow.holdsReadThrough
        // ADR 0090: the one ledger decides whether a read in this turn or the one before refuses a write.
        val ledgerTurn = ledger.current()
        updatePanel { it.withSpeaker(speakerName()).typedSent(typed) }
        inFlight = true
        onInFlightChanged(true)
        val turnSeq = clock()
        // His turn, counted as on voice: a calendar remove question is answerable in the next one (EventRemoval).
        com.kevin.legion.service.tools.day.EventRemoval.turnStarted()
        scope.launch {
            val result = try {
                turns.answer(
                    TypedTurnCall(
                        text = typed,
                        history = history,
                        executor = { name, args, readThrough ->
                            runTool(name, args, readThrough, turnSeq, typed, ledgerTurn)
                        },
                        onToolResult = { name, response -> showToolLine(name, response) },
                        onEngineTool = { name, ok, outcome ->
                            showToolLine(name, JSONObject().put("success", ok))
                            onEngineTool(name, ok, outcome)
                        },
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") e: Exception) {
                // Building the instruction failed before any model call or tool ran.
                TextTurnResult.Failed(
                    TextFailure.MODEL_ERROR,
                    TextChatEngine.failureWords(TextFailure.MODEL_ERROR, emptyList(), emptyList()),
                    writesDone = emptyList(),
                    readThroughTouched = false,
                )
            } finally {
                inFlight = false
                onInFlightChanged(false)
            }
            // No turn is recorded after a crisis: the controller forgets the conversation at once.
            if (!show(result, ledgerTurn, heldRead)) return@launch
            record(
                TypedTurnRecord(
                    turnSeq = turnSeq,
                    userText = typed,
                    replyText = (result as? TextTurnResult.Reply)?.text.orEmpty(),
                    readThrough = result.readThroughTouched || heldRead,
                ),
            )
        }
    }

    /** The result in the panel. False when it was the crisis card, which is the whole response. */
    private fun show(result: TextTurnResult, ledgerTurn: Long, heldRead: Boolean): Boolean {
        when (result) {
            is TextTurnResult.Reply -> {
                ledger.answered(ledgerTurn)
                updatePanel {
                    it.withSpeaker(speakerName()).typedReplied(result.text, result.readThroughTouched || heldRead)
                }
            }
            is TextTurnResult.Failed -> updatePanel { it.typedFailed(result.words) }
            // The engine's own check fired: the card is the whole response, as for the phone's check.
            TextTurnResult.Crisis -> {
                updatePanel { it.typedFailed(CRISIS_PANEL_NOTE) }
                onCrisis()
                return false
            }
        }
        return true
    }

    private companion object {
        /** Shown under his message when the engine's own crisis check answered it (the card is the response). */
        const val CRISIS_PANEL_NOTE = "Not answered: this was handled as a crisis check."
    }

    /**
     * The panel's tool line, the same rule as voice: only a result carrying an explicit `success`
     * gets a line, so nothing reads "Done" over a result nobody checked (CLAUDE.md sec 7).
     */
    private fun showToolLine(name: String, response: JSONObject) {
        if (!response.has("success")) return
        val ok = response.optBoolean("success", false)
        val detail = if (ok) null else response.optString("message").takeIf { it.isNotBlank() }
        updatePanel { it.tool(name, ok, detail) }
    }
}
