package com.kevin.legion.service.cascade

import com.kevin.legion.service.ReadThroughLedger
import com.kevin.legion.service.TextToolExecutor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A conversation's simple commands as [CascadeSession] drives them ([PhoneCommandConversation]):
 * what was said before his first turn, his turn taken or not, and the model asked exactly when the
 * phone did nothing. The session itself needs a live voice to build; these drive the object it hands
 * every decision to, with a counting executor and a counting model. Robolectric only for `org.json`.
 */
@RunWith(RobolectricTestRunner::class)
class PhoneCommandConversationTest {

    private val logged = mutableListOf<String>()
    private val toolCalls = mutableListOf<String>()
    private var modelCalls = 0
    private var response = JSONObject().put("success", true).put("message", "Paused.")

    private val tools = TextToolExecutor { name, _, _ ->
        toolCalls += name
        response
    }

    private val modelResult = GeminiTextLoop.Result(
        text = "The model's answer.", failure = null, failureWords = null, writesDone = emptyList(),
        toolsRan = emptyList(), readThrough = false, usage = GeminiTextLoop.Usage(rounds = 1),
    )

    private fun conversation(on: Boolean = true, hisOwn: Boolean = true) =
        PhoneCommandConversation(on, hisOwn, ReadThroughLedger(), log = { logged += it })

    private fun facts(c: PhoneCommandConversation, hisTurns: Int) = PhoneCommands.Turn(
        on = c.on, first = c.first(hisTurns), ownWords = true, voicedMs = VOICED, phoneBrain = true,
        drafted = false, startMarked = false, ledgerTurn = 0L, ringing = false,
    )

    /** His turn as the session runs it: counted, decided, run, then answered by the phone or the model. */
    private fun turn(c: PhoneCommandConversation, heard: String, hisTurns: Int = 1): GeminiTextLoop.Result =
        runBlocking {
            val ran = c.take(heard, facts(c, hisTurns), NAME, tools, FakeTurnRecord())
            c.reply(ran, object : GeminiTextLoop.Listener {}) {
                modelCalls++
                modelResult
            }
        }

    @Test
    fun `switch off, his turn goes to the model as before and nothing is logged or run`() {
        val c = conversation(on = false)
        assertFalse(c.ahead("Pause the music.", 0, NAME, ringing = false))
        val result = turn(c, "Pause the music.")
        assertEquals(1, modelCalls)
        assertEquals(modelResult, result)
        assertTrue(toolCalls.isEmpty())
        assertTrue(logged.isEmpty())
        // The timing readout's path is the phone loop's, as before the switch existed.
        val feed = TurnTimingFeed()
        val marks = checkNotNull(feed.start(START, START - 300, voiceBackend = "cloud"))
        marks.mark(TurnMark.Routed(engine = false, draftKept = false, phoneCommand = false))
        assertEquals(TurnTiming.AnswerPath.PHONE_LOOP, feed.turns.value.last().path)
    }

    @Test
    fun `a tapped conversation, nothing said yet, his command is done with no model round`() {
        val c = conversation()
        assertTrue("no draft starts on it", c.ahead("Pause the music.", 0, NAME, ringing = false))
        val result = turn(c, "Pause the music.")
        assertEquals(0, modelCalls)
        assertEquals(listOf("control_music"), toolCalls)
        assertEquals("Paused.", result.text)
        assertEquals(0, result.usage.rounds)
        assertEquals(listOf("phone_command hit=media"), logged)
    }

    @Test
    fun `a refusal that ran nothing goes to the model once, and the tool is not run twice`() {
        val c = conversation()
        response = JSONObject().put("success", false).put("needs_yes", true).put("message", "Asked for his yes.")
        val result = turn(c, "Pause the music.")
        assertEquals(1, toolCalls.size)
        assertEquals(1, modelCalls)
        assertEquals(modelResult, result)
        assertEquals(listOf("phone_command hit=media", "phone_command miss=refused_unrun"), logged)
    }

    @Test
    fun `a greeting or a scripted hello before his first turn closes the door for the conversation`() {
        val c = conversation()
        c.clipStarted(hisTurns = 0)
        assertFalse("a draft is not withheld for nothing", c.ahead("Skip it.", 0, NAME, ringing = false))
        turn(c, "Skip it.")
        assertTrue(toolCalls.isEmpty())
        assertEquals(1, modelCalls)
        assertEquals(listOf("phone_command miss=not_first_turn"), logged)
    }

    @Test
    fun `a line queued for the model before his first turn closes the door too`() {
        val c = conversation()
        c.lineQueued()
        turn(c, "Set a timer for ten minutes.")
        assertTrue(toolCalls.isEmpty())
        assertEquals(1, modelCalls)
    }

    @Test
    fun `his own turn's clips do not close it, and a later turn is never his first`() {
        val c = conversation()
        // A holding line of his first turn plays after it was counted.
        c.clipStarted(hisTurns = 1)
        assertTrue(c.first(1))
        assertFalse(c.first(2))
        turn(c, "Pause the music.", hisTurns = 2)
        assertTrue(toolCalls.isEmpty())
        assertEquals(1, modelCalls)
    }

    @Test
    fun `an opener, a call or a re-woken conversation is not his own`() {
        val c = conversation(hisOwn = false)
        assertFalse(c.first(1))
        assertFalse(c.ahead("Pause the music.", 0, NAME, ringing = false))
        turn(c, "Pause the music.")
        assertTrue(toolCalls.isEmpty())
        assertEquals(1, modelCalls)
    }

