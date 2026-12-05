package com.kevin.legion.ui.typeset

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kevin.legion.MidnightApplication
import com.kevin.legion.assistant.cards.ConversationCards
import com.kevin.legion.clock.AlarmMath
import com.kevin.legion.clock.ClockGraph
import com.kevin.legion.dumb.FeedOffRule
import com.kevin.legion.finance.NetCashFloor
import com.kevin.legion.finance.NetCashText
import com.kevin.legion.quiet.QuietMode
import com.kevin.legion.service.Phase
import com.kevin.legion.ui.assistant.CardDestination
import com.kevin.legion.ui.assistant.ChatPanelSheet
import com.kevin.legion.ui.assistant.rememberAssistantVoice
import com.kevin.legion.ui.common.startPhoneSettings
import com.kevin.legion.ui.dumb.FeedOffGatePanel
import com.kevin.legion.ui.home.DockSlotUi
import com.kevin.legion.ui.home.HomeCalendarUiState
import com.kevin.legion.ui.home.HomeMoneyUiState
import com.kevin.legion.ui.home.rememberClaudeWatchLine
import com.kevin.legion.ui.theme.soft.LocalTypesetEdition
import com.kevin.legion.ui.theme.soft.LocalTypesetEditionToggle
import com.kevin.legion.ui.theme.soft.SoftColors
import com.kevin.legion.ui.theme.soft.SoftTheme
import com.kevin.legion.ui.theme.soft.TypesetEdition
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * The Typeset front page, stateful (ADR 0081): HOME's own view-model state in, the glance and the
 * conversation out. Owns nothing the shell already owns: the clock string is the shell's ticker, the
 * dock slots and their launcher are `HomeScreen`'s, the voice truth is [rememberAssistantVoice]
 * (shared with the strip, which the shell hides on this route). The Controls panel is an overlay
 * here, not a route, so the gate's text field stays above the keyboard.
 */
