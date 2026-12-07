package com.kevin.legion.service.cascade

import com.kevin.legion.service.cascade.TurnTiming.FirstSound
import com.kevin.legion.service.cascade.TurnTiming.ModelRound
import com.kevin.legion.service.cascade.TurnTiming.Outcome
import com.kevin.legion.service.cascade.TurnTiming.ToolTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The on-screen turn timing ([TurnTiming]) as the voice loop's marks arrive, on a fake clock: the
 * decision is at 10 s and his last voiced frame 340 ms before it. The marks go in exactly as the
 * session sends them: through the turn's own handle, the first filler heard through its [TurnGap].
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
        marks.mark(TurnMark.Transcript(at(ms), SpeechBackend.Kind.CLOUD, engine, draft = false))

    /** A filler clip of [kind] handed to the player at [handedMs] and heard at [heardMs], as the session logs it. */
    private fun firstSound(kind: String, handedMs: Long, heardMs: Long) {
        gap.started(kind, at(handedMs))
        gap.heard(at(heardMs))
        gap.firstSoundLine()
    }

    /** The answer's first audio in hand (asked of the voice at [askedMs]), written to the player, then heard. */
    private fun answer(inHandMs: Long, askedMs: Long, writtenMs: Long, heardMs: Long, to: TurnTimingMarks = marks) {
        to.mark(TurnMark.AnswerInHand(at(inHandMs), at(askedMs)))
        to.mark(TurnMark.AnswerWritten(at(writtenMs)))
        to.mark(TurnMark.AnswerHeard(at(heardMs)))
    }

    @Test
    fun `a chat turn - the ack is the first sound, the answer its own heard number, counting up until final`() {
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
            assertNull(answerHeardAfterDecisionMs)
            assertNull(totalMs)
        }
        answer(inHandMs = 1_750, askedMs = 1_100, writtenMs = 1_755, heardMs = 1_790)
        assertFalse("still playing: not final", turn().isFinal)
        marks.mark(TurnMark.ReplyEnded(at(4_200)))
        with(turn()) {
            assertEquals(Outcome.ANSWERED, outcome)
            assertEquals("cloud", speechBackend)
            assertEquals("cloud", voiceBackend)
            assertEquals(TurnTiming.AnswerPath.PHONE_LOOP, path)
            assertEquals(listOf(ModelRound(1, 900)), thinking)
            assertEquals(1_500L, firstTextAfterDecisionMs)
            assertEquals(650L, voiceFirstAudioMs)
            assertEquals(1_750L, answerInHandAfterDecisionMs)
            assertEquals(1_755L, answerWrittenAfterDecisionMs)
            assertEquals(1_790L, answerHeardAfterDecisionMs)
            assertEquals(4_200L, replyEndAfterDecisionMs)
            assertEquals("his last word to the answer heard", 2_130L, totalMs)
            assertEquals(FirstSound(FirstSound.Kind.ACK, 110), firstSound)
        }
        assertEquals(1, feed.turns.value.size)
    }

    @Test
    fun `a working line queued ahead in the same track - written and heard differ by what was ahead of it`() =
        runTest {
            start()
            transcript(500)
            // The track as the session sees it: a 0.5 s working line (8,000 frames at 16 kHz) written at
            // 1.2 s, the head moving 16 frames a ms from then. The answer's first write waits on the gate
            // until 1.4 s, with the working line's frames still ahead of it.
            val rate = 16
            val lineFrames = 8_000L
            val lineAt = 1_200L
            fun head(): Long = ((testScheduler.currentTime - lineAt) * rate).coerceAtLeast(0)
            delay(1_400)
            marks.mark(TurnMark.AnswerInHand(at(1_380), at(900)))
            marks.mark(TurnMark.AnswerWritten(at(testScheduler.currentTime)))
            val heard = HeadPast.await(
                frames = lineFrames, head = ::head, watchMs = 6_000, pollMs = 10,
                clock = { testScheduler.currentTime },
            )
            marks.mark(TurnMark.AnswerHeard(at(checkNotNull(heard))))
            with(turn()) {
                assertEquals(1_400L, answerWrittenAfterDecisionMs)
                assertEquals("heard once the working line's last frame played", 1_710L, answerHeardAfterDecisionMs)
                assertTrue(answerHeardAfterDecisionMs!! > answerWrittenAfterDecisionMs!!)
                assertEquals(340L + 1_710L, totalMs)
            }
        }

    @Test
    fun `the head watch - an empty track is heard at its first frame, a flush stops the watch`() =
        runTest {
            var head: Long? = null
            var gen = 0
            val clock = { testScheduler.currentTime }
            // Not playing yet (null), then playing: heard the poll after the head moves past 0.
            val heard = async {
                HeadPast.await(0, { head }, watchMs = 6_000, pollMs = 10, clock = clock)
            }
            delay(305)
            head = 5
            assertEquals(310L, heard.await())
            // Flushed before it played: never heard, and the watch ends with the flush.
            val cut = async {
                HeadPast.await(1_000, { 0L }, watchMs = 6_000, pollMs = 10, watching = { gen == 0 }, clock = clock)
            }
            delay(200)
            gen = 1
            assertNull(cut.await())
            assertTrue(testScheduler.currentTime < 1_000)
        }

    @Test
    fun `a tool turn on the phone loop - the router's read before round 1 is listed before it`() {
        start()
        transcript(1_056)
        marks.mark(TurnMark.Routed(engine = false, draftKept = false))
        firstSound(TurnGap.BACKCHANNEL, handedMs = 90, heardMs = 109)
        marks.mark(TurnMark.Tool("read_calendar", 48))
        marks.mark(TurnMark.FirstToken(1, 1_010))
        marks.mark(TurnMark.Tool("day", 64))
        marks.mark(TurnMark.FirstToken(2, 792))
        answer(inHandMs = 4_020, askedMs = 3_400, writtenMs = 4_023, heardMs = 4_060)
        marks.mark(TurnMark.ReplyEnded(at(7_000)))
        with(turn()) {
            assertEquals(
                listOf(ToolTime("read_calendar", 48), ModelRound(1, 1_010), ToolTime("day", 64), ModelRound(2, 792)),
                thinking,
            )
            assertEquals(4_060L, answerHeardAfterDecisionMs)
            assertEquals(Outcome.ANSWERED, outcome)
        }
    }

    @Test
    fun `a router read not put in the turn stays listed, marked not used, and the model's own call is used`() {
        start()
        transcript(900)
        marks.mark(TurnMark.Routed(engine = false, draftKept = false))
        marks.mark(TurnMark.Tool("money", 210))
        marks.mark(TurnMark.ToolUnused("money"))
        marks.mark(TurnMark.FirstToken(1, 800))
        marks.mark(TurnMark.Tool("money", 190))
        assertEquals(
            listOf(ToolTime("money", 210, used = false), ModelRound(1, 800), ToolTime("money", 190)),
            turn().thinking,
        )
    }

    @Test
    fun `a kept draft's round 1 is not timed from its request, so it carries no figure`() {
        start()
        transcript(400)
        marks.mark(TurnMark.Routed(engine = false, draftKept = true))
        // Replayed at adoption: 0, the first token came before the draft was kept.
        marks.mark(TurnMark.FirstToken(1, 0))
        marks.mark(TurnMark.FirstToken(2, 610))
        assertEquals(listOf(ModelRound(1, null), ModelRound(2, 610)), turn().thinking)
    }

    @Test
    fun `an engine turn - the engine transcribed and answered, its tools have names but no phone time, no rounds`() {
        start()
        transcript(2_356, engine = true)
        // A draft is never kept over the engine.
        marks.mark(TurnMark.Routed(engine = true, draftKept = true))
        marks.mark(TurnMark.Tool("read_calendar", null))
        answer(inHandMs = 5_590, askedMs = 4_981, writtenMs = 5_593, heardMs = 5_630)
        marks.mark(TurnMark.ReplyEnded(at(9_000)))
        with(turn()) {
            assertEquals("engine", speechBackend)
            assertEquals(TurnTiming.AnswerPath.ENGINE, path)
            assertFalse(draftKept)
            assertEquals(listOf<TurnTiming.Step>(ToolTime("read_calendar", null)), thinking)
        }
    }

    @Test
    fun `a turn with a filler - the wait line is the first sound`() {
        start()
        gap.noteSkip("over_reply")
        transcript(899)
        firstSound(TurnGap.WAIT, handedMs = 2_034, heardMs = 2_080)
        answer(inHandMs = 3_530, askedMs = 2_900, writtenMs = 3_538, heardMs = 3_600)
        marks.mark(TurnMark.ReplyEnded(at(6_000)))
        with(turn()) {
            assertEquals(FirstSound(FirstSound.Kind.WAIT_LINE, 2_080), firstSound)
            assertEquals(3_600L, answerHeardAfterDecisionMs)
        }
    }

    @Test
    fun `no filler at all - the answer itself is the first sound, at its heard time`() {
        start()
        transcript(600)
        // The session's own tracker also logs the answer as the first sound; the readout takes the answer's mark.
        gap.answerHeard(at(1_800))
        gap.heard(at(1_850))
        gap.firstSoundLine()
        assertNull("the tracker's answer is never the readout's first sound", turn().firstSound)
        answer(inHandMs = 1_800, askedMs = 1_200, writtenMs = 1_802, heardMs = 1_848)
        assertEquals(FirstSound(FirstSound.Kind.ANSWER, 1_848), turn().firstSound)
    }

    @Test
    fun `a barge-in - cut is final at once, and nothing after it rewrites the turn`() {
        start()
        transcript(500)
        answer(inHandMs = 1_700, askedMs = 1_100, writtenMs = 1_700, heardMs = 1_740)
        marks.mark(TurnMark.Cut("barge_in"))
        val cut = turn()
        assertEquals(Outcome.CUT, cut.outcome)
        assertEquals("barge_in", cut.cut)
        assertEquals(1_740L, cut.answerHeardAfterDecisionMs)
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
            assertNull(answerHeardAfterDecisionMs)
            assertNull(totalMs)
            assertEquals(FirstSound(FirstSound.Kind.ACK, 120), firstSound)
        }
    }

    @Test
    fun `an answer written and never heard is still answered, with no heard figure`() {
        start()
        marks.mark(TurnMark.Failed("transcript"))
        marks.mark(TurnMark.AnswerWritten(at(3_000)))
        marks.mark(TurnMark.ReplyEnded(at(5_000)))
        assertEquals(Outcome.ANSWERED, turn().outcome)
        assertEquals(listOf("transcript"), turn().failed)
        assertNull(turn().answerHeardAfterDecisionMs)
        assertNull(turn().totalMs)
    }

    @Test
    fun `a reply said again on the other voice - its first word heard is the turn's answer`() {
        start()
        transcript(500)
        // The first voice failed before any audio; the session marks the fallback, then the new reply's audio.
        marks.mark(TurnMark.FellBack("voice_to_cloud"))
        answer(inHandMs = 4_100, askedMs = 3_700, writtenMs = 4_100, heardMs = 4_140)
        marks.mark(TurnMark.ReplyEnded(at(7_000)))
        with(turn()) {
            assertEquals(Outcome.ANSWERED, outcome)
            assertEquals(4_140L, answerHeardAfterDecisionMs)
            assertEquals(listOf("voice_to_cloud"), fellBack)
        }
    }

    @Test
    fun `a sound handed over and never heard is not a first sound`() {
        start()
        gap.started(TurnGap.BACKCHANNEL, at(80))
        gap.silentLine()
        assertNull(turn().firstSound)
    }

    @Test
    fun `a working line of the turn before is not this turn's first sound`() {
        start()
        gap.started(TurnGap.TOOL, at(300), foreign = true)
        gap.heard(at(340))
        assertTrue(gap.firstSoundLine()!!.contains("kind=tool"))
        assertNull(turn().firstSound)
    }

    @Test
    fun `no voiced frame marked - the speech offset and the total are absent, never zero`() {
        start(speechEndAtMs = 0)
        answer(inHandMs = 1_500, askedMs = 900, writtenMs = 1_500, heardMs = 1_540)
        assertNull(turn().speechToDecisionMs)
        assertNull(turn().totalMs)
        assertEquals(1_540L, turn().answerHeardAfterDecisionMs)
    }

    /**
     * The session path the review found: barge-in off (Bluetooth, a call), turn 1 called a write, and
     * he spoke again while it ran, so turn 2 is decided and queued behind it. Each mark goes through
     * the handle the session carries on that turn (turn 1's record and speaker; turn 2's after it).
     */
    @Test
    fun `a turn queued behind a write with barge-in off - each turn keeps its own marks`() {
        val first = checkNotNull(feed.start(DECISION, DECISION - 340, "cloud"))
        first.mark(TurnMark.Transcript(at(500), SpeechBackend.Kind.CLOUD, engine = false, draft = false))
        first.mark(TurnMark.Routed(engine = false, draftKept = false))
        first.mark(TurnMark.FirstToken(1, 800))
        // Turn 2 is decided while turn 1's write runs: turn 1 is not ended by it.
        val second = checkNotNull(feed.start(at(2_000), at(1_700), "cloud"))
        assertFalse("a new turn never ends the one still running", feed.turns.value.first().isFinal)
        // Turn 1's own write and reply, all after turn 2 was decided.
        first.mark(TurnMark.Tool("add_checklist_item", 380))
        first.mark(TurnMark.FirstText(at(2_600)))
        answer(inHandMs = 3_000, askedMs = 2_700, writtenMs = 3_000, heardMs = 3_050, to = first)
        first.mark(TurnMark.ReplyEnded(at(5_000)))
        first.mark(TurnMark.Finish)
        // Turn 2 runs once turn 1 is done: its words were read then, so their time is not known.
        second.mark(TurnMark.Transcript(null, SpeechBackend.Kind.CLOUD, engine = false, draft = false))
        val (one, two) = feed.turns.value
        with(one) {
            assertEquals(Outcome.ANSWERED, outcome)
            assertEquals(3_050L, answerHeardAfterDecisionMs)
            assertEquals(listOf(ModelRound(1, 800), ToolTime("add_checklist_item", 380)), thinking)
            assertEquals(5_000L, replyEndAfterDecisionMs)
        }
        with(two) {
            assertFalse(isFinal)
            assertNull("turn 1's answer never lands on turn 2", answerHeardAfterDecisionMs)
            assertNull(firstTextAfterDecisionMs)
            assertTrue(thinking.isEmpty())
            assertNull(transcriptAfterDecisionMs)
            assertEquals("cloud", speechBackend)
        }
    }

    @Test
    fun `speech lines go to the turn they belong to, and a warm-up flags nothing`() {
        val first = checkNotNull(feed.start(DECISION, DECISION - 340, "cloud"))
        feed.voicing = first
        first.mark(TurnMark.Transcript(at(500), SpeechBackend.Kind.CLOUD, engine = false, draft = false))
        val second = checkNotNull(feed.start(at(2_000), at(1_700), "cloud"))
        // Turn 2's words are not in: a transcript retry is its own. Turn 1's reply is being voiced:
        // a voice retry is turn 1's.
        feed.speechLine("stt_cloud_retry after=hung_3000")
        feed.speechLine("tts_cloud_retry after=timeout")
        // A warm-up fetch retried, and a line that is no retry or fallback: nobody's.
        feed.speechLine("tts_cloud_retry after=timeout warm=1")
        feed.speechLine("tts_warm lines=3")
        second.mark(TurnMark.Transcript(at(2_400), SpeechBackend.Kind.CLOUD, engine = false, draft = false))
        // Words in: a later transcript line (a draft for a turn not yet decided) is dropped, not put on turn 2.
        feed.speechLine("stt_cloud_hedge after_ms=900")
        val (one, two) = feed.turns.value
        assertEquals(listOf("voice"), one.retried)
        assertEquals(listOf("transcript"), two.retried)
        // Turn 1 ended: a voice line now belongs to no open turn.
        first.mark(TurnMark.ReplyEnded(at(5_000)))
        feed.speechLine("tts_voice_fallback from=Kore to=Puck")
        assertTrue(feed.turns.value.first().fellBack.isEmpty())
        assertTrue(feed.turns.value.last().fellBack.isEmpty())
    }

    @Test
    fun `the feed keeps only the recent turns, oldest first`() {
        repeat(TurnTimingFeed.KEEP + 3) { i -> feed.start(DECISION + 40_000 + i * 1_000L, 0, "cloud") }
        assertEquals(TurnTimingFeed.KEEP, feed.turns.value.size)
        val ids = feed.turns.value.map { it.id }
        assertEquals(ids.sorted(), ids)
    }

    @Test
    fun `a new conversation's feed is empty, and the last conversation's late marks stay out`() {
        start()
        answer(inHandMs = 1_500, askedMs = 900, writtenMs = 1_500, heardMs = 1_540)
        feed.clear()
        assertTrue(feed.turns.value.isEmpty())
        marks.mark(TurnMark.ReplyEnded(at(4_000)))
        feed.speechLine("tts_cloud_retry after=timeout")
        assertTrue(feed.turns.value.isEmpty())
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
        next.mark(TurnMark.AnswerHeard(DECISION + 21_500))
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
        marks.mark(TurnMark.AnswerHeard(at(1_400)))
        assertTrue(feed.turns.value.isEmpty())
        feed.setRecording(true)
        marks.mark(TurnMark.ReplyEnded(at(4_000)))
        assertTrue(feed.turns.value.isEmpty())
        val next = checkNotNull(feed.start(DECISION + 20_000, DECISION + 19_700, "cloud"))
        next.mark(TurnMark.Finish)
        assertEquals(listOf(300L), feed.turns.value.map { it.speechToDecisionMs })
    }

    @Test
    fun `the end-of-turn reason - the first only`() {
        start()
        marks.mark(TurnMark.Ended("extended", 1_020))
        marks.mark(TurnMark.Ended("base", 700))
        assertEquals(TurnTiming.End("extended", 1_020), turn().end)
    }

    @Test
    fun `a wait for the prompt is listed before round 1, inside thinking`() {
        start()
        transcript(390)
        marks.mark(TurnMark.Routed(engine = false, draftKept = false))
        marks.mark(TurnMark.PromptWait(2_010))
        marks.mark(TurnMark.FirstToken(1, 820))
        assertEquals(listOf(TurnTiming.PromptWait(2_010), ModelRound(1, 820)), turn().thinking)
    }

    private companion object {
        const val DECISION = 10_000L
    }
}
