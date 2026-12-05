package com.kevin.legion.ui.settings

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.kevin.legion.advisor.PlaybookStore
import com.kevin.legion.advisor.PrimingTopic
import com.kevin.legion.ai.CompanionProfileStore
import com.kevin.legion.ai.personaFor
import com.kevin.legion.service.AssistantIgnition
import com.kevin.legion.service.WakeEngineKind
import com.kevin.legion.service.WakeWordEngine
import com.kevin.legion.service.WakeWordPreferences
import com.kevin.legion.service.cascade.RouterReadSettings
import com.kevin.legion.service.cascade.SttStreamBreaker
import com.kevin.legion.service.cascade.TurnTimingSettings
import com.kevin.legion.service.cascade.VoiceEngineSettings
import com.kevin.legion.service.conversationlog.ConversationLog
import com.kevin.legion.service.conversationlog.TurnLog
import com.kevin.legion.service.testturn.TestTurnSettings
import com.kevin.legion.service.turn.VoiceTurnSettings
import com.kevin.legion.ui.ActiveCompanionRow
import com.kevin.legion.ui.IgnitionRow
import com.kevin.legion.ui.SettingsNavRow
import com.kevin.legion.ui.TemperatureUnitRow
import com.kevin.legion.ui.WakePipelineRow
import com.kevin.legion.ui.VoiceTurnRow
import com.kevin.legion.ui.WakeEngineRow
import com.kevin.legion.ui.WakeWordRow
import com.kevin.legion.ui.common.DeckScreenHeader
import com.kevin.legion.ui.common.SectionHeader
import com.kevin.legion.ui.help.VoiceGuideData
import com.kevin.legion.util.Temp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.ZoneId

/**
 * "Assistant" - the first of the five subscreens `settings/` split into (command-center ticket 02,
 * `.scratch/command-center/issues/02-settings-submenus.md`), replacing a slice of the old 718-line
 * `SettingsScreen.kt` wall. Owns the companion settings link, the ignition switch, the
 * playbook editor link, the wake word toggle, and conversation-adjacent behaviour (temperature
 * unit - spoken by the assistant, not just displayed).
 *
 * **Every row here is moved, not rewritten** - [IgnitionRow], [ActiveCompanionRow], [WakeWordRow]
 * and [TemperatureUnitRow] are the exact same composables the old screen called, with their exact
 * single-writer write paths ([AssistantIgnition], [WakeWordPreferences], [Temp]) unchanged. Only the
 * host screen and the state that feeds them moved.
 *
 * **The "What can I do" row (command-center ticket 09) lives here, not on
 * [com.kevin.legion.ui.settings.DataPrivacyScreen].** That screen answers "what does it store";
 * this one is the conversation-behaviour screen, and "what can I ask it" is a conversation
 * question, same family as the wake word phrase and the persona above it - not a privacy concern.
 */
