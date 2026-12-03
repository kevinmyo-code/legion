package com.kevin.legion.service

import com.kevin.legion.ai.AgentResult
import com.kevin.legion.ai.RestOutcome
import com.kevin.legion.service.ChatEntry.Kind
import com.kevin.legion.service.conversationlog.TurnAction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The new `onTyped` routing ([TypedChat], which [LiveSessionController.onTyped] forwards to): what
 * reaches the text model, what the panel shows, and what never happens. [TypedChat] is never given
 * the Live session, so "touches no socket" is structural; these tests pin the rest.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class TypedChatTest {

    private var panel = ChatTranscript()
    private val bodies = mutableListOf<JSONObject>()
    private val records = mutableListOf<TypedTurnRecord>()
    private val inFlightEvents = mutableListOf<Boolean>()
    private var crises = 0
    private var hasKey = true
    private val toolRuns = mutableListOf<String>()
    // One ledger per test, standing for the app's shared one: every door goes through it (#558).
    private val ledger = ReadThroughLedger()

    private fun textReply(t: String) = RestOutcome.Ok(
        JSONObject().put(
            "candidates",
            JSONArray().put(
                JSONObject().put(
                    "content",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", t))),
                ),
            ),
        ).toString(),
    )

    private fun toolCall(name: String) = RestOutcome.Ok(
        JSONObject().put(
            "candidates",
            JSONArray().put(
                JSONObject().put(
                    "content",
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("functionCall", JSONObject().put("name", name))),
                    ),
                ),
            ),
        ).toString(),
    )

    private fun TestScope.chat(
        gate: CompletableDeferred<Unit>? = null,
        toolResult: (String) -> JSONObject = { JSONObject().put("success", true) },
        vararg replies: RestOutcome,
    ): TypedChat {
        val queue = ArrayDeque(replies.toList())
        return TypedChat(
            scope = this,
            turns = PhoneTypedTurns(
                engine = TextChatEngine(
                    transport = { body ->
                        bodies.add(JSONObject(body.toString()))
                        gate?.await()
                        queue.removeFirst()
                    },
                    classify = { AgentResult.Failed },
                    isMutating = { name, _ -> name == "log_meal" },
                    isReadThrough = { it == "ask_mail" },
                ),
                systemParts = { listOf("BASE") },
                declarations = { JSONArray() },
            ),
            hasKey = { hasKey },
            isOnline = { true },
            isCrisis = { it.contains("end it all") },
            runTool = { name, args, readThrough, _, userText, ledgerTurn ->
                // The controller's one runner asks the real guard first, then runs the tool.
                ReadThroughWriteGuard.check(name, args, readThrough, userText, ledgerTurn, ledger) ?: run {
                    toolRuns.add(name)
                    toolResult(name)
                }
            },
            speakerName = { "Alfred" },
            onCrisis = { crises++ },
            onInFlightChanged = { inFlightEvents.add(it) },
            record = { records.add(it) },
            clock = { 42L },
            readPanel = { panel },
            updatePanel = { panel = it(panel) },
            ledger = ledger,
        )
    }

    @Test
    fun `a typed message is answered in text and shown, not spoken`() = runTest {
        val c = chat(replies = arrayOf(textReply("It is four.")))
        assertEquals(TypedTurnPolicy.Decision.Send, c.onTyped("  what time is it  "))
        assertTrue(c.inFlight)
        assertEquals("", panel.pendingTypedReply)
        advanceUntilIdle()
        assertFalse(c.inFlight)
        assertNull(panel.pendingTypedReply)
        assertEquals(listOf(Kind.USER, Kind.ASSISTANT), panel.entries.map { it.kind })
        assertEquals("what time is it", panel.entries[0].text)
        assertEquals(ChatEntry.Via.TYPED, panel.entries[1].via)
        assertEquals("Alfred", panel.entries[1].speaker)
        assertEquals(listOf(true, false), inFlightEvents)
        assertEquals(listOf(TypedTurnRecord(42L, "what time is it", "It is four.", readThrough = false)), records)
    }

    @Test
    fun `a typed follow-up to a spoken mail read is read-through, so only a bare mark is saved`() = runTest {
        val actions = mutableListOf<com.kevin.legion.service.conversationlog.TurnAction>()
        val typedAudit = TypedChatAudit(
            enabled = { false },
            audit = LiveAudit(sink = {}, isReadThroughTool = { false }, onSession = {}, turns = { actions += it }),
        )
        // By voice: "read my latest email", answered in a conversation that read it.
        panel = panel.turnComplete(
            "read my latest email",
            "It is from Sam, about lunch.",
            typed = false,
            readThrough = true,
        )
        val c = chat(replies = arrayOf(textReply("Sam, about lunch.")))
        typedAudit.user("who was that from?")
        c.onTyped("who was that from?")
        advanceUntilIdle()
        typedAudit.turn(records.single())
        assertTrue(records.single().readThrough)
        val save = actions.filterIsInstance<com.kevin.legion.service.conversationlog.TurnAction.Save>().single().body
        assertTrue(save.readThrough)
        assertEquals("" to "", save.userText to save.assistantText)
        // The panel says so too, so the next typed turn is read-through as well.
        assertTrue(panel.entries.last().readThrough)
    }

    private fun TestScope.typedAfterSpokenRead(vararg replies: RestOutcome): List<TurnAction> {
        val actions = mutableListOf<TurnAction>()
        val typedAudit = TypedChatAudit(
            enabled = { false },
            audit = LiveAudit(sink = {}, isReadThroughTool = { false }, onSession = {}, turns = { actions += it }),
        )
        panel = panel.turnComplete("read my latest email", "It is from Sam.", typed = false, readThrough = true)
        val c = chat(replies = replies)
        val words = "remember that the invoice is due Friday"
        typedAudit.user(words)
        c.onTyped(words)
        advanceUntilIdle()
        typedAudit.turn(records.single())
        return actions
    }

    @Test
    fun `a failed typed turn after a spoken read sends only a bare mark and keeps no fact`() = runTest {
        val actions = typedAfterSpokenRead(RestOutcome.Network, RestOutcome.Network, RestOutcome.Network)
        assertEquals("", records.single().replyText)
        val save = actions.filterIsInstance<TurnAction.Save>().single().body
        assertTrue(save.readThrough)
        assertEquals("" to "", save.userText to save.assistantText)
        assertTrue(actions.none { it is TurnAction.Remember })
    }

    @Test
    fun `a blank typed reply after a spoken read sends only a bare mark and keeps no fact`() = runTest {
        val actions = typedAfterSpokenRead(textReply(""), textReply(""), textReply(""))
        assertEquals("", records.single().replyText)
        val save = actions.filterIsInstance<TurnAction.Save>().single().body
        assertTrue(save.readThrough)
        assertTrue(actions.none { it is TurnAction.Remember })
    }

    @Test
    fun `the panel, spoken lines included, is the history and the new message is not sent twice`() = runTest {
        panel = panel.turnComplete("what's on tomorrow", "Dentist at nine.", typed = false).sessionEnded()
        val c = chat(replies = arrayOf(textReply("Moved.")))
        c.onTyped("move it to ten")
        advanceUntilIdle()
        val contents = bodies.single().getJSONArray("contents")
        val texts = (0 until contents.length()).map {
            contents.getJSONObject(it).getJSONArray("parts").getJSONObject(0).getString("text")
        }
        assertEquals(listOf("what's on tomorrow", "Dentist at nine.", "move it to ten"), texts)
        // And the voice close did not wipe the panel.
        assertEquals("what's on tomorrow", panel.entries.first().text)
    }

    @Test
    fun `a crisis phrase shows the crisis response and sends nothing`() = runTest {
        val c = chat()
        assertEquals(TypedTurnPolicy.Decision.Crisis, c.onTyped("I want to end it all"))
        advanceUntilIdle()
        assertEquals(1, crises)
        assertTrue(bodies.isEmpty())
        assertTrue(panel.entries.isEmpty())
        assertTrue(records.isEmpty())
    }

    @Test
    fun `no key is refused in words and nothing is sent`() = runTest {
        hasKey = false
        val c = chat()
        c.onTyped("hello")
        advanceUntilIdle()
        assertTrue(bodies.isEmpty())
        val e = panel.entries.single()
        assertEquals(Kind.NOT_SENT, e.kind)
        assertEquals(TypedTurnPolicy.Refusal.NO_KEY.words, e.note)
    }

    @Test
    fun `a second message while the first is being answered is refused, not queued or cancelled`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val c = chat(gate = gate, replies = arrayOf(textReply("First.")))
        c.onTyped("one")
        runCurrent() // not advanceUntilIdle: that would run virtual time past the turn budget
        assertTrue(c.inFlight)
        assertEquals(TypedTurnPolicy.Decision.Refuse(TypedTurnPolicy.Refusal.BUSY), c.onTyped("two"))
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, bodies.size)
        assertEquals(
            listOf(Kind.USER, Kind.NOT_SENT, Kind.ASSISTANT),
            panel.entries.map { it.kind },
        )
        assertEquals("First.", panel.entries.last().text)
    }

    @Test
    fun `tools run through the shared runner and get panel lines only when they report success`() = runTest {
        val c = chat(
            toolResult = { if (it == "log_meal") JSONObject().put("success", true) else JSONObject().put("x", 1) },
            replies = arrayOf(toolCall("log_meal"), toolCall("get_current_time"), textReply("Logged.")),
        )
        c.onTyped("two eggs")
        advanceUntilIdle()
        assertEquals(listOf("log_meal", "get_current_time"), toolRuns)
        assertEquals(listOf(Kind.USER, Kind.TOOL, Kind.ASSISTANT), panel.entries.map { it.kind })
        assertEquals("Log meal", panel.entries[1].text)
    }

    @Test
    fun `a read-through turn is recorded as read-through`() = runTest {
        val c = chat(replies = arrayOf(toolCall("ask_mail"), textReply("One unread from the bank.")))
        c.onTyped("any mail")
        advanceUntilIdle()
        assertTrue(records.single().readThrough)
    }

    @Test
    fun `a failed turn says what did not happen and leaves no pending reply`() = runTest {
        val c = chat(replies = arrayOf(RestOutcome.Network))
        c.onTyped("hello")
        advanceUntilIdle()
        assertNull(panel.pendingTypedReply)
        assertEquals(
            "Not answered: couldn't reach Gemini. Check the connection and try again. Nothing was changed.",
            panel.entries.last().text,
        )
        assertFalse(c.inFlight)
        assertEquals("", records.single().replyText)
    }

    @Test
    fun `blank text does nothing at all`() = runTest {
        val c = chat()
        assertEquals(TypedTurnPolicy.Decision.Ignore, c.onTyped("   "))
        assertTrue(panel.entries.isEmpty())
        assertTrue(inFlightEvents.isEmpty())
    }

    // --- #558: one ledger for every door -----------------------------------------------------------

    /** The spoken door's mail read, through the same guard the controller's runTool runs. */
    private fun spokenRead(turn: Long = ledger.current()) {
        val refused = ReadThroughWriteGuard.check("ask_mail", JSONObject(), false, "read my mail", turn, ledger)
        assertNull("the read itself runs", refused)
    }

    /** The spoken door's write in [turn]: null when it would run, else the refusal. */
    private fun spokenWrite(turn: Long = ledger.current(), words: String = "log it as lunch") =
        ReadThroughWriteGuard.check("log_meal", JSONObject(), false, words, turn, ledger)

    private fun refusalOf(line: ChatEntry) = line.note!!

    @Test
    fun `a typed write with no read anywhere runs`() = runTest {
        val c = chat(replies = arrayOf(toolCall("log_meal"), textReply("Logged.")))
        c.onTyped("log it as lunch")
        advanceUntilIdle()
        assertEquals(listOf("log_meal"), toolRuns)
    }

    @Test
    fun `the typed turn right after a spoken read is refused in carry words, and only that turn`() = runTest {
        spokenRead()
        ledger.answered(0)
        val c = chat(
            replies = arrayOf(
                toolCall("log_meal"), textReply("Not now."),
                toolCall("log_meal"), textReply("Logged."),
            ),
        )
        c.onTyped("log that as lunch")
        advanceUntilIdle()
        assertTrue("the write did not run", toolRuns.isEmpty())
        val line = panel.entries.last { it.kind == Kind.TOOL }
        assertTrue(refusalOf(line).startsWith("Did not run: Nothing was done"))
        assertTrue(refusalOf(line).contains("The turn before this one read outside text"))
        assertFalse(refusalOf(line).contains("This turn read"))
        c.onTyped("log it as lunch")
        advanceUntilIdle()
        assertEquals("the turn after that is clean", listOf("log_meal"), toolRuns)
    }

    @Test
    fun `a failed typed turn after a spoken read does not spend the carry`() = runTest {
        spokenRead()
        ledger.answered(0)
        val c = chat(replies = arrayOf(RestOutcome.Network, toolCall("log_meal"), textReply("Not now.")))
        c.onTyped("hello")
        advanceUntilIdle()
        c.onTyped("log it as lunch")
        advanceUntilIdle()
        assertTrue("still carried", toolRuns.isEmpty())
    }

    @Test
    fun `a typed write after a read in the same typed turn is refused in same-turn words`() = runTest {
        val c = chat(replies = arrayOf(toolCall("ask_mail"), toolCall("log_meal"), textReply("Not now.")))
        c.onTyped("any mail, then log lunch")
        advanceUntilIdle()
        assertEquals(listOf("ask_mail"), toolRuns)
        val line = panel.entries.last { it.kind == Kind.TOOL && it.note != null }
        assertTrue(refusalOf(line).contains("This turn read outside text"))
    }

    @Test
    fun `a typed write sent while a spoken read is still mid-turn is refused`() = runTest {
        // The spoken turn has called its mail tool but not answered: nothing is in the panel yet.
        spokenRead()
        val c = chat(replies = arrayOf(toolCall("log_meal"), textReply("Not now.")))
        c.onTyped("log it as lunch")
        advanceUntilIdle()
        assertTrue("the write did not run", toolRuns.isEmpty())
    }

    @Test
    fun `a spoken read that starts and ends inside an uncarried typed turn carries to the next typed write`() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val c = chat(
                gate = gate,
                replies = arrayOf(textReply("Hello."), toolCall("log_meal"), textReply("Not now.")),
            )
            c.onTyped("hello")
            runCurrent()
            assertTrue(c.inFlight)
            // The whole spoken turn happens while the typed one waits on the model.
            spokenRead()
            ledger.answered(0)
            gate.complete(Unit)
            advanceUntilIdle()
            c.onTyped("log it as lunch")
            advanceUntilIdle()
            assertTrue("the typed write after both turns still refuses", toolRuns.isEmpty())
            assertTrue(refusalOf(panel.entries.last { it.kind == Kind.TOOL }).contains("The turn before this one"))
        }

    @Test
    fun `a write the page asked for does not lift the carry`() = runTest {
        val c = chat(
            replies = arrayOf(
                toolCall("ask_mail"), toolCall("log_meal"), textReply("I did not log it."),
                toolCall("log_meal"), textReply("Not now."),
            ),
        )
        c.onTyped("check my mail")
        advanceUntilIdle()
        val refused = panel.entries.last { it.kind == Kind.TOOL && it.note != null }
        assertTrue("unasked words promise nothing", refusalOf(refused).contains("did not ask for this change"))
        c.onTyped("ok")
        advanceUntilIdle()
        assertEquals("a refused write nobody asked for does not lift", listOf("ask_mail"), toolRuns)
    }

    @Test
    fun `a change his own words asked for, refused in its own read, lifts the carry for the next turn`() = runTest {
        val c = chat(
            replies = arrayOf(
                toolCall("ask_mail"), toolCall("log_meal"), textReply("Ask me again."),
                toolCall("log_meal"), textReply("Logged."),
            ),
        )
        c.onTyped("check my mail, then log lunch")
        advanceUntilIdle()
        assertEquals(listOf("ask_mail"), toolRuns)
        c.onTyped("log lunch")
        advanceUntilIdle()
        assertEquals(listOf("ask_mail", "log_meal"), toolRuns)
    }

    @Test
    fun `typed read then spoken write is refused for one spoken turn`() = runTest {
        val c = chat(replies = arrayOf(toolCall("ask_mail"), textReply("One from Sam.")))
        c.onTyped("any mail")
        advanceUntilIdle()
        val refused = spokenWrite()
        assertTrue(refused!!.optString("message").contains("The turn before this one read outside text"))
        // The spoken turn that refused is answered; the one after it is clean.
        ledger.answered(ledger.current())
        assertNull(spokenWrite())
    }
}
