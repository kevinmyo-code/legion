package com.kevin.legion.data.local

import com.kevin.legion.testutil.RoomTestReset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * #538 (Kevin, 2026-12-01: retire the audit upload and delete the rows already stored). Every
 * `conversation_audit` row on the phone goes, on every start, and the greeting's "last talked"
 * time survives the delete. Invented rows only.
 */
@RunWith(RobolectricTestRunner::class)
class ConversationAuditPurgeTest {

    private val context = RuntimeEnvironment.getApplication()
    private val t0 = 1_790_000_000_000L

    @Before
    fun reset() {
        RoomTestReset.resetCarDatabaseSingleton()
        context.getSharedPreferences("last_talked", android.content.Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun row(kind: String, at: Long, content: String) =
        ConversationAudit(turnSeq = 0, kind = kind, content = content, at = at)

    @Test
    fun `every audit row is deleted, and a second run is a no-op`() = runBlocking {
        val db = CarDatabase.getDatabase(context)
        val dao = db.conversationAuditDao()
        dao.insert(row(ConversationAudit.Kind.USER, t0, "an invented question"))
        dao.insert(row(ConversationAudit.Kind.TOOL_RESULT, t0 + 1_000, "an invented web page"))
        dao.insert(row(ConversationAudit.Kind.COMPANION, t0 + 2_000, "an invented answer"))
        db.memoryAuditDao().record(MemoryAudit.Event.SPOKEN, MemoryAudit.Store.SPEECH, "an invented line")

        assertEquals(3, ConversationAuditPurge.run(context))
        assertEquals(0, dao.count())
        assertEquals("a neighbouring table is untouched", 1, db.memoryAuditDao().count())

        assertEquals(0, ConversationAuditPurge.run(context))
        assertEquals(0, dao.count())
        assertEquals(1, db.memoryAuditDao().count())
    }

    @Test
    fun `the last user line's time is kept before the rows go, and a second run cannot clear it`() = runBlocking {
        val dao = CarDatabase.getDatabase(context).conversationAuditDao()
        dao.insert(row(ConversationAudit.Kind.USER, t0, "an invented question"))
        dao.insert(row(ConversationAudit.Kind.USER, t0 + 60_000, "an invented follow-up"))
        dao.insert(row(ConversationAudit.Kind.COMPANION, t0 + 90_000, "a reply is not him talking"))

        ConversationAuditPurge.run(context)
        assertEquals(t0 + 60_000, LastTalked.at(context))

        ConversationAuditPurge.run(context)
        assertEquals(t0 + 60_000, LastTalked.at(context))
    }

    @Test
    fun `a newer time already noted is never moved back by an old row`() = runBlocking {
        val dao = CarDatabase.getDatabase(context).conversationAuditDao()
        LastTalked.note(context, t0 + 500_000)
        dao.insert(row(ConversationAudit.Kind.USER, t0, "an invented question"))

        ConversationAuditPurge.run(context)
        assertEquals(t0 + 500_000, LastTalked.at(context))
    }

    @Test
    fun `an empty table on a fresh install notes nothing`() = runBlocking {
        assertEquals(0, ConversationAuditPurge.run(context))
        assertNull(LastTalked.at(context))
    }
}
