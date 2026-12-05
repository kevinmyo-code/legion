package com.kevin.legion.service.cascade

import com.kevin.legion.service.cascade.TurnTiming.FirstSound
import com.kevin.legion.service.cascade.TurnTiming.ModelRound
import com.kevin.legion.service.cascade.TurnTiming.Outcome
import com.kevin.legion.service.cascade.TurnTiming.ToolTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The on-screen turn timing ([TurnTiming]) as the voice loop's marks arrive, on a fake clock: the
 * decision is at 10 s and his last voiced frame 340 ms before it. The marks go in exactly as the
 * session sends them, the first sound and the answer in hand through its [TurnGap].
 */
class TurnTimingTest {
    private val feed = TurnTimingFeed()
    private lateinit var gap: TurnGap
    private lateinit var marks: TurnTimingMarks

    private fun turn(): TurnTiming = feed.turns.value.last()

    /** [ms] after the decision, on the fake clock. */
    private fun at(ms: Long) = DECISION + ms

    private fun start(speechEndAtMs: Long = DECISION - 340) {
        marks = checkNotNull(feed.start(DECISION, speechEndAtMs, voiceBackend = "cloud"))
        gap = TurnGap(DECISION, speechEndAtMs, marks)
    }

    private fun transcript(ms: Long, engine: Boolean = false) =
        marks.mark(TurnMark.Transcript(DECISION, at(ms), SpeechBackend.Kind.CLOUD, engine, draft = false))

    /** A filler clip of [kind] handed to the player at [handedMs] and heard at [heardMs], as the session logs it. */
    private fun firstSound(kind: String, handedMs: Long, heardMs: Long) {
        gap.started(kind, at(handedMs))
        gap.heard(at(heardMs))
        gap.firstSoundLine()
    }

    /** The answer's first audio in hand (asked of the voice at [askedMs]) and then at the player. */
    private fun answer(inHandMs: Long, askedMs: Long, playingMs: Long) {
        gap.answerHeard(at(inHandMs))
        gap.line(at(inHandMs), at(askedMs))
        marks.mark(TurnMark.AnswerPlaying(at(playingMs)))
    }

    @Test
    fun `a chat turn - the ack is the first sound, the answer its own number, counting up until final`() {
        start()
        assertEquals(340L, turn().speechToDecisionMs)
        assertNull(turn().transcriptAfterDecisionMs)
        transcript(550)
        marks.mark(TurnMark.Routed(engine = false, draftKept = false))
        firstSound(TurnGap.BACKCHANNEL, handedMs = 80, heardMs = 110)
        marks.mark(TurnMark.FirstToken(round = 1, ms = 900))
        marks.mark(TurnMark.FirstText(at(1_500)))
        marks.mark(TurnMark.FirstText(at(1_600)))
        // Live: the first sound and the transcript are in, the answer is not.
        with(turn()) {
            assertFalse(isFinal)
            assertEquals(550L, transcriptAfterDecisionMs)
            assertEquals(FirstSound(FirstSound.Kind.ACK, 110), firstSound)
            assertNull(answerAfterDecisionMs)
            assertNull(totalMs)
        }
        answer(inHandMs = 1_750, askedMs = 1_100, playingMs = 1_755)
        assertFalse("still playing: not final", turn().isFinal)
        marks.mark(TurnMark.ReplyEnded(at(4_200)))
        with(turn()) {
            assertEquals(Outcome.ANSWERED, outcome)
            assertEquals("cloud", speechBackend)
            assertEquals("cloud", voiceBackend)
            assertEquals(TurnTiming.AnswerPath.PHONE_LOOP, path)
            assertEquals(listOf(ModelRound(1, 900)), rounds)
            assertEquals(1_500L, firstTextAfterDecisionMs)
            assertEquals(650L, voiceFirstAudioMs)
            assertEquals(1_750L, answerInHandAfterDecisionMs)
            assertEquals(1_755L, answerAfterDecisionMs)
            assertEquals(4_200L, replyEndAfterDecisionMs)
            assertEquals(2_095L, totalMs)
            assertEquals(FirstSound(FirstSound.Kind.ACK, 110), firstSound)
        }
        assertEquals(1, feed.turns.value.size)
    }

