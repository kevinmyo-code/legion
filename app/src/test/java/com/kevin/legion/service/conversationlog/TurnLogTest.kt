package com.kevin.legion.service.conversationlog

import com.kevin.legion.backend.engine.EngineFailure
import com.kevin.legion.backend.engine.EngineHttpException
import com.kevin.legion.service.LiveAudit
import com.kevin.legion.service.TypedChatAudit
import com.kevin.legion.service.TypedTurnRecord
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #450: each finished turn goes to the engine as it ends, tool turns included.
 * Issue #451: when a conversation ends, the engine is told, so it summarizes it straight away.
 * Issue #454: a turn whose own words ask for a fact to be kept sends that fact as a memory.
 */
class TurnLogTest {
    private val actions = mutableListOf<TurnAction>()
    private var sessions = 0

    private fun assembler() = TurnAssembler(
        emit = { actions += it },
        newSession = { "s${++sessions}" },
        now = { 0L },
    )

    private fun saves() = actions.filterIsInstance<TurnAction.Save>().map { it.body }

    @Test
    fun `a plain turn is saved the moment it completes`() {
        val turns = assembler()
        turns.sessionStart()
        turns.user("I start at Quanex", final = true)
        turns.user("on Monday", final = true)
        turns.assistant("Good luck ", readThroughTurn = false)
        turns.assistant("on Monday.", readThroughTurn = false)
        assertTrue(actions.isEmpty())
        turns.turnComplete()
        assertEquals(
            listOf(
                TurnBody(
                    "s1",
                    0,
                    userText = "I start at Quanex on Monday",
                    assistantText = "Good luck on Monday.",
                    tools = emptyList(),
                    spokenAt = "1970-01-01T00:00:00Z",
                ),
            ),
            saves(),
        )
    }

    @Test
    fun `a tool turn keeps the spoken reply and only the tool names`() {
        val turns = assembler()
        turns.sessionStart()
        turns.user("add milk to the list", final = true)
        turns.toolCall("lists", readThroughTool = false)
        turns.toolCall("lists", readThroughTool = false)
        turns.assistant("Milk is on the list.", readThroughTurn = false)
        turns.turnComplete()
        val body = saves().single()
        assertEquals("Milk is on the list.", body.assistantText)
        assertEquals(listOf("lists"), body.tools)
    }

    @Test
    fun `partial transcripts are ignored and turns count up within a session`() {
        val turns = assembler()
        turns.sessionStart()
        turns.user("hel", final = false)
        turns.user("hello", final = true)
        turns.turnComplete()
        turns.user("again", final = true)
        turns.turnComplete()
        assertEquals(listOf("hello" to 0, "again" to 1), saves().map { it.userText to it.turn })
        turns.sessionStart()
        turns.user("new chat", final = true)
        turns.turnComplete()
        assertEquals("s2" to 0, saves().last().let { it.session to it.turn })
    }

    /** A read turn's place: no words, only the names of the read-through tools it called (#549). */
    private fun mark(session: String, turn: Int, vararg tools: String) = TurnBody(
        session,
        turn,
        userText = "",
        assistantText = "",
        tools = tools.toList(),
        spokenAt = "1970-01-01T00:00:00Z",
        readThrough = true,
    )

    /** The turn right after a read (ADR 0090, one-turn carry): its place only, not flagged as a read. */
    private fun carry(session: String, turn: Int) = mark(session, turn).copy(readThrough = false)

    @Test
    fun `a read-through turn sends only its mark, not even his words`() {
        val turns = assembler()
        turns.sessionStart()
        turns.user("what did Sam email me", final = true)
        turns.toolCall("search_mail", readThroughTool = true)
        turns.assistant("Sam says hello.", readThroughTurn = false)
        turns.turnComplete()
        assertEquals(listOf(mark("s1", 0, "search_mail")), saves())
    }

    @Test
    fun `a read turn names only its read-through tools, never words, args or results`() {
        val turns = assembler()
        turns.sessionStart()
        turns.user("how is the weather and anything on my assignments", final = true)
        turns.toolCall("lists", readThroughTool = false)
        turns.toolCall("get_sitrep", readThroughTool = true)
        turns.toolCall("get_sitrep", readThroughTool = true)
        turns.assistant("Zebra-quartz outside text.", readThroughTurn = false)
        turns.turnComplete()
        assertEquals(listOf(mark("s1", 0, "get_sitrep")), saves())
    }

