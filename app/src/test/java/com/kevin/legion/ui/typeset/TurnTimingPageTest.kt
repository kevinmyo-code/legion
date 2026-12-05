package com.kevin.legion.ui.typeset

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextStyle
import com.kevin.legion.service.cascade.TurnTiming
import com.kevin.legion.ui.assistant.TurnReadouts
import com.kevin.legion.ui.assistant.TurnTimingUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The turn-timing readout on the front page, at the A25's width: the big counter runs off the clock
 * from the end of his speech and stops on the answer, the first sound has its own figure, the split
 * and the flags are in words, and with the setting off the page is the glance as before.
 * Made-up turns only: the repo is public.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w384dp-h832dp")
class TurnTimingPageTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var now by mutableLongStateOf(TurnTimingSamples.LIVE_NOW)

    private fun show(ui: TurnTimingUi) {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            TypesetPage { Column { TurnTimingPage(ui, caption = "Most live one to two years.", clock = { now }) } }
        }
        rule.mainClock.advanceTimeBy(FRAME_MS)
    }

    @Test
    fun `a finished turn - the answer figure, its label, the first sound and the split`() {
        show(TurnTimingSamples.finishedUi)
        rule.onNodeWithContentDescription(
            "answer, first word heard: 1.80 seconds, from the end of your speech",
        ).assertExists()
        rule.onNodeWithContentDescription("first sound: 0.45 seconds, acknowledgement").assertExists()
        rule.onNodeWithContentDescription("deciding you had finished: 0.34 seconds").assertExists()
        rule.onNodeWithContentDescription("thinking: 0.55 seconds").assertExists()
        rule.onNodeWithContentDescription("model round 1, first token: 0.52 seconds").assertExists()
        rule.onNodeWithContentDescription("voice: 0.41 seconds").assertExists()
        rule.onNodeWithContentDescription("sentence wait and playback: 0.05 seconds").assertExists()
        rule.onNodeWithContentDescription("answer: 1.80 seconds").assertExists()
        rule.onNodeWithText("phone loop, cloud transcript, cloud voice").assertExists()
        rule.onNodeWithText("Most live one to two years.").assertExists()
    }

    @Test
    fun `a router read not put in the turn is shown as not used, so it is not read as the answer's source`() {
        val thinking = listOf(
            TurnTiming.ToolTime("money", 210, used = false),
            TurnTiming.ModelRound(round = 1, firstTokenMs = 520),
        )
        show(TurnReadouts.of(listOf(TurnTimingSamples.finishedChat.copy(thinking = thinking))))
        rule.onNodeWithContentDescription("money, not used: 0.21 seconds").assertExists()
        rule.onNodeWithContentDescription("money: 0.21 seconds").assertDoesNotExist()
    }

    @Test
    fun `a live turn is announced by its label and stage, never by its ticking number`() {
        show(TurnTimingSamples.liveUi)
        rule.onNodeWithContentDescription("since you stopped speaking: thinking").assertExists()
        now += 250
        rule.mainClock.advanceTimeBy(FRAME_MS)
        rule.onNodeWithContentDescription("since you stopped speaking: thinking").assertExists()
        rule.onNodeWithContentDescription("first sound: 0.40 seconds, acknowledgement").assertExists()
    }

    @Test
    fun `the live figure is the clock read each frame minus the zero, not a count of its own`() {
        rule.mainClock.autoAdvance = false
        rule.setContent { TypesetPage { LiveFigure(zeroAtMs = 1_000, clock = { now }, style = TextStyle.Default) } }
        now = 2_350
        rule.mainClock.advanceTimeBy(FRAME_MS)
        rule.onNodeWithText("1.2").assertExists()
        now = 2_600
        rule.mainClock.advanceTimeBy(FRAME_MS)
        rule.onNodeWithText("1.4").assertExists()
        // The frame clock moving with the wall clock still is no time at all.
        rule.mainClock.advanceTimeBy(FRAME_MS * 5)
        rule.onNodeWithText("1.4").assertExists()
    }

    @Test
    fun `the running counter never shows more than the answer it stops on`() {
        // The answer heard at 1.78 s reaches the screen up to the hold later; the counter never passed it.
        val answerMs = 1_780L
        for (late in 0L..RUNNING_HOLD_MS) {
            val shown = runningSeconds(answerMs + late).toDouble() * 1_000
            assertTrue("$late ms late it showed $shown", shown <= answerMs)
        }
        assertEquals("0.0", runningSeconds(40))
    }

    private val answerFirst = TurnTimingSamples.finishedChat.copy(
        firstSound = TurnTiming.FirstSound(TurnTiming.FirstSound.Kind.ANSWER, 1_460),
        outcome = TurnTiming.Outcome.CUT,
    )

    @Test
    fun `the answer as the first sound shows its heard figure, and a cut while it worked is said in words`() {
        show(TurnReadouts.of(listOf(answerFirst.copy(cut = "speech_during_tools"))))
        rule.onNodeWithContentDescription("first sound: 1.80 seconds, was the answer: nothing played before it")
            .assertExists()
        rule.onNodeWithText("Cut: you spoke while it was working").assertExists()
    }

    @Test
    fun `a cut this build has no words for says cut, never its raw token`() {
        show(TurnReadouts.of(listOf(answerFirst.copy(cut = "a_reason_with_no_words"))))
        rule.onNodeWithText("Cut").assertExists()
        rule.onNodeWithText("a_reason_with_no_words", substring = true).assertDoesNotExist()
    }

    @Test
    fun `a value the phone did not measure is a dash, and a cut is said in words`() {
        val engine = TurnTiming(
            id = 9, decisionAtMs = 0, speechToDecisionMs = null, voiceBackend = null,
            transcriptAfterDecisionMs = 600, path = TurnTiming.AnswerPath.ENGINE, cut = "barge_in",
            outcome = TurnTiming.Outcome.CUT,
        )
        show(TurnReadouts.of(listOf(engine)))
        rule.onNodeWithContentDescription(
            "no answer: not measured, cut before the answer started",
        ).assertExists()
        rule.onNodeWithContentDescription("deciding you had finished: not measured").assertExists()
        rule.onNodeWithContentDescription("first sound: not measured").assertExists()
        rule.onNodeWithText("Cut: you spoke over it").assertExists()
        rule.onNodeWithText("engine, – transcript, – voice").assertExists()
    }

    @Test
    fun `switched on with no turn since, it says when timing starts and shows no numbers`() {
        show(TurnTimingUi(latest = null, earlier = emptyList()))
        rule.onNodeWithText("Timing starts with your next turn.").assertExists()
        rule.onNodeWithContentDescription("first sound", substring = true).assertDoesNotExist()
        rule.onNodeWithTag(BAR_TAG, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `older turns are one line each at the foot, a cut one flagged in words`() {
        show(TurnTimingSamples.finishedUi)
        rule.onNodeWithText("first sound 0.45 s · answer 1.80 s").assertExists()
        rule.onNodeWithText("answer 1.80 s · cut").assertExists()
    }

    private val decided = TurnTiming(
        id = 4, decisionAtMs = TurnTimingSamples.LIVE_NOW - 900, speechToDecisionMs = 300, voiceBackend = "cloud",
    )

    @Test
    fun `live, after the decision only, the decision's part shows and nothing after it`() {
        show(TurnReadouts.of(listOf(decided)))
        said("deciding you had finished: 0.30 seconds")
        val waiting = listOf("transcript", "thinking", "voice", "sentence wait and playback", "answer")
        waiting.forEach { said("$it: not yet") }
        part(1).assertExists()
        for (n in 2..5) part(n).assertDoesNotExist()
        rule.onNodeWithTag("$BAR_TAG-running", useUnmergedTree = true).assertExists()
        rule.onNodeWithContentDescription("first sound: nothing yet").assertExists()
    }

    @Test
    fun `live, after the transcript, the transcript fills in and thinking waits`() {
        show(TurnReadouts.of(listOf(decided.copy(transcriptAfterDecisionMs = 400, speechBackend = "cloud"))))
        said("since you stopped speaking: thinking")
        said("deciding you had finished: 0.30 seconds")
        said("transcript: 0.40 seconds")
        said("thinking: not yet")
        part(2).assertExists()
        part(3).assertDoesNotExist()
    }

    @Test
    fun `live, after round 1's first token, that row shows and thinking is still open`() {
        val turn = decided.copy(
            transcriptAfterDecisionMs = 400, speechBackend = "cloud", path = TurnTiming.AnswerPath.PHONE_LOOP,
            thinking = listOf(TurnTiming.ModelRound(1, 420)),
        )
        show(TurnReadouts.of(listOf(turn)))
        said("model round 1, first token: 0.42 seconds")
        said("thinking: not yet")
        said("answer: not yet")
        part(3).assertDoesNotExist()
        // The bar grows with the clock, never ahead of the counter's held figure.
        val before = width("$BAR_TAG-running")
        now += 600
        rule.mainClock.advanceTimeBy(FRAME_MS)
        assertTrue("the running span grew: $before", width("$BAR_TAG-running") > before)
    }

    @Test
    fun `the legend's parts add up to its answer, and each span's width is its part's time`() {
        show(TurnTimingSamples.finishedUi)
        val parts = listOf("deciding you had finished", "transcript", "thinking", "voice", "sentence wait and playback")
            .map { label -> secondsSaid(label) }
        assertEquals(secondsSaid("answer"), parts.sum(), 0.0001)
        val bar = rule.onNodeWithTag(BAR_TAG, useUnmergedTree = true).getUnclippedBoundsInRoot()
        var left = bar.left
        parts.forEachIndexed { i, p ->
            val span = part(i + 1).getUnclippedBoundsInRoot()
            assertEquals("part ${i + 1} starts where the one before ends", left.value, span.left.value, 0.5f)
            val expected = (bar.right - bar.left).value * p / parts.sum()
            val drawn = (span.right - span.left).value.toDouble()
            assertEquals("part ${i + 1} is its share of the answer", expected, drawn, 1.0)
            left = span.right
        }
        assertEquals(bar.right.value, left.value, 0.5f)
    }

    @Test
    fun `an unmeasured voice is a dash in the legend and one hatched span in the bar, never a width of its own`() {
        show(TurnReadouts.of(listOf(TurnTimingSamples.finishedChat.copy(voiceFirstAudioMs = null))))
        said("voice: not measured")
        said("sentence wait and playback: not measured")
        said("answer: 1.80 seconds")
        part(4).assertDoesNotExist()
        part(5).assertDoesNotExist()
        // Voice and the rest together are the answer less the three measured parts: 0.46 s of 1.80 s.
        val bar = rule.onNodeWithTag(BAR_TAG, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val unknown = rule.onNodeWithTag("$BAR_TAG-unknown", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals((bar.right - bar.left).value * 460 / 1_800, (unknown.right - unknown.left).value, 1f)
    }

    @Test
    fun `a turn cut while it thought shows what was measured and says cut`() {
        val cut = decided.copy(
            transcriptAfterDecisionMs = 400, speechBackend = "cloud", cut = "barge_in",
            outcome = TurnTiming.Outcome.CUT,
        )
        show(TurnReadouts.of(listOf(cut)))
        said("no answer: not measured, cut before the answer started")
        rule.onNodeWithText("Cut: you spoke over it").assertExists()
        said("deciding you had finished: 0.30 seconds")
        said("transcript: 0.40 seconds")
        listOf("thinking", "voice", "sentence wait and playback", "answer").forEach { said("$it: not measured") }
        rule.onNodeWithTag("$BAR_TAG-unknown", useUnmergedTree = true).assertExists()
        rule.onNodeWithTag("$BAR_TAG-running", useUnmergedTree = true).assertDoesNotExist()
    }

    private fun said(description: String) = rule.onNodeWithContentDescription(description).assertExists()

    private fun part(n: Int) = rule.onNodeWithTag("$BAR_TAG-part-$n", useUnmergedTree = true)

    private fun width(tag: String): Float =
        rule.onNodeWithTag(tag, useUnmergedTree = true).getUnclippedBoundsInRoot().let { (it.right - it.left).value }

    /** The seconds a legend entry says, from its words for the screen reader. */
    private fun secondsSaid(label: String): Double {
        val node = rule.onNode(
            SemanticsMatcher("$label's entry") { n ->
                n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it.startsWith("$label: ") }
            },
        ).fetchSemanticsNode()
        val words = node.config[SemanticsProperties.ContentDescription].single()
        return words.removePrefix("$label: ").removeSuffix(" seconds").toDouble()
    }

    private companion object {
        const val FRAME_MS = 800L
    }
}
