package com.kevin.legion.service.conversationlog

import com.kevin.legion.ai.CrisisDetector
import com.kevin.legion.memory.RememberAsk
import com.kevin.legion.service.LiveAudit
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** One finished turn as `POST /api/member-memories/turns` takes it (`server/member_memory/turn_views.py`). */
@Serializable
internal data class TurnBody(
    val session: String,
    val turn: Int,
    val source: String = "phone",
    @SerialName("user_text") val userText: String,
    @SerialName("assistant_text") val assistantText: String,
    val tools: List<String>,
    @SerialName("spoken_at") val spokenAt: String,
    /** The conversation read third-party text in or before this turn: the engine keeps none of it. */
    @SerialName("read_through") val readThrough: Boolean = false,
    /** The sign-in it was made under, set by [TurnSender] as it sends; the engine refuses another's. */
    val member: String = "",
)

/** `POST /api/member-memories/turns/end` (issue #451): a conversation ended, so summarize it. */
@Serializable
internal data class EndBody(
    val session: String,
    @SerialName("ended_by") val endedBy: String,
)

/**
 * `POST /api/member-memories/` (issue #454): a fact he asked to be remembered, in his own words.
 * The same body the Memory screen's own save sends ([com.kevin.legion.memory.MemoryController.remember]).
 */
@Serializable
internal data class RememberBody(
    val text: String,
    val shared: Boolean = false,
    val source: String = "phone",
)

/**
 * What a closed turn asks the engine for: keep this turn, forget a whole conversation, (issue
 * #451) note that a conversation ended so the engine writes its summary at once, or (issue #454)
 * keep a fact he asked to be remembered. [Remember.session] is the conversation it came from, so a
 * forget can drop it while it still waits; it is not sent.
 */
internal sealed interface TurnAction {
    /** The conversation this action belongs to. */
    val session: String

    data class Save(val body: TurnBody) : TurnAction {
        override val session: String get() = body.session
    }

    data class Forget(override val session: String) : TurnAction

    data class End(val body: EndBody) : TurnAction {
        override val session: String get() = body.session
    }

    data class Remember(override val session: String, val body: RememberBody) : TurnAction
}

/**
 * Builds each finished turn from the same events `LiveAudit` logs (issue #450): the person's final
 * words, the reply as it was spoken, and the names of the tools the turn called. One per
 * conversation source (a Live or cascade session, typed chat), fed under `LiveAudit`'s own lock.
 *
 * **CLAUDE.md section 7, ADR 0090 and ADR 0075 (amended for #549).** A turn that called a
 * read-through tool, was marked read-through (a look, a brief, grounding, web text) or would have
 * logged a redacted line goes to the engine as a read-through mark: no words, no reply, no
 * remembered fact, only the NAMES of the read-through tools it called, so the engine can store
 * "Asked about the weather" and nothing else. The one turn after it may repeat what was read, so it
 * goes as a bare carry (no words, no tools, not flagged); the engine stores it as a carry stub too.
 * From the turn after that the conversation uploads normally: the taint carries one turn, as in
 * the engine, and no longer wipes the rest of a call. Tool arguments and results are never seen
 * here.
 *
 * **Crisis.** The moment a crisis phrase is heard in his words or the reply ([crisis]), the turn
 * is dropped and the engine is asked to forget the whole conversation: nothing more of it is
 * saved. A typed crisis gets no `turnComplete`, so this cannot wait for one. A source with session
 * events holds that until the next session starts; typed chat, which has none, starts a fresh
 * conversation id after the forget.
 *
 * **End (issue #451).** When a session ends, by hand, by the idle auto-close or by a failure, and
 * at least one of its turns was sent, the engine is told so it writes the conversation's summary
 * straight away. A crisis conversation sends no end: it was forgotten. Typed chat has no session
 * end; the engine summarizes it once its turns have gone quiet.
 *
 * **One memory per ask, and never a false word about it.** A remember ask is the engine's to save on
 * a turn the engine brain has ([engineTurn]): its router sends the same asks to its own `remember`,
 * and a second copy from here would outlive a "forget" of the first. A current engine says "That
 * wasn't saved" itself when no `remember` went through, and tells the phone (`done.save_ask_unsaved`,
 * voice wire v1); an engine without that backstop does neither, so the phone keeps the ask only where
 * the engine answered and kept nothing ([keepsAsk]):
 *
 * | Turn | Phone keeps the ask | He hears |
 * |---|---|---|
 * | The phone's own loop answered | yes | the phone's reply |
 * | Engine `done`, a `remember` came back ok | no: the engine kept it | its reply, or "Done: saved X" |
 * | Engine `done`, `save_ask_unsaved` | no | "That wasn't saved: ...", or its line that nothing changed |
 * | Engine `done`, neither: no backstop | yes | the engine's reply |
 * | Engine failed or refused, cut off, unreachable, too long | no | the failure line (below) |
 *
 * The failure line is said even after words played when his words asked to save
 * (`CascadeSession.answerTurn`), so a broken turn never leaves him thinking it was kept.
 *
 * A `remember` that came back not ok is no save: with no field, the phone keeps the ask.
 */
