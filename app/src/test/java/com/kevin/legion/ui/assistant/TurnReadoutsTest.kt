package com.kevin.legion.ui.assistant

import com.kevin.legion.service.cascade.TurnTiming
import com.kevin.legion.service.cascade.TurnTiming.FirstSound
import com.kevin.legion.ui.assistant.TurnReadout.Counter
import com.kevin.legion.ui.assistant.TurnReadout.Detail
import com.kevin.legion.ui.assistant.TurnReadout.FirstSoundLine
import com.kevin.legion.ui.assistant.TurnReadout.Flag
import com.kevin.legion.ui.assistant.TurnReadout.NoAnswerWhy
import com.kevin.legion.ui.assistant.TurnReadout.Origin
import com.kevin.legion.ui.assistant.TurnReadout.SoundKind
import com.kevin.legion.ui.assistant.TurnReadout.Stage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the turn-timing readout shows for a timing record: every figure from one zero (his last voiced
 * frame when marked), a dash (null) for anything the phone did not measure, and the stops and flags in
 * words. Made-up turns shaped like the bench: the decision is at 100 s, his speech ended 340 ms before.
 */
class TurnReadoutsTest {

    private fun live(change: (TurnTiming) -> TurnTiming = { it }): TurnTiming =
        change(TurnTiming(id = 1, decisionAtMs = DECIDED, speechToDecisionMs = 340, voiceBackend = "cloud"))

    private val chat = live {
        it.copy(
            transcriptAfterDecisionMs = 450, speechBackend = "cloud", path = TurnTiming.AnswerPath.PHONE_LOOP,
            thinking = listOf(TurnTiming.ModelRound(1, 520)),
            firstSound = FirstSound(FirstSound.Kind.ACK, 110),
            firstTextAfterDecisionMs = 1_000, voiceFirstAudioMs = 410, answerInHandAfterDecisionMs = 1_410,
            answerWrittenAfterDecisionMs = 1_412, answerHeardAfterDecisionMs = 1_460, replyEndAfterDecisionMs = 5_600,
            outcome = TurnTiming.Outcome.ANSWERED,
        )
    }

    @Test
    fun `a live turn counts from the end of his speech and says its stage`() {
        val r = TurnReadouts.readout(live())
        assertEquals(Origin.SPEECH_END, r.origin)
        assertEquals(DECIDED - 340, r.zeroAtMs)
        assertEquals(Counter.Running(Stage.TRANSCRIBING), r.counter)
        assertEquals(FirstSoundLine.NothingYet, r.firstSound)
        // Only the decision's part is marked yet: every other value is still null, never a guess.
        val s = r.split
        assertEquals(340L, s.deciding)
        val rest = listOf(s.transcript, s.thinking, s.voice, s.rest, s.answerMs)
        assertEquals(listOf(null, null, null, null, null), rest)
        assertTrue(s.thinkingDetail.isEmpty())

        val thinking = TurnReadouts.readout(live { it.copy(transcriptAfterDecisionMs = 450) })
        assertEquals(Counter.Running(Stage.THINKING), thinking.counter)
        val voicing = TurnReadouts.readout(
            live { it.copy(transcriptAfterDecisionMs = 450, firstTextAfterDecisionMs = 1_000) },
        )
        assertEquals(Counter.Running(Stage.VOICING), voicing.counter)
    }

