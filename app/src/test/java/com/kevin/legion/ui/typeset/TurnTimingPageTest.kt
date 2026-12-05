package com.kevin.legion.ui.typeset

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextStyle
import com.kevin.legion.service.cascade.TurnTiming
import com.kevin.legion.ui.assistant.TurnReadouts
import com.kevin.legion.ui.assistant.TurnTimingUi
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
            "answer, first word of the reply: 1.80 seconds, from the end of your speech",
        ).assertExists()
        rule.onNodeWithContentDescription("first sound: 0.45 seconds, acknowledgement").assertExists()
        rule.onNodeWithContentDescription("deciding you had finished: 0.34 seconds").assertExists()
        rule.onNodeWithContentDescription("thinking: 0.55 seconds").assertExists()
        rule.onNodeWithContentDescription("model round 1, first token: 0.52 seconds").assertExists()
        rule.onNodeWithContentDescription("answer: 1.80 seconds").assertExists()
        rule.onNodeWithText("phone loop, cloud transcript, cloud voice").assertExists()
        rule.onNodeWithText("Most live one to two years.").assertExists()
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
        now = 2_200
        rule.mainClock.advanceTimeBy(FRAME_MS)
        rule.onNodeWithText("1.20").assertExists()
        now = 2_450
        rule.mainClock.advanceTimeBy(FRAME_MS)
        rule.onNodeWithText("1.45").assertExists()
        // The frame clock moving with the wall clock still is no time at all.
        rule.mainClock.advanceTimeBy(FRAME_MS * 5)
        rule.onNodeWithText("1.45").assertExists()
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
        rule.onNodeWithText("FIRST SOUND").assertDoesNotExist()
    }

    @Test
    fun `older turns are one line each at the foot, a cut one flagged in words`() {
        show(TurnTimingSamples.finishedUi)
        rule.onNodeWithText("first sound 0.45 s · answer 1.80 s").assertExists()
        rule.onNodeWithText("answer 1.80 s · cut").assertExists()
    }

    private companion object {
        const val FRAME_MS = 800L
    }
}
