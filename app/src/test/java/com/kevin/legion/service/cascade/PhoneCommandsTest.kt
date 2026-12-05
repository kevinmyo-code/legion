package com.kevin.legion.service.cascade

import com.kevin.legion.service.ReadThroughLedger
import com.kevin.legion.service.ReadThroughWriteGuard
import com.kevin.legion.service.TextToolExecutor
import com.kevin.legion.service.local.LocalCommand
import com.kevin.legion.service.local.MediaAction
import com.kevin.legion.service.local.VolumeAction
import com.kevin.legion.ui.assistant.TurnReadout
import com.kevin.legion.ui.assistant.TurnReadouts
import kotlinx.coroutines.runBlocking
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
 * ADR 0088 on the cascade (2026-12-05): his final transcript, punctuation and capitals included, is
 * done on the phone only when every word is one command's, on his first turn, and only when the
 * model's own call of the same tool would have run. Anything else is a miss, and the model answers.
 */
@RunWith(RobolectricTestRunner::class) // org.json, and the guards read LiveToolbox
class PhoneCommandsTest {

    private val ledger = ReadThroughLedger()

    private fun turn(
        voicedMs: Long? = VOICED,
        first: Boolean = true,
        startMarked: Boolean = false,
        ledgerTurn: Long = ledger.current(),
    ) = PhoneCommands.Turn(
        on = true, first = first, ownWords = true, voicedMs = voicedMs, phoneBrain = true, drafted = false,
        startMarked = startMarked, ledgerTurn = ledgerTurn, ringing = false,
    )

    private fun decide(heard: String, t: PhoneCommands.Turn = turn()) = PhoneCommands.decide(heard, t, NAME, ledger)

    private fun hit(heard: String): LocalCommand {
        val d = decide(heard)
        assertTrue("expected a hit for \"$heard\", got $d", d is PhoneCommands.Decision.Hit)
        return (d as PhoneCommands.Decision.Hit).command
    }

    private fun miss(heard: String, t: PhoneCommands.Turn = turn()): String {
        val d = decide(heard, t)
        assertTrue("expected a miss for \"$heard\", got $d", d is PhoneCommands.Decision.Miss)
        return (d as PhoneCommands.Decision.Miss).reason
    }

    @Test
    fun `a free transcript with its punctuation and capitals is read as the command it is`() {
        assertEquals(LocalCommand.Media(MediaAction.PAUSE), hit("Pause."))
        assertEquals(LocalCommand.Media(MediaAction.PAUSE), hit("Pause the music."))
        assertEquals(LocalCommand.Timer(300), hit("set a timer for five minutes"))
        assertEquals(LocalCommand.Timer(300), hit("Set a timer for 5 minutes, please."))
        assertEquals(LocalCommand.Timer(300), hit("set a timer for 5 minutes please"))
        assertEquals(LocalCommand.Alarm(7, 0), hit("Wake me up at 7 a.m."))
        assertEquals(LocalCommand.Volume(VolumeAction.UP, null), hit("Alfred, turn it up."))
        assertEquals(LocalCommand.Volume(VolumeAction.SET, 40), hit("Set the volume to 40%."))
        assertEquals(LocalCommand.Media(MediaAction.NEXT), hit("Next track."))
        assertEquals(LocalCommand.Media(MediaAction.PREVIOUS), hit("Go back a song."))
        assertEquals(LocalCommand.ClearTicked("groceries"), hit("Clear the ticked items on Groceries."))
        assertEquals(LocalCommand.Alarm(23, 0), hit("Set an alarm for 11 tonight."))
        assertEquals(LocalCommand.Media(MediaAction.PAUSE), hit("Alfred, could you pause the music?"))
        assertEquals(LocalCommand.Timer(300), hit("Would you set a timer for five minutes?"))
    }

    @Test
    fun `anything not wholly one command goes to the model`() {
        for (heard in listOf(
            "pause the dishwasher reminder", "next week", "Next week?", "What's next?",
            "set a timer for five minutes and pause the music", "Pause and turn it down.",
            "don't pause", "Don't pause the music.", "do not pause", "Set a timer for 1.5 minutes.",
            "set a timer", "play some jazz", "Set an alarm for 7.", "Set a timer for ten minutes for the pasta.",
        )) {
            assertEquals(heard, "not_a_command", miss(heard))
        }
    }

    @Test
    fun `the cascade reads stricter than Live where a phrase means something else here`() {
        // Its own stop rule closes a conversation and leaves "never mind" after a question to the model.
        for (heard in listOf("That's all.", "never mind", "Go to sleep.", "Quiet.")) {
            assertEquals(heard, "not_a_command", miss(heard))
        }
        // A drive, not the home screen; the app's back, not the music.
        for (heard in listOf("Take me home.", "Go home.", "go to my lists", "Go back.")) {
            assertEquals(heard, "not_a_command", miss(heard))
        }
    }

