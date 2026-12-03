package com.kevin.legion.service

import org.json.JSONArray
import org.json.JSONObject

/**
 * Everything one typed message hands to whatever answers it (sprint 3b T5 PR3). [executor] is the
 * controller's one tool runner, the same function the voice path calls (ADR 0035), so no tool has a
 * second implementation. [onToolResult] draws the panel's tool line; [onEngineTool] reports a tool the
 * engine ran on its own side (a name, whether it worked, the engine's outcome token), which the panel
 * and the audit show like a phone-run one.
 */
class TypedTurnCall(
    val text: String,
    /** The panel's earlier lines, oldest first, already capped. Only the phone's own loop reads them. */
    val history: List<ChatTurn>,
    val executor: TextToolExecutor,
    val onToolResult: (name: String, response: JSONObject) -> Unit,
    val onEngineTool: (name: String, ok: Boolean, outcome: String) -> Unit,
)

/**
 * What answers a typed message. The engine ([com.kevin.legion.service.cascade.EngineTypedTurns]) is the
 * brain when it is on; [PhoneTypedTurns] is the phone's own text loop, the answer when the engine is
 * not this phone's brain (the switch off, or an attach that got no answer: K3 is not changed here).
 * [TypedChat] owns the crisis check, the busy rule and the panel; this owns only the answer.
 */
interface TypedTurns {
    /** Answers [call]. Never throws except a cancellation: a failure is a worded [TextTurnResult.Failed]. */
    suspend fun answer(call: TypedTurnCall): TextTurnResult

    /** True when answering needs the phone's own Gemini key (the phone loop); the engine uses its own. */
    fun needsKey(): Boolean

    /** "New conversation": the next message starts a fresh conversation on whatever answers. */
    fun newConversation()
}

/** The phone's own typed loop ([TextChatEngine]) behind the seam: the engine-absent answer. */
class PhoneTypedTurns(
    private val engine: TextChatEngine,
    private val systemParts: suspend () -> List<String>,
    private val declarations: () -> JSONArray,
) : TypedTurns {
    override suspend fun answer(call: TypedTurnCall): TextTurnResult = engine.answer(
        systemParts = systemParts(),
        history = call.history,
        message = call.text,
        declarations = declarations(),
        executor = call.executor,
        onToolResult = call.onToolResult,
    )

    override fun needsKey() = true

    override fun newConversation() = Unit
}
