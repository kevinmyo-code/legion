package com.kevin.legion.service.cascade

import com.kevin.legion.service.ReadThroughWriteGuard
import com.kevin.legion.service.TextToolExecutor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

/**
 * The engine as Alfred's brain for one conversation (engine-brain ticket 04, slice P1), behind the
 * member's own "answer on the engine" setting, as this phone last read it from the engine
 * ([EngineBrainSettings], read at open, default off). With it off nothing here is
 * built: the cascade is untouched. With it on and the engine not the brain (dark, `brain: phone`,
 * unreachable at attach), every turn is the phone's own, exactly as with it off.
 *
 * What stays on the phone (plan 1119 section 1): the mic, its end of turn, the noise rule, stop and
 * goodbye, the crisis check (as well as the engine's), barge-in, the fillers, speech (the phone's own
 * voice says the engine's sentences), the confirm gates, and every relayed tool through the ONE
 * tool runner with its guards and `TestTurnPolicy` (the turn's own [TextToolExecutor]), after the
 * phone's own gate on what it offered ([EngineCallGate]).
 *
 * What moves: speech-to-text (streamed while he speaks, [EngineUtterance]) and the model with its
 * tools.
 *
 * The phone sends `speak:false` on both routes (the form route and the stream route), so the
 * engine makes no speech for these turns: no `audio`, filler or `speech_*` events and no
 * text-to-speech cost. The phone's own voice says the sentences, as the cascade does today. (This
 * used to say the stream route had no `speak` switch and the engine spoke every audio turn; that
 * stopped being true when `speak` landed on both routes.)
 */