    @Test
    fun `a wall clock that stepped mid-turn shows dashes, never a negative or absurd figure`() {
        // Turn-timing review r2, 9: a network time sync between two marks moved every later one.
        val back = TurnReadouts.readout(
            chat.copy(answerHeardAfterDecisionMs = -3_000, firstSound = FirstSound(FirstSound.Kind.ACK, -3_500)),
        )
        assertEquals("heard, at a time the clock cannot vouch for", Counter.Answer(null), back.counter)
        assertEquals(FirstSoundLine.NotMeasured, back.firstSound)
        val split = back.split
        assertNull(split.answerMs)
        assertNull(split.rest)
        assertEquals(450L, split.transcript)
        val ahead = TurnReadouts.readout(chat.copy(firstTextAfterDecisionMs = 3_601_000, voiceFirstAudioMs = 3_600_000))
        assertNull("an hour of thinking is a clock step", ahead.split.thinking)
        assertNull(ahead.split.voice)
        assertEquals(Counter.Answer(1_800), ahead.counter)
        // A step between his speech and the decision: the zero falls back to the decision, said as such.
        val early = TurnReadouts.readout(chat.copy(speechToDecisionMs = -2_000))
        assertEquals(Origin.DECISION, early.origin)
        assertEquals(DECIDED, early.zeroAtMs)
        assertNull(early.split.deciding)
        assertEquals(Counter.Answer(1_460), early.counter)
        val earlier = TurnReadouts.of(listOf(chat.copy(answerHeardAfterDecisionMs = 9_000_000), chat)).earlier.single()
        assertTrue(earlier.answered)
        assertNull(earlier.answerMs)
    }

    @Test
    fun `the counter stops when the answer is heard, before the turn is final, and not when it is written`() {
        val r = TurnReadouts.readout(chat.copy(replyEndAfterDecisionMs = null, outcome = null))
        assertEquals(Counter.Answer(1_800), r.counter)
        assertEquals(1_800L, r.split.answerMs)
        // Written to the player behind a working line, not heard yet: still running.
        val behind = TurnReadouts.readout(
            chat.copy(answerHeardAfterDecisionMs = null, replyEndAfterDecisionMs = null, outcome = null),
        )
        assertEquals(Counter.Running(Stage.VOICING), behind.counter)
        // Over, written, and its heard time never measured: answered, with a dash, never the written time.
        val unheard = TurnReadouts.readout(chat.copy(answerHeardAfterDecisionMs = null))
        assertEquals(Counter.Answer(null), unheard.counter)
        val earlier = TurnReadouts.of(listOf(chat.copy(answerHeardAfterDecisionMs = null), chat)).earlier.single()
        assertTrue(earlier.answered)
        assertNull(earlier.answerMs)
    }

    @Test
    fun `a finished chat turn - the answer, the first sound on its own, and a split that adds up`() {
        val r = TurnReadouts.readout(chat)
        assertEquals(Counter.Answer(1_800), r.counter)
        assertEquals(FirstSoundLine.Heard(SoundKind.ACKNOWLEDGEMENT, 450), r.firstSound)
        val s = r.split
        assertEquals(340L, s.deciding)
        assertEquals(450L, s.transcript)
        assertEquals(550L, s.thinking)
        assertEquals("the voice's own time to first audio", 410L, s.voice)
        assertEquals("the sentence wait and the player around it", 50L, s.rest)
        assertEquals(1_800L, s.answerMs)
        assertEquals(s.answerMs, listOf(s.deciding, s.transcript, s.thinking, s.voice, s.rest).sumOf { it!! })
        assertEquals(listOf(Detail.Round(1, 520)), s.thinkingDetail)
        assertEquals(TurnReadout.Path(TurnTiming.AnswerPath.PHONE_LOOP, false, "cloud", "cloud"), s.path)
        assertTrue(r.flags.isEmpty())
    }

    @Test
    fun `a tool turn lists each round and each tool under thinking, and a working line as first sound`() {
        val r = TurnReadouts.readout(
            chat.copy(
                thinking = listOf(
                    TurnTiming.ToolTime("read_calendar", 40),
                    TurnTiming.ModelRound(1, 420),
                    TurnTiming.ToolTime("add_checklist_item", 380),
                    TurnTiming.ModelRound(2, 550),
                ),
                firstSound = FirstSound(FirstSound.Kind.TASK_LINE, 1_640),
            ),
        )
        assertEquals(
            listOf(
                Detail.Tool("read_calendar", 40), Detail.Round(1, 420),
                Detail.Tool("add_checklist_item", 380), Detail.Round(2, 550),
            ),
            r.split.thinkingDetail,
        )
        assertEquals(FirstSoundLine.Heard(SoundKind.WORKING_LINE, 1_980), r.firstSound)
    }

