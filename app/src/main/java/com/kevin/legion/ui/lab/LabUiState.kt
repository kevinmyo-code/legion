package com.kevin.legion.ui.lab

import com.kevin.legion.board.LabView
import com.kevin.legion.board.LabWords
import com.kevin.legion.claude.ClaudeMachine
import com.kevin.legion.claude.ClaudeOverview
import com.kevin.legion.claude.ClaudeTask
import com.kevin.legion.claude.ClaudeWording
import com.kevin.legion.claude.LaptopHealthWording
import com.kevin.legion.ui.claudesession.ClaudeQuickRows
import com.kevin.legion.ui.claudesession.ClaudeTaskRowUi
import com.kevin.legion.ui.controlroom.ControlRoomRows
import java.time.Duration
import java.time.Instant

/** Where a Lab row's tap goes: a control room tab, or the Claude session screen. */
enum class LabTarget { BOARD, DECISIONS, SESSIONS, APPROVALS, CLAUDE }

/** One thing waiting on him: what it is ([title]), how long in words ([detail]), and where it opens. */
data class LabNeedUi(val title: String, val detail: String, val target: LabTarget)

/** A board project: its name, the board's counts in words, and its questions under it. */
data class LabProjectUi(val name: String, val counts: String, val flag: Boolean, val needs: List<LabNeedUi>)

/**
 * One of his Claude machines (or "No machine"), its line in words, what waits on him there, and
 * its tasks ([tasks], each opening the task dialog): his newest of any status but approval and
 * pick-machine ones (those are needs), as the header sheet
 * listed them, and every task it runs (LAB-517 T2 review 2).
 */
data class LabPlaceUi(
    val name: String,
    val line: String,
    val flag: Boolean,
    val needs: List<LabNeedUi>,
    val tasks: List<ClaudeTaskRowUi> = emptyList(),
)

/** One repo's counts in words, or why nothing was read. Not a link: nothing behind it yet. */
data class LabRepoUi(val name: String, val line: String)

/**
 * What a Lab tap does, as the control room's [com.kevin.legion.ui.controlroom.ControlRoomActions]:
 * [onOpen] a control room tab or the Claude session screen, [onOpenTask] a task's dialog.
 */
data class LabActions(
    val onBack: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onOpen: (LabTarget) -> Unit = {},
    val onOpenTask: (Int) -> Unit = {},
)

/**
 * Everything the Lab screen draws, as one value (CLAUDE.md section 8). Each note is a reason in
 * words drawn in place of its list, so unreadable is never drawn as empty (CLAUDE.md section 1).
 */
data class LabUiState(
    val loading: Boolean = true,
    /** The board's freshness line, or "Reading the lab." before the first read; null when unread. */
    val readLine: String? = READING,
    /** Why there is no project to show: switched off, unreachable, never sent, or nothing open. */
    val projectsNote: String? = null,
    val projects: List<LabProjectUi> = emptyList(),
    /** GitHub not set up, or the lab unreadable, in words. */
    val githubNote: String? = null,
    val repos: List<LabRepoUi> = emptyList(),
    /** His Claude machines unreadable, or none connected yet, in words. */
    val placesNote: String? = null,
    val places: List<LabPlaceUi> = emptyList(),
) {
    companion object {
        const val READING = "Reading the lab."

        /** `GET /api/lab` answered but carried no card the phone could read. */
        const val NO_CARD = "The engine sent no lab to show."
    }
}

/** Pure mappings from the engine's Lab card and the Claude overview; every word is code-made or quoted data. */
object LabRows {

    fun projects(view: LabView): List<LabProjectUi> = view.projects.map { p ->
        val needs = p.needs.map { LabNeedUi(it.title, LabWords.need(it), LabTarget.DECISIONS) }
        val more = if (p.more > 0) listOf(LabNeedUi("And ${p.more} more.", "", LabTarget.DECISIONS)) else emptyList()
        LabProjectUi(p.name, LabWords.counts(p), flag = p.needs.isNotEmpty(), needs = needs + more)
    }

    fun repos(view: LabView): List<LabRepoUi> =
        view.github.repos.map { LabRepoUi(it.repo.substringAfter('/'), LabWords.repo(it)) } +
            if (view.github.more > 0) listOf(LabRepoUi("And ${view.github.more} more.", "")) else emptyList()