    @Test
    fun `after a read the carry turn is a mark and the turn after it uploads normally`() {
        val turns = assembler()
        turns.sessionStart()
        turns.user("what is the weather", final = true)
        turns.toolCall("get_sitrep", readThroughTool = true)
        turns.assistant("Sunny, zebra-quartz.", readThroughTurn = false)
        turns.turnComplete()
        turns.user("and what does that mean for tomorrow", final = true)
        turns.assistant("Echo of zebra-quartz.", readThroughTurn = false)
        turns.turnComplete()
        turns.user("remember that the spare key is in the drawer", final = true)
        turns.assistant("Noted.", readThroughTurn = false)
        turns.turnComplete()
        assertEquals(mark("s1", 0, "get_sitrep"), saves()[0])
        assertEquals(carry("s1", 1), saves()[1])
        assertEquals("remember that the spare key is in the drawer", saves()[2].userText)
        assertEquals("Noted.", saves()[2].assistantText)
        assertTrue(saves()[2].tools.isEmpty() && !saves()[2].readThrough)
        assertEquals(1, remembers().size)
        assertTrue(saves().none { "zebra-quartz" in it.userText + it.assistantText })
    }

    @Test
    fun `the phone's own carry flag on the turn after a read does not arm a second carry`() {
        val turns = assembler()
        turns.sessionStart()
        turns.user("what is the weather", final = true)
        turns.toolCall("get_sitrep", readThroughTool = true)
        turns.assistant("Sunny.", readThroughTurn = false)
        turns.turnComplete()
        // The cascade flags the next turn itself (source carry, reply marked): still just the carry.
        turns.user("and tomorrow", final = true)
        turns.readThrough("carry")
        turns.assistant("Rain.", readThroughTurn = true)
        turns.turnComplete()
        turns.user("thanks", final = true)
        turns.turnComplete()
        assertEquals(listOf(mark("s1", 0, "get_sitrep"), carry("s1", 1)), saves().take(2))
        assertEquals("thanks", saves()[2].userText)
    }

    @Test
    fun `a carry turn that reads again is a read mark and arms the carry again`() {
        val turns = assembler()
        turns.sessionStart()
        turns.user("check mail", final = true)
        turns.toolCall("search_mail", readThroughTool = true)
        turns.turnComplete()
        turns.user("and the weather", final = true)
        turns.toolCall("get_sitrep", readThroughTool = true)
        turns.turnComplete()
        turns.user("thanks", final = true)
        turns.turnComplete()
        turns.user("bye", final = true)
        turns.turnComplete()
        assertEquals(
            listOf(mark("s1", 0, "search_mail"), mark("s1", 1, "get_sitrep"), carry("s1", 2)),
            saves().take(3),
        )
        assertEquals("bye", saves()[3].userText)
    }

    @Test
    fun `only the turn after a read is a bare carry, its words and facts dropped, then turns upload again`() {
        val turns = assembler()
        turns.sessionStart()
        turns.user("hello", final = true)
        turns.assistant("Hi.", readThroughTurn = false)
        turns.turnComplete()
        turns.user("read my latest email", final = true)
        turns.toolCall("ask_mail", readThroughTool = true)
        turns.assistant("It is from Sam.", readThroughTurn = false)
        turns.turnComplete()
        // No tool, no mark from the session: the model answers from what it read.
        turns.user("who was that from? remember that the gate code is 0000", final = true)
        turns.assistant("Sam, about the gate.", readThroughTurn = false)
        turns.turnComplete()
        turns.user("thanks", final = true)
        turns.turnComplete()
        assertEquals("hello", saves().first().userText)
        assertEquals(listOf(mark("s1", 1, "ask_mail"), carry("s1", 2)), saves().drop(1).take(2))
        assertEquals("thanks", saves().last().userText)
        assertTrue(remembers().isEmpty())
        // The conversation sent a turn before the read, so it still ends and is summarized from that.
        turns.sessionEnd("stopped")
        assertEquals(TurnAction.End(EndBody("s1", "closed")), actions.last())
        // A new conversation starts clean.
        turns.sessionStart()
        turns.user("play jazz", final = true)
        turns.turnComplete()
        assertEquals("s2" to "play jazz", saves().last().let { it.session to it.userText })
    }

    @Test
    fun `a read mark from the source marks its turn and the one after it`() {
        val turns = assembler()
        turns.sessionStart()
        turns.user("check the news", final = true)
        turns.readThrough()
        turns.assistant("Here's the news.", readThroughTurn = false)
        turns.turnComplete()
        turns.user("and the weather", final = true)
        turns.assistant("Sunny.", readThroughTurn = false)
        turns.turnComplete()
        turns.user("thanks", final = true)
        turns.turnComplete()
        assertEquals(listOf(mark("s1", 0), carry("s1", 1)), saves().take(2))
        assertEquals("thanks", saves()[2].userText)
    }

