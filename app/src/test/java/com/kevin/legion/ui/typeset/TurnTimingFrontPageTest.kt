package com.kevin.legion.ui.typeset

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.kevin.legion.assistant.cards.ChecklistLine
import com.kevin.legion.assistant.cards.ConversationCard
import com.kevin.legion.screenshot.ShellHome
import com.kevin.legion.service.cascade.TurnTiming
import com.kevin.legion.ui.assistant.TurnReadouts
import com.kevin.legion.ui.assistant.TurnTimingUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    private fun show(
        timing: TurnTimingUi?,
        actions: TypesetHomeActions = TypesetHomeActions(),
        call: CallButtonUi? = null,
    ) {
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
                        call = call,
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

    /**
     * The height the app's window really has on the A25, not its whole display: 832 dp less the
     * three-button bar (48 dp) and the status bar (32 dp, rounded up). The app is not edge to edge
     * (MainActivity), so both bars come out of the page. The Call button is up and the turn carries
     * two flag lines, the most the counter block grows by in practice.
     */
    @Test
    @Config(qualifiers = "w384dp-h752dp")
    fun `in the A25's real window, with the Call button and two flags, the answer row and path stay whole`() {
        showWithCall(fellBack = listOf("voice_default"))
        assertTheAnswerStaysWhole()
        assertLeftOutIsSaid()
    }

    @Test
    @Config(qualifiers = "w384dp-h752dp")
    fun `with three flags the counter and the answer row stay whole`() {
        showWithCall(fellBack = listOf("voice_default", "voice_model"))
        rule.onNodeWithText("Fell back: the cloud voice's standard model").assertIsDisplayed()
        assertTheAnswerStaysWhole()
        assertLeftOutIsSaid()
    }

    @Test
    @Config(qualifiers = "w384dp-h700dp")
    fun `on a 700 dp window the counter and the answer row stay whole, and rows give way clear of the answer`() {
        showWithCall(fellBack = listOf("voice_default"))
        assertTheAnswerStaysWhole()
        assertTrue("rows give way at 700 dp", assertLeftOutIsSaid())
        assertNothingDrawsOverTheAnswerRow()
    }

    /** Three flags is the most the counter block grows by; the window is short enough that rows give way. */
    @Test
    @Config(qualifiers = "w384dp-h660dp")
    fun `on a 660 dp window with three flags the left-out line stays clear of the answer row`() {
        showWithCall(fellBack = listOf("voice_default", "voice_model"))
        assertNothingDrawsOverTheAnswerRow()
    }

    @Test
    @Config(qualifiers = "w384dp-h620dp")
    fun `on a 620 dp window with three flags the left-out line stays clear of the answer row`() {
        showWithCall(fellBack = listOf("voice_default", "voice_model"))
        assertNothingDrawsOverTheAnswerRow()
    }

    /**
     * By position, not size: a split row, or the line saying rows were left out, ends at or above where
     * the answer row begins. A line with no room to be placed is not drawn at all.
     */
    private fun assertNothingDrawsOverTheAnswerRow() {
        val answerTop = rule.onNodeWithContentDescription("answer: 3.10 seconds").getUnclippedBoundsInRoot().top
        val above = SPLIT_ROWS.mapNotNull { label ->
            runCatching { rule.onNode(rowNamed(label)).getUnclippedBoundsInRoot() }.getOrNull()
        } + listOfNotNull(runCatching { rule.onNodeWithText(LEFT_OUT).getUnclippedBoundsInRoot() }.getOrNull())
        above.forEach { assertTrue("$it reaches the answer row at $answerTop", it.bottom <= answerTop) }
    }

    private fun showWithCall(fellBack: List<String>) {
        val flagged = write.copy(fellBack = fellBack)
        val earlier = listOf(TurnTimingSamples.finishedChat.copy(id = 5), TurnTimingSamples.finishedChat.copy(id = 6))
        show(TurnReadouts.of(earlier + flagged), call = CallButtonUi("Call", enabled = true, detail = "Call, earpiece"))
        rule.onNodeWithContentDescription("Call, earpiece").assertIsDisplayed()
    }

    /** The big counter, the flags, the answer row and the path line, each drawn whole. */
    private fun assertTheAnswerStaysWhole() {
        rule.onNodeWithContentDescription(
            "answer, first word heard: 3.10 seconds, from the end of your speech",
        ).assertIsDisplayed().assertHeightIsAtLeast(120.dp)
        rule.onNodeWithText("Asked again: the transcript").assertIsDisplayed()
        rule.onNodeWithText("Fell back: the cloud voice's default voice").assertIsDisplayed()
        val answer = rule.onNodeWithContentDescription("answer: 3.10 seconds")
        assertTrue(placesOnThePage(), answer.isDisplayed())
        answer.assertHeightIsAtLeast(20.dp)
        // The path line is measured after every row above it: whole, it means none of them was cut.
        val path = rule.onNodeWithText("phone loop, cloud transcript, cloud voice").assertIsDisplayed()
        assertFalse("the path line is cut through", layoutOf(path).didOverflowHeight)
    }

    /**
     * Every split row is drawn, or the line saying some were left out is: the rows shown are never
     * read as the whole sum. A slot with no room even for that line draws no row and no line. True
     * when rows were left out.
     */
    private fun assertLeftOutIsSaid(): Boolean {
        val shown = SPLIT_ROWS.filter { label -> drawn { rule.onNode(rowNamed(label)) } }
        val said = drawn { rule.onNodeWithText(LEFT_OUT) }
        val left = shown.size < SPLIT_ROWS.size
        if (shown.isNotEmpty()) assertEquals("rows drawn: $shown", left, said)
        return left
    }

    private fun drawn(node: () -> SemanticsNodeInteraction): Boolean =
        runCatching { node().isDisplayed() }.getOrDefault(false)

    private fun rowNamed(label: String) = SemanticsMatcher("a split row named $label") { n ->
        n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it.startsWith("$label: ") }
    }

    /** Where each block landed, said when the answer row is not drawn, so a miss names its cause. */
    private fun placesOnThePage(): String = listOf(
        "Talk to Alfred", "Call, earpiece", "answer, first word heard: 3.10 seconds, from the end of your speech",
        "first sound: 0.48 seconds, acknowledgement", "deciding you had finished: 0.36 seconds", "answer: 3.10 seconds",
    ).joinToString("; ", prefix = "root ${rule.onRoot().getUnclippedBoundsInRoot()}; ") { d ->
        "$d at " + runCatching { rule.onNodeWithContentDescription(d).getUnclippedBoundsInRoot() }.getOrNull()
    }

    private fun layoutOf(node: SemanticsNodeInteraction): TextLayoutResult {
        val out = mutableListOf<TextLayoutResult>()
        node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(out)
        return out.single()
    }

    @Test
    fun `with the setting off the cards hold the page as before`() {
        show(timing = null)
        rule.onNodeWithText("To do: Oat milk").assertExists()
        rule.onNodeWithText("FIRST SOUND").assertDoesNotExist()
    }

    private companion object {
        const val FRAME_MS = 800L
        const val LEFT_OUT = "Rows left out for room: not the whole sum."

        /** The worst turn's split rows above the answer row, in order. */
        val SPLIT_ROWS = listOf(
            "deciding you had finished", "transcript", "thinking", "model round 1, first token", "add_checklist_item",
            "model round 2, first token", "voice", "sentence wait and playback",
        )
        val GLANCE = TypesetGlance(
            dateline = "Monday, 9 November",
            time = "14:20",
            next = TypesetFigure("15:30", null, "Study group", listOf("in 1 h 10 min, the library")),
            due = TypesetFigure("3", null, "due today", listOf("Essay draft")),
            left = TypesetFigure("\$1,240", null, "left for November", listOf("of \$2,000")),
        )
    }
}
