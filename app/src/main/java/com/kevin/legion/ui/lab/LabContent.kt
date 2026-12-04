package com.kevin.legion.ui.lab

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.kevin.legion.ui.claudesession.ClaudeTaskRowUi
import com.kevin.legion.ui.controlroom.Masthead
import com.kevin.legion.ui.controlroom.Ruled
import com.kevin.legion.ui.controlroom.gutter
import com.kevin.legion.ui.controlroom.head
import com.kevin.legion.ui.controlroom.note
import com.kevin.legion.ui.theme.soft.SoftColors
import com.kevin.legion.ui.theme.soft.TypesetType

/**
 * The Lab (LAB-517 T2), Typeset with the control room's parts: the masthead and when the board was
 * read; Projects, each with its questions indented under it; GitHub, rows that open nothing; Where
 * work runs, each machine (and "No machine") with its tasks, his newest of any status and every one
 * running (each opens the task dialog, as the header sheet's rows did), and what waits on him there
 * under it (sessions, approvals, a task waiting for a machine), then "Open Claude sessions", drawn
 * whatever the read said so the Claude session screen is one tap away even with no machine or a
 * failed read. Nothing else: no start, no merge or deploy. Stateless; [LabScreen] wires the
 * ViewModel and where each tap goes.
 */
@Composable
fun LabContent(state: LabUiState, actions: LabActions, modifier: Modifier = Modifier) {
    val onOpen = actions.onOpen
    Column(modifier.fillMaxSize().background(SoftColors.ground).testTag(ROOT_TAG)) {
        Masthead("Lab", actions.onBack, actions.onRefresh)
        state.readLine?.let {
            val at = gutter.padding(vertical = 8.dp)
            Text(it, style = TypesetType.smallItalic, color = SoftColors.text2, modifier = at)
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            head("Projects")
            state.projectsNote?.let { note(it) }
            state.projects.forEach { p ->
                item { Ruled(p.name, p.counts, flag = p.flag, onClick = { onOpen(LabTarget.BOARD) }) }
                needs(p.needs, onOpen)
            }
            head("GitHub")
            state.githubNote?.let { note(it) }
            state.repos.forEach { r -> item { Ruled(r.name, r.line) } }
            head("Where work runs")
            state.placesNote?.let { note(it) }
            state.places.forEach { p ->
                item { Ruled(p.name, p.line, flag = p.flag, onClick = { onOpen(LabTarget.CLAUDE) }) }
                // What waits on him first, then the task rows: he should not scroll past ten rows to it.
                needs(p.needs, onOpen)
                tasks(p.tasks, actions.onOpenTask)
            }
            item { Ruled(OPEN_CLAUDE, onClick = { onOpen(LabTarget.CLAUDE) }) }
        }
    }
}

/** His tasks, indented under their machine; each opens its task dialog. */
private fun LazyListScope.tasks(tasks: List<ClaudeTaskRowUi>, onOpenTask: (Int) -> Unit) {
    tasks.forEach { t ->
        val detail = "${t.statusText}, ${t.age}"
        item { Box(Modifier.padding(start = INDENT)) { Ruled(t.doing, detail, onClick = { onOpenTask(t.taskId) }) } }
    }
}

/** What waits on him, indented under the row it belongs to; each opens where it is answered. */
private fun LazyListScope.needs(needs: List<LabNeedUi>, onOpen: (LabTarget) -> Unit) {
    needs.forEach { n ->
        item { Box(Modifier.padding(start = INDENT)) { Ruled(n.title, n.detail, onClick = { onOpen(n.target) }) } }
    }
}

private val INDENT = 16.dp

internal const val ROOT_TAG = "lab"

/** The header sheet's link to the Claude session screen, kept in the Lab (LAB-517 T2 review). */
internal const val OPEN_CLAUDE = "Open Claude sessions"
