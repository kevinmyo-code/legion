package com.kevin.legion.ui.assistant

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.kevin.legion.ai.CompanionProfile
import com.kevin.legion.claude.ClaudeSessionController
import com.kevin.legion.claude.ProblemReport
import com.kevin.legion.service.AriaForegroundService
import com.kevin.legion.service.AssistantChatStore
import com.kevin.legion.service.ChatEntry
import com.kevin.legion.service.cascade.TurnTimingReadout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * What the assistant strip's typed box and reply panel draw. One value, collected with
 * `collectAsStateWithLifecycle` (CLAUDE.md sec 8).
 */
data class AssistantChatUiState(
    /** The active companion's name, from the profile. Never a literal in copy (CLAUDE.md sec 1). */
    val companionName: String,
    val entries: List<ChatEntry>,
    /** A typed reply still arriving (text so far, possibly empty), or null. */
    val pendingReply: String?,
    /** The turn-timing readout; null while "Show turn timing" is off, so the page draws as it always has. */
    val timing: TurnTimingUi? = null,
) {
    val hasConversation: Boolean get() = entries.isNotEmpty() || pendingReply != null
}

/**
 * The assistant strip's ViewModel (`AndroidViewModel`, no Hilt - same as
 * [com.kevin.legion.ui.money.MoneyMonthViewModel]). It only reads the process-global
 * [AssistantChatStore] the foreground service's controller writes, and sends the same start-intents
 * push-to-talk does: the controller is service-owned and this never binds or constructs one
 * (see [AssistantStrip]).
 */
class AssistantChatViewModel(application: Application) : AndroidViewModel(application) {
    /** Test seam: production reads the engine-backed controller. */
    internal var reportController: (Application) -> ClaudeSessionController = ClaudeSessionController::forContext

    private val companionName = MutableStateFlow(readCompanionName())

    init {
        // Live, not on resume: the Companions screen switches the companion while this strip's
        // ViewModel is alive, and the placeholder and speaker label must follow at once.
        viewModelScope.launch {
            CompanionProfile.nameFlow(application).collect { companionName.value = it.trim().ifBlank { FALLBACK_NAME } }
        }
    }

    private val timingOn = TurnTimingReadout.showing(application)

    val state: StateFlow<AssistantChatUiState> = combine(
        companionName, AssistantChatStore.transcript, timingOn, TurnTimingReadout.feed.turns,
    ) { name, t, on, turns ->
        AssistantChatUiState(name, t.entries, t.pendingTypedReply, timing = if (on) TurnReadouts.of(turns) else null)
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        // The store's current value, not empty: ChatPanelState's first observation is its baseline,
        // and an empty first value would make an old conversation look like a reply that just arrived.
        AssistantChatStore.transcript.value.let {
            AssistantChatUiState(
                companionName.value, it.entries, it.pendingTypedReply,
                timing = if (timingOn.value) TurnReadouts.of(TurnTimingReadout.feed.turns.value) else null,
            )
        },
    )

    /** The companion can change in Settings while this ViewModel lives; re-read on ON_RESUME. */
    fun refreshCompanionName() {
        companionName.value = readCompanionName()
    }

    fun send(text: String) {
        val app = getApplication<Application>()
        app.startService(
            Intent(app, AriaForegroundService::class.java)
                .setAction(AriaForegroundService.ACTION_TYPE)
                .putExtra(AriaForegroundService.EXTRA_TYPED_TEXT, text),
        )
    }

    fun newConversation() {
        val app = getApplication<Application>()
        app.startService(
            Intent(app, AriaForegroundService::class.java).setAction(AriaForegroundService.ACTION_NEW_CHAT),
        )
        // Immediate, rather than waiting on the service round trip.
        AssistantChatStore.clear()
    }

    /**
     * The button door of "report a problem": the same controller the `report` voice action calls
     * (ADR 0035). The outcome lands in the panel as a line in words, filed or not; nothing says
     * "reported" before the engine took it.
     */
    fun reportProblem(reply: ProblemReport.ReplyRef, note: String) {
        val app = getApplication<Application>()
        viewModelScope.launch {
            val out = reportController(app).reportProblem(note, ProblemReport.SOURCE_BUTTON, reply)
            AssistantChatStore.update { it.add(ChatEntry.Kind.SYSTEM, out.sentence) }
        }
    }

    private fun readCompanionName(): String =
        CompanionProfile.name(getApplication()).trim().ifBlank { FALLBACK_NAME }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L

        /** Only when a profile has no name at all; a generic noun, not a persona name. */
        const val FALLBACK_NAME = "the assistant"
    }
}