@Suppress("TooManyFunctions") // one function per audit event it reads, as LiveAudit has
internal class TurnAssembler(
    private val emit: (TurnAction) -> Unit,
    private val newSession: () -> String = { UUID.randomUUID().toString() },
    private val now: () -> Long = System::currentTimeMillis,
    private val isCrisis: (String) -> Boolean = CrisisDetector::detect,
) {
    private var session: String? = null
    private var sawSessionEvents = false
    private var turn = 0
    private var crisis = false
    private var savedAny = false

    /** The turn just sent read third-party text: the next one is a bare carry (ADR 0090), then it clears. */
    private var carryNext = false
    private val user = mutableListOf<String>()
    private val assistant = StringBuilder()
    private val tools = linkedSetOf<String>()

    /** Names of the read-through tools this turn called: the only thing a read turn uploads. */
    private val readTools = linkedSetOf<String>()

    /** The turn itself read outside text (a read-through tool, a look, grounding). */
    private var readFresh = false

    /** The turn is flagged only because the line before it read (a `carry`, a redacted reply). */
    private var readFlagged = false

    /** The turn so far is not his to keep (a refused line, a typed crisis): drop it, words and reply. */
    private var discarding = false

    /**
     * The engine brain has this turn: it answers it, or failed it, or the route to it was cut off. Its
     * remember asks are then the engine's to save unless it answered and kept nothing ([keepsAsk]). Set at
     * each route, so the last route of a turn that spans a cancel wins; cleared as the turn closes.
     */
    var engineTurn = false

    /** The engine's `done` came back with status `done` this turn: it answered, not failed or refused. */
    private var engineAnswered = false

    /** A `remember` the engine ran this turn came back ok: his ask is kept. */
    private var remembered = false

    /** The engine's `done` said his save ask was not kept, and told him so (`save_ask_unsaved`). */
    private var askUnsaved = false

    /** A tool's result: a `remember` that came back ok is the engine's save of his ask. */
    fun toolResult(name: String, ok: Boolean) {
        if (ok && name == REMEMBER_TOOL) remembered = true
    }

    /** The engine's `done` for this turn: its [status], and whether it said his save ask was not kept. */
    fun engineDone(status: String, saveAskUnsaved: Boolean) {
        if (status == ENGINE_ANSWERED) engineAnswered = true
        if (saveAskUnsaved) askUnsaved = true
    }

    fun sessionStart() {
        turnComplete()
        sawSessionEvents = true
        session = newSession()
        turn = 0
        crisis = false
        carryNext = false
        savedAny = false
    }

    /** [reason] is the session's own close reason, as `LiveAudit` logs it. */
    fun sessionEnd(reason: String = "") {
        turnComplete()
        val id = session
        if (id != null && savedAny && !crisis) emit(TurnAction.End(EndBody(id, endedBy(reason))))
        session = null
        savedAny = false
    }

    fun user(text: String, final: Boolean) {
        val cleaned = text.trim().replace(WHITESPACE, " ")
        when {
            !final || cleaned.isEmpty() -> Unit
            isCrisis(cleaned) -> crisis()
            else -> {
                // New words start a new turn: what was discarded stays discarded.
                if (discarding) takeTurn()
                user += cleaned
            }
        }
    }

    fun assistant(chunk: String, readThroughTurn: Boolean) {
        if (readThroughTurn) readFlagged = true
        if (!discarding) assistant.append(chunk)
    }

    fun toolCall(name: String, readThroughTool: Boolean) {
        if (readThroughTool) {
            readFresh = true
            if (name.isNotBlank()) readTools += name
        }
        if (name.isNotBlank()) tools += name
    }

    /**
     * The turn was marked read-through. [source] `carry` is the previous turn's read still on the
     * model's mind, not a new read, so it must not arm another carry.
     */
    fun readThrough(source: String? = null) {
        if (source == CARRY_SOURCE) readFlagged = true else readFresh = true
    }

    /**
     * A crisis phrase was heard: the turn closes now and the conversation is forgotten at once,
     * with no wait for a `turnComplete` that a typed crisis never sends. Idempotent.
     */
    fun crisis() {
        takeTurn()
        // A reply still on its way (a typed turn in flight) belongs to the forgotten exchange.
        discarding = true
        if (crisis) return
        crisis = true
        session?.let { emit(TurnAction.Forget(it)) }
        // Typed chat has no session events: its next message is a new conversation.
        if (!sawSessionEvents) {
            session = null
            turn = 0
            crisis = false
            carryNext = false
        }
    }

    /** The turn so far is not saved (a line refused before it was answered); the next words start a new one. */
    fun discardTurn() {
        takeTurn()
        discarding = true
    }

    fun turnComplete() {
        val closed = takeTurn() ?: return
        when {
            crisis -> Unit
            isCrisis(closed.reply) -> crisis()
            // A refused or discarded read still reached the model, so the next turn is a carry too.
            closed.discarded -> if (closed.readFresh) carryNext = true
            else -> keep(closed)
        }
    }

    /** Sends a closed turn: in full, as a read mark, or as the bare carry after a read. */
    private fun keep(closed: Closed) {
        val id = session ?: newSession().also { session = it }
        val index = turn++
        val spokenAt = Instant.ofEpochMilli(now()).toString()
        // A flag with no read of its own, right after a read, is that read's carry turn (ADR 0090).
        val read = closed.readFresh || (closed.readFlagged && !carryNext)
        when {
            read -> {
                carryNext = true
                emit(TurnAction.Save(readThroughBody(id, index, spokenAt, closed.readTools, readThrough = true)))
            }
            carryNext -> {
                carryNext = false
                emit(TurnAction.Save(readThroughBody(id, index, spokenAt, emptyList(), readThrough = false)))
            }
            closed.silent -> Unit
            else -> {
                savedAny = true
                emit(
                    TurnAction.Save(
                        TurnBody(
                            session = id,
                            turn = index,
                            userText = LiveAudit.scrub(closed.user),
                            assistantText = LiveAudit.scrub(closed.reply),
                            tools = closed.tools,
                            spokenAt = spokenAt,
                        ),
                    ),
                )
                if (keepsAsk(closed.engineTurn, closed.engineAnswered, closed.remembered, closed.askUnsaved)) {
                    for (fact in RememberAsk.facts(closed.user)) {
                        emit(TurnAction.Remember(id, RememberBody(LiveAudit.scrub(fact))))
                    }
                }
            }
        }
    }

    /**
     * The turn heard so far, cleared for the next one; null when nothing at all happened in it.
     */
    private fun takeTurn(): Closed? {
        val closed = Closed(
            user = user.joinToString(" "),
            reply = assistant.toString().trim().replace(WHITESPACE, " "),
            tools = tools.toList(),
            readTools = readTools.toList(),
            readFresh = readFresh,
            readFlagged = readFlagged,
            discarded = discarding,
            engineTurn = engineTurn,
            engineAnswered = engineAnswered,
            remembered = remembered,
            askUnsaved = askUnsaved,
        )
        user.clear()
        assistant.setLength(0)
        tools.clear()
        readTools.clear()
        readFresh = false
        readFlagged = false
        discarding = false
        engineTurn = false
        engineAnswered = false
        remembered = false
        askUnsaved = false
        return closed.takeUnless { it.silent && it.tools.isEmpty() && !it.readFresh && !it.readFlagged }
    }

    private data class Closed(
        val user: String,
        val reply: String,
        val tools: List<String>,
        val readTools: List<String>,
        val readFresh: Boolean,
        val readFlagged: Boolean,
        val discarded: Boolean,
        val engineTurn: Boolean,
        val engineAnswered: Boolean,
        val remembered: Boolean,
        val askUnsaved: Boolean,
    ) {
        val silent: Boolean get() = user.isEmpty() && reply.isEmpty()
    }

    internal companion object {
        /** The engine's tool that keeps a memory. */
        const val REMEMBER_TOOL = "remember"

        /** `done.status` of a turn the engine answered. */
        const val ENGINE_ANSWERED = "done"

        /** Whether the phone keeps a turn's remember asks itself: the case table in the class KDoc. */
        fun keepsAsk(engineTurn: Boolean, engineAnswered: Boolean, remembered: Boolean, askUnsaved: Boolean): Boolean =
            !engineTurn || (engineAnswered && !remembered && !askUnsaved)

        private val WHITESPACE = Regex("\\s+")

        /** `LiveAudit.readThrough`'s source for the turn after a read (`GeminiLiveSession.READ_THROUGH_CARRY`). */
        private const val CARRY_SOURCE = "carry"

        /**
         * A read turn or its carry turn: its place only, never its words. [tools] are the names of
         * the read-through tools it called (names only, so the engine can say what it was about).
         */
        private fun readThroughBody(
            session: String,
            turn: Int,
            spokenAt: String,
            tools: List<String>,
            readThrough: Boolean,
        ) = TurnBody(
            session = session,
            turn = turn,
            userText = "",
            assistantText = "",
            tools = tools,
            spokenAt = spokenAt,
            readThrough = readThrough,
        )

        /** Close reasons that mean nobody was talking any more: the idle auto-closes. */
        private val TIMEOUT_REASONS = setOf(
            "idle", "warm expired", "follow_up", "missed_twice", "noise", "check_in_no_reply",
        )

        /** Close reasons that mean something broke: a socket, the engine, the mic. */
        private val DROPPED_MARKS = listOf(
            "fail", "stale socket", "closed code", "goaway", "unreachable", "microphone", "mic_",
        )

        /** The engine's word for how a session ended (`turns/end`'s `ended_by`). */
        fun endedBy(reason: String): String {
            val r = reason.trim().lowercase()
            return when {
                r in TIMEOUT_REASONS -> "timeout"
                DROPPED_MARKS.any { it in r } -> "dropped"
                else -> "closed"
            }
        }
    }
}