    @Test
    fun `no screen is opened on the cascade, whatever names it`() {
        // "Open the garage" is the garage door's sentence; "show me my agenda" is another tool's.
        for (heard in listOf("Open the garage.", "Show me my agenda.", "Show me my calendar.", "Open settings.")) {
            assertEquals(heard, "not_a_command", miss(heard))
        }
    }

    @Test
    fun `a night word with an hour that would read as afternoon is not a clear time`() {
        // Live's matcher reads these as 12:00, 13:00, 14:00, 15:00 and 17:00.
        for (heard in listOf(
            "Set an alarm for 12 tonight.", "Set an alarm for one tonight.", "Wake me at 2 at night.",
            "Alarm for three tonight.", "Set an alarm for 5 at night.",
        )) {
            assertEquals(heard, "not_a_command", miss(heard))
        }
        assertEquals(LocalCommand.Alarm(18, 0), hit("Set an alarm for 6 tonight."))
        assertEquals(LocalCommand.Alarm(19, 0), hit("Set an alarm for 7 pm."))
    }

    @Test
    fun `evening with 12 reads as noon and misses, a clear night or morning hour is taken`() {
        for (heard in listOf(
            "Set an alarm for 12 at night.", "Set an alarm for midnight.", "Set an alarm for 12 in the evening.",
        )) {
            assertEquals(heard, "not_a_command", miss(heard))
        }
        assertEquals(LocalCommand.Alarm(23, 0), hit("Set an alarm for eleven tonight."))
        assertEquals(LocalCommand.Alarm(1, 0), hit("Set an alarm for one in the morning."))
        assertEquals(LocalCommand.Alarm(21, 0), hit("Set an alarm for tonight at 9."))
        assertEquals(LocalCommand.Alarm(17, 0), hit("Set an alarm for 5 in the evening."))
    }

    @Test
    fun `while an alarm or timer rings, media and volume are left to the model, a timer is still taken`() {
        val ringing = turn().copy(ringing = true)
        for (heard in listOf(
            "Pause.", "Pause the music.", "Next track.", "Alfred, turn it up.", "Set the volume to 40%.",
        )) {
            assertTrue(heard, decide(heard) is PhoneCommands.Decision.Hit)
            assertEquals(heard, "not_a_command", miss(heard, ringing))
        }
        assertTrue(decide("Set a timer for five minutes.", ringing) is PhoneCommands.Decision.Hit)
    }

    @Test
    fun `a question, an untick, an again and a stutter are left to the model`() {
        for (heard in listOf(
            "Pause?", "Next track?", "Set a timer for ten minutes?",
            "Remove the tick from groceries.", "Remove the tick from Groceries.",
            "Play that again.", "Play it again.",
            "Set a timer for ten minutes ten minutes.", "Set a timer for twenty five minutes twenty five minutes.",
            "Set a timer for a minute a minute.",
        )) {
            assertEquals(heard, "not_a_command", miss(heard))
        }
        assertEquals(LocalCommand.Timer(600), hit("Set a timer for ten minutes."))
    }

    @Test
    fun `only his first turn of a conversation he opened, with his own words, on the phone's brain`() {
        assertEquals("not_first_turn", miss("Pause.", turn(first = false)))
        assertEquals("off", miss("Pause.", turn().copy(on = false)))
        assertEquals("engine", miss("Pause.", turn().copy(phoneBrain = false)))
        assertEquals("drafted", miss("Pause.", turn().copy(drafted = true)))
        assertEquals("carried_words", miss("Pause.", turn().copy(ownWords = false)))
    }

    @Test
    fun `a one word command needs a voiced clip, a longer one rests on its words`() {
        assertEquals("unvoiced", miss("Pause.", turn(voicedMs = null)))
        assertEquals("unvoiced", miss("Next.", turn(voicedMs = SttGuard.MIN_VOICED_MS - 1)))
        assertTrue(decide("Pause.", turn(voicedMs = SttGuard.MIN_VOICED_MS)) is PhoneCommands.Decision.Hit)
        assertTrue(decide("Pause the music.", turn(voicedMs = null)) is PhoneCommands.Decision.Hit)
    }

