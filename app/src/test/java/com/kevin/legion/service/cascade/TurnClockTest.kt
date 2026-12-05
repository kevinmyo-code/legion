package com.kevin.legion.service.cascade

import com.kevin.legion.ai.NO_CLOCK_CLAUSE
import com.kevin.legion.ai.clockNote
import com.kevin.legion.ai.localDates
import com.kevin.legion.ai.withoutClockNote
import com.kevin.legion.service.ChatTurn
import com.kevin.legion.service.tools.day.SpokenClock
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The voice's clock (12-04). On the phone run, `day get_current_time` returned "6:32 PM
 * (America/Chicago, ...)" beside a prompt clock in "UTC-06:00", and the reply said "twelve thirty-two at
 * night", the UTC hour. Now every turn of his carries one stamp: his local time in the words to say,
 * no zone id, and the rule that it is the time now and is never converted.
 */
class TurnClockTest {
    private val chicago = ZoneId.of("America/Chicago")
    private val evening = ZonedDateTime.of(2026, 12, 4, 18, 32, 0, 0, chicago)

    private fun lastParts(history: List<ChatTurn>, heard: String) =
        CascadePrompt.contents(history, heard, preamble = "", now = evening).let { c ->
            c.getJSONObject(c.length() - 1).getJSONArray("parts")
        }

    @Test
    fun `his turn carries the time now, in his zone, in the words to say`() {
        val parts = lastParts(emptyList(), "what time is it")
        assertEquals("what time is it", parts.getJSONObject(0).getString("text"))
        val stamp = parts.getJSONObject(1).getString("text")
        assertTrue(stamp, stamp.startsWith("[Said at six thirty-two in the evening"))
        assertTrue(stamp, stamp.contains("(6:32 PM on Friday, December 4, 2026)"))
        assertTrue(stamp, stamp.contains("his local time"))
        assertFalse(stamp, stamp.contains("America/") || stamp.contains("Chicago"))
        assertFalse("no UTC hour anywhere to say", stamp.contains("12:32") || stamp.contains("twelve thirty-two"))
    }

    @Test
    fun `only the latest turn is stamped, so the history never holds a stale time`() {
        val history = listOf(
            ChatTurn(fromUser = true, text = "an invented question"),
            ChatTurn(fromUser = false, text = "an invented answer"),
        )
        val sent = CascadePrompt.contents(history, "and now?", preamble = "", now = evening)
        assertEquals(1, sent.getJSONObject(0).getJSONArray("parts").length())
        assertEquals(2, sent.getJSONObject(2).getJSONArray("parts").length())
        assertEquals(1, sent.toString().split("[Said at ").size - 1)
    }

    @Test
    fun `the voice's date paragraph swaps the no-clock rule for the stamp rule`() {
        val base = "An invented instruction.\n\n" + localDates(evening) + " The user's clock reads UTC-06:00." +
            NO_CLOCK_CLAUSE + "\n\nMore rules."
        val split = CascadePrompt.split(base)
        assertFalse(split.volatile, split.volatile.contains("get_current_time"))
        assertTrue(split.volatile, split.volatile.endsWith(CascadePrompt.STAMP_CLAUSE))
        assertTrue(CascadePrompt.STAMP_CLAUSE.contains("never convert it to UTC"))
    }

    @Test
    fun `times read the way they are said`() {
        assertEquals("six thirty-two in the evening", SpokenClock.words(LocalTime.of(18, 32)))
        assertEquals("nine oh five in the morning", SpokenClock.words(LocalTime.of(9, 5)))
        assertEquals("seven o'clock in the morning", SpokenClock.words(LocalTime.of(7, 0)))
        assertEquals("twelve fifteen in the afternoon", SpokenClock.words(LocalTime.of(12, 15)))
        assertEquals("noon", SpokenClock.words(LocalTime.of(12, 0)))
        assertEquals("midnight", SpokenClock.words(LocalTime.of(0, 0)))
        assertEquals("twelve thirty-two at night", SpokenClock.words(LocalTime.of(0, 32)))
        assertEquals("eleven fifty-nine at night", SpokenClock.words(LocalTime.of(23, 59)))
    }

    @Test
    fun `the cascade's live context drops its opening clock note, and only that`() {
        val note = clockNote(evening)
        assertEquals("Location: home", withoutClockNote(note + "\n\nLocation: home"))
        assertEquals("", withoutClockNote(note))
        // A live context that does not open with the note is left whole.
        assertEquals("Location: home\n\nMore", withoutClockNote("Location: home\n\nMore"))
    }
}