@Composable
@Suppress("LongParameterList", "LongMethod") // one host: HOME's state and the shell's hand-offs, nothing invented here
fun TypesetHomeHost(
    calendar: HomeCalendarUiState,
    money: HomeMoneyUiState,
    /** The shell's clock, "HH:mm". */
    clock: String,
    dockSlots: List<DockSlotUi>,
    onLaunchSlot: (DockSlotUi) -> Unit,
    nav: TypesetHomeNav,
    /** The old dock's long-press: unpin, and move by -1 or +1. */
    onUnpinSlot: (DockSlotUi) -> Unit = {},
    onMoveSlot: (DockSlotUi, Int) -> Unit = { _, _ -> },
    /** The app groups row (Banking, Music, ...), stateful, from HOME. */
    groups: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current
    val voice = rememberAssistantVoice(nav.onOpenSettings)
    val cards by ConversationCards.state.collectAsStateWithLifecycle()
    val edition = LocalTypesetEdition.current
    val toggleEdition = LocalTypesetEditionToggle.current
    var controlsOpen by remember { mutableStateOf(false) }
    val controls = rememberControls(nav, onClose = { controlsOpen = false })

    val floor by NetCashFloor.flow(context).collectAsStateWithLifecycle()
    val now = remember(clock) { runCatching { LocalTime.parse(clock) }.getOrDefault(LocalTime.now()) }
    val glance = TypesetGlance(
        dateline = calendar.today.format(DATELINE),
        time = clock,
        // Today's rows, never the day being browsed: `dayRows` follows the drill-down's selection.
        next = TypesetHomeDerive.next(calendar.todayRows, now),
        due = TypesetHomeDerive.due(calendar.dueToday, calendar.dueNote),
        left = TypesetHomeDerive.left(money.budgets, money.today.month.getDisplayName(TextStyle.FULL, Locale.US)),
        // Re-said each minute with the shell's clock, so "today" and "over a day old" stay true.
        cash = NetCashText.model(money.netCash, floor, Instant.now(), ZoneId.systemDefault()),
    )
    val status = if (voice.enabled) voice.state.label else "Assistant off, tap to set it up"
    val onTalk = if (voice.enabled) voice.talk else nav.onOpenSettings
    val call = rememberCallButton(voice.phase)
    val slotOf: (TypesetDockTile) -> DockSlotUi? = { tile -> dockSlots.firstOrNull { slotTile(it) == tile } }
    val actions = TypesetHomeActions(
        onHome = voice.typedChat.onNewConversation,
        onControls = { controlsOpen = true },
        onToggleEdition = toggleEdition,
        onOpenClock = nav.onOpenClock,
        onOpenToday = nav.onOpenToday,
        onOpenMoney = nav.onOpenMoney,
        onOpenCar = nav.onOpenCar,
        onOpenField = nav.onOpenField,
        onBreathe = { BreathActivity.start(context) },
        onTalk = onTalk,
        onType = voice.panel::show,
        onCall = if (voice.enabled) voice.call else nav.onOpenSettings,
        onDismissCard = ConversationCards::dismiss,
        onCloseCard = ConversationCards::close,
        // Opening the screen behind a card puts the cards away first, so the glance is what is
        // left when he comes back to the front page.
        onOpenCard = { where ->
            ConversationCards.dismiss()
            when (where) {
                CardDestination.TODAY -> nav.onOpenToday()
                CardDestination.MONEY -> nav.onOpenMoney()
                CardDestination.CAR -> nav.onOpenCar()
                CardDestination.LISTS -> nav.onOpenLists()
                else -> nav.onOpenRoute(com.kevin.legion.ui.assistant.cardRoute(where))
            }
        },
        onOpenApp = { tile -> slotOf(tile)?.let(onLaunchSlot) },
        onAllApps = nav.onOpenApps,
        onMore = nav.onOpenMore,
        onOpenGames = nav.onOpenGames,
        onOpenBooks = nav.onOpenBooks,
        onOpenLists = nav.onOpenLists,
        onOpenIdeas = nav.onOpenIdeas,
        onOpenTodos = nav.onOpenTodos,
        onBrief = nav.onBrief,
        onOpenMedia = nav.onOpenMedia,
        onUnpin = { tile -> slotOf(tile)?.let(onUnpinSlot) },
        onMoveLeft = { tile -> slotOf(tile)?.let { onMoveSlot(it, -1) } },
        onMoveRight = { tile -> slotOf(tile)?.let { onMoveSlot(it, 1) } },
    )
    // SoftTheme here, not only in the tests: without it SoftColors fell back to the soft-dark palette
    // and the page drew black in light mode (Kevin, 2026-11-10).
    TypesetPage {
        TypesetHomeContent(
            glance = glance,
            phase = orbPhase(voice.phase, voice.enabled),
            status = status,
            night = edition == TypesetEdition.NIGHT,
            cards = cards.visible,
            cardSerial = cards.serial,
            actions = actions,
            dock = dockSlots.map(::slotTile),
            groups = groups,
            caption = voice.state.subtitle.takeIf { voice.enabled },
            call = call,
            // The readout takes the page only while a conversation is open; between conversations the
            // front page is the glance as always.
            timing = voice.timing.takeIf { voice.enabled && voice.phase != Phase.IDLE },
        )
        if (controlsOpen) ControlsOverlay(controls, onClose = { controlsOpen = false })
        if (voice.panel.open) ChatPanelSheet(voice.typedChat, onTalk = onTalk, onClose = voice.panel::hide)
    }
}

/**
 * The Typeset page frame: the edition's palette ([SoftTheme]), its ground, and ink as the content
 * colour, so a bare `Text` reads ink on paper by day and cream on warm black by night.
 */
@Composable
fun TypesetPage(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    SoftTheme {
        CompositionLocalProvider(LocalContentColor provides SoftColors.text) {
            Box(modifier.fillMaxSize().background(SoftColors.ground)) { content() }
        }
    }
}

/** The orb's phase from the controller's. CONNECTING reads as thinking: nothing to hear yet. */
internal fun orbPhase(phase: Phase, enabled: Boolean): OrbPhase = when {
    !enabled -> OrbPhase.IDLE
    phase == Phase.LISTENING -> OrbPhase.LISTENING
    phase == Phase.THINKING || phase == Phase.CONNECTING -> OrbPhase.THINKING
    phase == Phase.SPEAKING -> OrbPhase.SPEAKING
    else -> OrbPhase.IDLE
}

/** A dock pin as a monogram tile: the label's first two letters, as the prototype's "Wa", "Gm". */
internal fun slotTile(slot: DockSlotUi): TypesetDockTile {
    val letters = slot.label.filter { it.isLetterOrDigit() }
    val monogram = letters.take(2).lowercase().replaceFirstChar { it.uppercase() }.ifBlank { "?" }
    val status = com.kevin.legion.ui.home.slotStatusWord(slot)?.takeIf { it != "Loading" }
    val shortcut = slot.app?.shortcutId != null
    return TypesetDockTile(
        monogram, slot.label, icon = slot.icon, status = status,
        // Who made a shortcut, and "work" for a work-profile app or shortcut: the icons are one ink now,
        // so a personal and a work copy must differ in words (review 2026-11-18).
        note = listOfNotNull(slot.app?.origin.takeIf { shortcut }, "work".takeIf { slot.app?.isWork == true })
            .joinToString(", ").ifBlank { null },
        isShortcut = shortcut,
    )
}

