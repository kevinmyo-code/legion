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
    fun theConversationClosesBeforeTheRecorderStarts() = runBlocking {
        val h = VoiceNoteHandover()
        h.arm("meeting", "Standup")
        assertTrue(h.armed)
        h.closeThenStart(::close, startOk()) { log += "notice:$it" }
        assertEquals(listOf("close", "start:meeting:Standup"), log)
        assertFalse(h.armed)
    }

    @Test
    fun nothingArmedIsJustTheClose() = runBlocking {
        VoiceNoteHandover().closeThenStart(::close, startOk()) { log += "notice:$it" }
        assertEquals(listOf("close"), log)
    }

    @Test
    fun aDisarmedAskNeverStarts() = runBlocking {
        val h = VoiceNoteHandover()
        h.arm("solo", null)
        h.disarm()
        h.closeThenStart(::close, startOk()) { log += "notice:$it" }
        assertEquals(listOf("close"), log)
    }

    @Test
    fun aRefusedStartIsShownInTheRecordersOwnWordsAndStartsNothingTwice() = runBlocking {
        val h = VoiceNoteHandover()
        h.arm("solo", null)
        h.closeThenStart(
            ::close,
            { _, _ -> VoiceNoteStartResult.Refused("A voice note is already recording.") },
        ) { log += "notice:$it" }
        assertEquals(listOf("close", "notice:A voice note is already recording."), log)
        h.closeThenStart(::close, startOk()) { log += "notice:$it" }
        assertEquals("close", log.last())
        assertEquals(3, log.size)
    }
}