    @Test
    fun `a write done on the phone is owed when its line is cut off and paid when it plays whole`() {
        val args = JSONObject(mapOf("action" to "clear_ticked", "list" to "Groceries"))
        val done = JSONObject().put("success", true).put("message", "Removed 3 ticked items from \"Groceries\".")
        val ran = PhoneCommands.Ran(PhoneCommands.Call("manage_checklist", args, done, 5), done.getString("message"))
        fun answered(played: Boolean): OwedWrites {
            val owed = OwedWrites()
            val writes = TurnWrites()
            // The session's own listener: the fact on the turn's writes, the line paid only when it played.
            val listener = object : GeminiTextLoop.Listener {
                override fun onWriteFact(fact: ScriptedLines.WriteFact) = writes.add(fact)
                override fun onCodeLine(text: String, facts: List<ScriptedLines.WriteFact>) {
                    if (played) writes.played(facts)
                }
            }
            PhoneCommands.answer(ran, listener)
            owed.endTurn(writes, cutOff = !played)
            return owed
        }
        assertNull("heard whole: nothing owed", answered(played = true).due())
        assertNotNull("cut off: said at the next thing said", answered(played = false).due())
    }

    @Test
    fun `while it rings, a pause is not withheld from a draft and goes to the model`() {
        val c = conversation()
        assertFalse(c.ahead("Pause the music.", 0, NAME, ringing = true))
    }

    @Test
    fun `his next words while a hit runs are his next turn, the action runs once, and the cut turn says it was done`() =
        runBlocking {
            val c = conversation()
            val record = FakeTurnRecord()
            val release = CompletableDeferred<Unit>()
            val midRun = mutableListOf<CascadeRules.NewSpeech>()
            val slow = TextToolExecutor { name, _, _ ->
                toolCalls += name
                midRun += record.newSpeech(bargeIn = true)
                release.await()
                JSONObject().put("success", true).put("message", "Skipped.")
            }
            // "Next." and, while the skip runs, "and turn it up a bit": the session interrupts the turn.
            var ran: PhoneCommands.Ran? = null
            val first = launch { ran = c.take("Next.", facts(c, 1), NAME, slow, record) }
            while (midRun.isEmpty()) yield()
            assertEquals(listOf(CascadeRules.NewSpeech.INTERRUPT), midRun)
            first.cancel()
            release.complete(Unit)
            first.join()
            // The skip was not cut in half: it ran once, and the record says it is done, which a cut
            // turn's history carries to the next turn's model ("Already done and confirmed").
            assertEquals(listOf("control_music"), toolCalls)
            assertEquals(listOf("control_music"), record.doneNames)
            assertEquals("Skipped.", ran?.words)
            // His next words are his own turn, never merged with the skip: the model answers, nothing runs again.
            turn(c, "And turn it up a bit.", hisTurns = 2)
            assertEquals(1, modelCalls)
            assertEquals(listOf("control_music"), toolCalls)
        }

    @Test
    fun `a write cut while it runs runs once and is told as done, so his next turn never clears again`() =
        runBlocking {
            val c = conversation()
            val record = FakeTurnRecord()
            val release = CompletableDeferred<Unit>()
            val removed = JSONObject().put("success", true).put("message", "Removed 3 ticked items from \"Groceries\".")
            val slow = TextToolExecutor { name, _, _ ->
                toolCalls += name
                release.await()
                removed
            }
            var ran: PhoneCommands.Ran? = null
            val first = launch { ran = c.take("Clear the ticked items on groceries.", facts(c, 1), NAME, slow, record) }
            while (toolCalls.isEmpty()) yield()
            assertEquals(CascadeRules.NewSpeech.INTERRUPT, record.newSpeech(bargeIn = true))
            first.cancel()
            release.complete(Unit)
            first.join()
            // The session answers before the cut is seen: the write's result reaches the record as done.
            val done = mutableListOf<String>()
            val listener = object : GeminiTextLoop.Listener {
                override fun onToolResult(
                    name: String,
                    args: JSONObject,
                    response: JSONObject,
                    ms: Long,
                    writeDone: Boolean,
                ) {
                    if (writeDone) done += name
                }
            }
            c.reply(ran, listener) { error("the model is not asked") }
            assertEquals(listOf("manage_checklist"), done)
            turn(c, "And add eggs.", hisTurns = 2)
            assertEquals(listOf("manage_checklist"), toolCalls)
            assertEquals(1, modelCalls)
        }

    private companion object {
        const val NAME = "Alfred"
        const val VOICED = 400L
        const val START = 10_000L
    }
}

/**
 * The session's turn record as a hit marks it (`CascadeSession.commandMarks`, read by
 * [PhoneCommandsWiringTest]): claimed and counted before the tool runs, its mark taken back when a
 * refusal ran nothing, and each call noted done, or sent and not confirmed, when it came back.
 */
internal class FakeTurnRecord : PhoneCommands.Marks {
    val toolsRan = mutableListOf<String>()
    val doneNames = mutableListOf<String>()
    val sentNames = mutableListOf<String>()
    var writeCalled = false

    override fun starting(name: String): Boolean {
        writeCalled = true
        toolsRan += name
        return true
    }

    /** As the session's: a call that ran nothing gives its claim back. */
    override fun unrun(name: String) {
        writeCalled = false
        toolsRan -= name
    }

    override fun ended(name: String, outcome: ActOnce.Outcome) {
        when (outcome) {
            ActOnce.Outcome.DONE -> doneNames += name
            ActOnce.Outcome.SENT -> sentNames += name
            ActOnce.Outcome.NOTHING -> Unit
        }
    }

    /** What [CascadeRules.newSpeech] does with his new words now, a turn of his running and nothing audible. */
    fun newSpeech(bargeIn: Boolean) = CascadeRules.newSpeech(
        turnRunning = true, replyAudible = false, pendingFromUser = true,
        writeCalled = writeCalled, bargeIn = bargeIn,
    )
}