    @Test
    fun `live, each value fills in only when its mark has come`() {
        val transcribed = live { it.copy(transcriptAfterDecisionMs = 480, speechBackend = "cloud") }
        assertEquals(480L, TurnReadouts.readout(transcribed).split.transcript)
        assertNull(TurnReadouts.readout(transcribed).split.thinking)
        // A tool turn's round 1 first token is a tool call, not the reply's text: thinking is not over.
        val firstToken = transcribed.copy(thinking = listOf(TurnTiming.ModelRound(1, 420)))
        val s = TurnReadouts.readout(firstToken).split
        assertEquals(listOf(Detail.Round(1, 420)), s.thinkingDetail)
        assertNull(s.thinking)
        assertNull(s.voice)
        val voiced = firstToken.copy(firstTextAfterDecisionMs = 2_250, voiceFirstAudioMs = 410)
        assertEquals(1_770L, TurnReadouts.readout(voiced).split.thinking)
        assertEquals(410L, TurnReadouts.readout(voiced).split.voice)
        assertNull("the rest waits for the answer to be heard", TurnReadouts.readout(voiced).split.rest)
    }

    @Test
    fun `the five parts add up to the answer to the millisecond, whatever the figures round to`() {
        val odd = chat.copy(
            speechToDecisionMs = 347, transcriptAfterDecisionMs = 453, firstTextAfterDecisionMs = 1_006,
            voiceFirstAudioMs = 418, answerHeardAfterDecisionMs = 1_467,
        )
        val s = TurnReadouts.readout(odd).split
        val parts = listOf(s.deciding, s.transcript, s.thinking, s.voice, s.rest).map { it!! }
        assertEquals(listOf(347L, 453L, 553L, 418L, 43L), parts)
        assertEquals(1_814L, s.answerMs)
        assertEquals(s.answerMs, parts.sum())
    }

    @Test
    fun `with no acknowledgement the first sound was the answer, at its heard figure`() {
        val r = TurnReadouts.readout(chat.copy(firstSound = FirstSound(FirstSound.Kind.ANSWER, 1_460)))
        assertEquals(FirstSoundLine.WasTheAnswer(1_800), r.firstSound)
        assertEquals(Counter.Answer(1_800), r.counter)
    }

    @Test
    fun `a kept draft's round 1 has no figure, marked as the early draft`() {
        val r = TurnReadouts.readout(
            chat.copy(
                draftKept = true,
                thinking = listOf(TurnTiming.ModelRound(1, null), TurnTiming.ModelRound(2, 300)),
            ),
        )
        assertEquals(
            listOf(Detail.Round(1, null, drafted = true), Detail.Round(2, 300)),
            r.split.thinkingDetail,
        )
    }

    @Test
    fun `an engine turn - what the phone did not see is null, never zero`() {
        val r = TurnReadouts.readout(
            live {
                it.copy(
                    transcriptAfterDecisionMs = 600, speechBackend = "engine", path = TurnTiming.AnswerPath.ENGINE,
                    thinking = listOf(TurnTiming.ToolTime("read_calendar", null)),
                    answerWrittenAfterDecisionMs = 2_050, answerHeardAfterDecisionMs = 2_100,
                    outcome = TurnTiming.Outcome.ANSWERED,
                )
            },
        )
        val s = r.split
        assertNull(s.thinking)
        assertNull(s.voice)
        assertNull(s.rest)
        assertEquals(listOf(Detail.EngineRounds, Detail.Tool("read_calendar", null)), s.thinkingDetail)
        assertEquals(2_440L, s.answerMs)
        assertEquals(FirstSoundLine.NotMeasured, r.firstSound)
    }