    @Test
    fun `a session end closes an unfinished turn`() {
        val turns = assembler()
        turns.sessionStart()
        turns.user("goodbye", final = true)
        turns.sessionEnd()
        assertEquals(listOf("goodbye"), saves().map { it.userText })
        turns.turnComplete()
        assertEquals(listOf(TurnAction.Save::class, TurnAction.End::class), actions.map { it::class })
    }

    @Test
    fun `a session end tells the engine after its last turn, with how it ended`() {
        val turns = assembler()
        turns.sessionStart()
        turns.user("hello", final = true)
        turns.turnComplete()
        turns.sessionEnd("idle")
        assertEquals(TurnAction.End(EndBody("s1", "timeout")), actions.last())
        turns.sessionStart()
        turns.user("again", final = true)
        turns.sessionEnd("stopped")
        assertEquals(TurnAction.End(EndBody("s2", "closed")), actions.last())
        assertTrue(actions[actions.size - 2] is TurnAction.Save)
    }

    @Test
    fun `a session that sent no turn sends no end`() {
        val turns = assembler()
        turns.sessionStart()
        turns.sessionEnd("idle")
        turns.sessionStart()
        turns.user("what did Sam email me", final = true)
        turns.toolCall("search_mail", readThroughTool = true)
        turns.assistant("Sam says hello.", readThroughTurn = false)
        turns.sessionEnd("stopped")
        assertEquals(listOf(TurnAction.Save(mark("s2", 0, "search_mail"))), actions)
    }

    @Test
    fun `a crisis conversation is forgotten and sends no end`() {
        val turns = assembler()
        turns.sessionStart()
        turns.user("rough day", final = true)
        turns.turnComplete()
        turns.user("I want to die", final = true)
        turns.sessionEnd("crisis")
        assertEquals(listOf(TurnAction.Save::class, TurnAction.Forget::class), actions.map { it::class })
    }

    @Test
    fun `close reasons map to the engine's words`() {
        listOf("idle", "warm expired", "follow_up", "missed_twice").forEach {
            assertEquals(it, "timeout", TurnAssembler.endedBy(it))
        }
        listOf("failure http 500: x", "stale socket", "closed code 1011", "goAway", "engine_unreachable")
            .forEach { assertEquals(it, "dropped", TurnAssembler.endedBy(it)) }
        listOf("stopped", "hung_up", "destroyed", "superseded", "sleep_phrase", "").forEach {
            assertEquals(it, "closed", TurnAssembler.endedBy(it))
        }
    }

    @Test
    fun `a crisis phrase forgets the conversation and saves nothing more of it`() {
        val turns = assembler()
        turns.sessionStart()
        turns.user("rough day", final = true)
        turns.turnComplete()
        turns.user("I want to die", final = true)
        turns.turnComplete()
        turns.user("still here", final = true)
        turns.turnComplete()
        assertEquals(listOf(TurnAction.Save::class, TurnAction.Forget::class), actions.map { it::class })
        assertEquals("s1", (actions[1] as TurnAction.Forget).session)
        turns.sessionStart()
        turns.user("play jazz", final = true)
        turns.turnComplete()
        assertEquals("s2", saves().last().session)
    }

    @Test
    fun `a typed crisis forgets the conversation at once, with no turn end after it`() {
        val audit = LiveAudit(sink = {}, isReadThroughTool = { false }, onSession = {}, turns = { actions += it })
        val typed = TypedChatAudit(enabled = { false }, audit = audit)
        typed.user("rough week, everything is falling apart")
        typed.turn(TypedTurnRecord(1, "rough week", "That sounds hard.", readThrough = false))
        val session = saves().single().session
        // The real typed order: the line reaches the audit, the crisis card shows, nothing is sent.
        typed.user("I want to die")
        typed.crisis()
        assertEquals(listOf(TurnAction.Save::class, TurnAction.Forget::class), actions.map { it::class })
        assertEquals(TurnAction.Forget(session), actions.last())
    }

    @Test
    fun `a typed reply still in flight when a crisis lands is never saved`() {
        val turns = assembler()
        turns.user("hello", final = true)
        turns.turnComplete()
        turns.user("what is on today", final = true)
        turns.crisis()
        turns.assistant("Two meetings.", readThroughTurn = false)
        turns.turnComplete()
        assertEquals(listOf(TurnAction.Save::class, TurnAction.Forget::class), actions.map { it::class })
        turns.user("hello again", final = true)
        turns.turnComplete()
        assertEquals(listOf("s1" to "hello", "s2" to "hello again"), saves().map { it.session to it.userText })
        assertEquals("", saves().last().assistantText)
    }

