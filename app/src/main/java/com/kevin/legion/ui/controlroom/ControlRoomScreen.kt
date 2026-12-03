package com.kevin.legion.ui.controlroom

import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.kevin.legion.ui.theme.soft.SoftTheme

/**
 * The control room route (`LegionRoute.CONTROL_ROOM`, control room C1-C4): Claude sessions, the
 * one approvals queue, the factory board with the whole backlog, and the board's questions. The
 * hands path for the voice `needs` action and for every message card (ADR 0035). Reached from
 * Controls ("Claude sessions") and the home line. Tasks and workflows stay on the Claude session
 * screen ([onOpenTasks]). The Lab opens it on the tab a tapped row belongs to ([initialTab],
 * LAB-517 T2); null keeps the tab it was on.
 *
 * The tab is applied once per navigation: [onInitialTab] tells the caller it was, and the caller
 * clears it. Kept, it was applied again each time this screen came back into composition (Back
 * from the Claude session screen undid his own tab pick), and a later link to the control room
 * opened on the Lab's old tab (LAB-517 T2 review).
 */
@Composable
fun ControlRoomScreen(
    onBack: () -> Unit,
    onOpenTasks: () -> Unit,
    initialTab: ControlTab? = null,
    onInitialTab: () -> Unit = {},
) {
    val viewModel: ControlRoomViewModel = viewModel()
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(initialTab) {
        initialTab?.let {
            viewModel.pick(it)
            onInitialTab()
        }
    }
    val activity = LocalContext.current as? Activity
    val confirmer = remember(activity) {
        activity?.let(::BiometricActionConfirmer)
            ?: ActionConfirmer { _, _, refused -> refused(BiometricActionConfirmer.CANCELLED) }
    }
    SoftTheme {
        ControlRoomContent(
            state = state,
            actions = ControlRoomActions(
                onBack = onBack,
                onRefresh = viewModel::refresh,
                onTab = viewModel::pick,
                onSummary = viewModel::summarise,
                onOpenTasks = onOpenTasks,
                onYes = { card -> viewModel.yes(card, confirmer) },
                onAllow = { card -> viewModel.allow(card, confirmer) },
                onDecline = viewModel::decline,
                onAnswer = viewModel::answer,
                onType = viewModel::type,
                onVote = viewModel::vote,
            ),
        )
    }
}