    @Test
    fun `with no end of speech marked, every figure counts from the decision and says so`() {
        val r = TurnReadouts.readout(chat.copy(speechToDecisionMs = null))
        assertEquals(Origin.DECISION, r.origin)
        assertEquals(DECIDED, r.zeroAtMs)
        assertEquals(Counter.Answer(1_460), r.counter)
        assertNull(r.split.deciding)
        assertEquals(FirstSoundLine.Heard(SoundKind.ACKNOWLEDGEMENT, 110), r.firstSound)
    }

    @Test
    fun `a turn cut before the answer has no answer figure, and the cut is a flag in words`() {
        val r = TurnReadouts.readout(
            live {
                it.copy(transcriptAfterDecisionMs = 450, cut = "barge_in", outcome = TurnTiming.Outcome.CUT)
            },
        )
        assertEquals(Counter.NoAnswer(NoAnswerWhy.CUT), r.counter)
        assertEquals(listOf<Flag>(Flag.Cut("barge_in")), r.flags)
        assertNull(r.split.answerMs)
    }

    @Test
    fun `a reply cut after it started keeps its answer figure and carries the cut`() {
        val r = TurnReadouts.readout(chat.copy(cut = "tap", outcome = TurnTiming.Outcome.CUT))
        assertEquals(Counter.Answer(1_800), r.counter)
        assertEquals(listOf<Flag>(Flag.Cut("tap")), r.flags)
    }

    @Test
    fun `a failed turn says so, with every retry and fallback before it`() {
        val r = TurnReadouts.readout(
            live {
                it.copy(
                    retried = listOf("transcript"), fellBack = listOf("voice_default"),
                    failed = listOf("engine_lost"), outcome = TurnTiming.Outcome.FAILED,
                )
            },
        )
        assertEquals(Counter.NoAnswer(NoAnswerWhy.FAILED), r.counter)
        assertEquals(
            listOf(Flag.Retried("transcript"), Flag.FellBack("voice_default"), Flag.Failed("engine_lost")),
            r.flags,
        )
        assertNull(r.split.transcript)
    }

    @Test
    fun `a turn that ended without a reply is unanswered, not failed`() {
        val r = TurnReadouts.readout(live { it.copy(outcome = TurnTiming.Outcome.UNANSWERED) })
        assertEquals(Counter.NoAnswer(NoAnswerWhy.UNANSWERED), r.counter)
        assertEquals(FirstSoundLine.NotMeasured, r.firstSound)
    }

    @Test
    fun `marks out of order never show as a negative time`() {
        val r = TurnReadouts.readout(chat.copy(firstTextAfterDecisionMs = 300))
        assertNull(r.split.thinking)
    }

    @Test
    fun `older turns drop to one line each, the newest two before the latest`() {
        val turns = (1L..4L).map { chat.copy(id = it, decisionAtMs = DECIDED + it * 10_000) }
        val ui = TurnReadouts.of(turns + chat.copy(id = 5, firstSound = null, cut = "barge_in"))
        assertEquals(5L, ui.latest!!.id)
        assertEquals(listOf(3L, 4L), ui.earlier.map { it.id })
        assertEquals(450L, ui.earlier[0].firstSoundMs)
        assertEquals(1_800L, ui.earlier[0].answerMs)
        assertTrue(ui.earlier[0].flags.isEmpty())
        assertFalse(ui.earlier[0].fromDecision)
    }

    @Test
    fun `switched on with no turn yet, there is a readout with nothing in it`() {
        val ui = TurnReadouts.of(emptyList())
        assertNull(ui.latest)
        assertTrue(ui.earlier.isEmpty())
    }

    @Test
    fun `the 9-26 turn - the prompt wait and the end reason are shown, not read as the model's`() {
        val t = chat.copy(
            end = TurnTiming.End("extended", 1_020),
            thinking = listOf(TurnTiming.PromptWait(2_050), TurnTiming.ModelRound(1, 820)),
        )
        val s = TurnReadouts.readout(t).split
        assertEquals(listOf(Detail.PromptWait(2_050), Detail.Round(1, 820)), s.thinkingDetail)
        assertEquals(TurnTiming.End("extended", 1_020), s.path.end)
    }

    private companion object {
        const val DECIDED = 100_000L
    }
}