/** The Controls panel's state, taps and feed gate. */
private class ControlsWiring(
    val ui: ControlsUi,
    val actions: ControlsActions,
    val gate: @Composable () -> Unit,
)

/**
 * Quiet and the feed blocker are wired exactly as their settings rows are (`FeedBlockRow`); turning
 * the blocker off is the ADR 0066 gate, unchanged, under the panel's row.
 */
@Composable
@Suppress("LongMethod") // one state holder: the panel's six rows, read top to bottom
private fun rememberControls(nav: TypesetHomeNav, onClose: () -> Unit): ControlsWiring {
    val context = LocalContext.current
    val graph = remember(context) { (context.applicationContext as MidnightApplication).dumb }
    val store = graph.feedBlock
    val gate = graph.feedOffGate
    var quietOn by remember { mutableStateOf(QuietMode.isOn(context)) }
    var feedOn by remember { mutableStateOf(store.get()) }
    var askingOff by remember { mutableStateOf(feedOn && gate.waitRemainingMs(FeedOffRule.SWITCH) != null) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        quietOn = QuietMode.isOn(context)
        feedOn = store.get()
        askingOff = feedOn && gate.waitRemainingMs(FeedOffRule.SWITCH) != null
        graph.feedBlockWatch.check()
    }
    val clockState by remember(context) { ClockGraph.controller(context.applicationContext) }.state
        .collectAsStateWithLifecycle()
    val claude = rememberClaudeWatchLine()
    val triggers = clockState.alarms.mapNotNull {
        AlarmMath.nextTrigger(it, System.currentTimeMillis(), ZoneId.systemDefault())
    }
    val ui = ControlsUi(
        quietOn = quietOn,
        feedBlockOn = feedOn,
        feedNote = if (feedOn) "Feed apps blocked. Off needs the 60 s wait and the sentence." else "Off",
        feedGateOpen = feedOn && askingOff,
        clockNote = nextAlarmWords(triggers),
        claudeNote = claude ?: "None running",
    )
    val actions = ControlsActions(
        onClose = onClose,
        onToggleQuiet = {
            when (val r = QuietMode.toggle(context)) {
                is QuietMode.Result.Refused -> Toast.makeText(context, r.message, Toast.LENGTH_LONG).show()
                else -> quietOn = QuietMode.isOn(context)
            }
        },
        onFeedBlockOn = {
            store.set(true)
            feedOn = true
            gate.cancel(FeedOffRule.SWITCH)
            askingOff = false
            graph.feedBlockWatch.check()
        },
        onFeedBlockOff = {
            gate.request(FeedOffRule.SWITCH)
            askingOff = true
        },
        onOpenClock = { onClose(); nav.onOpenClock() },
        onOpenClaude = { onClose(); nav.onOpenClaude() },
        onOpenLegionSettings = { onClose(); nav.onOpenSettings() },
        onOpenPhoneSettings = {
            startPhoneSettings(context)?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
        },
    )
    val gatePanel: @Composable () -> Unit = {
        FeedOffGatePanel(
            gate, FeedOffRule.SWITCH, FeedOffRule.SWITCH_SENTENCE, "Turn off",
            onConfirmed = {
                store.set(false)
                feedOn = false
                askingOff = false
                graph.feedBlockWatch.check()
            },
            onDropped = { askingOff = false },
        )
    }
    return ControlsWiring(ui, actions, gatePanel)
}

/** The Controls panel over the page: a scrim that closes it, the panel at the top. */
@Composable
private fun ControlsOverlay(controls: ControlsWiring, onClose: () -> Unit) {
    Box(
        Modifier.fillMaxSize().background(SoftColors.text.copy(alpha = SCRIM))
            .clickable(role = Role.Button, onClickLabel = "Close controls", onClick = onClose),
        contentAlignment = Alignment.TopCenter,
    ) {
        ControlsPanel(
            controls.ui,
            controls.actions,
            modifier = Modifier.fillMaxWidth().clickable(enabled = false) {},
            gate = controls.gate,
        )
    }
}

/** "Next alarm 06:30", 24-hour, or "No alarm set". */
internal fun nextAlarmWords(triggersMs: List<Long>, zone: ZoneId = ZoneId.systemDefault()): String {
    val at = triggersMs.minOrNull() ?: return "No alarm set"
    val t = Instant.ofEpochMilli(at).atZone(zone).toLocalTime()
    return "Next alarm " + AlarmMath.hhmm(t.hour, t.minute)
}

private const val SCRIM = 0.4f
private val DATELINE: DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.US)
