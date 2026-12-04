package com.kevin.legion.service.cascade

import com.kevin.legion.service.ChatEntry
import com.kevin.legion.service.ChatTranscript
import com.kevin.legion.service.ReadThroughLedger
import com.kevin.legion.service.TextTurnResult
import com.kevin.legion.service.TypedChat
import com.kevin.legion.service.TypedTurnCall
import com.kevin.legion.service.TypedTurnPolicy
import com.kevin.legion.service.TypedTurnRecord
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

    /** Messages marked as the engine brain's: their remember asks are the engine's to save. */
    private var engineTurns = 0

    private fun turns(vararg brains: EngineBrain, on: Boolean = true): EngineTypedTurns {
        val queue = ArrayDeque(brains.toList())
        return EngineTypedTurns(
            phone,
            switchedOn = { on },
            open = { queue.removeFirstOrNull() },
            engineTurn = { engineTurns++ },
            engineDone = { status, unsaved -> ends += status to unsaved },
        )
    }

    /** Each engine `done` the typed turns passed on: its status, and `save_ask_unsaved`. */
    private val ends = mutableListOf<Pair<String, Boolean>>()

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
        val facts = body.getJSONObject("client_facts")
        assertEquals("a typed turn is not a test turn", false, facts.optBoolean("test_mode"))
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
                    event("sentence", """{"text": "Please call.", "line_id": "1.1.1", "role": "answer"}"""),
                    event("crisis", """{"text": "Please call."}"""),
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
    fun `an engine that is not the brain leaves the phone loop to answer, then is asked again`() = runBlocking {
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

    @Test
    fun `after an engine turn, a message it cannot route is said in words, not the phone loop`() = runBlocking {
        val wire = FakeEngineWire().also { it.textAnswers.add(said("One.")); it.textAnswers.add(said("Three.")) }
        val t = turns(brain(this, wire))
        assertTrue(t.answer(call("first")) is TextTurnResult.Reply)
        // A blank message is one the engine's route will not post: the same null as an engine that went away.
        val gone = t.answer(call("   "))
        assertEquals(EngineBrainRules.UNREACHABLE_LINE, (gone as TextTurnResult.Failed).words)
        assertTrue("the phone loop never answers mid-conversation", phoneCalls.isEmpty())
        // The conversation is kept: the next message is still the engine's, in the same conversation.
        assertEquals("Three.", (t.answer(call("third")) as TextTurnResult.Reply).text)
        assertEquals("c1", wire.texts[1].getString("conversation_id"))
        assertTrue(phoneCalls.isEmpty())
    }

    @Test
    fun `before any engine turn, a message it cannot route is the phone loop, as with the switch off`() = runBlocking {
        val wire = FakeEngineWire().also { it.textAnswers.add(said("Engine.")) }
        val t = turns(brain(this, wire))
        assertEquals("phone loop", (t.answer(call("   ")) as TextTurnResult.Reply).text)
        assertEquals(listOf("   "), phoneCalls)
    }

    @Test
    fun `only a message the phone loop answers is left to the phone to save its remember ask`() = runBlocking {
        val off = FakeEngineWire().also { it.attachAnswer = json(200, """{"brain": "phone"}""") }
        val on = FakeEngineWire().also { it.textAnswers.add(said("Saved.")) }
        val t = turns(brain(this, off), brain(this, on))
        t.answer(call("remember that the bins go out on Tuesday"))
        assertEquals("the phone loop answered: the phone saves", 0, engineTurns)
        t.answer(call("remember that the spare key is in the blue tin"))
        assertEquals("the engine answered: the engine saves", 1, engineTurns)
        // The engine cannot be reached mid-conversation: nobody answered, so nobody saves.
        t.answer(call("   "))
        assertEquals(2, engineTurns)
        assertEquals(listOf("remember that the bins go out on Tuesday"), phoneCalls)
    }

    @Test
    fun `the engine's done is passed on with its save ask verdict, and an old engine's reads as none`() = runBlocking {
        val wire = FakeEngineWire().also {
            it.textAnswers.add(
                stream(
                    event("turn", """{"turn_id": "t1", "conversation_id": "c1", "seq": 1}"""),
                    event("sentence", """{"text": "Got it.", "line_id": "1.1.1", "role": "answer"}"""),
                    event("sentence", """{"text": "That wasn't saved.", "line_id": "1.1.2", "role": "answer"}"""),
                    event("done", """{"status": "done", "save_ask_unsaved": true}"""),
                ),
            )
            it.textAnswers.add(said("Noted."))
        }
        val t = turns(brain(this, wire))
        t.answer(call("remember that the gate code is 4417"))
        t.answer(call("remember that the bins go out on Tuesday"))
        assertEquals(listOf("done" to true, "done" to false), ends)
    }

    @Test
    fun `an engine error or a message too long for it leaves nothing for the phone to save`() = runBlocking {
        val wire = FakeEngineWire().also {
            it.textAnswers.add(
                stream(
                    event("turn", """{"turn_id": "t1", "conversation_id": "c1", "seq": 1}"""),
                    event("error", """{"words": "The engine could not answer that."}"""),
                ),
            )
        }
        val t = turns(brain(this, wire))
        assertTrue(t.answer(call("remember that the gate code is 4417")) is TextTurnResult.Failed)
        assertEquals(1, engineTurns)
        assertEquals("a failed end is no answer: the phone keeps nothing", listOf("failed" to false), ends)
        assertTrue(t.answer(call("remember " + "x".repeat(EngineTypedTurns.MAX_CHARS))) is TextTurnResult.Failed)
        assertEquals(2, engineTurns)
        assertTrue(phoneCalls.isEmpty())
    }

    @Test
    fun `a typed turn that read outside text marks it and the next stays in that conversation`() = runBlocking {
        val marks = mutableListOf<String>()
        val wire = FakeEngineWire().also {
            it.textAnswers.add(
                stream(
                    event("turn", """{"turn_id": "t1", "conversation_id": "c1", "seq": 1}"""),
                    event("sentence", """{"text": "A page says so.", "line_id": "1.1.1", "role": "answer"}"""),
                    event("done", """{"status": "done", "tainted": true}"""),
                ),
            )
            it.textAnswers.add(said("Nothing was changed."))
        }
        val queue = ArrayDeque(listOf(brain(this, wire)))
        val t = EngineTypedTurns(
            phone,
            switchedOn = { true },
            open = { queue.removeFirstOrNull() },
            readThroughMark = { marks.add(it) },
        )
        val first = t.answer(call("look it up")) as TextTurnResult.Reply
        assertTrue("the outside read is carried to the panel's ledger", first.readThroughTouched)
        assertTrue(marks.isNotEmpty())
        // His "yes" is the second turn of the SAME engine conversation, which is where the engine's
        // carry (no write after outside text) and its waiting confirm live.
        t.answer(call("yes"))
        assertEquals("c1", wire.texts[1].getString("conversation_id"))
        assertEquals("yes", wire.texts[1].getString("transcript"))
        val facts = wire.texts[1].getJSONObject("client_facts")
        assertEquals("a typed turn is never a test turn", false, facts.optBoolean("test_mode"))
    }

    @Test
    fun `the engine crisis check through typed chat shows the card, records nothing, shows no reply`() = runBlocking {
        val wire = FakeEngineWire().also {
            it.textAnswers.add(
                stream(
                    event("turn", """{"turn_id": "t1", "conversation_id": "c1", "seq": 1}"""),
                    event("sentence", """{"text": "Please call.", "line_id": "1.1.1", "role": "answer"}"""),
                    event("crisis", """{"text": "Please call."}"""),
                    event("done", """{"status": "crisis", "end": true}"""),
                ),
            )
        }
        var panel = ChatTranscript()
        var crises = 0
        val records = mutableListOf<TypedTurnRecord>()
        val chat = TypedChat(
            scope = this,
            turns = turns(brain(this, wire)),
            hasKey = { false },
            isOnline = { true },
            isCrisis = { false }, // the phone's own check did not fire: only the engine's does
            runTool = { _, _, _, _, _, _ -> JSONObject() },
            speakerName = { "Alfred" },
            onCrisis = { crises++ },
            record = { records.add(it) },
            readPanel = { panel },
            updatePanel = { panel = it(panel) },
            ledger = ReadThroughLedger(),
        )
        assertEquals(TypedTurnPolicy.Decision.Send, chat.onTyped("made up words"))
        while (chat.inFlight) delay(1)
        delay(20) // the result is shown just after the turn's last in-flight edge
        assertEquals(1, crises)
        assertTrue(records.isEmpty())
        assertTrue(
            "no assistant reply is shown for a crisis",
            panel.entries.none { it.kind == ChatEntry.Kind.ASSISTANT },
        )
        assertTrue(phoneCalls.isEmpty())
    }
}
