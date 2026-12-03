package com.kevin.legion.service.cascade

import com.kevin.legion.testutil.MainSource
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the wiring the handover's own test cannot see: no close of the session leaves a voice-note
 * arm dangling without a word (relay census review round 3, finding 1).
 */
class VoiceNoteCloseWiringTest {
    private val src = MainSource.read(MainSource.CASCADE_SESSION)

    private fun after(marker: String, window: Int = 700): String {
        val at = src.indexOf(marker)
        assertTrue("missing $marker", at >= 0)
        return src.substring(at, minOf(src.length, at + window))
    }

    @Test
    fun releaseDropsAnUnclaimedArmBeforeAnythingElse() {
        val body = after("private suspend fun release(reason: String) {")
        assertTrue(body.contains("voiceNoteHandover.dropArmed("))
    }

    @Test
    fun everyShutdownReachesRelease() {
        assertTrue(after("private suspend fun shutdown(reason: String) {", 2500).contains("release(reason)"))
    }

    @Test
    fun aNewUtteranceDropsTheArmAndItsDismissal() {
        assertTrue(after("private fun onUserTurnStart() {", 400).contains("abandonVoiceNoteAsk()"))
        val body = after("private fun abandonVoiceNoteAsk() {", 200)
        assertTrue(body.contains("voiceNoteHandover.dropArmed("))
        assertTrue(body.contains("dismissAfterReply = false"))
    }

    @Test
    fun theCheckInCloseTakesTheArmBeforeItsShutdown() {
        val body = after("CascadeRules.AfterReply.CHECK_IN_ANSWERED ->", 700)
        assertTrue(body.indexOf("voiceNoteHandover.take()") in 0 until body.indexOf("shutdown(\"check_in_answered\")"))
    }

    @Test
    fun theOutcomeIsReportedThroughTheGlobalNoticeNotOnlyTheBridge() {
        val body = after("private fun reportVoiceNote(text: String) {", 200)
        assertTrue(body.contains("CompanionPhase.showNotice(text)"))
    }
}
