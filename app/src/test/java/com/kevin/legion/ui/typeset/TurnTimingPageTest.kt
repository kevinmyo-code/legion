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
import java.util.Locale
import kotlin.math.abs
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
        // Nothing routed yet: the path says only the voice, never a dash for what is still to come.
        rule.onNodeWithText("cloud voice").assertExists()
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
        rule.onNodeWithText("cloud transcript, cloud voice").assertExists()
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
    fun `the legend's parts add up to its answer when no part is a whole hundredth, each within one of its time`() {
        // The review's turn: 304, 364, 844, 284 and 124 ms. Each rounded alone they show 1.90 against 1.92.
        val turn = TurnTimingSamples.finishedChat.copy(
            speechToDecisionMs = 304, transcriptAfterDecisionMs = 364, firstTextAfterDecisionMs = 1_208,
            voiceFirstAudioMs = 284, answerInHandAfterDecisionMs = 1_492, answerWrittenAfterDecisionMs = 1_494,
            answerHeardAfterDecisionMs = 1_616,
        )
        show(TurnReadouts.of(listOf(turn)))
        val measured = listOf(304, 364, 844, 284, 124)
        val shown = LEGEND.map { secondsSaid(it) }
        assertEquals(1.92, secondsSaid("answer"), 0.0001)
        rule.onNodeWithContentDescription("answer, first word heard: 1.92 seconds", substring = true).assertExists()
        assertEquals(secondsSaid("answer"), shown.sum(), 0.0001)
        shown.forEachIndexed { i, s ->
            assertTrue("part ${i + 1} shows $s for ${measured[i]} ms", abs(s * 1_000 - measured[i]) < 10)
        }
    }

    @Test
    fun `timed from the decision, the four measured parts add up to the answer and deciding is still a dash`() {
        val turn = TurnTimingSamples.finishedChat.copy(
            speechToDecisionMs = null, transcriptAfterDecisionMs = 364, firstTextAfterDecisionMs = 1_208,
            voiceFirstAudioMs = 284, answerInHandAfterDecisionMs = 1_492, answerWrittenAfterDecisionMs = 1_494,
            answerHeardAfterDecisionMs = 1_616,
        )
        show(TurnReadouts.of(listOf(turn)))
        said("deciding you had finished: not measured")
        val measured = listOf(364, 844, 284, 124)
        val shown = LEGEND.drop(1).map { secondsSaid(it) }
        assertEquals(1.62, secondsSaid("answer"), 0.0001)
        assertEquals(secondsSaid("answer"), shown.sum(), 0.0001)
        shown.forEachIndexed { i, s ->
            assertTrue("part ${i + 2} shows $s for ${measured[i]} ms", abs(s * 1_000 - measured[i]) < 10)
        }
    }

    @Test
    fun `each span's width is its part's measured time, not the figure the legend shows`() {
        // A turn so short a hundredth is wide: 14, 36, 64, 44 and 36 ms, shown 0.01 0.04 0.06 0.04 0.04.
        val turn = TurnTimingSamples.finishedChat.copy(
            speechToDecisionMs = 14, transcriptAfterDecisionMs = 36, firstTextAfterDecisionMs = 100,
            voiceFirstAudioMs = 44, answerInHandAfterDecisionMs = 144, answerWrittenAfterDecisionMs = 146,
            answerHeardAfterDecisionMs = 180,
        )
        show(TurnReadouts.of(listOf(turn)))
        val measured = listOf(14, 36, 64, 44, 36)
        assertEquals(listOf(0.01, 0.04, 0.06, 0.04, 0.04), LEGEND.map { secondsSaid(it) })
        val bar = rule.onNodeWithTag(BAR_TAG, useUnmergedTree = true).getUnclippedBoundsInRoot()
        var left = bar.left
        measured.forEachIndexed { i, ms ->
            val span = part(i + 1).getUnclippedBoundsInRoot()
            assertEquals("part ${i + 1} starts where the one before ends", left.value, span.left.value, 0.5f)
            val expected = (bar.right - bar.left).value.toDouble() * ms / measured.sum()
            val drawn = (span.right - span.left).value.toDouble()
            assertEquals("part ${i + 1} is its share of the answer", expected, drawn, 1.0)
            left = span.right
        }
        assertEquals(bar.right.value, left.value, 0.5f)
    }

    @Test
    fun `the page's two-place figures round a half up, as the legend's sum takes the answer`() {
        for (ms in 0L..20_000L) {
            val hundredths = shownParts(listOf(ms), ms).single()!! / 10
            assertEquals("$ms ms", String.format(Locale.US, "%d.%02d", hundredths / 100, hundredths % 100), seconds(ms))
        }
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
        val LEGEND = listOf(
            "deciding you had finished", "transcript", "thinking", "voice", "sentence wait and playback",
        )
    }
}
