package com.kevin.legion.ui.lab

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.kevin.legion.backend.engine.EngineConfig
import com.kevin.legion.backend.engine.EngineHttp
import com.kevin.legion.board.BoardBackend
import com.kevin.legion.board.BoardOutcome
import com.kevin.legion.board.EngineBoardBackend
import com.kevin.legion.board.LabWords
import com.kevin.legion.claude.ClaudeLiveWatch
import com.kevin.legion.claude.ClaudeModalHolder
import com.kevin.legion.claude.ClaudeOutcome
import com.kevin.legion.claude.ClaudeSessionController
import com.kevin.legion.claude.ClaudeWording
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The Lab screen's one state (LAB-517 T2, CLAUDE.md section 8). Two sources, each read on its own
 * so one failing never blanks the other:
 * - the engine's Lab card (`GET /api/lab`, the read voice's `where` speaks): projects and GitHub.
 *   Dark with the board: off, both say so in [EngineBoardBackend.OFF]'s words.
 * - "Where work runs" through [ClaudeSessionController], the controller `claude_session` calls
 *   (ADR 0035), so it still works while the board is off. Every read goes to [live] as the header
 *   sheet's did, so the badge and the "Claude: N running" notification agree with what is drawn.
 *
 * No `init` read: [LabScreen] runs [poll] while the screen is started, and Refresh calls [refresh].
 * A running task's row opens its dialog through [holder] ([openTask]).
 */
class LabViewModel(
    application: Application,
    private val board: BoardBackend,
    private val controller: ClaudeSessionController,
    private val live: ClaudeLiveWatch,
    private val holder: ClaudeModalHolder,
    private val now: () -> Instant = Instant::now,
) : AndroidViewModel(application) {

    constructor(application: Application) : this(
        application,
        EngineBoardBackend(EngineHttp(EngineConfig(application))),
        ClaudeSessionController.forContext(application),
        ClaudeLiveWatch.get(application),
        ClaudeModalHolder.get(application),
    )

    private val _state = MutableStateFlow(LabUiState())
    val state: StateFlow<LabUiState> = _state.asStateFlow()

    private val wording = ClaudeWording(now)

    fun refresh() {
        viewModelScope.launch { load() }
    }

    /** A running task's row: its dialog opens over the Lab, already seen (the header sheet's door). */
    fun openTask(id: Int) = holder.open(id)

    /** Reads both sources, then again every [every], for as long as the caller keeps it running. */
    suspend fun poll(every: Duration = POLL) {
        while (true) {
            load()
            delay(every)
        }
    }

    private suspend fun load() {
        loadLab()
        loadClaude()
        _state.update { it.copy(loading = false) }
    }

    private suspend fun loadLab() {
        when (val out = board.lab()) {
            is BoardOutcome.Failed -> _state.update {
                it.copy(
                    readLine = null,
                    projectsNote = out.sentence,
                    projects = emptyList(),
                    githubNote = out.sentence,
                    repos = emptyList(),
                )
            }
            is BoardOutcome.Ok -> {
                val view = out.value.card?.view
                _state.update {
                    if (view == null) {
                        it.copy(
                            readLine = null,
                            projectsNote = LabUiState.NO_CARD,
                            projects = emptyList(),
                            githubNote = LabUiState.NO_CARD,
                            repos = emptyList(),
                        )
                    } else {
                        it.copy(
                            // Never sent: the freshness line IS the reason, drawn once, as the projects note.
                            readLine = view.freshness.takeIf { view.boardSent },
                            projectsNote = when {
                                !view.boardSent -> view.freshness
                                view.projects.isEmpty() -> LabWords.NOTHING_OPEN
                                else -> null
                            },
                            projects = LabRows.projects(view),
                            githubNote = view.github.note.takeIf { !view.github.configured },
                            repos = LabRows.repos(view),
                        )
                    }
                }
            }
        }
    }

    private suspend fun loadClaude() {
        when (val out = controller.overview()) {
            is ClaudeOutcome.Ok -> {
                live.seen(out.value)
                _state.update {
                    it.copy(
                        placesNote = LabWords.NO_MACHINE.takeIf { out.value.status.machines.isEmpty() },
                        places = LabRows.places(out.value, now(), wording),
                    )
                }
            }
            else -> {
                // A count nobody could confirm comes down (the watch's own rule, CLAUDE.md section 7).
                live.unreadable()
                _state.update {
                    it.copy(placesNote = ClaudeWording.failed(out, "read your Claude machines"), places = emptyList())
                }
            }
        }
    }

    companion object {
        val POLL: Duration = 30.seconds
    }
}
