package com.kevin.legion.service.cascade

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The readout's recent turns, newest last ([turns]), and the start of each new one ([start]). A
 * conversation holds one only while "Show turn timing" is on ([TurnTimingReadout.forConversation]);
 * off, it holds none and every mark is a skipped null check.
 */
internal class TurnTimingFeed(private val keep: Int = KEEP) {
    private val _turns = MutableStateFlow<List<TurnTiming>>(emptyList())
    val turns: StateFlow<List<TurnTiming>> = _turns.asStateFlow()

    @Volatile private var live: TurnTimingMarks? = null
    private var nextId = 0L

    /**
     * A turn of his was decided at [eotAtMs]; [speechEndAtMs] is his last voiced frame (0: none). The
     * turn before it is finished first if it was still open.
     */
    @Synchronized
    fun start(eotAtMs: Long, speechEndAtMs: Long, voiceBackend: String?): TurnTimingMarks {
        live?.mark(TurnMark.Finish)
        val first = TurnTiming(
            id = nextId++,
            decisionAtMs = eotAtMs,
            speechToDecisionMs = speechEndAtMs.takeIf { it in 1..eotAtMs }?.let { eotAtMs - it },
            voiceBackend = voiceBackend,
        )
        put(first)
        return TurnTimingMarks(first, ::put).also { live = it }
    }

    /** A cloud speech log line: a retry or fallback ([TurnMark.ofSpeechLine]) for the open turn. */
    fun speechLine(line: String) {
        val open = live ?: return
        TurnMark.ofSpeechLine(line)?.let(open::mark)
    }

    fun clear() {
        live = null
        _turns.value = emptyList()
    }

    private fun put(turn: TurnTiming) = _turns.update { list ->
        val at = list.indexOfFirst { it.id == turn.id }
        (if (at >= 0) list.toMutableList().also { it[at] = turn } else list + turn).takeLast(keep)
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
        t.answerAfterDecisionMs != null -> TurnTiming.Outcome.ANSWERED
        t.failed.isNotEmpty() -> TurnTiming.Outcome.FAILED
        else -> TurnTiming.Outcome.UNANSWERED
    }
}

/** The process's one feed, which the conversation screen collects, and the switch that hands it to a conversation. */
internal object TurnTimingReadout {
    val feed = TurnTimingFeed()

    /** The feed for a conversation opening now, or null when the readout is off (read once per conversation). */
    fun forConversation(context: Context): TurnTimingFeed? = feed.takeIf { TurnTimingSettings.show(context) }
}

/** Settings > Assistant > Show turn timing. Off by default. */
internal object TurnTimingSettings {
    private const val PREFS = "turn_timing"
    private const val KEY_SHOW = "show"

    fun show(context: Context): Boolean = prefs(context).getBoolean(KEY_SHOW, false)

    fun setShow(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_SHOW, on).apply()
        if (!on) TurnTimingReadout.feed.clear()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