    @Test
    fun `a write after outside text misses as the real guard would refuse it, a timer still runs`() {
        // His turn before this one read outside text: ADR 0090's one-turn carry.
        ledger.readOutside()
        ledger.answered(ledger.current())
        val carried = turn()
        val clear = "Clear the ticked items on Groceries."
        assertEquals("guard", miss(clear, carried))
        assertTrue(decide("Set a timer for five minutes.", carried) is PhoneCommands.Decision.Hit)
        // Deciding changed nothing: the real guard still refuses the model's own call of it.
        val args = JSONObject(mapOf("action" to "clear_ticked", "list" to "Groceries"))
        assertNotNull(ReadThroughWriteGuard.check("manage_checklist", args, false, null, carried.ledgerTurn, ledger))
        // A turn that starts marked (the cascade's own carry) misses the same way.
        val fresh = ReadThroughLedger()
        val marked = turn(startMarked = true, ledgerTurn = fresh.current())
        assertTrue(PhoneCommands.decide(clear, marked, NAME, fresh) is PhoneCommands.Decision.Miss)
        val unmarked = turn(ledgerTurn = fresh.current())
        assertTrue(PhoneCommands.decide(clear, unmarked, NAME, fresh) is PhoneCommands.Decision.Hit)
        assertNull(ReadThroughWriteGuard.check("manage_checklist", args, false, null, fresh.current(), fresh))
    }

    @Test
    fun `a hit runs the model's own call through the turn's executor and says the tool's words`() = runBlocking {
        val calls = mutableListOf<Triple<String, JSONObject, Boolean>>()
        val tools = TextToolExecutor { name, args, readThrough ->
            calls += Triple(name, args, readThrough)
            JSONObject().put("success", true).put("message", "Timer set for 5 minutes.")
        }
        val ran = checkNotNull(PhoneCommands.run(hitOf("set a timer for five minutes"), tools, FakeTurnRecord()))
        assertEquals("Timer set for 5 minutes.", ran.words)
        val (name, args, readThrough) = calls.single()
        assertEquals("clock", name)
        assertEquals("timer_start", args.getString("action"))
        assertEquals(300, args.getInt("seconds"))
        assertEquals(false, readThrough)
    }

    @Test
    fun `a failed tool says what did not happen, a refusal that ran nothing goes to the model`() = runBlocking {
        val hit = hitOf("Pause.")
        val record = FakeTurnRecord()
        suspend fun said(response: JSONObject) =
            PhoneCommands.run(hit, { _, _, _ -> response }, record)?.words
        assertEquals("Spotify is not connected.", said(fail().put("message", "Spotify is not connected.")))
        assertEquals("That didn't work, so nothing was changed.", said(fail()))
        assertTrue("a failure is not done", record.doneNames.isEmpty())
        assertEquals("Done.", said(JSONObject().put("success", true)))
        assertEquals(listOf("control_music"), record.doneNames)
        // A refusal that ran nothing takes its mark and its claim back: the turn called no tool after
        // all, so his next words join the model turn that answers it (review r3, c).
        for (refusal in listOf(
            fail().put("read_through", true).put("message", "Say so; they can simply ask again."),
            fail().put("needs_yes", true),
            fail().put(PhoneCommands.SUPERSEDED, true),
        )) {
            record.toolsRan.clear()
            assertNull(said(refusal))
            assertTrue(record.toolsRan.isEmpty())
            for (bargeIn in listOf(true, false)) assertEquals(CascadeRules.NewSpeech.MERGE, record.newSpeech(bargeIn))
        }
        // A tool that ran, done, failed, sent or timed out, keeps the claim: it is never run twice.
        for (ran in listOf(
            JSONObject().put("success", true),
            fail(),
            fail().put("dispatched", true),
            fail().put(ActOnce.TIMED_OUT, true),
        )) {
            said(ran)
            assertEquals("$ran", CascadeRules.NewSpeech.INTERRUPT, record.newSpeech(bargeIn = true))
            assertEquals("$ran", CascadeRules.NewSpeech.NONE, record.newSpeech(bargeIn = false))
        }
    }

    // Review r1 of 1b82c541 (N1): "Next." whose read-back said nothing was sent and may have taken. A cut
    // turn's record says so ("sent, not confirmed"), never that it is done, and never drops it.
    @Test
    fun `a skip sent with no read-back is noted sent, never done`() = runBlocking {
        val record = FakeTurnRecord()
        val unread = fail().put("dispatched", true)
            .put("message", "I sent the skip, and the player reported nothing back, so I can't say whether it took.")
        checkNotNull(PhoneCommands.run(hitOf("Next."), { _, _, _ -> unread }, record))
        assertTrue(record.doneNames.isEmpty())
        assertEquals(listOf("control_music"), record.sentNames)
    }