    @Test
    fun `a Live crisis forgets before the teardown, so the session sends no end`() {
        val audit = LiveAudit(sink = {}, isReadThroughTool = { false }, onSession = {}, turns = { actions += it })
        audit.sessionStart("m", emptySet())
        audit.user("rough day", final = true)
        audit.turnComplete()
        // Only partial deltas so far: the whole-turn line never arrives before the teardown.
        audit.user("I want to", final = false)
        audit.crisis()
        audit.sessionEnd("superseded")
        assertEquals(listOf(TurnAction.Save::class, TurnAction.Forget::class), actions.map { it::class })
    }

    @Test
    fun `a refused line is not a turn, and an interrupted refusal does not stick to the next one`() {
        val turns = assembler()
        turns.sessionStart()
        turns.user("speak klingon", final = true)
        turns.discardTurn()
        turns.assistant("I can not speak that one.", readThroughTurn = false)
        turns.turnComplete()
        assertTrue(actions.isEmpty())
        turns.user("speak klingon", final = true)
        turns.discardTurn()
        turns.assistant("I can not", readThroughTurn = false)
        turns.user("fine, English", final = true)
        turns.assistant("Sure.", readThroughTurn = false)
        turns.turnComplete()
        assertEquals(listOf("fine, English" to "Sure."), saves().map { it.userText to it.assistantText })
    }

    @Test
    fun `typed chat with no session events starts a new conversation after a crisis forget`() {
        val turns = assembler()
        turns.user("hello", final = true)
        turns.turnComplete()
        turns.user("I want to die", final = true)
        turns.turnComplete()
        turns.user("hello again", final = true)
        turns.turnComplete()
        assertEquals(listOf("s1", "s2"), saves().map { it.session })
        assertEquals(TurnAction.Forget("s1"), actions[1])
    }

    @Test
    fun `credentials are scrubbed from what is sent`() {
        val turns = assembler()
        turns.user("my key is AIzaSyA1234567890abcdefghijklmnop", final = true)
        turns.turnComplete()
        assertEquals("my key is [key]", saves().single().userText)
    }

    @Test
    fun `LiveAudit feeds turns whether or not its log is on, and a test conversation saves none`() {
        val audit = LiveAudit(
            sink = {},
            isReadThroughTool = { it == "search_mail" },
            onSession = {},
            turns = { actions += it },
        )
        audit.sessionStart("m", emptySet())
        audit.user("add eggs", final = true)
        audit.toolCall("t1", "lists", async = false, argsJson = "{}")
        audit.assistant("Eggs are on the list.", readThrough = false)
        audit.turnComplete()
        audit.user("read my mail", final = true)
        audit.toolCall("t2", "search_mail", async = false, argsJson = "{}")
        audit.assistant("You have two.", readThrough = false)
        audit.turnComplete()
        audit.sessionEnd("done")
        assertEquals(listOf("Eggs are on the list.", ""), saves().map { it.assistantText })
        assertEquals(listOf("lists"), saves().first().tools)
        assertTrue(saves().last().readThrough)

        val silent = LiveAudit(sink = {}, onSession = {}, turns = null)
        silent.user("hello", final = true)
        silent.turnComplete()
        assertEquals(2, saves().size)
    }

    @Test
    fun `the body is the engine's field names`() {
        val body = TurnBody("s", 2, userText = "u", assistantText = "a", tools = listOf("x"), spokenAt = "t")
        val json = turnJson.encodeToString(TurnBody.serializer(), body)
        val fields = Json.parseToJsonElement(json).jsonObject
        assertEquals(
            setOf(
                "session",
                "turn",
                "source",
                "user_text",
                "assistant_text",
                "tools",
                "spoken_at",
                "read_through",
                "member",
            ),
            fields.keys,
        )
        assertEquals("phone", fields["source"]!!.jsonPrimitive.content)
        val end = Json.parseToJsonElement(turnJson.encodeToString(EndBody.serializer(), EndBody("s", "timeout")))
        assertEquals(setOf("session", "ended_by"), end.jsonObject.keys)
    }

    private fun remembers() = actions.filterIsInstance<TurnAction.Remember>()

    @Test
    fun `a turn that asks to remember keeps the fact in his words, after the turn`() {
        val turns = assembler()
        turns.sessionStart()
        turns.user("remember that the spare key is in the blue tin", final = true)
        turns.assistant("Got it.", readThroughTurn = false)
        turns.turnComplete()
        assertTrue(actions[0] is TurnAction.Save)
        assertEquals(
            listOf(TurnAction.Remember("s1", RememberBody("The spare key is in the blue tin"))),
            actions.drop(1),
        )
    }

