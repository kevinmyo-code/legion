package com.kevin.legion.data.local

import android.content.Context

/**
 * When the user last said or typed anything: one timestamp, read by the greeting's continuity gap
 * (`AriaBrain.buildContinuityNote`). It used to be `MAX(at)` over [ConversationAudit] USER rows;
 * that table is retired (#538), and the gap needs a time, not his words.
 *
 * Only ever moves forward, so a late or repeated note can never make the gap look longer than it is.
 */
object LastTalked {
    private const val PREFS = "last_talked"
    private const val KEY_AT = "last_user_line_at"

    /** He spoke or typed a line at [atMs]. */
    fun note(context: Context, atMs: Long = System.currentTimeMillis()) {
        val prefs = prefs(context)
        if (atMs > prefs.getLong(KEY_AT, 0L)) prefs.edit().putLong(KEY_AT, atMs).apply()
    }

    /** The time of his last line, or null before he has said anything on this install. */
    fun at(context: Context): Long? = prefs(context).getLong(KEY_AT, 0L).takeIf { it > 0L }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/**
 * Deletes every [ConversationAudit] row on this phone (#538, Kevin 2026-12-01: retire the audit
 * upload and delete the rows already stored). The rows held his words, the assistant's replies and
 * tool results, some of them outside text in clear; nothing reads them any more.
 *
 * **Runs on every start, not once.** A database restored from a Drive backup or a pre-migration copy
 * brings old rows back; an unconditional DELETE removes them again, and on an empty table it costs
 * one statement. It removes rows, never schema, so the table keeps its v80 shape (CLAUDE.md
 * section 5). Before deleting, the newest USER row's time is handed to [LastTalked], so the
 * greeting's gap survives; [LastTalked.note] only moves forward, so a second run cannot undo it.
 *
 * @return rows deleted.
 */
object ConversationAuditPurge {
    suspend fun run(context: Context): Int {
        val dao = CarDatabase.getDatabase(context).conversationAuditDao()
        dao.lastUserLineAt()?.let { LastTalked.note(context, it) }
        return dao.deleteAll()
    }
}