    @Test
    fun `a tool turn on the phone loop - two rounds and the tool's own time`() {
        start()
        transcript(1_056)
        marks.mark(TurnMark.Routed(engine = false, draftKept = false))
        firstSound(TurnGap.BACKCHANNEL, handedMs = 90, heardMs = 109)
        marks.mark(TurnMark.FirstToken(1, 1_010))
        marks.mark(TurnMark.Tool("day", 64))
        marks.mark(TurnMark.FirstToken(2, 792))
        answer(inHandMs = 4_020, askedMs = 3_400, playingMs = 4_023)
        marks.mark(TurnMark.ReplyEnded(at(7_000)))
        with(turn()) {
            assertEquals(listOf(ModelRound(1, 1_010), ModelRound(2, 792)), rounds)
            assertEquals(listOf(ToolTime("day", 64)), tools)
            assertEquals(4_023L, answerAfterDecisionMs)
            assertEquals(Outcome.ANSWERED, outcome)
        }
    }

    @Test
    fun `an engine turn - the engine transcribed and answered, its tools have names but no phone time, no rounds`() {
        start()
        transcript(2_356, engine = true)
        // A draft is never kept over the engine.
        marks.mark(TurnMark.Routed(engine = true, draftKept = true))
        marks.mark(TurnMark.Tool("read_calendar", null))
        answer(inHandMs = 5_590, askedMs = 4_981, playingMs = 5_593)
        marks.mark(TurnMark.ReplyEnded(at(9_000)))
        with(turn()) {
            assertEquals("engine", speechBackend)
            assertEquals(TurnTiming.AnswerPath.ENGINE, path)
            assertFalse(draftKept)
            assertTrue("the phone does not see the engine's rounds", rounds.isEmpty())
            assertEquals(listOf(ToolTime("read_calendar", null)), tools)
        }
    }

    @Test
    fun `a turn with a filler - the wait line is the first sound, and a voice retry is named`() {
        start()
        gap.noteSkip("over_reply")
        transcript(899)
        firstSound(TurnGap.WAIT, handedMs = 2_034, heardMs = 2_080)
        feed.speechLine("tts_cloud_retry after=timeout")
        // A line that is not a retry or a fallback changes nothing.
        feed.speechLine("tts_warm lines=3")
        answer(inHandMs = 3_530, askedMs = 2_900, playingMs = 3_538)
        marks.mark(TurnMark.ReplyEnded(at(6_000)))
        with(turn()) {
            assertEquals(FirstSound(FirstSound.Kind.WAIT_LINE, 2_080), firstSound)
            assertEquals(3_538L, answerAfterDecisionMs)
            assertEquals(listOf("voice"), retried)
            assertTrue(fellBack.isEmpty())
        }
    }

    @Test
    fun `no filler at all - the answer itself is the first sound, said as the answer`() {
        start()
        transcript(600)
        gap.answerHeard(at(1_800))
        gap.line(at(1_800), at(1_200))
        gap.heard(at(1_850))
        gap.firstSoundLine()
        marks.mark(TurnMark.AnswerPlaying(at(1_802)))
        assertEquals(FirstSound(FirstSound.Kind.ANSWER, 1_850), turn().firstSound)
    }

    @Test
    fun `a barge-in - cut is final at once, and nothing after it rewrites the turn`() {
        start()
        transcript(500)
        answer(inHandMs = 1_700, askedMs = 1_100, playingMs = 1_700)
        marks.mark(TurnMark.Cut("barge_in"))
        val cut = turn()
        assertEquals(Outcome.CUT, cut.outcome)
        assertEquals("barge_in", cut.cut)
        assertEquals(1_700L, cut.answerAfterDecisionMs)
        marks.mark(TurnMark.Tool("late_tool", 40))
        marks.mark(TurnMark.ReplyEnded(at(3_000)))
        marks.mark(TurnMark.Finish)
        assertEquals(cut, turn())
        assertNull(turn().replyEndAfterDecisionMs)
    }

    @Test
    fun `a failed turn - no transcript and no answer, so no times for them and no total, only what failed`() {
        start()
        // The session's order when the engine loses a turn: no words came, so no transcript mark.
        firstSound(TurnGap.BACKCHANNEL, handedMs = 90, heardMs = 120)
        marks.mark(TurnMark.Failed("transcript"))
        marks.mark(TurnMark.Failed("engine_lost"))
        assertFalse("a failure alone is not the end of the turn's work", turn().isFinal)
        marks.mark(TurnMark.Finish)
        with(turn()) {
            assertEquals(Outcome.FAILED, outcome)
            assertEquals(listOf("transcript", "engine_lost"), failed)
            assertNull(transcriptAfterDecisionMs)
            assertNull(speechBackend)
            assertNull(path)
            assertNull(answerAfterDecisionMs)
            assertNull(totalMs)
            assertEquals(FirstSound(FirstSound.Kind.ACK, 120), firstSound)
        }
    }