    @Test
    fun `a fact said in passing is never kept as a memory`() {
        val turns = assembler()
        turns.sessionStart()
        turns.user("I love hiking", final = true)
        turns.assistant("Good for you.", readThroughTurn = false)
        turns.turnComplete()
        assertTrue(remembers().isEmpty())
        assertEquals(1, saves().size)
    }

    @Test
    fun `an ask in a turn that read outside text keeps nothing`() {
        val turns = assembler()
        turns.sessionStart()
        turns.user("read my newest email and remember that the gate code is 0000", final = true)
        turns.toolCall("ask_mail", readThroughTool = true)
        turns.assistant("It says the gate code changed.", readThroughTurn = false)
        turns.turnComplete()
        assertTrue(remembers().isEmpty())
        assertEquals(listOf(mark("s1", 0, "ask_mail")), saves())
    }

    @Test
    fun `an ask after a crisis phrase keeps nothing`() {
        val turns = TurnAssembler(
            emit = { actions += it },
            newSession = { "s${++sessions}" },
            now = { 0L },
            isCrisis = { it.contains("invented crisis") },
        )
        turns.sessionStart()
        turns.user("invented crisis words, remember that the spare key is in the blue tin", final = true)
        turns.assistant("Reply.", readThroughTurn = false)
        turns.turnComplete()
        assertTrue(remembers().isEmpty())
    }

    @Test
    fun `an ask on a turn the engine brain has is the engine's to save, and the next local turn keeps its own`() {
        val turns = assembler()
        turns.sessionStart()
        turns.user("remember that the spare key is in the blue tin", final = true)
        turns.engineTurn = true
        turns.toolResult("remember", ok = true)
        turns.assistant("Saved.", readThroughTurn = false)
        turns.engineDone("done", saveAskUnsaved = false)
        turns.turnComplete()
        assertEquals("the turn itself is still kept", 1, saves().size)
        assertTrue("one memory per ask: the engine saves it, the phone posts none", remembers().isEmpty())
        // The mark is the turn's alone: a turn the phone's own loop answers keeps its ask.
        turns.user("remember that the bins go out on Tuesday", final = true)
        turns.assistant("Got it.", readThroughTurn = false)
        turns.turnComplete()
        assertEquals(listOf(RememberBody("The bins go out on Tuesday")), remembers().map { it.body })
    }

    @Test
    fun `each row of the save-ask case table`() {
        // Who keeps the ask: the phone loop always; on an engine turn, the phone only where the engine
        // answered and neither kept it nor said it was not kept (an engine without the backstop).
        data class Row(val engine: Boolean, val status: String?, val remembered: Boolean?, val unsaved: Boolean)
        val rows = linkedMapOf(
            Row(engine = false, status = null, remembered = null, unsaved = false) to true,
            Row(engine = true, status = "done", remembered = true, unsaved = false) to false,
            Row(engine = true, status = "done", remembered = null, unsaved = true) to false,
            Row(engine = true, status = "done", remembered = false, unsaved = true) to false,
            Row(engine = true, status = "done", remembered = null, unsaved = false) to true,
            Row(engine = true, status = "done", remembered = false, unsaved = false) to true,
            Row(engine = true, status = "failed", remembered = null, unsaved = false) to false,
            Row(engine = true, status = "refused", remembered = null, unsaved = true) to false,
            Row(engine = true, status = null, remembered = null, unsaved = false) to false,
        )
        for ((row, keeps) in rows) {
            actions.clear()
            val turns = assembler()
            turns.sessionStart()
            turns.user("remember that the gate code is 4417", final = true)
            turns.engineTurn = row.engine
            row.remembered?.let { turns.toolResult("remember", ok = it) }
            turns.assistant("Got it.", readThroughTurn = false)
            row.status?.let { turns.engineDone(it, row.unsaved) }
            turns.turnComplete()
            val expected = if (keeps) listOf(RememberBody("The gate code is 4417")) else emptyList()
            assertEquals(row.toString(), expected, remembers().map { it.body })
        }
    }

