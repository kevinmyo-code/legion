package com.kevin.legion.service.cascade

import com.kevin.legion.service.cascade.FakeEngineWire.Companion.event
import com.kevin.legion.service.cascade.FakeEngineWire.Companion.json
import com.kevin.legion.service.cascade.FakeEngineWire.Companion.sse
import com.kevin.legion.testutil.MainSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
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
 * Who answers a turn when the phone and the engine hand over (re-check round 2): his answer to the
 * PHONE's own question stays on the phone (R1); a turn queued behind another is taken back at once
 * rather than its go arriving after the engine's hold ran out (R2); a turn kept for mail reaches the
 * engine blanked (R3); the skip-once flag cannot stick (R5); nested arguments are checked and an
 * unknown schema type fails closed (R6); every engine hook in the cascade stays null-safe. Invented
 * data. Robolectric only for `org.json`.
 */
@RunWith(RobolectricTestRunner::class)
class EngineHandoverTest {
    private val wire = FakeEngineWire()
    private val his = EngineBrain.RouteFacts(test = false, kind = TurnKind.User, engineHeard = true)
    private val open = EngineBrainRules.DeviceState(locked = false, screenOn = true)

    private suspend fun brain(scope: CoroutineScope): EngineBrain {
        val b = EngineBrain(wire, scope, { open }, {}, tail = scope)
        b.attach { EngineLimbManifest.Offer(JSONObject(), emptyMap(), emptyMap()) }
        while (b.state == EngineBrain.State.ATTACHING) delay(1)
        return b
    }

    private fun heard(words: String) = sse(
        listOf(
            event("turn", """{"turn_id": "t1", "seq": 1}"""),
            event("heard", """{"text": "$words"}"""),
            event("done", """{"status": "done"}"""),
        ).joinToString("\n"),
    )

    private suspend fun speak(u: EngineUtterance) {
        val pcm = ByteArray(32_000) { i -> if (i in 8_000 until 24_000) ((i * 37) % 200 - 100).toByte() else 0 }
        u.audio(pcm, 0, pcm.size)
        u.end()
        u.result(1_000)
    }

    // --- R1: his answer to the phone's own question goes to the engine (sprint 3b T5) ----------------

    @Test
    fun `his answer to a phone line goes to the engine, the line rides as prior_line`() = runBlocking {
        val b = brain(this)
        b.context.greeted("Morning. Anything I can do?")
        b.context.recorded("", "Want a look at today?", readThrough = false, fromUser = false)
        b.context.recorded("what's the weather", "Sunny. Anything else?", readThrough = false, fromUser = true)
        assertNotNull("his answer streams to the engine", b.utterance(cloudVoice = true))
        assertEquals("Sunny. Anything else?", b.context.facts().getString("prior_line"))
    }

    @Test
    fun `a yes to a relayed needs_confirmation stays on the engine, held for its own confirm window`() =
        runBlocking {
            wire.streamAnswers.add(heard("yes"))
            val b = brain(this)
            // The phone's relayed tool asked him something and holds the question (needs_confirmation).
            b.context.recorded("email the plumber", "Send it to the plumber?", readThrough = false, fromUser = true)
            val u = checkNotNull(b.utterance(cloudVoice = true))
            speak(u)
            assertNotNull("his yes goes to the engine", b.route(u, "yes", his))
            assertFalse(u.released)
            assertTrue("never taken back for the phone", wire.decisions.none { it.startsWith("take:") })
        }

    @Test
    fun `a check-in reply goes to the engine as a user turn, the state machine stays with the session`() =
        runBlocking {
            wire.attachAnswer = json(200, """{"brain": "engine", "kinds": ["user","greeting","check_in"]}""")
            wire.textAnswers.add(stream("""{"status": "done"}"""))
            val b = brain(this)
            // The check-in line was the engine's own turn; his answer is an ordinary user turn.
            val start = checkNotNull(b.route(null, "pretty good, thanks", his.copy(engineHeard = false)))
            start()
            val sent = wire.texts.single()
            assertEquals("user", sent.getString("kind"))
            assertEquals("pretty good, thanks", sent.getString("transcript"))
            assertFalse("no go on a transcript: it means go", sent.has("check_in"))
        }

    private fun stream(done: String) = sse(listOf(event("done", done)).joinToString("\n"))

    // --- R2: a turn queued behind another -----------------------------------------------------------

    @Test
    fun `a turn queued behind a slow one is taken back, then posted again as a transcript under a new turn id`() =
        runBlocking {
            wire.streamAnswers.add(heard("and the weather"))
            val b = brain(this)
            val u = checkNotNull(b.utterance(cloudVoice = true))
            speak(u)
            // The session's early step while the previous turn still runs: the words, then the take.
            val words = u.result(0) as SttResult.Text
            u.release()
            delay(SLOW_PREVIOUS_MS)
            // The slow previous turn is done; this turn is routed only now: the engine answers it, as a
            // fresh transcript turn (T5), never a go arriving after the engine's hold ran out.
            val start = checkNotNull(b.route(u, words.text, his))
            assertEquals("and the weather", words.text)
            assertEquals(listOf("take:${u.turnId}"), wire.decisions)
            start()
            val posted = wire.texts.single()
            assertEquals("and the weather", posted.getString("transcript"))
            assertTrue("a new turn id: the taken turn acted on nothing", posted.getString("turn_id") != u.turnId)
        }

