package com.kevin.legion.service.cascade

import com.kevin.legion.service.TextTurnResult
import com.kevin.legion.service.TypedTurnCall
import com.kevin.legion.service.TypedTurns
import com.kevin.legion.service.cascade.FakeEngineWire.Companion.event
import com.kevin.legion.service.cascade.FakeEngineWire.Companion.json
import com.kevin.legion.service.cascade.FakeEngineWire.Companion.sse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Sprint 3b T5 PR3: a typed message is an ordinary `user` turn on the engine's text route, in one engine
 * conversation per typed conversation, with the engine's own crisis check and engine-run tool lines.
 * A fake engine behind the wire; invented words only. Robolectric only for `org.json`.
 */
@RunWith(RobolectricTestRunner::class)
class EngineTypedTurnsTest {
    private val open = EngineBrainRules.DeviceState(locked = false, screenOn = true)
    private val phoneCalls = mutableListOf<String>()
    private val phone = object : TypedTurns {
        override suspend fun answer(call: TypedTurnCall): TextTurnResult {
            phoneCalls.add(call.text)
            return TextTurnResult.Reply("phone loop", emptyList(), false)
        }

        override fun needsKey() = true

        override fun newConversation() = Unit
    }

    private suspend fun brain(scope: CoroutineScope, wire: FakeEngineWire): EngineBrain {
        val b = EngineBrain(wire, scope, { open }, {}, tail = scope)
        b.attach { EngineLimbManifest.Offer(JSONObject(), emptyMap(), emptyMap()) }
        while (b.state == EngineBrain.State.ATTACHING) delay(1)
        return b
    }

    private fun turns(vararg brains: EngineBrain, on: Boolean = true): EngineTypedTurns {
        val queue = ArrayDeque(brains.toList())
        return EngineTypedTurns(phone, switchedOn = { on }, open = { queue.removeFirstOrNull() })
    }

    private val toolLines = mutableListOf<String>()
    private val panelLines = mutableListOf<String>()

    private fun call(text: String) = TypedTurnCall(
        text = text,
        history = emptyList(),
        executor = { _, _, _ -> JSONObject().put("success", true) },
        onToolResult = { name, _ -> panelLines.add(name) },
        onEngineTool = { name, ok, outcome -> toolLines.add("$name:$ok:$outcome") },
    )

    private fun stream(vararg events: String) = sse(events.joinToString("\n"))

    private fun said(text: String, convo: String = "c1") = stream(
        event("turn", """{"turn_id": "t-$text", "conversation_id": "$convo", "seq": 1}"""),
        event("sentence", """{"text": "$text", "line_id": "1.1.1", "role": "answer"}"""),
        event("done", """{"status": "done"}"""),
    )

    @Test
    fun `a typed message is one user turn with its words as the transcript, and no audio`() = runBlocking {
        val wire = FakeEngineWire().also { it.textAnswers.add(said("Two things.")) }
        val result = turns(brain(this, wire)).answer(call("what is due"))
        assertTrue(result is TextTurnResult.Reply)
        assertEquals("Two things.", (result as TextTurnResult.Reply).text)
        val body = wire.texts.single()
        assertEquals("user", body.getString("kind"))
        assertEquals("what is due", body.getString("transcript"))
        assertFalse(body.has("audio"))
        assertEquals(false, body.getBoolean("speak"))
        assertEquals("a typed turn is not a test turn", false, body.getJSONObject("client_facts").optBoolean("test_mode"))
        assertTrue(phoneCalls.isEmpty())
    }

    @Test
    fun `the second message stays in the engine conversation and a new conversation starts another`() = runBlocking {
        val wire = FakeEngineWire().also { it.textAnswers.add(said("One.")); it.textAnswers.add(said("Two.")) }
        val second = FakeEngineWire().also { it.textAnswers.add(said("Three.", "c2")) }
        val t = turns(brain(this, wire), brain(this, second))
        t.answer(call("first"))
        t.answer(call("second"))
        assertNull("the first turn opens the conversation", wire.texts[0].optString("conversation_id").ifBlank { null })
        assertEquals("c1", wire.texts[1].getString("conversation_id"))
        t.newConversation()
        t.answer(call("third"))
        assertNull(second.texts.single().optString("conversation_id").ifBlank { null })
    }