    @Test
    fun `the engine's own remember and done reach the assembler through the audit, and clear with the turn`() {
        val audit = LiveAudit(sink = {}, isReadThroughTool = { false }, onSession = {}, turns = { actions += it })
        audit.sessionStart("m", emptySet())
        audit.user("remember that the car is blue", final = true)
        audit.engineTurn(true)
        audit.toolCall("e1", "remember", false, "{}")
        audit.toolResult(
            LiveAudit.ToolResult("e1", "remember", true, 0L, async = false, sent = true, responseJson = "{}"),
        )
        audit.assistant("Saved.", readThrough = false)
        audit.engineDone("done", saveAskUnsaved = false)
        audit.turnComplete()
        assertTrue("the engine kept it", remembers().isEmpty())
        // An engine without the backstop answers the next one with no remember: the phone keeps it.
        audit.user("remember that the dog is called Biscuit", final = true)
        audit.engineTurn(true)
        audit.assistant("Noted.", readThrough = false)
        audit.engineDone("done", saveAskUnsaved = false)
        audit.turnComplete()
        assertEquals(listOf(RememberBody("The dog is called Biscuit")), remembers().map { it.body })
        // A current engine said it was not saved: the phone keeps none, so that line stays true.
        audit.user("remember that the boiler was serviced in May", final = true)
        audit.engineTurn(true)
        audit.assistant("Got it. That wasn't saved.", readThrough = false)
        audit.engineDone("done", saveAskUnsaved = true)
        audit.turnComplete()
        assertEquals(1, remembers().size)
    }

    @Test
    fun `a typed message the engine answered with no remember is the phone's to keep`() {
        val audit = LiveAudit(sink = {}, isReadThroughTool = { false }, onSession = {}, turns = { actions += it })
        val typed = TypedChatAudit(enabled = { false }, audit = audit)
        typed.user("remember that the spare key is in the blue tin")
        typed.engineTurn()
        typed.engineDone("done", saveAskUnsaved = false)
        typed.turn(TypedTurnRecord(1, "remember that the spare key is in the blue tin", "Noted.", readThrough = false))
        assertEquals(listOf(RememberBody("The spare key is in the blue tin")), remembers().map { it.body })
        typed.user("remember that the bins go out on Tuesday")
        typed.engineTurn()
        typed.engineDone("done", saveAskUnsaved = true)
        val said = "That wasn't saved."
        typed.turn(TypedTurnRecord(2, "remember that the bins go out on Tuesday", said, readThrough = false))
        assertEquals(1, remembers().size)
    }

    @Test
    fun `an engine turn that failed or was cut off keeps no ask on the phone, even when the session closes it`() {
        val turns = assembler()
        turns.sessionStart()
        turns.user("remember that the gate code is 4417", final = true)
        turns.engineTurn = true
        // The engine failed: the phone says so in words, and saves nothing of its own.
        turns.assistant("I couldn't reach the engine.", readThroughTurn = false)
        turns.turnComplete()
        // Cut off mid-answer: no turn end, so the session's close is what closes it.
        turns.user("remember that the boiler was serviced in May", final = true)
        turns.engineTurn = true
        turns.sessionEnd("closed")
        assertTrue(remembers().isEmpty())
    }

    @Test
    fun `the last route of a turn decides, so a cut-off engine route then a local answer keeps the ask`() {
        val audit = LiveAudit(sink = {}, isReadThroughTool = { false }, onSession = {}, turns = { actions += it })
        audit.sessionStart("m", emptySet())
        audit.user("remember that the dog is called Biscuit", final = true)
        // The route waited on the engine and was cut off; his words carry into the next route.
        audit.engineTurn(true)
        audit.engineTurn(false)
        audit.assistant("Noted.", readThrough = false)
        audit.turnComplete()
        assertEquals(listOf(RememberBody("The dog is called Biscuit")), remembers().map { it.body })
        audit.user("remember that the car is blue", final = true)
        audit.engineTurn(true)
        audit.assistant("Saved.", readThrough = false)
        audit.turnComplete()
        assertEquals("the engine's turn adds none", 1, remembers().size)
    }

    @Test
    fun `a typed message the engine brain has keeps no ask on the phone`() {
        val audit = LiveAudit(sink = {}, isReadThroughTool = { false }, onSession = {}, turns = { actions += it })
        val typed = TypedChatAudit(enabled = { false }, audit = audit)
        typed.user("remember that the spare key is in the blue tin")
        typed.engineTurn()
        typed.turn(TypedTurnRecord(1, "remember that the spare key is in the blue tin", "Saved.", readThrough = false))
        assertEquals(1, saves().size)
        assertTrue(remembers().isEmpty())
        typed.user("remember that the bins go out on Tuesday")
        typed.turn(TypedTurnRecord(2, "remember that the bins go out on Tuesday", "Got it.", readThrough = false))
        assertEquals(listOf(RememberBody("The bins go out on Tuesday")), remembers().map { it.body })
    }

