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
 * work runs, each machine with its waiting sessions and approvals under it. Nothing else: no start,
 * no merge or deploy. Stateless; [LabScreen] wires the ViewModel and where each tap goes.
 */
@Composable
fun LabContent(
    state: LabUiState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onOpen: (LabTarget) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize().background(SoftColors.ground).testTag(ROOT_TAG)) {
        Masthead("Lab", onBack, onRefresh)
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
                needs(p.needs, onOpen)
            }
        }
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
