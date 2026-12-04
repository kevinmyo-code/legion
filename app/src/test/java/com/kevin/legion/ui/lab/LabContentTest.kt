package com.kevin.legion.ui.lab

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import com.kevin.legion.claude.ClaudeOverview
import com.kevin.legion.claude.ClaudeStatus
import com.kevin.legion.claude.ClaudeTask
import com.kevin.legion.claude.ClaudeWording
import com.kevin.legion.claude.FakeClaudeBackend.Companion.NOW
import com.kevin.legion.claude.FakeClaudeBackend.Companion.machine
import com.kevin.legion.claude.FakeClaudeBackend.Companion.task
import com.kevin.legion.ui.claudesession.ClaudeTaskRowUi
import com.kevin.legion.ui.theme.soft.SoftTheme
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * The Lab screen (LAB-517 T2), stateless over a made-up state: each row opens where its thing is
 * done (a project the board, a question the decisions, a machine the Claude screen, a task of any
 * status its dialog, a waiting session or an approval its control room tab), a repo row opens nothing,
 * "Open Claude sessions" is there with no machine and after a failed read, and every note is drawn
 * in words. Made-up data only.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LabContentTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val state = LabUiState(
        loading = false,
        readLine = "The laptop's board, sent 3 minutes ago.",
        projects = listOf(
            LabProjectUi(
                "LEGION phone", "2 working", flag = true,
                needs = listOf(LabNeedUi("Pick a teapot colour", "Question, waiting 1 h", LabTarget.DECISIONS)),
            ),
        ),
        repos = listOf(LabRepoUi("sample", "The latest builds passed. 2 open pull requests, 1 open issue.")),
        places = listOf(
            LabPlaceUi(
                "Workshop PC", "On, busy. 1 session.", flag = true,
                needs = listOf(
                    LabNeedUi("garden planner", "Waiting on you, 12 min", LabTarget.SESSIONS),
                    LabNeedUi("Claude task 41", "Waits for your yes, 30 min", LabTarget.APPROVALS),
                ),
                tasks = listOf(ClaudeTaskRowUi(52, "reading Downloads", "Running", "just now")),
            ),
        ),
    )

    private val tasksOpened = mutableListOf<Int>()

    private fun show(s: LabUiState, opened: MutableList<LabTarget> = mutableListOf()): MutableList<LabTarget> {
        val actions = LabActions(onOpen = { opened += it }, onOpenTask = { tasksOpened += it })
        rule.setContent { SoftTheme { LabContent(s, actions) } }
        return opened
    }

    private fun tap(text: String) {
        rule.onNode(hasScrollAction()).performScrollToNode(hasText(text))
        rule.onNodeWithText(text).performClick()
    }

    @Test
    fun `each row opens its own place, in the order tapped`() {
        val opened = show(state)
        listOf("LEGION phone", "Pick a teapot colour", "Workshop PC", "garden planner", "Claude task 41").forEach(::tap)
        assertEquals(
            listOf(LabTarget.BOARD, LabTarget.DECISIONS, LabTarget.CLAUDE, LabTarget.SESSIONS, LabTarget.APPROVALS),
            opened,
        )
    }

    @Test
    fun `a running task sits under its machine and opens its own dialog, as the sheet's row did`() {
        val opened = show(state)
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("reading Downloads"))
        rule.onNodeWithText("Running, just now").assertExists()
        tap("reading Downloads")
        assertEquals(listOf(52), tasksOpened)
        assertEquals(emptyList<LabTarget>(), opened)
    }

    @Test
    fun `his newest tasks of any status are rows under their machine, and a Done row opens its dialog`() {
        // The header sheet's rows, kept in the Lab (the sheet's test before LAB-517 T2; T2 review 2).
        val overview = ClaudeOverview(
            ClaudeStatus(listOf(machine("Alienware", state = "busy", running = listOf(41))), emptyList()),
            listOf(
                task(41, ClaudeTask.RUNNING, progress = "reading Gmail"),
                task(40, ClaudeTask.DONE, request = "find the AW4 wiring PDF"),
            ),
        )
        val places = LabRows.places(overview, NOW, ClaudeWording(now = { NOW }, zone = { ZoneOffset.UTC }))
        val opened = show(LabUiState(loading = false, places = places))
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("reading Gmail"))
        rule.onNodeWithText("Running, just now").assertExists()
        rule.onNodeWithText("find the AW4 wiring PDF").assertExists()
        tap("Done, just now")
        assertEquals(listOf(40), tasksOpened)
        assertEquals(emptyList<LabTarget>(), opened)
    }

    @Test
    fun `Open Claude sessions is there with no machine and after a failed read`() {
        val noMachine = LabUiState(loading = false, placesNote = "No laptop has connected to Claude yet.")
        val failed = noMachine.copy(placesNote = "The engine could not be reached. Nothing was read.")
        var shown by mutableStateOf(noMachine)
        val opened = mutableListOf<LabTarget>()
        rule.setContent { SoftTheme { LabContent(shown, LabActions(onOpen = { opened += it })) } }
        tap(OPEN_CLAUDE)
        shown = failed
        rule.onNodeWithText("The engine could not be reached. Nothing was read.").assertExists()
        tap(OPEN_CLAUDE)
        assertEquals(listOf(LabTarget.CLAUDE, LabTarget.CLAUDE), opened)
    }

    @Test
    fun `a repo row has no click action and opens nothing`() {
        val opened = show(state)
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("sample"))
        rule.onNodeWithText("sample").assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
        assertEquals(emptyList<LabTarget>(), opened)
    }

    @Test
    fun `the masthead, the read line and each note are drawn in words`() {
        show(
            LabUiState(
                loading = false,
                readLine = null,
                projectsNote = "The factory board is switched off on the engine, so I can't read it or add to it.",
                githubNote = "GitHub is not set up on this engine, so builds and pull requests are not known.",
                placesNote = "No laptop has connected to Claude yet.",
            ),
        )
        rule.onNodeWithText("Lab").assertExists()
        rule.onNodeWithContentDescription("Back").assertExists()
        rule.onNodeWithContentDescription("Refresh").assertExists()
        rule.onNodeWithText("The factory board is switched off on the engine, so I can't read it or add to it.")
            .assertExists()
        rule.onNodeWithText("GitHub is not set up on this engine, so builds and pull requests are not known.")
            .assertExists()
        rule.onNodeWithText("No laptop has connected to Claude yet.").assertExists()
    }

    @Test
    fun `before the first read it says it is reading`() {
        show(LabUiState())
        rule.onNodeWithText(LabUiState.READING).assertExists()
    }
}