internal class EngineBrain(
    private val wire: EngineWire,
    private val scope: CoroutineScope,
    private val deviceState: () -> EngineBrainRules.DeviceState,
    private val log: (String) -> Unit,
    /** Outlives the session by [EngineBrainRules.TAIL_MS]: cancels that must reach the engine. */
    private val tail: CoroutineScope = TAIL,
) {
    enum class State { ATTACHING, ON, OFF }

    @Volatile var state = State.ATTACHING
        private set
    @Volatile private var gate: EngineCallGate? = null

    /**
     * Completed when the attach has been answered, or given up (its own [EngineBrainRules.ATTACH_MS]
     * timeout): [route] waits for it instead of handing a turn that comes first to the phone.
     */
    private val settled = CompletableDeferred<Unit>()

    /**
     * The turn kinds the engine says it builds (the attach answer's `kinds`), or null: an engine that
     * did not say (older) builds none of the four prompt kinds, so [route] sends such a kind down the
     * unsaid path (a scripted greeting, a notification, a dropped check-in), never the phone loop
     * (no fallback brain).
     */
    @Volatile var kinds: Set<String>? = null
        private set

    /**
     * The attach got NO answer (no network, a 5xx, a timeout), as opposed to the engine saying it is not
     * the brain (`brain: phone`, 404, a refusal). A prompt kind the engine could not be asked for is the
     * unsaid path then (a scripted greeting, a raise posted as a notification), never the phone
     * composing the line (no fallback brain: contract voice-wire-v1.md 6a). A turn of HIS words in that state still
     * goes to the phone loop as with the switch off (K3 stays the owner's call: review A-3).
     */
    @Volatile var unreachable = false
        private set

    /** The last engine turn's end: status, `dropped` reason, `question`, `fallback` ([EngineTurnEnd]). */
    @Volatile var lastEnd: EngineTurnEnd? = null
        private set
    @Volatile private var streamOff = false
    @Volatile private var conversationId: String? = null
    @Volatile private var executor: TextToolExecutor? = null
    @Volatile private var listener: GeminiTextLoop.Listener? = null
    @Volatile private var relay: EngineRelay? = null
    @Volatile private var deviceActions: List<EngineCall> = emptyList()
    @Volatile private var crisis = false
    @Volatile private var lastCancel: Job? = null

    /** The `turn_id` of the text post [route] made, for [answer]'s cancel before any answer (r1 F2). */
    @Volatile private var postedTurnId: String? = null
    private val failures = AtomicInteger()
    private val early: MutableSet<EngineUtterance> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * Turns whose go went early and that no turn has read yet (review round 4). A stop, a goodbye and
     * every close release them all: each is cancelled on the engine, never spoken, never recorded.
     */
    val earlyTurns: Set<EngineUtterance> get() = early.toSet()
    private val ids = AtomicInteger()
    private val now: () -> Long = System::currentTimeMillis
    private val calls = EngineCalls(scope, ::runCall, ::postLate, now)
    private val poster = EngineResultPoster(wire)

    /** What the engine is told about the turns the phone answered ([EnginePhoneContext]). */
    val context = EnginePhoneContext(now)

    /**
     * A TEST conversation is over: the engine scrubs every word it kept of it (voice-wire-v1 section 5).
     * Nothing for any other conversation. On the tail scope, so a close of the whole session still
     * reaches the engine; a miss is the engine's 30-minute idle sweep's to catch. (A function-typed
     * property, not a method: the class is at detekt's function ceiling.)
     */
    val closeTestConversation: () -> Unit = {
        conversationId?.takeIf { context.testMode }?.let { id ->
            tail.launch { withTimeoutOrNull(EngineBrainRules.TAIL_MS) { wire.closeConversation(id) } }
        }
    }

    /**
     * `POST /api/agents/limb` with the [offer] it builds, in the background (the chime never waits).
     * Only `brain: engine` makes the engine this conversation's brain; anything else (`phone`, a
     * switched-off engine, a refusal, no answer in [EngineBrainRules.ATTACH_MS]) is
     * [EngineBrainRules.engineAbsent]: every turn is the phone loop's, silently (logged). K3 never
     * fires here: the engine was never the brain. A turn that comes before the answer waits for it
     * ([route]); it is not handed to the phone.
     */
    fun attach(offer: () -> EngineLimbManifest.Offer) {
        val started = now()
        scope.launch {
            try {
                val o = offer()
                val reply = withTimeoutOrNull(EngineBrainRules.ATTACH_MS) { wire.attach(o.json) }
                    ?: WireReply.Unreachable("timeout")
                val answer = (reply as? WireReply.Json)?.takeIf { it.status in OK_RANGE }?.body
                val brain = answer?.optString("brain")
                // The engine's own refusals (Contract v2 12.5c): never offered, so never run here either.
                val dropped = answer?.optJSONArray("dropped")
                    ?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("name") } }.orEmpty()
                if (dropped.isNotEmpty()) {
                    val names = dropped.joinToString(",") { EngineCallGate.safeName(it) }
                    log("engine_attach dropped=${dropped.size} tools=$names")
                }
                val offered = EngineLimbManifest.Offer(o.json, o.tools - dropped.toSet(), o.params)
                if (brain == "engine") gate = EngineCallGate(offered)
                state = if (brain == "engine") State.ON else State.OFF
                val serverError = (reply as? WireReply.Json)
                    ?.let { it.status >= EngineBrainRules.HTTP_SERVER_ERROR } == true
                unreachable = answer == null && (reply is WireReply.Unreachable || serverError)
                // The kinds the engine builds (sprint 3b T5): absent on an older engine, so none of the four.
                kinds = answer?.optJSONArray("kinds")?.let { EngineEventParse.strings(it).toSet() }
                val why = (reply as? WireReply.Json)?.let { "http_${it.status}" }
                    ?: (reply as WireReply.Unreachable).reason
                val ms = now() - started
                log("engine_attach state=${state.name.lowercase()} brain=${brain ?: "none"} why=$why ms=$ms")
            } finally {
                settled.complete(Unit)
            }
        }
    }

    /**
     * His next utterance, spoken to the engine, or null when the phone transcribes it: the engine not
     * (yet) the brain, or the laptop voice (its own transcriber ends turns). A null utterance is not
     * the phone's turn: its words are posted as a transcript once the attach settles ([route]). Every
     * engine-heard turn is held until the phone's go ([EngineUtterance]).
     */
    fun utterance(cloudVoice: Boolean): EngineUtterance? =
        if (state != State.ON || !cloudVoice) {
            null
        } else {
            val setup = UtteranceSetup(wire, scope, tail, ::meta, !streamOff, lastCancel, early, context::heard)
            EngineUtterance(ids.incrementAndGet(), setup, ::switchedOff, { lastCancel = it })
        }

    /** Every turn's metadata: the phone speaks with its own voice (`speak: false`), and its facts. */
    private fun meta(): JSONObject = JSONObject()
        .put("client", "phone")
        .put("contract_version", EngineBrainRules.CONTRACT_VERSION)
        .put("speak", false)
        .put("client_facts", context.facts())
        .apply { conversationId?.let { put("conversation_id", it) } }

    private fun switchedOff(streamOnly: Boolean) {
        streamOff = true
        if (!streamOnly) state = State.OFF
        log("engine_switched_off route=${if (streamOnly) "stream" else "turn"}")
    }

    /**
     * Who answers this turn: the engine's turn (its first answer, opened by [utt], or posted now as a
     * transcript, or as a prompt kind's payload), or null for the phone loop, which is only the case
     * when the engine is absent ([EngineBrainRules.engineAbsent]: not this conversation's brain). A
     * turn that comes while the attach is still in flight waits for its answer, at most
     * [EngineBrainRules.ATTACH_MS], instead of being handed to the phone.
     *
     * Nothing here takes a turn back for the phone. A turn whose utterance was taken back before it was routed
     * ([EngineUtterance.released]: it waited behind another turn, review R2, or the phone's own checks
     * took it while tools were still running) is posted AGAIN as a transcript under a new `turn_id`;
     * the caller routes only words that passed the phone's own word checks (stop, crisis, the guard),
     * and the taken turn acted on nothing (a take is held, nothing recorded).
     */
    suspend fun route(utt: EngineUtterance?, words: String, facts: RouteFacts): (suspend () -> WireReply)? {
        context.newTurn()
        postedTurnId = null
        withTimeoutOrNull(EngineBrainRules.ATTACH_MS + SETTLE_GRACE_MS) { settled.await() }
        val kind = facts.kind
        val on = state == State.ON && !EngineBrainRules.engineAbsent(state)
        val live = utt?.takeIf { !it.released && !kind.isPrompt }
        // The engine being absent is the only way a turn is the phone's: a held turn is taken back and
        // the phone loop answers.
        if (!on) {
            utt?.release()
            context.lastEngineTurn = null
        }
        return when {
            !on -> absentRoute(kind, unreachable)
            // The engine is the brain but its attach answer does not list this prompt kind (an older one):
            // the unsaid path, never the phone composing the line (no fallback brain; contract 6a).
            kind.isPrompt && kind.wire !in kinds.orEmpty() -> suspend { WireReply.Unreachable("kind") }
            // Cancelled AFTER its go: it may already have acted, so it is never posted again (a take is).
            utt?.cancelled == true -> null
            live != null -> suspend { live.go() }
            kind.isPrompt -> {
                val id = java.util.UUID.randomUUID().toString().also { postedTurnId = it }
                suspend { wire.turnTextOnceMore(kind.request(meta()).put("turn_id", id)) }
            }
            words.isBlank() -> null
            else -> {
                val id = java.util.UUID.randomUUID().toString().also { postedTurnId = it }
                suspend {
                    wire.turnTextOnceMore(meta().put("kind", "user").put("transcript", words).put("turn_id", id))
                }
            }
        }
    }

    /** What [route] needs from the session besides the words. */
    data class RouteFacts(
        val test: Boolean,
        /** What the turn is: his words ([TurnKind.User]) or one of the four prompt kinds. */
        val kind: TurnKind,
        /** The engine heard this turn (streamed audio), or the laptop voice's words may go to it. */
        val engineHeard: Boolean,
    )

    /**
     * The engine answers the turn [start] opened: its sentences to [listener] as they arrive (the
     * reply speaker says each), its relayed calls through [EngineCallGate] then [executor] (the phone's
     * guards in the path), as the phone loop's own result. Cancelled (a tap, barge-in, a merge): the
     * engine's turn is cancelled on the tail scope and the round's unstarted calls are posted
     * `not_run`; a turn that had touched outside text is marked read-through first (review B-13).
     */
    suspend fun answer(
        start: suspend () -> WireReply,
        utt: EngineUtterance?,
        executor: TextToolExecutor,
        listener: GeminiTextLoop.Listener,
    ): GeminiTextLoop.Result {
        // Device actions from a turn whose reply never played: answered `not_run`, never run late.
        val unplayed = deviceActions
        deviceActions = emptyList()
        val previous = relay
        if (previous != null && unplayed.isNotEmpty()) tail.launch { previous.runAfterReply(unplayed, run = false) }
        this.executor = executor
        this.listener = listener
        gate?.newTurn()
        val turn = EngineTurnSink(listener, now)
        val r = EngineRelay(wire, calls, turn, poster, postedTurnId.also { postedTurnId = null })
        relay = r
        // What this turn's request or go carries as heard; a go that went early read it then.
        val heard = context.heard.takeIf { utt?.goPosted != true }
        context.engineAnswering()
        val end = try {
            r.follow(start(), EngineBrainRules.FIRST_EVENT_MS)
        } catch (e: CancellationException) {
            context.lastEngineTurn = r.turnId ?: utt?.turnId
            if (turn.touchedOutside) {
                listener.onReadThrough(READ_THROUGH_SOURCE)
                ReadThroughWriteGuard.noteRead(READ_THROUGH_SOURCE)
            }
            val cancelled = tail.launch { withTimeoutOrNull(EngineBrainRules.TAIL_MS) { r.cancel() } }
            lastCancel = cancelled
            // A post with no turn yet is asked again apart: the next utterance's open waits on lastCancel.
            tail.launch {
                cancelled.join()
                r.unlanded?.let { withTimeoutOrNull(EngineBrainRules.TAIL_MS) { wire.cancelUntilFound(it) } }
            }
            log(EngineTimings.line(utt, turn, "cancelled", r.turnId != null))
            throw e
        }
        turn.conversationId?.let { conversationId = it }
        lastEnd = end
        context.lastEngineTurn = end.turnId ?: utt?.turnId
        // Answered: the engine stored what the turn carried (review r2 L4). A refusal keeps it to send again.
        if (end.status != EngineTurnEnd.FAILED) context.delivered(heard)
        crisis = turn.crisis
        if (end.words == null) failures.set(0) else failures.incrementAndGet()
        if (end.tainted) {
            listener.onReadThrough(READ_THROUGH_SOURCE)
            ReadThroughWriteGuard.noteRead(READ_THROUGH_SOURCE)
        }
        // The engine closed the conversation (`done.end`): armed as the model's own end is.
        if (end.end) executor.run(END_CONVERSATION, JSONObject(), false)
        deviceActions = end.deviceActions
        log(EngineTimings.line(utt, turn, end.status, end.turnId != null))
        return turn.result(end)
    }

    /**
     * An engine turn failed before it could answer (no words came). True when the conversation
     * closes now (K3, after [EngineBrainRules.FAILURE_BUDGET] in a row); false: say so and listen.
     * A transcript the engine missed is not a failure of the engine.
     */
    fun failed(missed: Boolean): Boolean {
        if (missed) return false
        val inARow = failures.incrementAndGet()
        return inARow >= EngineBrainRules.FAILURE_BUDGET &&
            EngineBrainRules.UNREACHABLE_AT_OPEN == EngineBrainRules.WhenUnreachable.SAY_AND_CLOSE
    }

    /** The last turn's engine crisis check fired: true once, then false. */
    fun takeCrisis(): Boolean = crisis.also { crisis = false }

    /** `done.device_actions` of the last turn, once its reply played (K1; empty until he rules). */
    suspend fun runDeviceActions() {
        val actions = deviceActions
        deviceActions = emptyList()
        if (actions.isNotEmpty()) relay?.runAfterReply(actions)
    }

    /**
     * One relayed call: the phone's own gate first ([EngineCallGate]: offered tools only, its own
     * flags, argument schema, taint across the turn, `needs`), then the turn's own executor (the one
     * tool runner: the read-through guard, `TestTurnPolicy`, the lone-word guard, the audit).
     */
    private suspend fun runCall(call: EngineCall): CallOutcome {
        val started = now()
        val run = executor
        val decision = gate?.decide(call, deviceState())
            ?: EngineCallGate.Decision.Refuse("${EngineCallGate.NOT_OFFERED}: this phone offered no tools.")
        val outcome = when {
            decision is EngineCallGate.Decision.Refuse -> CallOutcome(CallOutcome.REFUSED, null, decision.words, 0)
            run == null -> CallOutcome(CallOutcome.NOT_RUN, null, "No turn to run ${call.name} in.", 0)
            else -> {
                val go = decision as EngineCallGate.Decision.Run
                // Outside text is on its way: the turn is marked now, before any cut-off (review B-13).
                if (go.outside) listener?.onReadThrough(READ_THROUGH_SOURCE)
                val ran = run.run(go.name, go.args, go.readThrough)
                // After the run, not before: a relayed tool that reads and acts must not refuse itself.
                if (go.outside) ReadThroughWriteGuard.noteRead(READ_THROUGH_SOURCE)
                EngineBrainRules.outcomeOf(ran, now() - started)
            }
        }
        val name = EngineCallGate.safeName(call.name)
        log("engine_relay tool=$name outcome=${outcome.outcome} tool_result_ms=${outcome.ms}")
        return outcome
    }

    /** A write reported `timed_out` landed after all: `ok` for the same call id (relay contract 7). */
    private suspend fun postLate(call: EngineCall, outcome: CallOutcome) {
        poster.post(call.turnId, call, outcome)
        log("engine_relay tool=${EngineCallGate.safeName(call.name)} outcome=late_ok")
    }

    companion object {
        const val READ_THROUGH_SOURCE = "engine"
        private const val END_CONVERSATION = "end_conversation"

        /** After the attach's own timeout, how long [route] still waits for it to settle. */
        private const val SETTLE_GRACE_MS = 500L
        private val OK_RANGE = 200..299

        /** Process-wide: a cancel must outlive the session that sent it, for a bounded time. */
        private val TAIL = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /**
         * The words for a turn the engine could not answer at all ([EngineUtterance] lost it), true
         * as said: nothing reached it, or it went and no answer came (it may still finish).
         */
        fun lostWords(utt: EngineUtterance): String = utt.refusal?.let { EngineBrainRules.wordsFor(it) }
            ?: if (utt.postedAtMs > 0) EngineBrainRules.NO_ANSWER_LINE else EngineBrainRules.UNREACHABLE_LINE
    }
}

/**
 * A turn of [kind] when the engine is not this conversation's brain: a prompt kind whose attach got NO
 * answer ([EngineBrain.unreachable]) is the unsaid path's (a scripted greeting, a notification, never
 * the phone composing the line); every other turn is the phone loop's (null), as with the switch off.
 * Top-level: [EngineBrain] is at detekt's function ceiling.
 */
internal fun absentRoute(kind: TurnKind, unreachable: Boolean): (suspend () -> WireReply)? =
    if (kind.isPrompt && unreachable) suspend { WireReply.Unreachable("attach") } else null
