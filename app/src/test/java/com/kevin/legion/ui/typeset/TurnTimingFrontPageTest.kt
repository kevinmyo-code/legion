package com.kevin.legion.ui.typeset

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.kevin.legion.assistant.cards.ChecklistLine
import com.kevin.legion.assistant.cards.ConversationCard
import com.kevin.legion.screenshot.ShellHome
import com.kevin.legion.service.cascade.TurnTiming
import com.kevin.legion.ui.assistant.TurnReadouts
import com.kevin.legion.ui.assistant.TurnTimingUi
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The readout in the real front page, under the shell's StatusLine, at the A25's 384 x 832 dp, with
 * the worst turn the prototype shows (two model rounds, a tool, a retry) and two older turns: the
 * counter, the first sound and the answer row stay whole, the cards wait, and the orb still talks.
 * Made-up turns only: the repo is public.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w384dp-h832dp")
class TurnTimingFrontPageTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val write = TurnTimingSamples.finishedChat.copy(
        id = 7,
        thinking = listOf(
            TurnTiming.ModelRound(1, 420),
            TurnTiming.ToolTime("add_checklist_item", 380),
            TurnTiming.ModelRound(2, 550),
        ),
        firstSound = TurnTiming.FirstSound(TurnTiming.FirstSound.Kind.ACK, 120),
        transcriptAfterDecisionMs = 480, firstTextAfterDecisionMs = 2_250, answerHeardAfterDecisionMs = 2_740,
        speechToDecisionMs = 360, retried = listOf("transcript"),
    )

    private val card = ConversationCard.Checklist("Groceries", "Lists", listOf(ChecklistLine("Oat milk", false)))

    private fun show(timing: TurnTimingUi?, actions: TypesetHomeActions = TypesetHomeActions()) {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            ShellHome {
                TypesetPage {
                    TypesetHomeContent(
                        glance = GLANCE,
                        phase = OrbPhase.SPEAKING,
                        status = "Speaking…",
                        night = false,
                        cards = listOf(card),
                        actions = actions,
                        caption = "Added oat milk to the grocery list.",
                        timing = timing,
                    )
                }
            }
        }
        rule.mainClock.advanceTimeBy(FRAME_MS)
    }

    @Test
    fun `the worst turn fits whole on the A25, the cards wait and the orb still talks`() {
        var talked = 0
        val earlier = listOf(TurnTimingSamples.finishedChat.copy(id = 5), TurnTimingSamples.finishedChat.copy(id = 6))
        show(TurnReadouts.of(earlier + write), TypesetHomeActions(onTalk = { talked++ }))
        rule.onNodeWithContentDescription(
            "answer, first word heard: 3.10 seconds, from the end of your speech",
        ).assertIsDisplayed().assertHeightIsAtLeast(120.dp)
        rule.onNodeWithContentDescription("first sound: 0.48 seconds, acknowledgement").assertIsDisplayed()
            .assertHeightIsAtLeast(36.dp)
        rule.onNodeWithContentDescription("answer: 3.10 seconds").assertIsDisplayed().assertHeightIsAtLeast(20.dp)
        rule.onNodeWithText("Asked again: the transcript").assertIsDisplayed()
        rule.onNodeWithText("To do: Oat milk").assertDoesNotExist()
        rule.onNodeWithContentDescription("Talk to Alfred").performClick()
        assertEquals(1, talked)
    }

    @Test
    fun `with the setting off the cards hold the page as before`() {
        show(timing = null)
        rule.onNodeWithText("To do: Oat milk").assertExists()
        rule.onNodeWithText("FIRST SOUND").assertDoesNotExist()
    }

    private companion object {
        const val FRAME_MS = 800L
        val GLANCE = TypesetGlance(
            dateline = "Monday, 9 November",
            time = "14:20",
            next = TypesetFigure("15:30", null, "Study group", listOf("in 1 h 10 min, the library")),
            due = TypesetFigure("3", null, "due today", listOf("Essay draft")),
            left = TypesetFigure("\$1,240", null, "left for November", listOf("of \$2,000")),
        )
    }
}
