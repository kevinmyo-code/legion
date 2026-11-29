package com.kevin.midnightai.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** Issue #489 on the head unit: Moose searches past chats the way Alfred does. */
class PastChatsSearchTest {

    @Test
    fun `four chats today all come back, the third newest included`() {
        val chats = (1..4).map { chat(at(2026, 11, 28, 8 + it), "Chat number $it.") }
        val since = PastChatsSearch.bound("2026-11-28", ZONE, end = false)
        val until = PastChatsSearch.bound("2026-11-28", ZONE, end = true)
        val hits = PastChatsSearch.search(chats, CAR, "", since, until)
        assertEquals(listOf("Chat number 4.", "Chat number 3.", "Chat number 2.", "Chat number 1."), hits.map { it.summary })
    }

    @Test
    fun `a topic and a day range find the right chat`() {
        val brakes = chat(at(2026, 11, 20, 18), "They talked about the brake noise.", listOf("the brakes squeal"))
        val tahoe = chat(at(2026, 11, 24, 15), "Planning the Tahoe trip.")
        val oldBrakes = chat(at(2026, 10, 2, 9), "Brake pads ordered.")
        val all = listOf(brakes, tahoe, oldBrakes)
        val hits = PastChatsSearch.search(
            all,
            CAR,
            "what did we say about the brakes",
            PastChatsSearch.bound("2026-11-15", ZONE, end = false),
            PastChatsSearch.bound("2026-11-28", ZONE, end = true),
        )
        assertEquals(listOf(brakes), hits)
    }

    @Test
    fun `until is inclusive of its day`() {
        val late = chat(at(2026, 11, 24, 23), "Late chat about tires.")
        val hits = PastChatsSearch.search(listOf(late), CAR, "tires", null, PastChatsSearch.bound("2026-11-24", ZONE, end = true))
        assertEquals(listOf(late), hits)
    }

    @Test
    fun `a topic word matches at a word start, not inside another word`() {
        val rv = chat(at(2026, 11, 22, 10), "Looked at RVs for the summer.")
        val server = chat(at(2026, 11, 23, 10), "Fixed the server at work.")
        assertEquals(listOf(rv), PastChatsSearch.search(listOf(rv, server), CAR, "rv", null, null))
    }

    @Test
    fun `more matched words rank first, then newest`() {
        val both = chat(at(2026, 11, 20, 10), "Oil change and brake check.")
        val oilNew = chat(at(2026, 11, 25, 10), "Oil is due.")
        val oilOld = chat(at(2026, 11, 21, 10), "Oil looked dark.")
        val hits = PastChatsSearch.search(listOf(oilOld, both, oilNew), CAR, "oil brake", null, null)
        assertEquals(listOf(both, oilNew, oilOld), hits)
    }

    @Test
    fun `another car's chat never comes back`() {
        val mine = chat(at(2026, 11, 25, 10), "Oil is due.")
        val theirs = mine.copy(vehicleId = "car:other", endedAtMs = mine.endedAtMs + 1)
        assertEquals(listOf(mine), PastChatsSearch.search(listOf(mine, theirs), CAR, "oil", null, null))
        assertNull(PastChatsSearch.find(listOf(theirs), CAR, PastChatsSearch.idOf(theirs)))
    }

    @Test
    fun `the search result names each chat and labels it as a past conversation`() {
        val c = chat(at(2026, 11, 24, 15, 10), "Planning the Tahoe trip.", listOf("Tahoe next week"))
        val out = PastChatsSearch.searchResult(listOf(c), CAR, "tahoe", "", "", ZONE)
        assertTrue(out.getBoolean("success"))
        val row = out.getJSONArray("chats").getJSONObject(0)
        assertEquals(PastChatsSearch.idOf(c), row.getString("id"))
        assertEquals("Tue Nov 24, 3:10 PM", row.getString("ended"))
        assertEquals("Tahoe next week", row.getJSONArray("driver_said").getString(0))
        assertEquals(PastChatsSearch.USE_NOTE, out.getString("how_to_use"))
    }

    @Test
    fun `no match says so and never invents one`() {
        val out = PastChatsSearch.searchResult(emptyList(), CAR, "tahoe", "", "", ZONE)
        assertTrue(out.getBoolean("success"))
        assertEquals(0, out.getInt("count"))
        assertEquals(PastChatsSearch.EMPTY_NOTE, out.getString("message"))
        assertFalse(out.has("chats"))
    }

    @Test
    fun `a bad day searches nothing`() {
        val out = PastChatsSearch.searchResult(emptyList(), CAR, "", "last tuesday", "", ZONE)
        assertFalse(out.getBoolean("success"))
        assertEquals(PastChatsSearch.BAD_DAY_NOTE, out.getString("message"))
    }

    @Test
    fun `opening a chat gives the driver's own lines only`() {
        val c = chat(at(2026, 11, 24, 15), "Planning the Tahoe trip.", listOf("Tahoe next week", "leave Friday"))
        val out = PastChatsSearch.openResult(listOf(c), CAR, PastChatsSearch.idOf(c), ZONE)
        val lines = out.getJSONArray("lines")
        assertEquals("Driver: Tahoe next week", lines.getString(0))
        assertEquals("Driver: leave Friday", lines.getString(1))
    }

    @Test
    fun `a forgotten or unknown chat reads nothing`() {
        val out = PastChatsSearch.openResult(emptyList(), CAR, "12345", ZONE)
        assertEquals(PastChatsSearch.NO_CHAT_NOTE, out.getString("message"))
        assertFalse(PastChatsSearch.openResult(emptyList(), CAR, " ", ZONE).getBoolean("success"))
    }

    @Test
    fun `topic words and day bounds match the phone and the engine`() {
        assertEquals(listOf("brakes", "tahoe"), PastChatsSearch.topicWords("What did we talk about the brakes and Tahoe today?"))
        assertEquals(
            at(2026, 11, 21, 0),
            PastChatsSearch.bound("2026-11-21", ZONE, end = false),
        )
        assertEquals(
            at(2026, 11, 28, 0),
            PastChatsSearch.bound("2026-11-27", ZONE, end = true),
        )
        assertNull(PastChatsSearch.bound(" ", ZONE, end = false))
    }

    private fun chat(endedAtMs: Long, summary: String?, lines: List<String> = emptyList()) =
        RecentChat(CAR, endedAtMs, summary, lines)

    private fun at(y: Int, m: Int, d: Int, h: Int, min: Int = 0): Long =
        LocalDateTime.of(y, m, d, h, min).atZone(ZONE).toInstant().toEpochMilli()

    private companion object {
        const val CAR = "car:xj"
        val ZONE: ZoneId = ZoneId.of("America/Chicago")
    }
}