    @Test
    fun `every command kind marks its turn before the tool runs, so his words during the run are never merged`() =
        runBlocking {
            for (heard in listOf(
                "Set a timer for five minutes.", "Set an alarm for 7 am.", "Next.", "Alfred, turn it up.",
                "Clear the ticked items on Groceries.",
            )) {
                val record = FakeTurnRecord()
                val midRun = mutableListOf<CascadeRules.NewSpeech>()
                val tools = TextToolExecutor { _, _, _ ->
                    // His next words while the tool runs, with barge-in on and off (Bluetooth, a call).
                    midRun += record.newSpeech(bargeIn = true)
                    midRun += record.newSpeech(bargeIn = false)
                    JSONObject().put("success", true)
                }
                checkNotNull(PhoneCommands.run(hitOf(heard), tools, record))
                val expected = listOf(CascadeRules.NewSpeech.INTERRUPT, CascadeRules.NewSpeech.NONE)
                assertEquals(heard, expected, midRun)
                assertEquals(heard, expected, listOf(record.newSpeech(true), record.newSpeech(false)))
                // A refused claim (his next words took the turn over first): nothing runs.
                var ran = false
                val claimed = object : PhoneCommands.Marks by record {
                    override fun starting(name: String) = false
                }
                assertNull(PhoneCommands.run(hitOf(heard), { _, _, _ -> JSONObject().also { ran = true } }, claimed))
                assertFalse(heard, ran)
            }
        }

    @Test
    fun `the answer is the tool's result then its words, with no model round`() {
        val events = mutableListOf<String>()
        val listener = object : GeminiTextLoop.Listener {
            override fun onToolCalls(names: List<String>) { events += "calls:$names" }
            override fun onToolResult(
                name: String,
                args: JSONObject,
                response: JSONObject,
                ms: Long,
                writeDone: Boolean,
            ) {
                events += "result:$name:$ms:$writeDone"
            }
            override fun onText(delta: String) { events += "text:$delta" }
            override fun onFirstPart(round: Int, ms: Long) { events += "round:$round" }
            override fun onWriteFact(fact: ScriptedLines.WriteFact) { events += "fact:${fact.said}" }
            override fun onCodeLine(text: String, facts: List<ScriptedLines.WriteFact>) {
                events += "line:$text:${facts.size}"
            }
        }
        val args = JSONObject(mapOf("action" to "clear_ticked", "list" to "Groceries"))
        val response = JSONObject().put("success", true).put("message", "Removed 3 ticked items from \"Groceries\".")
        val call = PhoneCommands.Call("manage_checklist", args, response, 42)
        val ran = PhoneCommands.Ran(call, response.getString("message"))
        val result = PhoneCommands.answer(ran, listener)
        // A write that went through is told as the loop tells one: its facts, then its words as the code line.
        // Its call was marked before it ran ([PhoneCommands.Marks.starting]): not told a second time.
        assertEquals(
            listOf("result:manage_checklist:42:true", "fact:true", "line:${ran.words}:1"),
            events,
        )
        assertEquals(ran.words, result.text)
        assertEquals(listOf("manage_checklist"), result.writesDone)
        assertEquals(1, result.codeLines)
        assertNull(result.failure)
        assertEquals(0, result.usage.rounds)
        // A read is the tool's words, as text; no fact, no code line.
        events.clear()
        val timer = JSONObject().put("success", true).put("message", "Timer set for 5 minutes.")
        val timerArgs = JSONObject(mapOf("action" to "timer_start", "seconds" to 300))
        val clock = PhoneCommands.Call("clock", timerArgs, timer, 3)
        PhoneCommands.answer(PhoneCommands.Ran(clock, "Timer set."), listener)
        assertEquals(listOf("result:clock:3:false", "text:Timer set."), events)
    }

    @Test
    fun `the timing readout says the phone did it, with its tool and no model round`() {
        val feed = TurnTimingFeed()
        val marks = checkNotNull(feed.start(DECISION, DECISION - 300, voiceBackend = "cloud"))
        marks.mark(TurnMark.Transcript(DECISION + 400, SpeechBackend.Kind.CLOUD, engine = false, draft = false))
        marks.mark(TurnMark.Routed(engine = false, draftKept = false, phoneCommand = true))
        marks.mark(TurnMark.Tool("clock", 35))
        marks.mark(TurnMark.FirstText(DECISION + 440))
        marks.mark(TurnMark.AnswerHeard(DECISION + 900))
        marks.mark(TurnMark.ReplyEnded(DECISION + 2_000))
        val split = checkNotNull(TurnReadouts.readout(feed.turns.value.last()).split)
        assertEquals(TurnTiming.AnswerPath.PHONE_COMMAND, split.path.answeredBy)
        assertEquals(listOf<TurnReadout.Detail>(TurnReadout.Detail.Tool("clock", 35)), split.thinkingDetail)
        assertEquals(40L, split.thinking)
    }

    @Test
    fun `the log line names the command or the reason, never his words`() {
        assertEquals("phone_command hit=timer", PhoneCommands.line(decide("set a timer for five minutes")))
        assertEquals("phone_command miss=not_a_command", PhoneCommands.line(decide("pause the dishwasher reminder")))
    }

    private fun hitOf(heard: String) = decide(heard) as PhoneCommands.Decision.Hit

    private fun fail() = JSONObject().put("success", false)

    private companion object {
        const val NAME = "Alfred"
        const val VOICED = 400L
        const val DECISION = 10_000L
    }
}
