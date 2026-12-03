package com.kevin.legion.ui.lab

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.kevin.legion.ui.controlroom.ControlTab
import com.kevin.legion.ui.theme.soft.SoftTheme

/**
 * The Lab route (`LegionRoute.LAB`, LAB-517 T2), behind the header's terminal icon: per project
 * what is moving and what waits on him, GitHub's counts, and where work runs. The hands path for
 * the voice `where` (ADR 0035). Read only: every tap opens the screen where the thing is done, a
 * control room tab ([onOpenControlRoom]), the Claude session screen ([onOpenClaude]), or a running
 * task's dialog over the Lab ([LabViewModel.openTask]). It reads again every [LabViewModel.POLL]
 * while it is started, and stops when it is not.
 */
@Composable
fun LabScreen(onBack: () -> Unit, onOpenControlRoom: (ControlTab) -> Unit, onOpenClaude: () -> Unit) {
    val viewModel: LabViewModel = viewModel()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(viewModel, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.poll() }
    }
    SoftTheme {
        LabContent(
            state = state,
            actions = LabActions(
                onBack = onBack,
                onRefresh = viewModel::refresh,
                onOpen = { target ->
                    when (target) {
                        LabTarget.BOARD -> onOpenControlRoom(ControlTab.BOARD)
                        LabTarget.DECISIONS -> onOpenControlRoom(ControlTab.DECISIONS)
                        LabTarget.SESSIONS -> onOpenControlRoom(ControlTab.SESSIONS)
                        LabTarget.APPROVALS -> onOpenControlRoom(ControlTab.APPROVALS)
                        LabTarget.CLAUDE -> onOpenClaude()
                    }
                },
                onOpenTask = viewModel::openTask,
            ),
        )
    }
}
