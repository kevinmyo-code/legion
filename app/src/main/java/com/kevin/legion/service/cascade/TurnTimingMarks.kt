package com.kevin.legion.service.cascade

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The readout's recent turns, newest last ([turns]), and the start of each new one ([start]). Every
 * conversation holds the one feed ([TurnTimingReadout.forConversation]), emptied as it opens; it records
 * only while [recording] is on ("Show turn timing"), checked at each turn's start, so the switch takes
 * effect from the next turn of a conversation already open. Off, [start] hands back null and every mark
 * of that turn is a skipped null check.
 *
 * Each turn's marks go through its own [TurnTimingMarks], which the voice loop carries on the turn
 * (its record, its reply's speaker): a mark of one turn never lands on another, and a new turn never
 * ends the one before it, which ends on its own reply's end, cut or failure.
 */
internal class TurnTimingFeed(private val keep: Int = KEEP, recording: Boolean = true) {
    private val _turns = MutableStateFlow<List<TurnTiming>>(emptyList())
    val turns: StateFlow<List<TurnTiming>> = _turns.asStateFlow()

    private val _recording = MutableStateFlow(recording)
    val recording: StateFlow<Boolean> = _recording.asStateFlow()

    /** The newest turn: a retry or hedge of a transcript belongs to it while its words are not in. */
    @Volatile private var newest: TurnTimingMarks? = null

    /**
     * The turn whose reply the voice is saying now, set as each reply's speaker is made (null for a
     * line of no turn of his): a voice retry or fallback belongs to it, and a cut cuts it.
     */
    @Volatile var voicing: TurnTimingMarks? = null

    private var nextId = 0L

    /** Turns below this id were started before the last [clear]; their late marks are dropped. */
    private var floorId = 0L

    /** Guards [floorId] and the list together; a leaf lock (taken last, never held while taking another). */
    private val listLock = Any()

    /**
     * A turn of his was decided at [eotAtMs]; [speechEndAtMs] is his last voiced frame (0: none). Null
     * while not [recording]: a turn is timed whole or not at all, never from its middle.
     */
    @Synchronized
    fun start(eotAtMs: Long, speechEndAtMs: Long, voiceBackend: String?): TurnTimingMarks? {
        if (!_recording.value) {
            newest = null
            return null
        }
        val first = TurnTiming(
            id = nextId++,
            decisionAtMs = eotAtMs,
            speechToDecisionMs = speechEndAtMs.takeIf { it in 1..eotAtMs }?.let { eotAtMs - it },
            voiceBackend = voiceBackend,
        )
        put(first)
        return TurnTimingMarks(first, ::put).also { newest = it }
    }

    /**
     * A cloud speech log line: a retry or fallback ([TurnMark.ofSpeechLine]) for the turn it belongs
     * to. A transcript's goes to the newest turn while its words are not in; the voice's to the turn
     * being voiced ([voicing]). Neither open: it is dropped, never put on whatever turn is live.
     */
    fun speechLine(line: String) {
        val mark = TurnMark.ofSpeechLine(line) ?: return
        val to = if (TurnMark.isSpeechToText(line)) newest?.takeIf { it.awaitingWords } else voicing
        to?.mark(mark)
    }

    /** On: the next turn is timed. Off: nothing is kept, and the open turns' later marks are dropped. */
    @Synchronized
    fun setRecording(on: Boolean) {
        _recording.value = on
        if (!on) clear()
    }

    /** Empty: a new conversation, or the setting off. Turns already started drop their later marks. */
    @Synchronized
    fun clear() {
        newest = null
        voicing = null
        synchronized(listLock) {
            floorId = nextId
            _turns.value = emptyList()
        }
    }

    private fun put(turn: TurnTiming) = synchronized(listLock) {
        if (turn.id < floorId) return@synchronized
        _turns.update { list ->
            val at = list.indexOfFirst { it.id == turn.id }
            (if (at >= 0) list.toMutableList().also { it[at] = turn } else list + turn).takeLast(keep)
        }
    }

    companion object {
        const val KEEP = 12
    }
}

/**
 * One turn's record as its marks arrive ([TurnMark]). A mark after the turn is final is ignored, so a
 * late tool or a later line never rewrites it. Thread-safe.
 */
internal class TurnTimingMarks(start: TurnTiming, private val publish: (TurnTiming) -> Unit) {
    private var turn = start

    /** Open, and his words not in yet (no transcript, none failed). */
    val awaitingWords: Boolean
        get() = synchronized(this) { !turn.isFinal && turn.speechBackend == null && TRANSCRIPT !in turn.failed }

    fun mark(m: TurnMark) {
        synchronized(this) {
            if (turn.isFinal) return
            val next = m.applyTo(turn)
            turn = if (m.ends) next.copy(outcome = outcomeOf(next)) else next
            // Inside the lock: marks from two threads reach the feed in the order they were made.
            publish(turn)
        }
    }

    private fun outcomeOf(t: TurnTiming) = when {
        t.cut != null -> TurnTiming.Outcome.CUT
        t.answerWrittenAfterDecisionMs != null -> TurnTiming.Outcome.ANSWERED
        t.failed.isNotEmpty() -> TurnTiming.Outcome.FAILED
        else -> TurnTiming.Outcome.UNANSWERED
    }

    private companion object {
        const val TRANSCRIPT = "transcript"
    }
}

/** The process's one feed, which the conversation screen collects, and hands it to every conversation. */
internal object TurnTimingReadout {
    val feed = TurnTimingFeed(recording = false)

    @Volatile private var loaded = false

    /**
     * The feed for a conversation opening now, emptied: a new conversation never opens on the last
     * one's figures. It times a turn only while the setting is on.
     */
    fun forConversation(context: Context): TurnTimingFeed = loaded(context).also { it.clear() }

    /** "Show turn timing", live: the saved setting, then every flip of it, at once. */
    fun showing(context: Context): StateFlow<Boolean> = loaded(context).recording

    /** The setting flipped: the feed follows at once ([TurnTimingFeed.setRecording]). */
    fun setRecording(context: Context, on: Boolean) = loaded(context).setRecording(on)

    /** The saved setting is read once per process; after that [TurnTimingSettings.setShow] keeps the feed in step. */
    private fun loaded(context: Context): TurnTimingFeed {
        if (!loaded) {
            synchronized(this) {
                if (!loaded) {
                    feed.setRecording(TurnTimingSettings.show(context))
                    loaded = true
                }
            }
        }
        return feed
    }
}

/** Settings > Assistant > Show turn timing. Off by default; a flip applies from the next turn. */
internal object TurnTimingSettings {
    private const val PREFS = "turn_timing"
    private const val KEY_SHOW = "show"

    fun show(context: Context): Boolean = prefs(context).getBoolean(KEY_SHOW, false)

    fun setShow(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_SHOW, on).apply()
        TurnTimingReadout.setRecording(context, on)
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
