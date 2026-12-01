package com.kevin.legion.service

import android.content.Context
import com.kevin.legion.data.local.EpisodicTurn
import com.kevin.legion.data.local.LastTalked
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * What a typed turn leaves behind, now that it no longer rides the Live socket (2026-10-27).
 *
 * Before the move, a typed turn reached episodic memory and the conversation audit trail through
 * `GeminiLiveSession`'s turnComplete like any spoken one. Leaving it unrecorded would silently drop
 * typed chat from memory, so this writes the same rows with the same rules:
 *
 * - **Episodic memory** ([EpisodicTurn]): no longer written (memory-and-vault ticket 10). The
 *   engine distils memories from the #450 turn log, which redacts a read-through turn.
 * - **Conversation audit**: retired (#538). Nothing is written to Room; only the time of his line
 *   goes to [LastTalked], for the greeting's continuity gap.
 * - **[ProactiveBus.noteReply]**: a typed brush-off of a nudge suppresses it like a spoken one.
 *
 * Kept apart from `GeminiLiveSession`'s private writers rather than extracted from them, to stay
 * out of that heavily edited file; the two are short and name each other. Folding both onto one
 * writer is owed.
 *
 * Episodic rows are grouped under one session id per typed conversation, minted here and renewed
 * by [newConversation].
 */
object TypedTurnRecorder {
    private val io = CoroutineScope(Dispatchers.IO + SupervisorJob())

    @Volatile private var sessionId: String = UUID.randomUUID().toString()

    /** "New conversation": later typed turns group under a fresh episodic session. */
    fun newConversation() {
        sessionId = UUID.randomUUID().toString()
    }

    fun record(context: Context, turn: TypedTurnRecord) {
        val app = context.applicationContext
        io.launch {
            if (turn.userText.isNotBlank()) LastTalked.note(app)
            // No episodic capture (memory-and-vault ticket 10): the engine distils memories from
            // the #450 turn log, which carries this turn redacted when it read third-party content.
            runCatching { ProactiveBus.noteReply(app, turn.userText) }
        }
    }
}
