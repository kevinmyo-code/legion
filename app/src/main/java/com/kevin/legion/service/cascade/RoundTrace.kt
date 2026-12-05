package com.kevin.legion.service.cascade

import org.json.JSONObject

/**
 * One model round's shape, for its `llm_round` log line (phone voice plan U0): the kinds of part
 * that came, in order, and when. All times are ms from the round's request; -1 when it never came.
 * Settles whether a slow round 1 ran a server-side tool (Google Search) before its call.
 */
data class RoundTrace(
    val round: Int,
    /** [kindOf] each part, in order, with [GROUNDING] where grounding metadata first came. */
    val parts: List<String>,
    val firstEventMs: Long,
    val firstPartMs: Long,
    /** The stream's end. */
    val endMs: Long,
    /** When the round's calls started running; -1 for a round with none. */
    val dispatchMs: Long,
) {
    fun line(): String =
        "llm_round round=$round parts=${runs(parts)} first_event_ms=$firstEventMs first_part_ms=$firstPartMs " +
            "end_ms=$endMs dispatch_ms=$dispatchMs"

    companion object {
        const val GROUNDING = "grounding"

        /**
         * `text`, `thought`, `call`, or the part's own first key for anything else (a server-side
         * `toolCall` or `toolResponse`, `executableCode`), never its content.
         */
        fun kindOf(part: JSONObject): String = when {
            part.has("functionCall") -> "call"
            part.has("text") -> if (part.optBoolean("thought", false)) "thought" else "text"
            else -> part.keys().asSequence().firstOrNull { it != "thoughtSignature" && it != "thought" } ?: "empty"
        }

        /** `text*3,call`: each run of one kind once, with its count when more than one; `none` for no parts. */
        fun runs(kinds: List<String>): String {
            if (kinds.isEmpty()) return "none"
            val out = mutableListOf<Pair<String, Int>>()
            for (k in kinds) {
                val last = out.lastOrNull()
                if (last?.first == k) out[out.size - 1] = k to last.second + 1 else out += k to 1
            }
            return out.joinToString(",") { (k, n) -> if (n > 1) "$k*$n" else k }
        }
    }
}