    @Test
    fun `a transcript that failed and was recovered is still an answered turn, with the failure named`() {
        start()
        marks.mark(TurnMark.Failed("transcript"))
        answer(inHandMs = 3_000, askedMs = 2_400, playingMs = 3_000)
        marks.mark(TurnMark.ReplyEnded(at(5_000)))
        assertEquals(Outcome.ANSWERED, turn().outcome)
        assertEquals(listOf("transcript"), turn().failed)
    }

    @Test
    fun `a sound handed over and never heard is not a first sound`() {
        start()
        gap.started(TurnGap.BACKCHANNEL, at(80))
        gap.silentLine()
        assertNull(turn().firstSound)
    }

    @Test
    fun `no voiced frame marked - the speech offset and the total are absent, never zero`() {
        start(speechEndAtMs = 0)
        answer(inHandMs = 1_500, askedMs = 900, playingMs = 1_500)
        assertNull(turn().speechToDecisionMs)
        assertNull(turn().totalMs)
        assertEquals(1_500L, turn().answerAfterDecisionMs)
    }

    @Test
    fun `a queued turn's transcript never lands on the turn after it`() {
        start()
        marks.mark(TurnMark.Transcript(DECISION - 5_000, at(300), SpeechBackend.Kind.CLOUD, false, false))
        assertNull(turn().transcriptAfterDecisionMs)
    }

    @Test
    fun `a new turn ends an open one, and the feed keeps only the recent turns`() {
        start()
        val first = marks
        val next = checkNotNull(feed.start(DECISION + 20_000, DECISION + 19_700, "cloud"))
        assertEquals(Outcome.UNANSWERED, feed.turns.value.first().outcome)
        assertFalse(feed.turns.value.last().isFinal)
        first.mark(TurnMark.Tool("stale", 1))
        assertTrue(feed.turns.value.first().tools.isEmpty())
        next.mark(TurnMark.Finish)
        repeat(TurnTimingFeed.KEEP + 3) { i -> feed.start(DECISION + 40_000 + i * 1_000L, 0, "cloud") }
        assertEquals(TurnTimingFeed.KEEP, feed.turns.value.size)
        val ids = feed.turns.value.map { it.id }
        assertEquals(ids.sorted(), ids)
    }

    @Test
    fun `with no turn started nothing is published, whatever the speech lines say`() {
        feed.speechLine("stt_cloud_retry after=hung_3000")
        assertTrue(feed.turns.value.isEmpty())
        // The voice loop's own tracker is unchanged with the readout off.
        val off = TurnGap(DECISION, DECISION - 340)
        off.started(TurnGap.BACKCHANNEL, at(80))
        off.heard(at(110))
        assertTrue(off.firstSoundLine()!!.startsWith("first_sound_ms=110 "))
        assertTrue(feed.turns.value.isEmpty())
    }

    @Test
    fun `switched on in an open conversation, the next turn is timed whole`() {
        val off = TurnTimingFeed(recording = false)
        assertNull(off.start(DECISION, DECISION - 340, "cloud"))
        assertTrue(off.turns.value.isEmpty())
        off.setRecording(true)
        val next = checkNotNull(off.start(DECISION + 20_000, DECISION + 19_660, "cloud"))
        next.mark(TurnMark.AnswerPlaying(DECISION + 21_500))
        val t = off.turns.value.single()
        assertEquals(340L, t.speechToDecisionMs)
        assertEquals(1_840L, t.totalMs)
    }

    @Test
    fun `switched off mid-turn, that turn is gone for good, even if switched on again before it ends`() {
        start()
        transcript(450)
        feed.setRecording(false)
        assertTrue(feed.turns.value.isEmpty())
        marks.mark(TurnMark.AnswerPlaying(at(1_400)))
        assertTrue(feed.turns.value.isEmpty())
        feed.setRecording(true)
        marks.mark(TurnMark.ReplyEnded(at(4_000)))
        assertTrue(feed.turns.value.isEmpty())
        val next = checkNotNull(feed.start(DECISION + 20_000, DECISION + 19_700, "cloud"))
        next.mark(TurnMark.Finish)
        assertEquals(listOf(300L), feed.turns.value.map { it.speechToDecisionMs })
    }

    private companion object {
        const val DECISION = 10_000L
    }
}