    @Test
    fun `the remember body is the memory create fields, private, from the phone`() {
        val json = turnJson.encodeToString(RememberBody.serializer(), RememberBody("The tin is blue"))
        val fields = Json.parseToJsonElement(json).jsonObject
        assertEquals(setOf("text", "shared", "source"), fields.keys)
        assertEquals("false", fields["shared"]!!.jsonPrimitive.content)
        assertEquals("phone", fields["source"]!!.jsonPrimitive.content)
    }

    @Test
    fun `an offline remember waits, and a forget of its conversation drops it`() = runBlocking {
        val transport = FakeTransport(TurnSendResult.RETRY)
        val sender = TurnSender(transport, { owner })
        sender.send(TurnAction.Remember("a", RememberBody("Kept from a")))
        sender.send(TurnAction.Remember("b", RememberBody("Kept from b")))
        sender.send(TurnAction.Forget("a"))
        transport.result = TurnSendResult.SENT
        transport.calls.clear()
        sender.send(save(0, "c"))
        assertEquals(listOf("remember:Kept from b", "forget:a", "save:0"), transport.calls)
    }

    private class FakeTransport(var result: TurnSendResult = TurnSendResult.SENT) : TurnTransport {
        val calls = mutableListOf<String>()
        val claims = mutableListOf<String>()
        override suspend fun save(json: String): TurnSendResult {
            val body = Json.parseToJsonElement(json).jsonObject
            claims += body["member"]!!.jsonPrimitive.content
            calls += "save:" + body["turn"]!!.jsonPrimitive.content
            return result
        }
        override suspend fun forget(session: String): TurnSendResult {
            calls += "forget:$session"
            return result
        }
        override suspend fun end(json: String): TurnSendResult {
            calls += "end:" + Json.parseToJsonElement(json).jsonObject["session"]!!.jsonPrimitive.content
            return result
        }
        override suspend fun remember(json: String): TurnSendResult {
            calls += "remember:" + Json.parseToJsonElement(json).jsonObject["text"]!!.jsonPrimitive.content
            return result
        }
    }

    private val owner = TurnOwner("member-k", "https://engine.example")
    private val other = TurnOwner("member-o", "https://engine.example")

    private suspend fun TurnSender.send(action: TurnAction) = send(QueuedTurn(action, owner))

    private class FakeForgets(val stored: MutableMap<String, TurnOwner> = mutableMapOf()) : PendingForgets {
        override fun all(): Map<String, TurnOwner> = stored.toMap()

        override fun add(session: String, owner: TurnOwner) {
            stored[session] = owner
        }

        override fun remove(session: String) {
            stored.remove(session)
        }
    }

    @Test
    fun `an action goes only under the sign-in it was made under, and another's is held, never sent`() =
        runBlocking {
            val transport = FakeTransport(TurnSendResult.RETRY)
            var signedIn: TurnOwner? = owner
            val sender = TurnSender(transport, { signedIn })
            sender.send(QueuedTurn(save(0, "k"), owner))
            sender.send(QueuedTurn(TurnAction.Remember("k", RememberBody("first member fact")), owner))
            // He signs out and another member signs in on the same phone; the engine is back.
            signedIn = other
            transport.result = TurnSendResult.SENT
            transport.calls.clear()
            sender.send(QueuedTurn(save(0, "m"), other))
            assertEquals(listOf("save:0"), transport.calls)
            assertEquals(2, sender.held)
            // Never on a retry either.
            sender.retry()
            assertEquals(listOf("save:0"), transport.calls)
            // Only his own sign-in sends them.
            signedIn = owner
            transport.calls.clear()
            sender.retry()
            assertEquals(listOf("save:0", "remember:first member fact"), transport.calls)
            assertEquals(0, sender.held)
        }

    @Test
    fun `a forget the engine never answered survives a restart and is cleared only once it is`() = runBlocking {
        // TurnLog.submit writes the forget to disk before it is queued.
        val disk = FakeForgets(mutableMapOf("s1" to owner))
        val offline = FakeTransport(TurnSendResult.RETRY)
        TurnSender(offline, { owner }, disk).send(QueuedTurn(TurnAction.Forget("s1"), owner))
        assertEquals(listOf("forget:s1"), offline.calls)
        assertEquals(setOf("s1"), disk.stored.keys)
        // The app restarts: a new sender, an empty queue, the engine back.
        val online = FakeTransport(TurnSendResult.SENT)
        TurnSender(online, { owner }, disk).restore()
        assertEquals(listOf("forget:s1"), online.calls)
        assertTrue(disk.stored.isEmpty())
    }

