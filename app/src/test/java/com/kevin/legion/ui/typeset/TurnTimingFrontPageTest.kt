package com.kevin.legion.ui.typeset

import androidx.activity.ComponentActivity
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
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpRect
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
 * The readout in the real front page, under the shell's StatusLine, with the Call button up, in the
 * A25's app window (384 x 752 dp: the display less the status bar and the three-button bar; the app
 * is not edge to edge) and shorter ones. The worst turn: a read the router ran before round 1, two
 * model rounds, one tool, two flags, one earlier turn. Checked by position: what is shown is whole
 * and nothing draws over anything else. Each test prints the free space it measured.
 * Made-up turns only: the repo is public.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w384dp-h752dp")
class TurnTimingFrontPageTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val worst = TurnTimingSamples.finishedChat.copy(
        id = 7,
        thinking = listOf(
            TurnTiming.ToolTime("read_calendar", 40),
            TurnTiming.ModelRound(1, 420),
            TurnTiming.ToolTime("add_checklist_item", 380),
            TurnTiming.ModelRound(2, 550),
        ),
        firstSound = TurnTiming.FirstSound(TurnTiming.FirstSound.Kind.ACK, 120),
        transcriptAfterDecisionMs = 480, firstTextAfterDecisionMs = 2_250, answerHeardAfterDecisionMs = 2_740,
        speechToDecisionMs = 360, retried = listOf("transcript_hedge"), fellBack = listOf("voice_model"),
    )

    private val card = ConversationCard.Checklist("Groceries", "Lists", listOf(ChecklistLine("Oat milk", false)))

    private fun show(timing: TurnTimingUi?, actions: TypesetHomeActions = TypesetHomeActions(), call: Boolean = true) {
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
                        caption = "Added oat milk. The dentist is at 09:30 tomorrow.",
                        timing = timing,
                        call = if (call) CallButtonUi("Call", enabled = true, detail = CALL) else null,
                    )
                }
            }
        }
        rule.mainClock.advanceTimeBy(FRAME_MS)
    }

    private fun showWorst(turn: TurnTiming = worst) {
        show(TurnReadouts.of(listOf(TurnTimingSamples.finishedChat.copy(id = 6), turn)))
        rule.onNodeWithContentDescription(CALL).assertIsDisplayed()
    }

    @Test
    fun `in the A25's window the whole breakdown of the worst turn shows, two to a line, and nothing overlaps`() {
        showWorst()
        val counter = rule.onNodeWithContentDescription(COUNTER).assertIsDisplayed().getUnclippedBoundsInRoot()
        // The 92 counter in a 92 line, not the 127 dp its font would take: the label, it, and its line.
        assertTrue("counter block ${counter.bottom - counter.top}", counter.bottom - counter.top in 130.dp..150.dp)
        LEGEND.forEach { rule.onNode(rowNamed(it)).assertIsDisplayed() }
        rule.onNode(rowNamed("answer")).assertIsDisplayed()
        UNDER_THINKING.forEach { rule.onNode(rowNamed(it)).assertIsDisplayed() }
        rule.onNodeWithText(PATH).assertIsDisplayed()
        assertFalse("rows left out", shown { rule.onNodeWithText(LEFT_OUT) })
        // Two to a line: the legend's pairs and the rows under thinking share a top.
        assertEquals(top(rowNamed(LEGEND[0])), top(rowNamed(LEGEND[1])))
        assertEquals(top(rowNamed(LEGEND[4])), top(rowNamed("answer")))
        assertEquals(top(rowNamed(UNDER_THINKING[0])), top(rowNamed(UNDER_THINKING[1])))
        assertEquals(top(rowNamed(UNDER_THINKING[2])), top(rowNamed(UNDER_THINKING[3])))
        assertNothingOverlaps()
        report("worst turn, 752")
    }

    @Test
    fun `with no acknowledgement, the answer as the first sound, the whole breakdown still shows`() {
        // Its words beside the counter run to three lines and push the rows down.
        showWorst(worst.copy(firstSound = TurnTiming.FirstSound(TurnTiming.FirstSound.Kind.ANSWER, 2_740)))
        rule.onNodeWithContentDescription("first sound: 3.10 seconds, was the answer: nothing played before it")
            .assertIsDisplayed()
        LEGEND.forEach { rule.onNode(rowNamed(it)).assertIsDisplayed() }
        UNDER_THINKING.forEach { rule.onNode(rowNamed(it)).assertIsDisplayed() }
        assertFalse("rows left out", shown { rule.onNodeWithText(LEFT_OUT) })
        assertTheSumStaysWhole()
        assertNothingOverlaps()
        report("no acknowledgement, 752")
    }

    @Test
    @Config(qualifiers = "w384dp-h700dp")
    fun `on a 700 dp window only the earlier turn gives way, and every row still shows`() {
        showWorst()
        assertFalse("an earlier turn shown", shown { rule.onNodeWithText(EARLIER_WORDS) })
        (LEGEND + UNDER_THINKING).forEach { rule.onNode(rowNamed(it)).assertIsDisplayed() }
        assertFalse("rows left out", shown { rule.onNodeWithText(LEFT_OUT) })
        assertGivesWayInOrder()
        assertTheSumStaysWhole()
        assertNothingOverlaps()
        report("worst turn, 700")
    }

    @Test
    @Config(qualifiers = "w384dp-h690dp")
    fun `on a 690 dp window the rows under thinking give way, the line says so, and the legend stays whole`() {
        showWorst()
        assertFalse("an earlier turn shown", shown { rule.onNodeWithText(EARLIER_WORDS) })
        UNDER_THINKING.forEach { assertFalse("$it shown", shown { rule.onNode(rowNamed(it)) }) }
        rule.onNodeWithText(LEFT_OUT).assertIsDisplayed()
        LEGEND.forEach { rule.onNode(rowNamed(it)).assertIsDisplayed() }
        assertGivesWayInOrder()
        assertTheSumStaysWhole()
        assertNothingOverlaps()
        report("worst turn, 690")
    }

    @Test
    @Config(qualifiers = "w384dp-h660dp")
    fun `on a 660 dp window the rows under thinking are left out, and the line says so`() {
        showWorst()
        assertFalse("an earlier turn shown", shown { rule.onNodeWithText(EARLIER_WORDS) })
        assertTrue("rows under thinking left out", UNDER_THINKING.any { !shown { rule.onNode(rowNamed(it)) } })
        rule.onNodeWithText(LEFT_OUT).assertIsDisplayed()
        assertGivesWayInOrder()
        assertTheSumStaysWhole()
        assertNothingOverlaps()
        report("worst turn, 660")
    }

    /** Three flags on a short window: the last resort, legend lines go too, and the answer's line never does. */
    @Test
    @Config(qualifiers = "w384dp-h660dp")
    fun `with three flags on a 660 dp window the counter, the bar and the answer stay whole`() {
        showWorst(worst.copy(fellBack = listOf("voice_model", "voice_default")))
        rule.onNodeWithText("Fell back: the cloud voice's default voice").assertIsDisplayed()
        rule.onNodeWithText(LEFT_OUT).assertIsDisplayed()
        assertGivesWayInOrder()
        assertTheSumStaysWhole()
        assertNothingOverlaps()
        report("three flags, 660")
    }

    @Test
    fun `a long tool name takes a line of its own, and every row under thinking still shows`() {
        val long = worst.copy(
            thinking = worst.thinking.map {
                if (it is TurnTiming.ToolTime && it.name == "add_checklist_item") it.copy(name = LONG_TOOL) else it
            },
        )
        showWorst(long)
        val rows = listOf(UNDER_THINKING[0], UNDER_THINKING[1], LONG_TOOL, UNDER_THINKING[3])
        rows.forEach { rule.onNode(rowNamed(it)).assertIsDisplayed() }
        assertEquals(top(rowNamed(rows[0])), top(rowNamed(rows[1])))
        assertTrue("the long name shares no line", top(rowNamed(rows[2])) < top(rowNamed(rows[3])))
        LEGEND.forEach { rule.onNode(rowNamed(it)).assertIsDisplayed() }
        rule.onNodeWithText(PATH).assertIsDisplayed()
        assertNothingOverlaps()
        report("long tool name, 752")
    }

    @Test
    fun `a chat turn shows whole, with its earlier turns`() {
        show(TurnTimingSamples.finishedUi)
        LEGEND.forEach { rule.onNode(rowNamed(it)).assertIsDisplayed() }
        rule.onNodeWithContentDescription("answer: 1.80 seconds").assertIsDisplayed()
        rule.onNode(rowNamed("model round 1, first token")).assertIsDisplayed()
        rule.onNodeWithText("first sound 0.45 s · answer 1.80 s").assertIsDisplayed()
        rule.onNodeWithText("answer 1.80 s · cut").assertIsDisplayed()
        assertNothingOverlaps()
        report("chat turn, 752")
    }

    @Test
    @Config(qualifiers = "w384dp-h832dp")
    fun `on the full display the cards wait and the orb still talks`() {
        var talked = 0
        show(TurnReadouts.of(listOf(worst)), TypesetHomeActions(onTalk = { talked++ }), call = false)
        rule.onNodeWithContentDescription(COUNTER).assertIsDisplayed()
        rule.onNodeWithContentDescription("first sound: 0.48 seconds, acknowledgement").assertIsDisplayed()
        rule.onNodeWithText(RETRIED).assertIsDisplayed()
        rule.onNodeWithText("To do: Oat milk").assertDoesNotExist()
        rule.onNodeWithContentDescription("Talk to Alfred").performClick()
        assertEquals(1, talked)
    }

    @Test
    fun `with the setting off the cards hold the page as before`() {
        show(timing = null)
        rule.onNodeWithText("To do: Oat milk").assertExists()
        rule.onNodeWithContentDescription("first sound", substring = true).assertDoesNotExist()
        rule.onNodeWithTag(BAR_TAG, useUnmergedTree = true).assertDoesNotExist()
    }

    /** The counter, both flags, the bar, the answer's entry and the path, each drawn whole. */
    private fun assertTheSumStaysWhole() {
        rule.onNodeWithContentDescription(COUNTER).assertIsDisplayed().assertHeightIsAtLeast(130.dp)
        rule.onNodeWithText(RETRIED).assertIsDisplayed()
        rule.onNodeWithText("Fell back: the cloud voice's standard model").assertIsDisplayed()
        rule.onNodeWithTag(BAR_TAG, useUnmergedTree = true).assertIsDisplayed().assertHeightIsAtLeast(24.dp)
        rule.onNode(rowNamed("answer")).assertIsDisplayed().assertHeightIsAtLeast(20.dp)
        rule.onNodeWithText(PATH).assertIsDisplayed().assertHeightIsAtLeast(20.dp)
        val rows = bounds { rule.onNodeWithTag(ROWS_TAG, useUnmergedTree = true) }!!
        val path = bounds { rule.onNodeWithText(PATH) }!!
        assertTrue("the path line is cut: $path in $rows", path.bottom <= rows.bottom)
    }

    /**
     * What gave way went in order: the earlier turn before any row; the rows under thinking from the
     * last up, before any legend line; the legend's lines from the last up. Any row left out is said.
     */
    private fun assertGivesWayInOrder() {
        val under = UNDER_THINKING.map { label -> shown { rule.onNode(rowNamed(label)) } }
        // The fifth part shares its line with the answer, which never gives way.
        val legend = LEGEND.take(4).map { label -> shown { rule.onNode(rowNamed(label)) } }
        val earlier = shown { rule.onNodeWithText(EARLIER_WORDS) }
        val rowsGone = under.contains(false) || legend.contains(false)
        assertFalse("a row gave way before the earlier turn", rowsGone && earlier)
        assertEquals("rows under thinking go from the last up: $under", under.sortedDescending(), under)
        assertFalse("a legend line went before the rows under thinking", legend.contains(false) && under.contains(true))
        assertEquals("legend lines go from the last up: $legend", legend.sortedDescending(), legend)
        val said = shown { rule.onNodeWithText(LEFT_OUT) }
        assertEquals("the left-out line says so exactly when rows went", rowsGone, said)
    }

    /** No two drawn things share a pixel: the readout's lines, the bar, the chrome around them. */
    private fun assertNothingOverlaps() {
        val boxes = drawnBoxes()
        boxes.forEachIndexed { i, (a, ra) ->
            boxes.drop(i + 1).forEach { (b, rb) ->
                val allowed = setOf(a, b) == setOf(COUNTER_LABEL, FIRST_SOUND_LABEL)
                val w = minOf(ra.right, rb.right) - maxOf(ra.left, rb.left)
                val h = minOf(ra.bottom, rb.bottom) - maxOf(ra.top, rb.top)
                assertFalse("$a $ra overlaps $b $rb", !allowed && w > 0.5.dp && h > 0.5.dp)
            }
        }
    }

    private fun drawnBoxes(): List<Pair<String, DpRect>> {
        val labelled = (LEGEND + "answer").map { it to { rule.onNode(rowNamed(it)) } }
        // A detail row draws nothing in its 14 dp start indent; a pair's right row lies over its left's edge.
        val details = (UNDER_THINKING + LONG_TOOL).mapNotNull { name ->
            bounds { rule.onNode(rowNamed(name)) }?.let { name to it.copy(left = it.left + DETAIL_INDENT) }
        }
        val described = listOf(COUNTER_LABEL, FIRST_SOUND_LABEL, CALL, "Talk to Alfred").map { d ->
            d to { rule.onNode(described(d)) }
        }
        val texts = listOf(PATH, LEFT_OUT, EARLIER_WORDS, EARLIER_CUT, "Type", RETRIED)
            .plus(FLAGS).map { t -> t to { rule.onNodeWithText(t) } }
        val bar = listOf(BAR_TAG to { rule.onNodeWithTag(BAR_TAG, useUnmergedTree = true) })
        return (labelled + described + texts + bar).distinctBy { it.first }
            .mapNotNull { (name, node) -> bounds(node)?.let { name to it } } + details
    }

    /** The free space left at the foot of the timing column, printed for the report; and what gave way. */
    private fun report(case: String) {
        val rows = bounds { rule.onNodeWithTag(ROWS_TAG, useUnmergedTree = true) }!!
        val path = bounds { rule.onNodeWithText(PATH) }!!
        val earlier = bounds { rule.onNodeWithText(EARLIER_WORDS) }
        val foot = earlier?.let { it.top - EARLIER_RULE } ?: rows.bottom
        val gone = (LEGEND + UNDER_THINKING + LONG_TOOL).filter { label ->
            val exists = runCatching { rule.onNode(rowNamed(label)).assertExists() }.isSuccess
            exists && !shown { rule.onNode(rowNamed(label)) }
        }
        println(
            "TURN_TIMING_FIT $case: free ${foot - path.bottom}, rows column ${rows.bottom - rows.top}, " +
                "earlier turn ${if (earlier != null) "shown" else "gave way"}, rows gone $gone",
        )
    }

    private fun top(m: SemanticsMatcher) = rule.onNode(m).getUnclippedBoundsInRoot().top

    private fun bounds(node: () -> SemanticsNodeInteraction): DpRect? =
        if (shown(node)) node().getUnclippedBoundsInRoot() else null

    private fun shown(node: () -> SemanticsNodeInteraction): Boolean =
        runCatching { node().isDisplayed() }.getOrDefault(false)

    private fun rowNamed(label: String) = SemanticsMatcher("a row named $label") { n ->
        n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it.startsWith("$label: ") }
    }

    private fun described(d: String) = SemanticsMatcher("described as $d") { n ->
        n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it.startsWith(d) }
    }

    private companion object {
        const val FRAME_MS = 800L
        const val CALL = "Call, earpiece"
        const val COUNTER = "answer, first word heard: 3.10 seconds, from the end of your speech"
        const val COUNTER_LABEL = "answer, first word heard: "
        const val FIRST_SOUND_LABEL = "first sound: "
        const val EARLIER_CUT = "answer 1.80 s · cut"
        const val RETRIED = "Asked again: a second transcript request"
        const val PATH = "phone loop, cloud transcript, cloud voice"
        const val LEFT_OUT = "Rows left out for room: not the whole sum."
        const val EARLIER_WORDS = "first sound 0.45 s · answer 1.80 s"
        const val LONG_TOOL = "get_exercise_alternatives"
        val EARLIER_RULE = 1.dp
        val DETAIL_INDENT = 14.dp
        val FLAGS = listOf("Fell back: the cloud voice's standard model", "Fell back: the cloud voice's default voice")

        /** The five parts' legend entries, in order. */
        val LEGEND = listOf(
            "deciding you had finished", "transcript", "thinking", "voice", "sentence wait and playback",
        )

        /** The worst turn's rows under thinking, in the order they came in. */
        val UNDER_THINKING = listOf(
            "read_calendar", "model round 1, first token", "add_checklist_item", "model round 2, first token",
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
