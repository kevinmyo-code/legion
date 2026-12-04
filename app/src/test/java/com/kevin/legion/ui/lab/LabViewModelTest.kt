package com.kevin.legion.ui.lab

import android.app.Application
import com.kevin.legion.assistant.cards.ConversationCard
import com.kevin.legion.assistant.cards.ServerCards
import com.kevin.legion.board.BoardBackend
import com.kevin.legion.board.BoardOutcome
import com.kevin.legion.board.EngineBoardBackend
import com.kevin.legion.board.IdeaDraft
import com.kevin.legion.board.LabFixture
import com.kevin.legion.board.LabRead
import com.kevin.legion.board.LabWords
import com.kevin.legion.claude.ClaudeCodeSession
import com.kevin.legion.claude.ClaudeLivePoster
import com.kevin.legion.claude.ClaudeLiveWatch
import com.kevin.legion.claude.ClaudeModalHolder
import com.kevin.legion.claude.ClaudeModalPending
import com.kevin.legion.claude.ClaudeOutcome
import com.kevin.legion.claude.ClaudeOverview
import com.kevin.legion.claude.ClaudeSessionController
import com.kevin.legion.claude.ClaudeStatus
import com.kevin.legion.claude.ClaudeTask
import com.kevin.legion.claude.ClaudeWording
import com.kevin.legion.claude.FakeClaudeBackend
import com.kevin.legion.claude.FakeClaudeBackend.Companion.NOW
import com.kevin.legion.claude.FakeClaudeBackend.Companion.machine
import com.kevin.legion.claude.FakeClaudeBackend.Companion.task
import com.kevin.legion.claude.InMemoryClaudeModalMemory
import com.kevin.legion.ui.claudesession.ClaudeTaskRowUi
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * The Lab's ViewModel (LAB-517 T2) over fakes: the engine's Lab card and the Claude controller are
 * read on their own, so one failing never blanks the other; unreadable and empty never share a
 * sentence; what waits on him sits under its project and its machine, and his newest tasks of any
 * status, and every running one, under their machine or "No machine"; every Claude read feeds the
 * live watch; a task's row opens its dialog; poll reads both again. Made-up data only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class LabViewModelTest {
    private val claude = FakeClaudeBackend()
    private val board = FakeBoard()
    private val live = ClaudeLiveWatch(
        object : ClaudeLivePoster {
            override fun show(title: String, text: String, at: java.time.Instant) = Unit
            override fun clear() = Unit
            override fun showing() = false
        },
        now = { NOW },
    )
    private val holder = ClaudeModalHolder(InMemoryClaudeModalMemory(), now = { NOW })

    @Before
    fun main() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun reset() = Dispatchers.resetMain()

    private fun viewModel() = LabViewModel(
        RuntimeEnvironment.getApplication() as Application,
        board,
        ClaudeSessionController(claude),
        live,
        holder,
        now = { NOW },
    )

    private fun read() = viewModel().also { it.refresh() }.state.value

    private fun labCard() = ServerCards.parse(LabFixture.card) as ConversationCard.Lab

    private fun labWith(change: (com.kevin.legion.board.LabView) -> com.kevin.legion.board.LabView) =
        labCard().let { it.copy(view = change(it.view)) }

    private fun workshop() {
        claude.statusOut = ClaudeOutcome.Ok(
            ClaudeStatus(
                listOf(machine("Workshop PC", state = "busy", running = listOf(52))),
                listOf(
                    ClaudeCodeSession(
                        "workshop pc", "garden", ClaudeCodeSession.STATE_WAITING, null, NOW,
                        sessionId = "0a1b2c3d-0000-4000-8000-000000000001", name = "garden planner",
                        waitingSince = NOW.minusSeconds(12 * 60),
                    ),
                ),
            ),
        )
        claude.tasksOut = ClaudeOutcome.Ok(
            listOf(
                task(41, ClaudeTask.NEEDS_CONFIRMATION, machine = "Workshop PC", question = "Delete the old exports?")
                    .copy(createdAt = NOW.minusSeconds(30 * 60)),
                task(7, ClaudeTask.NEEDS_CONFIRMATION, machine = "Gone laptop", question = "Ship it?")
                    .copy(createdAt = NOW.minusSeconds(200 * 60)),
                task(52, ClaudeTask.RUNNING, machine = "Workshop PC", progress = "reading Downloads"),
            ),
        )
    }

    @Test
    fun `needs sit under their project and under their machine, a homeless approval under No machine`() {
        workshop()
        val s = read()
        assertEquals("The laptop's board, sent 3 minutes ago.", s.readLine)
        assertNull(s.projectsNote)
        val phone = s.projects.first()
        assertEquals("LEGION phone", phone.name)
        assertEquals("2 working, 1 testing or shipping, 1 waiting on you, 3 done today", phone.counts)
        val teapot = LabNeedUi("Pick a teapot colour", "Question, waiting 1 h", LabTarget.DECISIONS)
        assertEquals(listOf(teapot), phone.needs)
        assertEquals(LabNeedUi("And 2 more.", "", LabTarget.DECISIONS), s.projects[1].needs.last())
        val (workshop, homeless) = s.places
        assertEquals("Workshop PC", workshop.name)
        assertEquals("On, busy. 1 session, 1 task running.", workshop.line)
        assertEquals(
            listOf(
                LabNeedUi("garden planner", "Waiting on you, 12 min", LabTarget.SESSIONS),
                LabNeedUi("Claude task 41", "Waits for your yes, 30 min", LabTarget.APPROVALS),
            ),
            workshop.needs,
        )
        // Its tasks, as the header sheet drew them: the live step or the request, the status, the age.
        val asked = "find the AW4 wiring PDF in my downloads"
        assertEquals(
            listOf(
                ClaudeTaskRowUi(41, asked, "Waiting for your yes", "30 min ago"),
                ClaudeTaskRowUi(52, "reading Downloads", "Running", "just now"),
            ),
            workshop.tasks,
        )
        assertEquals(LabRows.NO_MACHINE, homeless.name)
        assertEquals(listOf(LabNeedUi("Claude task 7", "Waits for your yes, 3 h", LabTarget.APPROVALS)), homeless.needs)
        assertEquals(listOf(ClaudeTaskRowUi(7, asked, "Waiting for your yes", "3 h ago")), homeless.tasks)
        assertEquals(listOf("sample", "busy", "gone"), s.repos.map { it.name })
    }

    @Test
    fun `a task sent while the machine sleeps, a finished one and one waiting for a machine are all rows`() {
        // LAB-517 T2 review 2: the Lab drew running tasks only, so these three had no row and no tap.
        val overview = ClaudeOverview(
            ClaudeStatus(listOf(machine("Alienware", state = "offline")), emptyList()),
            listOf(
                task(62, ClaudeTask.NEEDS_MACHINE, machine = null).copy(createdAt = NOW.minusSeconds(45 * 60)),
                task(61, ClaudeTask.QUEUED),
                task(60, ClaudeTask.DONE, summary = "Found it."),
            ),
        )
        val (alienware, nowhere) = LabRows.places(overview, NOW, ClaudeWording(now = { NOW }))
        assertEquals("Off or offline. 0 sessions.", alienware.line)
        assertEquals(listOf(61 to "Queued", 60 to "Done"), alienware.tasks.map { it.taskId to it.statusText })
        assertEquals(LabRows.NO_MACHINE, nowhere.name)
        assertEquals(listOf(62 to "Pick a machine"), nowhere.tasks.map { it.taskId to it.statusText })
        // Nothing runs until he picks: it waits on him, in words, and opens where he picks one.
        val pick = LabNeedUi("Claude task 62", "Waits for you to pick a machine, 45 min", LabTarget.CLAUDE)
        assertEquals(listOf(pick), nowhere.needs)
        assertTrue(nowhere.flag)
    }

    @Test
    fun `only his newest ten tasks are rows, and No machine with no need is not flagged`() {
        val tasks = (1..12).map { task(100 - it, ClaudeTask.DONE, machine = null) }
        val overview = ClaudeOverview(ClaudeStatus(emptyList(), emptyList()), tasks)
        val nowhere = LabRows.places(overview, NOW, ClaudeWording(now = { NOW })).single()
        assertEquals((99 downTo 90).toList(), nowhere.tasks.map { it.taskId })
        assertTrue(nowhere.needs.isEmpty())
        assertEquals(false, nowhere.flag)
    }

    @Test
    fun `a running task older than the tasks read is still a row, by its number`() {
        val overview = ClaudeOverview(
            ClaudeStatus(listOf(machine("Workshop PC", running = listOf(99))), emptyList()),
            emptyList(),
        )
        val tasks = LabRows.places(overview, NOW, ClaudeWording(now = { NOW })).single().tasks
        assertEquals(listOf(ClaudeTaskRowUi(99, "Claude task 99", "Running", "time unknown")), tasks)
    }

    @Test
    fun `a task's row opens its dialog over the Lab, already seen`() {
        viewModel().openTask(52)
        assertEquals(ClaudeModalPending(52, NOW, seen = true), holder.pending.value)
    }

    @Test
    fun `every Claude read feeds the live watch, and a failed one takes its count down`() {
        workshop()
        read()
        assertEquals(1, live.summary.value?.running)
        claude.statusOut = ClaudeOutcome.Unreachable("down")
        read()
        assertNull(live.summary.value)
    }

    @Test
    fun `board off says so in the engine's words, and where work runs is still drawn`() {
        workshop()
        board.out = BoardOutcome.Failed(EngineBoardBackend.OFF)
        val s = read()
        assertEquals(EngineBoardBackend.OFF, s.projectsNote)
        assertEquals(EngineBoardBackend.OFF, s.githubNote)
        assertTrue(s.projects.isEmpty() && s.repos.isEmpty())
        assertNull(s.readLine)
        assertEquals("Workshop PC", s.places.first().name)
        assertNull(s.placesNote)
    }

    @Test
    fun `Claude unreadable says so in words, and the projects are still drawn`() {
        claude.statusOut = ClaudeOutcome.Unreachable("down")
        val s = read()
        assertEquals(
            ClaudeWording.failed(ClaudeOutcome.Unreachable("down"), "read your Claude machines"),
            s.placesNote,
        )
        assertTrue(s.places.isEmpty())
        assertEquals("LEGION phone", s.projects.first().name)
    }

    @Test
    fun `nothing open, never sent, unreadable and no machine are four different sentences`() {
        board.out = BoardOutcome.Ok(LabRead(labWith { it.copy(projects = emptyList()) }, listOf("x"), ""))
        val empty = read()
        assertEquals(LabWords.NOTHING_OPEN, empty.projectsNote)
        assertEquals(LabWords.NO_MACHINE, empty.placesNote)

        val never = "The laptop has never sent its board to the engine, so I don't know what's in flight."
        val unsent = labWith { it.copy(boardSent = false, freshness = never, projects = emptyList()) }
        board.out = BoardOutcome.Ok(LabRead(unsent, listOf(never), ""))
        val notSent = read()
        assertEquals(never, notSent.projectsNote)
        assertNull("the reason is said once, as the note", notSent.readLine)

        board.out = BoardOutcome.Failed("The engine could not be reached. Nothing was changed.")
        val unreadable = read().projectsNote
        assertEquals(4, setOf(empty.projectsNote, notSent.projectsNote, unreadable, empty.placesNote).size)
        assertNotEquals(LabWords.NOTHING_OPEN, unreadable)
    }

    @Test
    fun `GitHub not set up is the card's own sentence`() {
        val notSet = LabFixture.words.getString("github_not_set")
        val card = LabFixture.card.put(
            "github",
            org.json.JSONObject().put("state", "not_configured").put("note", notSet).put("repos", JSONArray()),
        )
        board.out = BoardOutcome.Ok(LabRead(ServerCards.parse(card) as ConversationCard.Lab, listOf("x"), ""))
        val s = read()
        assertEquals(notSet, s.githubNote)
        assertTrue(s.repos.isEmpty())
    }

    @Test
    fun `poll reads both sources, then both again after the delay`() = runTest {
        val vm = viewModel()
        val job = launch { vm.poll(30.seconds) }
        runCurrent()
        assertEquals(1, board.reads)
        assertEquals(LabWords.NO_MACHINE, vm.state.value.placesNote)
        workshop()
        advanceTimeBy(29.seconds)
        runCurrent()
        assertEquals(1, board.reads)
        advanceTimeBy(2.seconds)
        runCurrent()
        assertEquals(2, board.reads)
        assertEquals("Workshop PC", vm.state.value.places.first().name)
        job.cancel()
    }

    private inner class FakeBoard : BoardBackend {
        var reads = 0
        var out: BoardOutcome<LabRead> = BoardOutcome.Ok(LabRead(labCard(), listOf("Fresh."), "Fresh."))

        override suspend fun lab(): BoardOutcome<LabRead> {
            reads++
            return out
        }

        override suspend fun draftIdea(text: String): BoardOutcome<IdeaDraft> = error("unused")
        override suspend fun confirmIdea(id: String): BoardOutcome<String> = error("unused")
        override suspend fun dropIdea(id: String): BoardOutcome<String> = error("unused")
    }
}
