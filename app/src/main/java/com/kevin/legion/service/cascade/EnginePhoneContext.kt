package com.kevin.legion.service.cascade

import org.json.JSONArray
import org.json.JSONObject
import java.util.TimeZone

/**
 * What the engine cannot know about this conversation unless the phone says so (Contract v2
 * `client_facts`): the turns and lines the PHONE answered since the engine's last turn, the last line
 * it spoke, whether that line read outside text, his language, the clock's offset, and how much of a
 * cut-off engine reply he heard. Sent on the engine's next turn, then cleared; what he heard stays
 * until a turn that carried it is answered ([heard]).
 *
 * Read-through answers are never sent in clear: a tainted phone turn goes with its answer blanked
 * (the engine blanks it too), and a read-through line is never a `prior_line`; it sets
 * `carry_tainted` instead.
 */
internal class EnginePhoneContext(private val clock: () -> Long = System::currentTimeMillis) {
    private val turns = ArrayDeque<JSONObject>()
    private var priorLine: String? = null
    private var carryTainted = false
    private var heardUntil: JSONObject? = null
    private var engineTurnRecorded = false

    /**
     * A test conversation (`TestTurnPolicy`): every turn says so (`client_facts.test_mode`), and the
     * engine refuses its writes and acting calls and keeps its words only while the conversation runs: the
     * phone's close ([EngineBrain.closeTestConversation]) and an idle sweep scrub them (sprint 3b T5).
     */
    @Volatile var testMode = false

    /** The engine turn whose reply is (or was last) playing, for `heard_until`; null after a phone turn. */
    @Volatile var lastEngineTurn: String? = null

    /**
     * Where he is, as the phone's own place source in its three states (`client_facts.place`):
     * `facts`, `empty` (read, nothing worth saying: home) or `unreadable` (not read). Unreadable is
     * never sent as empty and neither says he is home. Null: not read yet.
     */
    @Volatile var place: JSONObject? = null

    /** His conversation language from the phone's whole-turn switch (a name, e.g. "Spanish"). */
    @Volatile var language: String? = null

    /** The engine is answering a turn: the facts were sent with it; its own record is not the phone's. */
    @Synchronized
    fun engineAnswering() {
        turns.clear()
        priorLine = null
        carryTainted = false
        engineTurnRecorded = true
    }

    /**
     * A new turn is being routed: the last turn's own record is in (review R5: a cut-off engine turn
     * that was never recorded must not make the next phone turn look like the engine's).
     */
    @Synchronized
    fun newTurn() {
        engineTurnRecorded = false
    }

    /** The greeting the phone spoke: the engine's `prior_line`, never phone state his reply answers. */
    @Synchronized
    fun greeted(line: String) {
        if (line.isNotBlank()) priorLine = line.take(MAX_PRIOR_CHARS)
    }

    /**
     * [chars] of the engine's last reply were heard before he cut in (a barge-in, a tap). The turn
     * noted, or null when no engine reply was playing.
     */
    @Synchronized
    fun cutOff(chars: Int): String? {
        val turn = lastEngineTurn ?: return null
        heardUntil = JSONObject().put("turn_id", turn).put("chars", chars.coerceAtLeast(0))
        lastEngineTurn = null
        return turn
    }

    /**
     * What he heard of a cut-off engine reply (`heard_until`), for every turn and every decision on a
     * held turn (`go`, `take`) until an engine turn that carried it is answered ([delivered]), a later
     * cut replaces it, or [uncut] takes it back (review r2 L4). Not cleared when a turn merely carries
     * it: that turn may never be the engine's (a take then a repost, a stop's take, a go after the
     * engine's 5 s hold ran out), and the engine stores a repeat once.
     */
    val heard: JSONObject?
        @Synchronized get() = heardUntil

    /** The engine answered a turn that carried [sent] as [heard]: it has it, so it goes no more. */
    @Synchronized
    fun delivered(sent: JSONObject?) {
        if (sent != null && heardUntil === sent) heardUntil = null
    }

    /**
     * The cut [cutOff] noted for [turn] did not happen: a held barge-in said nothing and the reply
     * played on ([BargeHold]). Nothing goes as heard, and the reply is the one a later cut reports.
     */
    @Synchronized
    fun uncut(turn: String) {
        if (heardUntil?.optString("turn_id") != turn) return
        heardUntil = null
        lastEngineTurn = turn
    }

    /**
     * One exchange the conversation recorded ([said] his words, or blank for a line the phone spoke
     * on its own, [answer] what was said). The engine's own turn is skipped once.
     */
    @Synchronized
    fun recorded(said: String, answer: String, readThrough: Boolean, fromUser: Boolean) {
        if (engineTurnRecorded) {
            engineTurnRecorded = false
            return
        }
        val blank = readThrough
        if (answer.isNotBlank()) {
            priorLine = if (blank) null else answer.take(MAX_PRIOR_CHARS)
            carryTainted = blank
        }
        if (fromUser && said.isNotBlank()) add(said, if (blank) "" else answer, blank)
    }

    private fun add(said: String, answer: String, tainted: Boolean) {
        turns.addLast(
            JSONObject()
                .put("said", said.take(MAX_SAID_CHARS))
                .put("answer", answer.take(MAX_ANSWER_CHARS))
                .put("tainted", tainted),
        )
        while (turns.size > MAX_TURNS || size() > MAX_TOTAL_CHARS) turns.removeFirst()
    }

    /** The `client_facts` object for the engine's next turn. */
    @Synchronized
    fun facts(): JSONObject {
        val offsetMinutes = TimeZone.getDefault().getOffset(clock()) / MS_PER_MINUTE
        val out = JSONObject().put("utc_offset_minutes", offsetMinutes)
        if (testMode) out.put("test_mode", true)
        place?.let { out.put("place", it) }
        language?.let { out.put("language", it.take(MAX_LANGUAGE_CHARS)) }
        if (carryTainted) out.put("carry_tainted", true)
        priorLine?.let { out.put("prior_line", it) }
        heardUntil?.let { out.put("heard_until", it) }
        if (turns.isNotEmpty()) out.put("phone_turns", JSONArray(turns.toList()))
        return out
    }

    private fun size(): Int = turns.sumOf { it.optString("said").length + it.optString("answer").length }

    companion object {
        /** The engine's `client_facts` limits (`agents/legion/client_facts.py`). */
        const val MAX_TURNS = 6
        const val MAX_SAID_CHARS = 500
        const val MAX_ANSWER_CHARS = 1_000
        const val MAX_TOTAL_CHARS = 4_000
        const val MAX_PRIOR_CHARS = 300
        const val MAX_LANGUAGE_CHARS = 32

        private const val MS_PER_MINUTE = 60_000

    }
}
