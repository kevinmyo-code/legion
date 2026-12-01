@file:Suppress("MaxLineLength") // invented log lines read best on one line

package com.kevin.legion.service

import com.kevin.legion.memory.MemberMemory
import com.kevin.legion.service.conversationlog.ConversationSpool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The one-off ADR 0090 cleanup (2026-11-17, Kevin: "Blank them", counts first). Dry run counts and
 * changes nothing; the real run blanks only a folded mail, brief, parcel or flight result and the
 * reply of that turn, with the marker new lines get. The Room audit half went with that table
 * (#538). Invented lines only.
 */
@RunWith(RobolectricTestRunner::class)
class ReadThroughCleanupTest {

    @get:Rule val tmp = TemporaryFolder()

    private val t0 = ReadThroughCleanup.SINCE_MS + 86_400_000L

    // --- the spool -------------------------------------------------------------------------------

    private fun l(msg: String) = "11-15 08:00:00.000 100 200 I LIVE_AUDIT: $msg"

    private val spool = listOf(
        l("session_start model=invented async_set=none"),
        l("user final=true text=\"read my newest email\""),
        l("tool_call id=c1 name=look_up async=false args={\"domain\":\"ask_mail\",\"question\":\"newest\"}"),
        l("tool_result id=c1 name=look_up success=true ms=900 scheduling=none sent=true response={\"text\":\"An invented mail body\"}"),
        l("assistant text=\"The invented mail says hello\""),
        l("turn_complete"),
        l("user final=true text=\"what's on today\""),
        l("tool_call id=c2 name=day async=false args={\"action\":\"read_calendar\"}"),
        l("tool_result id=c2 name=day success=true ms=90 scheduling=none sent=true response={\"events\":\"An invented event\"}"),
        l("assistant text=\"You have an invented event\""),
        l("turn_complete"),
        "11-15 08:00:01.000 100 200 I LIVE_LATENCY: tool_ms=900 tool=look_up",
    )

    @Test
    fun `the spool blanker blanks the mail result and that turn's reply only`() {
        val b = ReadThroughCleanup.SpoolBlanker()
        val out = spool.map(b::line)
        assertEquals(2, b.changed)
        assertFalse(out.joinToString("\n").contains("invented mail"))
        assertTrue(out[3].endsWith("response=\"${LiveAudit.REDACTED}\""))
        assertTrue(out[4].endsWith("assistant text=\"${LiveAudit.REDACTED}\""))
        assertEquals("his own words stay", spool[1], out[1])
        assertEquals("a calendar result stays", spool[8], out[8])
        assertEquals("the next turn's reply stays", spool[9], out[9])
        assertEquals(spool.last(), out.last())
        // Idempotent: a second pass changes nothing.
        val again = ReadThroughCleanup.SpoolBlanker()
        out.map(again::line)
        assertEquals(0, again.changed)
    }

    @Test
    fun `the spool is rewritten only when asked`() {
        val dir = tmp.newFolder("conversationlog")
        val s = ConversationSpool(dir)
        s.appendAll(spool, t0)
        val before = java.io.File(dir, "current.log").readText()
        assertEquals(2, s.rewrite(write = false, line = ReadThroughCleanup.SpoolBlanker()::line))
        assertEquals("a dry run changes nothing", before, java.io.File(dir, "current.log").readText())
        assertEquals(2, s.rewrite(write = true, line = ReadThroughCleanup.SpoolBlanker()::line))
        val after = java.io.File(dir, "current.log").readText()
        assertFalse(after.contains("invented mail"))
        assertTrue(after.contains("An invented event"))
        assertEquals(spool.size, after.lines().count { it.isNotEmpty() })
    }

    // --- memories --------------------------------------------------------------------------------

    private fun memory(id: String, source: String, at: Long, retired: String? = null) = MemberMemory(
        id = id, text = "invented", kind = "fact", importance = 1, decayClass = "durable", source = source,
        shared = false, aboutYou = true, createdAtMs = at, retiredReason = retired,
    )

    @Test
    fun `memories to review are consolidated ones made in the window, by id`() {
        val ids = ReadThroughCleanup.memoryCandidates(
            listOf(
                memory("m3", "consolidation", t0),
                memory("m1", "consolidation", t0 + 1),
                memory("m2", "phone", t0),
                memory("m4", "consolidation", ReadThroughCleanup.SINCE_MS - 1),
                memory("m5", "consolidation", t0, retired = "merged"),
            ),
        )
        assertEquals(listOf("m1", "m3"), ids)
    }

    // --- the report ------------------------------------------------------------------------------

    @Test
    fun `the report covers the spool and memories only, since the audit table is retired`() {
        val report = ReadThroughCleanup.Report(real = false, spoolLines = 2, memoryIds = listOf("m1"))
        assertEquals(
            listOf(
                "readthrough_cleanup dry=true table=conversation_log_spool rows=2",
                "readthrough_cleanup memories_to_review count=1 ids=m1",
            ),
            report.lines(),
        )
        assertEquals("Found 2 unsent log lines; 1 memories to review (m1).", report.summary())
    }
}
