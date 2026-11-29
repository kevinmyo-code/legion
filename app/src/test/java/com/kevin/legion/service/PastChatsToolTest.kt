package com.kevin.legion.service

import com.kevin.legion.memory.ChatSummary
import com.kevin.legion.memory.ChatTurn
import com.kevin.legion.memory.MemoryOutcome
import com.kevin.legion.memory.PastChats
import com.kevin.legion.memory.PastChatsSource
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * Issue #489: the `memory` tool's `chats` and `chat` actions over a fake engine. Robolectric for
 * `org.json`, which is stubbed in a plain JVM test. The engine's own search and privacy rules are
 * `server/tests/test_past_chats.py`.
 */
@RunWith(RobolectricTestRunner::class)
class PastChatsToolTest {

    private val context = RuntimeEnvironment.getApplication()
    private val zone = ZoneId.of("America/Chicago")

    private class FakeSource(
        val hits: List<ChatSummary> = emptyList(),
        val turns: List<ChatTurn> = emptyList(),
        val offline: Boolean = false,
    ) : PastChatsSource {
        val searches = mutableListOf<List<String?>>()
        val opened = mutableListOf<String>()

        override suspend fun search(query: String, since: String?, until: String?, limit: Int): MemoryOutcome<List<ChatSummary>> {
            searches.add(listOf(query, since, until))
            return if (offline) MemoryOutcome.Unreachable("No network.") else MemoryOutcome.Ok(hits)
        }

        override suspend fun open(session: String): MemoryOutcome<List<ChatTurn>> {
            opened.add(session)
            return if (offline) MemoryOutcome.Unreachable("No network.") else MemoryOutcome.Ok(turns)
        }
    }

    private fun ms(text: String): Long = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    private fun install(source: FakeSource) {
        MemoryToolbox.pastChatsFactory = { source }
    }

    private fun call(args: String): JSONObject = runBlocking {
        MemoryToolbox.dispatch(context, "memory", JSONObject(args), false)!!
    }

    @Before
    fun zone() {
        MemoryToolbox.zone = { zone }
    }

    @After
    fun reset() {
        MemoryToolbox.pastChatsFactory = MemoryToolbox::enginePastChats
        MemoryToolbox.zone = ZoneId::systemDefault
    }

    @Test
    fun `chats sends the topic and the person's own days, until inclusive`() {
        val source = FakeSource(
            hits = listOf(ChatSummary("s3", ms("2026-11-24T15:10"), "Kevin decided the RV leaves Katy in January.")),
        )
        install(source)
        val out = call("""{"action":"chats","query":"RV","since":"2026-11-21","until":"2026-11-27"}""")
        assertTrue(out.getBoolean("success"))
        assertEquals(listOf("RV", "2026-11-21T00:00-06:00", "2026-11-28T00:00-06:00"), source.searches.single())
        val hit = out.getJSONArray("chats").getJSONObject(0)
        assertEquals("s3", hit.getString("id"))
        assertEquals("Tue Nov 24, 3:10 PM", hit.getString("ended"))
        assertTrue(hit.getString("summary").contains("RV leaves Katy"))
        assertEquals(PastChats.USE_NOTE, out.getString("how_to_use"))
        assertTrue(out.getString("how_to_use").contains("not facts from the record"))
    }

    @Test
    fun `chats with no days sends no bounds, and an empty answer says never guess`() {
        val source = FakeSource()
        install(source)
        val out = call("""{"action":"chats","query":"gym"}""")
        assertEquals(listOf("gym", null, null), source.searches.single())
        assertTrue(out.getBoolean("success"))
        assertEquals(0, out.getInt("count"))
        assertEquals(PastChats.EMPTY_NOTE, out.getString("message"))
    }

    @Test
    fun `a day that is not a date searches nothing`() {
        val source = FakeSource()
        install(source)
        val out = call("""{"action":"chats","since":"last tuesday"}""")
        assertFalse(out.getBoolean("success"))
        assertEquals(PastChats.BAD_DAY_NOTE, out.getString("message"))
        assertTrue(source.searches.isEmpty())
    }

    @Test
    fun `offline says the engine is out of reach, with no phone copy`() {
        install(FakeSource(offline = true))
        val out = call("""{"action":"chats","query":"rv"}""")
        assertFalse(out.getBoolean("success"))
        assertTrue(out.getString("message").contains("can't reach the engine"))
        val opened = call("""{"action":"chat","id":"s1"}""")
        assertFalse(opened.getBoolean("success"))
    }

    @Test
    fun `chat opens his words and only tool-free replies, in order`() {
        val source = FakeSource(
            turns = listOf(
                ChatTurn("s1", 1, "Add milk to the list.", "Milk is on it, the store closes at nine.", true, ms("2026-11-24T15:01")),
                ChatTurn("s1", 0, "My gym moved to Elm Street.", "Noted, Elm Street.", false, ms("2026-11-24T15:00")),
            ),
        )
        install(source)
        val out = call("""{"action":"chat","id":"s1"}""")
        assertTrue(out.getBoolean("success"))
        assertEquals("s1", source.opened.single())
        val lines = out.getJSONArray("lines")
        assertEquals(
            listOf("User: My gym moved to Elm Street.", "You: Noted, Elm Street.", "User: Add milk to the list."),
            (0 until lines.length()).map { lines.getString(it) },
        )
        assertEquals("Tue Nov 24, 3:00 PM", out.getString("started"))
        assertFalse(out.has("note"))
    }

    @Test
    fun `a chat the engine does not have is said plainly, and a blank id reads nothing`() {
        install(FakeSource())
        val out = call("""{"action":"chat","id":"gone"}""")
        assertEquals(PastChats.NO_CHAT_NOTE, out.getString("message"))
        val blank = call("""{"action":"chat"}""")
        assertFalse(blank.getBoolean("success"))
        assertTrue(blank.getString("message").startsWith("Nothing was read"))
    }

    @Test
    fun `a long chat keeps the matching lines first, in order`() {
        val filler = (0 until 40).map { "User: line $it " + "x".repeat(200) }
        val lines = filler.take(10) + listOf("User: the RV leaves in January", "You: January it is") + filler.drop(10)
        val (kept, clipped) = PastChats.fit(lines, "what about the RV")
        assertTrue(clipped)
        assertTrue(kept.indexOf("User: the RV leaves in January") in 0 until kept.indexOf("You: January it is"))
        assertTrue(kept.sumOf { it.length + 1 } <= PastChats.OPEN_CHARS_MAX)
        assertEquals(filler.last(), kept.last())
    }

    @Test
    fun `topic words and day bounds match the engine's`() {
        assertEquals(listOf("rv"), PastChats.topicWords("What did we say about the RV last week, the RV?"))
        assertEquals(listOf("quanex", "ap", "report"), PastChats.topicWords("Quanex AP report"))
        assertNull(PastChats.bound(" ", zone, end = false))
        assertEquals("2026-11-25T00:00-06:00", PastChats.bound("2026-11-24", zone, end = true))
    }
}