    @Test
    fun `the engine's own crisis check ends the turn as a crisis`() = runBlocking {
        val wire = FakeEngineWire().also {
            it.textAnswers.add(
                stream(
                    event("turn", """{"turn_id": "t1", "conversation_id": "c1", "seq": 1}"""),
                    event("sentence", """{"text": "Please call the helpline.", "line_id": "1.1.1", "role": "answer"}"""),
                    event("crisis", """{"text": "Please call the helpline."}"""),
                    event("done", """{"status": "crisis", "end": true}"""),
                ),
            )
        }
        assertEquals(TextTurnResult.Crisis, turns(brain(this, wire)).answer(call("made up words")))
    }

    @Test
    fun `an engine tool is reported by name and outcome, a relayed one only through the runner`() = runBlocking {
        val wire = FakeEngineWire().also {
            it.textAnswers.add(
                stream(
                    event("turn", """{"turn_id": "t1", "conversation_id": "c1", "seq": 1}"""),
                    event("tool", """{"name": "read_calendar", "ok": true, "outcome": "ok"}"""),
                    event("sentence", """{"text": "Nothing on.", "line_id": "1.1.1", "role": "answer"}"""),
                    event("done", """{"status": "done"}"""),
                ),
            )
        }
        turns(brain(this, wire)).answer(call("anything on"))
        assertEquals(listOf("read_calendar:true:ok"), toolLines)
    }

    @Test
    fun `an engine that is not the brain leaves the phone loop to answer, and the next message asks again`() = runBlocking {
        val off = FakeEngineWire().also { it.attachAnswer = json(200, """{"brain": "phone"}""") }
        val on = FakeEngineWire().also { it.textAnswers.add(said("Engine now.")) }
        val t = turns(brain(this, off), brain(this, on))
        val first = t.answer(call("hello"))
        assertEquals("phone loop", (first as TextTurnResult.Reply).text)
        assertEquals(listOf("hello"), phoneCalls)
        assertTrue(off.texts.isEmpty())
        assertEquals("Engine now.", (t.answer(call("again")) as TextTurnResult.Reply).text)
    }

    @Test
    fun `an error from the engine is said in words and never answered by the phone`() = runBlocking {
        val wire = FakeEngineWire().also {
            it.textAnswers.add(
                stream(
                    event("turn", """{"turn_id": "t1", "conversation_id": "c1", "seq": 1}"""),
                    event("error", """{"words": "The engine could not answer that."}"""),
                ),
            )
        }
        val result = turns(brain(this, wire)).answer(call("hello"))
        assertTrue(result is TextTurnResult.Failed)
        assertEquals("The engine could not answer that.", (result as TextTurnResult.Failed).words)
        assertTrue(phoneCalls.isEmpty())
    }

    @Test
    fun `the phone's own key matters only while the engine is not the brain`() = runBlocking {
        assertFalse(turns(on = true).needsKey())
        assertTrue(turns(on = false).needsKey())
        val wire = FakeEngineWire().also { it.textAnswers.add(said("Hi.")) }
        val t = turns(brain(this, wire), on = false)
        t.answer(call("hi"))
        assertFalse("with a brain open the engine is answering", t.needsKey())
    }

    @Test
    fun `a message longer than the engine takes is refused in words and sent nowhere`() = runBlocking {
        val wire = FakeEngineWire()
        val result = turns(brain(this, wire)).answer(call("x".repeat(EngineTypedTurns.MAX_CHARS + 1)))
        assertEquals(EngineTypedTurns.TOO_LONG, (result as TextTurnResult.Failed).words)
        assertTrue(wire.texts.isEmpty())
    }
}
