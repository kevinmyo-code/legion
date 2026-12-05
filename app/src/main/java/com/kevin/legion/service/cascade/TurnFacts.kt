package com.kevin.legion.service.cascade

/**
 * What one turn of his knew, and when, for the bench (#521 T1, read by `tools/filler_report.py`): the
 * first tool that started (its name, its class and its holding-line key) and the answer's first text,
 * each in ms from his end of turn. Numbers and names only, never words: `LIVE_AUDIT` carries the words.
 *
 * [toolFields] rides every filler line and the gap line ([TurnGap.line]):
 * `tool_known_at_ms=<n|none> tool=<name|none> tool_kind=<slow|local|write|phone|none>
 * key=<key|generic|silent|none>`.
 * `tool_kind` is the engine's class for its own tools and `phone` for a call the phone runs (its own
 * loop's, or one the engine relayed); `key` is the tool's [ToolFillers] key, `generic` when it has no
 * lines of its own. Thread-safe.
 */
internal class TurnFacts(private val eotAtMs: Long) {
    private var tool: String? = null
    private var kind = NONE
    private var key = NONE
    private var toolAtMs: Long? = null
    private var firstTextAtMs: Long? = null

    /** A tool started at [atMs]; the turn's first one is kept. */
    @Synchronized
    fun toolStarted(name: String, kind: String, key: String, atMs: Long) {
        if (tool != null) return
        tool = token(name)
        this.kind = token(kind)
        this.key = token(key)
        toolAtMs = atMs
    }

    /**
     * The tool [toolStarted] kept as the first was taken back: code's read, never put in the turn. The
     * next one to start is the turn's first. Another tool's name changes nothing.
     */
    @Synchronized
    fun toolWithdrawn(name: String) {
        if (tool != token(name)) return
        tool = null
        kind = NONE
        key = NONE
        toolAtMs = null
    }

    /** The answer's first text arrived at [atMs]; kept once. */
    @Synchronized
    fun firstText(atMs: Long) {
        if (firstTextAtMs == null) firstTextAtMs = atMs
    }

    /** When the answer's first text arrived, or null. */
    @Synchronized
    fun firstTextAtMs(): Long? = firstTextAtMs

    @Synchronized
    fun toolFields(): String =
        "tool_known_at_ms=${since(toolAtMs)} tool=${tool ?: NONE} tool_kind=$kind key=$key"

    /** `first_sentence_at_ms=<n|none>`: the answer's first text, from his end of turn. */
    @Synchronized
    fun firstTextField(): String = "first_sentence_at_ms=${since(firstTextAtMs)}"

    /** [atMs] as ms after his end of turn. */
    fun sinceEot(atMs: Long): Long = atMs - eotAtMs

    private fun since(at: Long?): String = at?.let { "${it - eotAtMs}" } ?: NONE

    companion object {
        const val NONE = "none"

        /** The fields when no turn of his is being timed. */
        const val NO_TOOL = "tool_known_at_ms=none tool=none tool_kind=none key=none"

        /** The class of a call the phone runs: its own loop's, or one the engine relayed. */
        const val PHONE = "phone"

        private const val MAX_TOKEN = 40

        /** A name as a log token: letters, digits, `_` and `:` only. */
        fun token(s: String): String =
            s.filter { it.isLetterOrDigit() || it == '_' || it == ':' }.take(MAX_TOKEN).ifEmpty { NONE }
    }
}