@Composable
fun AssistantSettingsScreen(
    onBack: () -> Unit,
    onOpenCompanions: () -> Unit,
    onOpenPlaybooks: () -> Unit,
    onOpenVoiceGuide: () -> Unit,
    onOpenWakeTuning: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var enabled by remember { mutableStateOf(AssistantIgnition.isEnabled(context)) }
    var refusalReason by remember { mutableStateOf<String?>(null) }
    var activeName by remember { mutableStateOf<String?>(null) }
    var activeBlurb by remember { mutableStateOf<String?>(null) }
    // Bumped on ON_RESUME to key the reload below - a plain Unit key would only ever fire once,
    // and this needs to re-fire every time the user comes back from the Companion screen having
    // edited it. Same shape the old monolith used for this same reload.
    var reloadNonce by remember { mutableStateOf(0) }
    var wakeWordOn by remember { mutableStateOf(WakeWordPreferences.isEnabled(context)) }
    var wakeTwoStage by remember { mutableStateOf(WakeWordPreferences.useTwoStage(context)) }
    val wakeTripped = WakeWordPreferences.twoStageTripped(context)
    var wakeEngine by remember { mutableStateOf(WakeWordPreferences.engine(context)) }
    var owwThreshold by remember { mutableStateOf(WakeWordPreferences.owwThreshold(context)) }
    val wakeEngineNote by WakeWordEngine.engineNote.collectAsState()
    var temperatureUnit by remember { mutableStateOf(Temp.unit(context)) }
    var smartEndOfTurn by remember { mutableStateOf(VoiceTurnSettings.smartEndOfTurn(context)) }
    var earlyEndOfTurn by remember { mutableStateOf(VoiceTurnSettings.earlyEndOfTurn(context)) }
    var bargeIn by remember { mutableStateOf(VoiceTurnSettings.bargeIn(context)) }
    var speculate by remember { mutableStateOf(VoiceEngineSettings.speculate(context)) }
    var streamStt by remember { mutableStateOf(VoiceEngineSettings.streamStt(context)) }
    // Why streaming is paused after faults and until when, or null ([SttStreamBreaker.pausedWords]).
    fun streamPausedNow() = SttStreamBreaker.PROCESS.pausedWords(
        SystemClock.elapsedRealtime(), System.currentTimeMillis(), ZoneId.systemDefault(),
        DateFormat.is24HourFormat(context),
    )
    var streamPaused by remember { mutableStateOf(streamPausedNow()) }
    // The note goes once the time it names passes, not only on the next visit.
    LaunchedEffect(streamPaused) {
        while (true) {
            val now = SystemClock.elapsedRealtime()
            val off = SttStreamBreaker.PROCESS.off(now) ?: break
            delay((off.until - now).coerceAtLeast(1))
        }
        streamPaused = streamPausedNow()
    }
    var timeOfDayLines by remember { mutableStateOf(VoiceEngineSettings.timeOfDayLines(context)) }
    var routerReads by remember { mutableStateOf(RouterReadSettings.on(context)) }
    var bluetoothMic by remember { mutableStateOf(VoiceTurnSettings.bluetoothMic(context)) }
    var localCommands by remember { mutableStateOf(VoiceTurnSettings.localCommands(context)) }
    var asyncLookups by remember { mutableStateOf(VoiceTurnSettings.asyncLookups(context)) }
    var auditLog by remember { mutableStateOf(VoiceTurnSettings.auditLog(context)) }
    var keepConversationLog by remember { mutableStateOf(VoiceTurnSettings.keepConversationLog(context)) }
    var conversationSending by remember { mutableStateOf(false) }
    var conversationResult by remember { mutableStateOf(ConversationLog.lastResult) }
    val turnsHeld by TurnLog.held.collectAsState()
    var editedPlaybookCount by remember { mutableStateOf(0) }
    var testTurns by remember { mutableStateOf(TestTurnSettings.allowed(context)) }
    var showTurnTiming by remember { mutableStateOf(TurnTimingSettings.show(context)) }

    suspend fun reloadActiveProfile() {
        val profile = CompanionProfileStore.activeProfile(context)
        activeName = profile?.assistantName
        activeBlurb = profile?.let { personaFor(it.persona).blurb }
    }

    // [PlaybookStore] is raw blocking file IO (its own doc comment), so the read is wrapped in
    // Dispatchers.IO here same as every other caller must.
    suspend fun reloadPlaybookStatus() {
        editedPlaybookCount = withContext(Dispatchers.IO) {
            PrimingTopic.entries.count { PlaybookStore.isCustomised(context, it) }
        }
    }

    LaunchedEffect(reloadNonce) {
        reloadActiveProfile()
        reloadPlaybookStatus()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        reloadNonce++
        enabled = AssistantIgnition.isEnabled(context)
        wakeWordOn = WakeWordPreferences.isEnabled(context)
        temperatureUnit = Temp.unit(context)
        streamPaused = streamPausedNow()
    }

    // Step 2 of the ignition chain: RECORD_AUDIO. Only reached once POST_NOTIFICATIONS is
    // settled (granted, or not applicable pre-Tiramisu). Unchanged from the old monolith.
    val requestMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            AssistantIgnition.start(context)
            enabled = true
            refusalReason = null
        } else {
            refusalReason = "Microphone permission was refused. The assistant needs it to " +
                "hear you - ledger, pantry, and fleet are unaffected."
        }
    }

    // Step 1 of the ignition chain: POST_NOTIFICATIONS (API 33+ only - see startIgnition).
    val requestNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            requestMic.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            refusalReason = "Notification permission was refused. Android requires it to keep " +
                "the assistant's persistent service visible while it runs - ledger, pantry, " +
                "and fleet are unaffected."
        }
    }

    fun startIgnition() {
        refusalReason = null
        val notificationsGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        val micGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

        when {
            !notificationsGranted -> requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            !micGranted -> requestMic.launch(Manifest.permission.RECORD_AUDIO)
            else -> {
                AssistantIgnition.start(context)
                enabled = true
            }
        }
    }

    fun stopIgnition() {
        AssistantIgnition.stop(context)
        enabled = false
        refusalReason = null
    }

    Surface(modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            DeckScreenHeader(title = "Assistant", onBack = onBack)
            Column(
                Modifier
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                IgnitionRow(
                    enabled = enabled,
                    refusalReason = refusalReason,
                    onToggle = { turnOn -> if (turnOn) startIgnition() else stopIgnition() },
                )

                Spacer(Modifier.height(8.dp))
                ActiveCompanionRow(name = activeName, blurb = activeBlurb, onOpenCompanions = onOpenCompanions)

                Spacer(Modifier.height(8.dp))
                OwnerNameRow(companionName = activeName)

                Spacer(Modifier.height(8.dp))
                SettingsNavRow(
                    label = "Playbooks",
                    status = if (editedPlaybookCount > 0) {
                        "$editedPlaybookCount of ${PrimingTopic.entries.size} edited"
                    } else {
                        "All ${PrimingTopic.entries.size} on the shipped default"
                    },
                    onClick = onOpenPlaybooks,
                )

                Spacer(Modifier.height(8.dp))
                WakeWordRow(
                    enabled = wakeWordOn,
                    companionName = activeName,
                    onToggle = { on ->
                        WakeWordPreferences.setEnabled(context, on)
                        wakeWordOn = on
                        if (on) WakeWordEngine.start(context) else WakeWordEngine.stop()
                    },
                )

                // 2026-11-10: Gemini Live or the laptop pipeline, to compare (VoiceEngineRow.kt).
                Spacer(Modifier.height(8.dp))
                VoiceEngineRow()

                // Engine-brain ticket 04: the member's own "answer on the engine" (EngineBrainRow.kt).
                Spacer(Modifier.height(8.dp))
                EngineBrainRow()

                Spacer(Modifier.height(8.dp))
                VoiceTurnRow(
                    title = "Smart end of turn",
                    explanation = "the phone decides when you have finished, and waits through a " +
                        "pause that sounds mid-thought. Applies from the next conversation.",
                    enabled = smartEndOfTurn,
                    onToggle = { on ->
                        VoiceTurnSettings.setSmartEndOfTurn(context, on)
                        smartEndOfTurn = on
                    },
                )

                // 2026-11-21: a clear "done" ends the turn at 300 ms instead of 500 (EndOfTurnPolicy).
                Spacer(Modifier.height(8.dp))
                VoiceTurnRow(
                    title = "End clear turns sooner",
                    explanation = "when you clearly sound finished, the answer starts a moment sooner. " +
                        "Turn off if it cuts you off. Needs smart end of turn. Applies from the next conversation.",
                    enabled = earlyEndOfTurn,
                    onToggle = { on ->
                        VoiceTurnSettings.setEarlyEndOfTurn(context, on)
                        earlyEndOfTurn = on
                    },
                )

                // 2026-11-15: speculative answers (voice-fast). Nothing is said or done early.
                Spacer(Modifier.height(8.dp))
                VoiceTurnRow(
                    title = "Answer sooner (start thinking at a pause)",
                    explanation = "when you seem to have finished, the answer is started early and " +
                        "kept only if you really had; nothing is said or done before then. A dropped " +
                        "start costs a fraction of a cent. Applies from the next conversation.",
                    enabled = speculate,
                    onToggle = { on ->
                        VoiceEngineSettings.setSpeculate(context, on)
                        speculate = on
                    },
                )

                // 2026-12-04: the cloud voice transcribes while he speaks (StreamingGeminiStt). On by default.
                Spacer(Modifier.height(8.dp))
                VoiceTurnRow(
                    title = "Transcribe while I speak",
                    explanation = "your words are sent as you say them, so the answer starts sooner. If " +
                        "that fails, the whole clip is sent the usual way. On the cloud voice it replaces " +
                        "\"Answer sooner\", which then starts nothing early. Costs about four times as much " +
                        "per turn to transcribe, still a fraction of a cent. English only. Applies from the " +
                        "next conversation.",
                    enabled = streamStt,
                    onToggle = { on ->
                        VoiceEngineSettings.setStreamStt(context, on)
                        streamStt = on
                        // Off then on again: a pause after faults is cleared, and streaming is tried at once.
                        if (on) SttStreamBreaker.PROCESS.reset()
                        streamPaused = streamPausedNow()
                    },
                    note = streamPaused?.takeIf { streamStt },
                )

                // #521 (Kevin, 12-04): time-of-day holding lines, on by default.
                Spacer(Modifier.height(8.dp))
                VoiceTurnRow(
                    title = "Time-of-day remarks while waiting",
                    explanation = "on a wait, a holding line may suit the hour (\"Up late, then.\") " +
                        "instead of a plain one. At most one turn in three. Applies from the next conversation.",
                    enabled = timeOfDayLines,
                    onToggle = { on ->
                        VoiceEngineSettings.setTimeOfDayLines(context, on)
                        timeOfDayLines = on
                    },
                )

                // Router reads on the phone (ADR 0097): on by default; the adb door sets the same switch.
                Spacer(Modifier.height(8.dp))
                VoiceTurnRow(
                    title = "Look up plain questions first",
                    explanation = "when a question plainly asks for today's or tomorrow's calendar, a weekday, " +
                        "this week, what's due, your reminders, your to-do list or your grocery list, the " +
                        "phone reads it before asking for the answer, so the reply comes sooner. Anything " +
                        "less plain is answered as before. Applies from the next question.",
                    enabled = routerReads,
                    onToggle = { on ->
                        RouterReadSettings.setOn(context, on)
                        routerReads = on
                    },
                )

                Spacer(Modifier.height(8.dp))
                VoiceTurnRow(
                    // The persona is renameable (CLAUDE.md sec 1): never a hardcoded name in copy.
                    title = "Interrupt ${activeName ?: "the assistant"} (call-style audio)",
                    explanation = "talk over a reply to stop it; the phone uses call audio while you " +
                        "talk. Never over car Bluetooth. Applies from the next conversation.",
                    enabled = bargeIn,
                    onToggle = { on ->
                        VoiceTurnSettings.setBargeIn(context, on)
                        bargeIn = on
                    },
                )

                // 2026-11-10 (BluetoothMic): in the car, listen through the car's own mic.
                Spacer(Modifier.height(8.dp))
                VoiceTurnRow(
                    title = "Use the car's or headset's microphone",
                    explanation = "with a Bluetooth hands-free device connected, listen through it " +
                        "instead of the phone. The link becomes call audio while you talk, so music " +
                        "pauses until the conversation ends. Applies from the next conversation.",
                    enabled = bluetoothMic,
                    onToggle = { on ->
                        VoiceTurnSettings.setBluetoothMic(context, on)
                        bluetoothMic = on
                    },
                )

                // ADR 0088: simple commands done on the phone, no model (the cascade, 2026-12-05). Off by default.
                Spacer(Modifier.height(8.dp))
                VoiceTurnRow(
                    title = "Simple commands on the phone",
                    explanation = "when the first thing you say, before anything is said to you, is a timer, " +
                        "an alarm, pause, skip, volume or clearing ticked items, the phone does it at once, " +
                        "without asking ${activeName ?: "the assistant"}, and the conversation ends. A tap " +
                        "qualifies; after the wake word, only when no greeting was spoken. Anything else " +
                        "goes to ${activeName ?: "the assistant"} unchanged. Applies from the next conversation.",
                    enabled = localCommands,
                    onToggle = { on ->
                        VoiceTurnSettings.setLocalCommands(context, on)
                        localCommands = on
                    },
                )

                // ADR 0065: read-only lookups run while the conversation carries on. Read when the
                // socket opens, so a warm connection keeps its old setting until it reconnects.
                Spacer(Modifier.height(8.dp))
                VoiceTurnRow(
                    title = "Answer lookups while talking",
                    explanation = "a slow lookup runs in the background after a short holding line, " +
                        "and the answer is spoken when it lands. Anything that changes your records " +
                        "still waits. Applies from the next connection.",
                    enabled = asyncLookups,
                    onToggle = { on ->
                        VoiceTurnSettings.setAsyncLookups(context, on)
                        asyncLookups = on
                    },
                )

                // Conversation-records ticket 03 (was async-lookups ticket 05's logcat-only row): the
                // engine spool and upload, the logcat mirror, and "Send now". Both off means no
                // LIVE_AUDIT line at all. Read when the socket opens, like the switch above.
                Spacer(Modifier.height(8.dp))
                ConversationLogRow(
                    keepAndSend = keepConversationLog,
                    logcatMirror = auditLog,
                    sending = conversationSending,
                    lastResult = conversationResult,
                    heldLine = ConversationLogCopy.held(turnsHeld),
                    onKeepAndSend = { on ->
                        VoiceTurnSettings.setKeepConversationLog(context, on)
                        ConversationLog.applySettings(context)
                        keepConversationLog = on
                    },
                    onLogcatMirror = { on ->
                        VoiceTurnSettings.setAuditLog(context, on)
                        ConversationLog.applySettings(context)
                        auditLog = on
                    },
                    onSendNow = {
                        conversationSending = true
                        scope.launch {
                            conversationResult = ConversationLog.sendNow().sentence
                            conversationSending = false
                        }
                    },
                )

                // Ticket 18: dev switch back to the Vosk-only wake path. Restarting the engine is what
                // makes the choice take effect, since the pipeline is chosen when capture opens.
                Spacer(Modifier.height(8.dp))
                WakePipelineRow(
                    twoStage = wakeTwoStage,
                    tripped = wakeTripped && !wakeTwoStage,
                    onToggle = { on ->
                        WakeWordPreferences.setUseTwoStage(context, on)
                        wakeTwoStage = on
                        if (wakeWordOn) {
                            WakeWordEngine.stop()
                            WakeWordEngine.start(context)
                        }
                    },
                )

                // Kevin 2026-11-10 ("i rather openwakeword"): which detector listens. The engine is
                // chosen when capture opens, so a change restarts it, same as the switch above.
                Spacer(Modifier.height(8.dp))
                WakeEngineRow(
                    engine = wakeEngine,
                    threshold = owwThreshold,
                    note = if (wakeWordOn) wakeEngineNote else null,
                    onSelect = { kind ->
                        WakeWordPreferences.setEngine(context, kind)
                        wakeEngine = kind
                        if (wakeWordOn) {
                            WakeWordEngine.stop()
                            WakeWordEngine.start(context)
                        }
                    },
                    onThreshold = { value ->
                        WakeWordPreferences.setOwwThreshold(context, value)
                        owwThreshold = WakeWordPreferences.owwThreshold(context)
                        if (wakeWordOn && wakeEngine == WakeEngineKind.OPEN_WAKE_WORD) {
                            WakeWordEngine.stop()
                            WakeWordEngine.start(context)
                        }
                    },
                )

                // Ticket 20: enrollment takes and the sample-recording switches, for tuning the wake
                // phrase to the owner's own voice.
                Spacer(Modifier.height(8.dp))
                SettingsNavRow(
                    label = "Tune the wake word to your voice",
                    status = "Record the wake phrase a few ways, saved on this phone",
                    onClick = onOpenWakeTuning,
                )

                // Ticket 07, amended 2026-08-18: the unit is a setting, not a fixed Celsius. Kept
                // here rather than under Connections/Data - it is spoken by the assistant, not just
                // displayed, so it is conversation behaviour same as the wake word phrase above it.
                Spacer(Modifier.height(8.dp))
                TemperatureUnitRow(
                    unit = temperatureUnit,
                    onSelect = { unit ->
                        Temp.setUnit(context, unit)
                        temperatureUnit = unit
                    },
                )

                // The phone's own per-turn timing on the front page (TurnTimingPage). Off by default.
                Spacer(Modifier.height(8.dp))
                VoiceTurnRow(
                    title = "Show turn timing",
                    explanation = "during a conversation the front page shows a large counter from when you " +
                        "stop speaking until you hear the first word of the answer, then the first sound and " +
                        "where the time went, as measured on this phone. The figures stop when the phone plays " +
                        "the sound, so a Bluetooth speaker's own delay is not in them. Takes effect from " +
                        "your next turn, in a conversation already open too.",
                    enabled = showTurnTiming,
                    onToggle = { on ->
                        TurnTimingSettings.setShow(context, on)
                        showTurnTiming = on
                    },
                )

                // 2026-11-15: test turns from a computer over adb (service/testturn/). Off by default.
                Spacer(Modifier.height(16.dp))
                SectionHeader("Testing")
                VoiceTurnRow(
                    title = "Allow test turns from a computer",
                    explanation = "a computer connected by USB or wireless debugging may hold short test " +
                        "conversations with ${activeName ?: "the assistant"}: typed or recorded words taken " +
                        "as yours. Lookups use your real data; anything that would change something or " +
                        "act is refused and not done. A test ends itself when idle, and a tap ends it at " +
                        "once (the wake word waits, as in any open conversation).",
                    enabled = testTurns,
                    onToggle = { on ->
                        TestTurnSettings.setAllowed(context, on)
                        testTurns = on
                    },
                )
                // ADR 0090 cleanup (2026-11-17): blanking only from here, after a confirm.
                Spacer(Modifier.height(8.dp))
                ReadThroughCleanupRow()

                // Command-center ticket 09: the app can now say what it does, and where the
                // button for it is - see ui/help/VoiceGuideScreen.kt.
                Spacer(Modifier.height(8.dp))
                SettingsNavRow(
                    label = "What can I do",
                    status = "${VoiceGuideData.TOOL_COUNT} things it can do by voice, and where the hands path is",
                    onClick = onOpenVoiceGuide,
                )

                Spacer(Modifier.height(24.dp))
            }
        }
    }
}