    @Test
    fun `barge-in off, he talks over a reply, the go goes at once and the answer waits for the reply to end`() =
        runBlocking {
            val sentence = event("sentence", """{"text": "It's sunny.", "line_id": "1.1.1"}""")
            wire.streamAnswers.add(
                sse(
                    listOf(
                        event("turn", """{"turn_id": "t1", "seq": 1}"""),
                        event("heard", """{"text": "and the weather"}"""),
                        sentence,
                        event("done", """{"status": "done"}"""),
                    ).joinToString("\n"),
                ),
            )
            val b = brain(this)
            val u = checkNotNull(b.utterance(cloudVoice = true))
            speak(u)
            // The session's early step while the previous reply still plays: the route says engine.
            u.goNow()
            assertEquals("go at once, inside the hold", listOf("go:${u.turnId}"), wire.decisions)
            assertTrue(u.goPosted)
            delay(SLOW_PREVIOUS_MS)
            // The previous reply ended; this turn is reached now. The go is final and not posted again.
            val start = checkNotNull(b.route(u, "and the weather", his))
            val said = StringBuilder()
            val listener = object : GeminiTextLoop.Listener {
                override fun onText(delta: String) {
                    said.append(delta)
                }
            }
            val executor = com.kevin.legion.service.TextToolExecutor { _, _, _ -> JSONObject() }
            b.answer(start, u, executor, listener)
            assertEquals("spoken once", "It's sunny. ", said.toString())
            assertEquals(listOf("go:${u.turnId}"), wire.decisions)
            assertTrue("reached normally: never cancelled", wire.cancels.isEmpty())
            assertTrue("read: no longer an open early turn", b.earlyTurns.isEmpty())
        }

    // --- round 4: an early go nobody reads is cancelled ---------------------------------------------

    /** One utterance, its early go posted, its stream's close recorded in [closed]. */
    private suspend fun earlyGone(b: EngineBrain, closed: MutableList<String>): EngineUtterance {
        val events = heard("add milk to the list")
        val u = checkNotNull(b.utterance(cloudVoice = true))
        wire.streamAnswers.add(WireReply.Events(events.events) { closed.add(u.turnId) })
        speak(u)
        u.goNow()
        return u
    }

    @Test
    fun `an early go then a stop over it, cancel posted, stream closed, nothing said`() = runBlocking {
        val b = brain(this)
        val closed = mutableListOf<String>()
        val u = earlyGone(b, closed)
        assertEquals(setOf(u), b.earlyTurns)
        // The stop (or a close) releases every early turn nobody has read.
        b.earlyTurns.forEach { it.release() }
        delay(20)
        assertEquals("a cancel, never a take after a go", listOf(u.turnId), wire.cancels)
        assertTrue(wire.decisions.none { it.startsWith("take:") })
        assertEquals(listOf(u.turnId), closed)
        assertTrue("the turn says nothing at all", u.cancelled)
        assertTrue(b.earlyTurns.isEmpty())
        // A turn cancelled AFTER its go may already have acted: it is never posted again (only a take is).
        // Not reached by the session (a stop ends the conversation); the phone loop's if it ever were.
        assertNull("routed later, it is not answered by the engine", b.route(u, "add milk to the list", his))
        assertTrue("and nothing was posted for it", wire.texts.isEmpty())
    }

    @Test
    fun `two early turns queued are both cancelled when the conversation closes`() = runBlocking {
        val b = brain(this)
        val closed = mutableListOf<String>()
        val first = earlyGone(b, closed)
        val second = earlyGone(b, closed)
        assertEquals(setOf(first, second), b.earlyTurns)
        b.earlyTurns.forEach { it.release() }
        delay(20)
        assertEquals(setOf(first.turnId, second.turnId), wire.cancels.toSet())
        assertEquals(setOf(first.turnId, second.turnId), closed.toSet())
        assertTrue(first.cancelled && second.cancelled)
    }

    // --- R3 and R5: what the engine is told of phone turns ------------------------------------------

    @Test
    fun `an ordinary phone turn keeps its words, a read-through one is blanked`() = runBlocking {
        val b = brain(this)
        b.context.recorded("read the page", "It says the meeting moved.", true, true)
        b.context.recorded("hold on", "Sure.", readThrough = false, fromUser = true)
        val turns = b.context.facts().getJSONArray("phone_turns")
        val first = turns.getJSONObject(0)
        assertEquals("read the page", first.getString("said"))
        assertEquals("", first.getString("answer"))
        assertTrue(first.getBoolean("tainted"))
        assertEquals("hold on", turns.getJSONObject(1).getString("said"))
        assertEquals("Sure.", turns.getJSONObject(1).getString("answer"))
    }