    /**
     * His machines in the engine's order, each with its waiting sessions ([ControlRoomRows.sessions],
     * the control room's own rows), its Claude tasks waiting for his yes ([ControlRoomRows.taskCards])
     * and its tasks waiting for him to pick a machine, matched by machine name ignoring case, then its
     * task rows ([taskRows]). Any of those on no machine of his (a queued or unaddressed task has none)
     * goes under "No machine" ([noMachine]). The header sheet's job, kept here (LAB-517 T2 review 2).
     */
    fun places(overview: ClaudeOverview, now: Instant, wording: ClaudeWording): List<LabPlaceUi> {
        // ControlRoomRows.sessions maps the overview's sessions one to one, in order: the raw row
        // carries when the wait began, the UI row the name the control room shows.
        val waiting = overview.status.sessions.zip(ControlRoomRows.sessions(overview, now))
            .filter { (_, ui) -> ui.waiting }
            .map { (raw, ui) ->
                // As the engine: the wait's start, else when the session was last seen.
                val since = raw.waitingSince ?: raw.lastSeenAt
                ui.machine to LabNeedUi(ui.name, need(LabWords.SESSION, since, now), LabTarget.SESSIONS)
            }
        val byId = overview.tasks.associateBy { it.id }
        val asks = ControlRoomRows.taskCards(overview).map { card ->
            val words = need(LabWords.APPROVAL, byId[card.id]?.createdAt, now)
            card.machine to LabNeedUi("Claude task ${card.id}", words, LabTarget.APPROVALS)
        }
        // Nothing runs until he picks one, so it waits on him; picked on the Claude session screen.
        val unplaced = overview.tasks.filter { it.status == ClaudeTask.NEEDS_MACHINE }.map { t ->
            val words = need(LabWords.PICK_MACHINE, t.createdAt, now)
            t.machine to LabNeedUi("Claude task ${t.id}", words, LabTarget.CLAUDE)
        }
        // A task that waits on him is drawn once, as the need above; not again as a plain row.
        val needIds = ControlRoomRows.taskCards(overview).map { it.id }.toSet() +
            overview.tasks.filter { it.status == ClaudeTask.NEEDS_MACHINE }.map { it.id }
        val newest = overview.tasks.take(TASKS_SHOWN).filterNot { it.id in needIds }
        val machines = overview.status.machines.map { m ->
            val mine = { name: String? -> name.equals(m.name, ignoreCase = true) }
            val sessions = overview.status.sessions.count { mine(it.machine) }
            val health = LaptopHealthWording.summary(m, wording)?.removePrefix("${m.name}: ")
                ?.replaceFirstChar(Char::uppercase)
            val line = listOfNotNull(LabWords.place(m.state, sessions, m.running.size), health?.let { "$it." })
            val needs = (waiting + asks + unplaced).filter { mine(it.first) }.map { it.second }
            val tasks = taskRows(newest.filter { mine(it.machine) }, m, byId, wording)
            LabPlaceUi(m.name, line.joinToString(" "), flag = needs.isNotEmpty(), needs = needs, tasks = tasks)
        }
        val known = overview.status.machines.map { it.name.lowercase() }.toSet()
        val homeless = (asks + unplaced).filter { it.first?.lowercase() !in known }.map { it.second }
        val loose = newest.filter { it.machine?.lowercase() !in known }.map { ClaudeQuickRows.taskRow(it, wording) }
        return machines + listOfNotNull(noMachine(homeless, loose))
    }

    /** "No machine": what waits on him and the tasks with no machine of his; null when there is neither. */
    private fun noMachine(needs: List<LabNeedUi>, tasks: List<ClaudeTaskRowUi>): LabPlaceUi? =
        if (needs.isEmpty() && tasks.isEmpty()) {
            null
        } else {
            val line = LabWords.place(LabWords.NO_MACHINE_STATE, 0, 0)
            LabPlaceUi(NO_MACHINE, line, flag = needs.isNotEmpty(), needs = needs, tasks = tasks)
        }

    /**
     * A machine's task rows: its tasks among his newest [TASKS_SHOWN] of any status but approval and
     * pick-machine ones (needs), newest first, as
     * the header sheet drew them ([ClaudeQuickRows.taskRow]); then each task it runs that is not among
     * those ([com.kevin.legion.claude.ClaudeMachine.running]), so "1 task running" never sits over no row.
     */
    private fun taskRows(
        newest: List<ClaudeTask>,
        m: ClaudeMachine,
        byId: Map<Int, ClaudeTask>,
        wording: ClaudeWording,
    ): List<ClaudeTaskRowUi> {
        val shown = newest.map { it.id }.toSet()
        val older = m.running.filterNot { it in shown }.map { id -> taskRow(id, byId[id], m.progress[id], wording) }
        return newest.map { ClaudeQuickRows.taskRow(it, wording) } + older
    }

    /** The task's own row, or for one not among the tasks read, its number and the machine's live step. */
    private fun taskRow(id: Int, task: ClaudeTask?, step: String?, wording: ClaudeWording): ClaudeTaskRowUi =
        task?.let { ClaudeQuickRows.taskRow(it, wording) }
            ?: ClaudeTaskRowUi(id, step?.ifBlank { null } ?: "Claude task $id", RUNNING, wording.age(null))

    /** No start known: no age said ([LabWords.need]). */
    private fun need(kind: String, since: Instant?, now: Instant): String =
        LabWords.need(kind, since?.let { Duration.between(it, now).toMinutes().coerceAtLeast(0) })

    /** The engine's own name for approvals with no machine of his (`server/board/lab.py`). */
    const val NO_MACHINE = "No machine"

    /**
     * The header sheet's count: his newest tasks, each a row except approval and pick-machine ones
     * (needs) (LAB-517 T2 review 2).
     */
    const val TASKS_SHOWN = 10

    /** A running task not among the tasks read: the machine's own word for it ([LabWords.place]). */
    private const val RUNNING = "Running"
}
