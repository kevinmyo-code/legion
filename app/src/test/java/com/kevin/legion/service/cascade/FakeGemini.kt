package com.kevin.legion.service.cascade

import org.json.JSONObject
import java.util.Collections

/** A Gemini transport that answers each POST through [answer] and records model and body. */
internal class FakeGemini(
    val answer: suspend (model: String, body: JSONObject, onEvent: (JSONObject) -> Unit) -> StreamOutcome,
) : GeminiStreamTransport {
    val calls: MutableList<Pair<String, JSONObject>> = Collections.synchronizedList(mutableListOf())

    override suspend fun stream(model: String, body: JSONObject, onEvent: (JSONObject) -> Unit): StreamOutcome {
        calls.add(model to JSONObject(body.toString()))
        return answer(model, body, onEvent)
    }
}