    @Test
    fun `an engine turn never recorded (a merge) does not swallow the next phone turn`() {
        val c = EnginePhoneContext()
        c.engineAnswering()
        // Merged away: no record for it. The next turn is routed, then recorded by the phone.
        c.newTurn()
        c.recorded("what's the time", "Ten past nine.", readThrough = false, fromUser = true)
        assertEquals(1, c.facts().getJSONArray("phone_turns").length())
    }

    // --- R6: arguments ------------------------------------------------------------------------------

    private val nested = JSONObject(
        """{"type": "OBJECT", "properties": {
            "when": {"type": "OBJECT", "properties": {"minutes": {"type": "INTEGER"}}, "required": ["minutes"]},
            "tags": {"type": "ARRAY", "items": {"type": "STRING", "enum": ["a", "b"]}},
            "level": {"type": "NUMBER", "enum": [5, 10]}}}""",
    )

    @Test
    fun `nested objects, array items and enums by value are checked`() {
        assertNull(EngineArgs.problem(nested, JSONObject("""{"when": {"minutes": 5}, "tags": ["a"], "level": 5.0}""")))
        assertNotNull(EngineArgs.problem(nested, JSONObject("""{"when": {"minutes": 5, "to": "x@example.com"}}""")))
        assertNotNull(EngineArgs.problem(nested, JSONObject("""{"when": {}}""")))
        assertNotNull(EngineArgs.problem(nested, JSONObject("""{"when": {"minutes": "soon"}}""")))
        assertNotNull(EngineArgs.problem(nested, JSONObject("""{"tags": ["a", "rm -rf"]}""")))
        assertNotNull(EngineArgs.problem(nested, JSONObject("""{"tags": [{"a": 1}]}""")))
        assertNotNull(EngineArgs.problem(nested, JSONObject("""{"level": 7}""")))
        assertNotNull(EngineArgs.problem(nested, JSONObject("""{"level": "5"}""")))
    }

    @Test
    fun `an unknown or missing schema type fails closed`() {
        val odd = JSONObject("""{"type": "OBJECT", "properties": {"x": {"type": "TUPLE"}, "y": {}}}""")
        assertNotNull(EngineArgs.problem(odd, JSONObject("""{"x": 1}""")))
        assertNotNull(EngineArgs.problem(odd, JSONObject("""{"y": 1}""")))
        assertNotNull("a list with no item schema", EngineArgs.problem(JSONObject(
            """{"type": "OBJECT", "properties": {"z": {"type": "ARRAY"}}}""",
        ), JSONObject().put("z", JSONArray().put(1))))
    }

    // --- the cascade's hooks ------------------------------------------------------------------------

    @Test
    fun `every engineBrain use in the cascade is null-safe, so the switch off reaches none of it`() {
        val src = MainSource.read(MainSource.CASCADE_SESSION)
        assertEquals("one place builds it", 1, src.split("EngineBrainOpen.open(").size - 1)
        val uses = src.lines().map { it.trim() }
            .filter { it.contains("engineBrain") && !it.startsWith("*") && !it.startsWith("//") }
        assertTrue(uses.isNotEmpty())
        for (line in uses) {
            val guarded = line.contains("engineBrain?.") || line.contains("engineBrain = brain0") ||
                line.contains("val brain = engineBrain") || line.contains("private var engineBrain") ||
                line.contains("engineBrain == null")
            assertTrue("unguarded: $line", guarded)
        }
        // The local copy and the utterance's engine half are only ever used null-safely too.
        assertFalse(src.contains("u.engine."))
        assertTrue(src.contains("brain?.route(") && src.contains("brain?.answer("))
    }

    @Test
    fun `a draft is never adopted ahead of the engine, and speculation is off while a brain is present`() {
        val src = MainSource.read(MainSource.CASCADE_SESSION)
        // Speculation is decided at the switch, with the brain (present from the open, attaching).
        assertTrue(src.contains("speculate = listens && VoiceEngineSettings.speculate(ctx) && engineBrain == null"))
        // A confirmed draft is adopted only when the engine does not answer the turn.
        assertTrue(src.contains("drafted?.takeIf { engineStart == null }"))
        assertTrue(src.contains("if (engineStart != null && drafted != null) drafted.discard()"))
    }

    @Test
    fun `nothing of the phone's mail path or keep-private placeholder is left in the engine brain`() {
        for (file in listOf("EngineBrainRules.kt", "EngineBrain.kt", "EnginePhoneContext.kt")) {
            val src = MainSource.read(listOf("service/cascade/$file"))
            val gone = listOf(
                "mailExchange", "phoneKept", "KEPT_PRIVATE", "FOLLOW_UPS", "MAIL_WORDS", "PHONE_READ_WORDS",
                "mailKept", "mailOnEngine",
            )
            val code = src.lines().map { it.trim() }.filter { !it.startsWith("*") && !it.startsWith("//") }
            for (name in gone) assertFalse("$file still names $name", code.any { it.contains(name) })
        }
    }

    private companion object {
        const val SLOW_PREVIOUS_MS = 50L
    }
}