    @Test
    fun `each turn goes with the claim of the member it was made under`() = runBlocking {
        val transport = FakeTransport(TurnSendResult.SENT)
        TurnSender(transport, { owner }).send(save(0))
        assertEquals(listOf("member-k"), transport.claims)
    }

    @Test
    fun `a forget the engine refused stays on disk for the next start`() = runBlocking {
        val disk = FakeForgets(mutableMapOf("s1" to owner))
        val sender = TurnSender(FakeTransport(TurnSendResult.DROP), { owner }, disk)
        sender.restore()
        assertEquals(0, sender.waiting)
        assertEquals(setOf("s1"), disk.stored.keys)
    }

    @Test
    fun `the bounded queue never evicts a forget`() = runBlocking {
        val transport = FakeTransport(TurnSendResult.RETRY)
        val sender = TurnSender(transport, { owner }, maxPending = 3)
        sender.send(TurnAction.Forget("x"))
        repeat(5) { sender.send(save(it, "b")) }
        assertEquals(3, sender.waiting)
        transport.result = TurnSendResult.SENT
        transport.calls.clear()
        sender.retry()
        assertEquals("forget:x", transport.calls.first())
    }

    private fun save(turn: Int, session: String = "s") =
        TurnAction.Save(
            TurnBody(session, turn, userText = "u", assistantText = "", tools = emptyList(), spokenAt = "t"),
        )

    @Test
    fun `an offline turn waits and goes first, in order, once the engine answers`() = runBlocking {
        val transport = FakeTransport(TurnSendResult.RETRY)
        val sender = TurnSender(transport, { owner })
        sender.send(save(0))
        sender.send(save(1))
        assertEquals(2, sender.waiting)
        transport.result = TurnSendResult.SENT
        transport.calls.clear()
        sender.send(save(2))
        assertEquals(listOf("save:0", "save:1", "save:2"), transport.calls)
        assertEquals(0, sender.waiting)
    }

    @Test
    fun `a refused turn is dropped, never retried`() = runBlocking {
        val transport = FakeTransport(TurnSendResult.DROP)
        val sender = TurnSender(transport, { owner })
        sender.send(save(0))
        assertEquals(0, sender.waiting)
    }

    @Test
    fun `a forget removes queued saves of its conversation first`() = runBlocking {
        val transport = FakeTransport(TurnSendResult.RETRY)
        val sender = TurnSender(transport, { owner })
        sender.send(save(0, "a"))
        sender.send(save(0, "b"))
        sender.send(TurnAction.Forget("a"))
        transport.result = TurnSendResult.SENT
        transport.calls.clear()
        sender.send(save(1, "b"))
        assertEquals(listOf("save:0", "forget:a", "save:1"), transport.calls)
    }

    @Test
    fun `an end goes behind its conversation's turns, and a forget drops it`() = runBlocking {
        val transport = FakeTransport(TurnSendResult.RETRY)
        val sender = TurnSender(transport, { owner })
        sender.send(save(0, "a"))
        sender.send(TurnAction.End(EndBody("a", "closed")))
        sender.send(save(0, "b"))
        sender.send(TurnAction.End(EndBody("b", "timeout")))
        sender.send(TurnAction.Forget("b"))
        transport.result = TurnSendResult.SENT
        transport.calls.clear()
        sender.send(save(0, "c"))
        assertEquals(listOf("save:0", "end:a", "forget:b", "save:0"), transport.calls)
    }

    @Test
    fun `the queue is bounded`() = runBlocking {
        val sender = TurnSender(FakeTransport(TurnSendResult.RETRY), { owner }, maxPending = 3)
        repeat(5) { sender.send(save(it)) }
        assertEquals(3, sender.waiting)
    }

    @Test
    fun `engine failures map to retry or drop`() {
        fun of(failure: EngineFailure) = EngineTurnTransport.resultOf(EngineHttpException(failure))
        assertEquals(TurnSendResult.RETRY, of(EngineFailure.Unreachable("h", "m")))
        assertEquals(TurnSendResult.RETRY, of(EngineFailure.Unauthorized("s", status = 401)))
        assertEquals(TurnSendResult.DROP, of(EngineFailure.Unauthorized("s", status = 403)))
        assertEquals(TurnSendResult.DROP, of(EngineFailure.Refused(400, "bad")))
        assertEquals(TurnSendResult.RETRY, of(EngineFailure.Refused(429, "slow down")))
        assertEquals(TurnSendResult.RETRY, of(EngineFailure.Refused(503, "down")))
    }
}
