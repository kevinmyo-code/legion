package com.kevin.legion.service.cascade

import com.kevin.legion.testutil.MainSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Where ADR 0088's simple commands sit in the cascade, read from source (the session needs a live
 * Context to construct): after the crisis check and the read-through carry, before any route,
 * prompt wait, router read or model round, on the turn's own executor.
 */
class PhoneCommandsWiringTest {

    private val session = MainSource.read(MainSource.CASCADE_SESSION)
        .replace(Regex("""/\*[\s\S]*?\*/"""), "")
        .replace(Regex("""//[^\n]*"""), "")

    @Test
    fun `the command is decided after the crisis check and the carry, before the router and the model`() {
        val answer = bodyOf("answerTurn")
        val at = answer.indexOf("phoneCommand(record, heard, drafted, seq)")
        assertTrue("the hook is in answerTurn", at >= 0)
        assertTrue("after the read-through carry", answer.indexOf("readThroughCarry.startTurn(") in 0 until at)
        for (later in listOf("routeTurn(brain", "awaitPromptFor(record)", "routeRead(record", "textLoop!!.answer(")) {
            assertTrue("$later comes after the command", answer.indexOf(later) > at)
        }
        val local = answer.indexOf("commands.reply(local,")
        assertTrue("a hit answers in place of the model", local in 0 until answer.indexOf("textLoop!!.answer("))
        val turn = bodyOf("runTurn")
        assertTrue("crisis first", turn.indexOf("CrisisDetector.detect(heard)") in 0 until turn.indexOf("answerTurn("))
    }

    @Test
    fun `a hit runs on the turn's own executor, is never drafted, and the switch is read once`() {
        assertTrue(bodyOf("phoneCommand").contains("executorFor(record, seq, null)"))
        assertTrue(bodyOf("draftable").contains("commands.ahead(heard, userTurns.get()"))
        assertEquals(1, Regex("""VoiceTurnSettings\.localCommands\(""").findAll(session).count())
    }

    @Test
    fun `every clip played and every line queued is told to the conversation's commands`() {
        assertTrue(session.contains("commands.clipStarted(userTurns.get())"))
        assertTrue(bodyOf("say").contains("commands.lineQueued()"))
    }

    @Test
    fun `a hit is marked as the loop marks a call, and a cut one is recorded as a cut model turn is`() {
        val marks = session.substring(session.indexOf("fun commandMarks("), session.indexOf("fun routeRead("))
        for (step in listOf("claimWrite(record, name)", "record.toolsRan.add(name)", "record.ended(name, outcome)")) {
            assertTrue(step, marks.contains(step))
        }
        // Review r3 (c): a hit that ran nothing gives its claim back under the lock it was claimed with.
        // A source pin: the session has no seam for its lock. PhoneCommandsTest pins that unrun is told
        // only for a result that ran nothing.
        val unrun = marks.substring(marks.indexOf("override fun unrun("), marks.indexOf("override fun ended("))
        assertTrue(unrun.contains("synchronized(turnLock) { record.writeCalled = false }"))
        val command = bodyOf("phoneCommand")
        assertTrue(command.contains("commandMarks(record)"))
        // The same record a cut model turn leaves in answerTurn: what was owed, his words, what was done.
        for (same in listOf(
            "owe(record, cutOff = true)",
            "if (!record.merged && (carry.isBlank() || record.toolsRan.isNotEmpty()))",
            "withWrites(\"\", record)",
        )) {
            assertTrue(same, command.contains(same))
            assertTrue(same, bodyOf("answerTurn").contains(same.replace("\"\"", "reply.spoken()")))
        }
        // He spoke again after a hit: he is answered, and the conversation does not close on him.
        val start = session.substring(session.indexOf("fun onUserTurnStart()"), session.indexOf("fun holdFirstHalf("))
        assertTrue(start.contains("commandCloses = false"))
        assertTrue(start.contains("pending?.spokenOver = true"))
        assertTrue(bodyOf("answerTurn").contains("if (local != null && !record.spokenOver) commandCloses = true"))
        assertTrue(bodyOf("afterReply").contains("dismissed = dismissAfterReply || commandCloses"))
    }

    /** The body of `fun [name](...)`: from its parameter list's close to its matching brace, or to the blank line. */
    private fun bodyOf(name: String): String {
        val start = session.indexOf("fun $name(")
        assertTrue("no fun $name(", start >= 0)
        var depth = 0
        var i = session.indexOf('(', start)
        while (true) {
            if (session[i] == '(') depth++ else if (session[i] == ')' && --depth == 0) break
            i++
        }
        val open = session.indexOf('{', i)
        val eq = session.indexOf('=', i)
        if (eq in i until open) return session.substring(eq, session.indexOf("\n\n", eq))
        depth = 0
        var j = open
        while (true) {
            if (session[j] == '{') depth++ else if (session[j] == '}' && --depth == 0) break
            j++
        }
        return session.substring(open, j)
    }
}
