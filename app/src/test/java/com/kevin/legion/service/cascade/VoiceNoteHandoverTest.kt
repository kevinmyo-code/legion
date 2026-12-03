package com.kevin.legion.service.cascade

import com.kevin.legion.voice.VoiceNoteStartResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceNoteHandoverTest {
    private val log = mutableListOf<String>()

    private suspend fun close() {
        log += "close"
    }

    private fun startOk(): suspend (String, String?) -> VoiceNoteStartResult = { kind, title ->
        log += "start:$kind:$title"
        VoiceNoteStartResult.Started(1L, "a.m4a")
    }

    @Test
    fun theConversationClosesBeforeTheRecorderStartsAndOnlyThenItSaysRecording() = runBlocking {
        val h = VoiceNoteHandover()
        h.arm("meeting", "Standup")
        assertTrue(h.armed)
        h.closeThenStart(::close, startOk(), { log += "report:$it" })
        assertEquals(listOf("close", "start:meeting:Standup", "report:${VoiceNoteHandover.RECORDING}"), log)
        assertFalse(h.armed)
    }

    @Test
    fun nothingArmedIsJustTheClose() = runBlocking {
        VoiceNoteHandover().closeThenStart(::close, startOk(), { log += "report:$it" })
        assertEquals(listOf("close"), log)
    }

    @Test
    fun aDisarmedAskNeverStarts() = runBlocking {
        val h = VoiceNoteHandover()
        h.arm("solo", null)
        h.dropArmed { }
        h.closeThenStart(::close, startOk(), { log += "report:$it" })
        assertEquals(listOf("close"), log)
    }

    @Test
    fun aRefusedStartIsReportedInWordsAsNotStartedAndStartsNothingTwice() = runBlocking {
        val h = VoiceNoteHandover()
        h.arm("solo", null)
        h.closeThenStart(
            ::close,
            { _, _ -> VoiceNoteStartResult.Refused("A voice note is already recording.") },
            { log += "report:$it" },
        )
        assertEquals(listOf("close", "report:The recording did NOT start: A voice note is already recording."), log)
        h.closeThenStart(::close, startOk(), { log += "report:$it" })
        assertEquals("close", log.last())
        assertEquals(3, log.size)
    }

    @Test
    fun theLineBeforeTheCloseMakesNoOutcomeClaim() {
        assertFalse(VoiceNoteHandover.SAY.lowercase().contains("recording now"))
        assertTrue(VoiceNoteHandover.SAY.startsWith("Starting"))
    }

    @Test
    fun aRecorderThatThrowsIsReportedInWords() = runBlocking {
        val h = VoiceNoteHandover()
        h.arm("solo", null)
        h.closeThenStart(::close, { _, _ -> error("mic busy") }, { log += "report:$it" })
        assertEquals(listOf("close", "report:The recording did NOT start: mic busy"), log)
    }

    @Test
    fun everyCloseThatIsNotTheHandoverDropsTheArmInWords() {
        // barge-in, error, timeout, a new conversation, a cancel, crisis, preemption: all reach
        // release(), which calls dropArmed (pinned by VoiceNoteCloseWiringTest).
        val reasons = listOf(
            "barge_in", "error", "timeout", "new conversation", "user_cancel", "crisis", "preempted", "destroyed",
        )
        for (reason in reasons) {
            val h = VoiceNoteHandover()
            val said = mutableListOf<String>()
            h.arm("solo", null)
            assertTrue(reason, h.dropArmed { said += it })
            assertFalse(reason, h.armed)
            assertEquals(reason, listOf(VoiceNoteHandover.DROPPED), said)
        }
    }

    @Test
    fun nothingArmedDropsNothingAndSaysNothing() {
        val said = mutableListOf<String>()
        assertFalse(VoiceNoteHandover().dropArmed { said += it })
        assertTrue(said.isEmpty())
    }

    @Test
    fun anAskTakenBeforeTheCloseIsNotDroppedByIt() = runBlocking {
        val h = VoiceNoteHandover()
        h.arm("solo", null)
        val taken = h.take()
        // The close's own release finds nothing armed to drop.
        assertFalse(h.dropArmed { log += "report:$it" })
        h.closeThenStart(::close, startOk(), { log += "report:$it" }, taken)
        assertEquals(listOf("close", "start:solo:null", "report:${VoiceNoteHandover.RECORDING}"), log)
    }
}
