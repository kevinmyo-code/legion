package com.kevin.legion.service.cascade

import com.kevin.legion.backend.EventKind
import com.kevin.legion.calendar.CalendarWindowRead
import com.kevin.legion.calendar.DueInput
import com.kevin.legion.calendar.DueList
import com.kevin.legion.calendar.DueSource
import com.kevin.legion.data.local.Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.ZonedDateTime

/**
 * [SnapshotBlock] and [TodaySnapshot]'s pure rules (#572, ADR 0093 amended 2026-12-07): Kevin's rule
 * in the header, today's agenda as it was, the next six days, the lists, each part as facts, EMPTY or
 * COULD NOT BE READ, the caps, and when a kept copy may be used. Invented data only.
 */
class SnapshotBlockTest {

    private val zone = ZoneOffset.UTC
    private val today = LocalDate.of(2099, 3, 3)

    /** 09:05 UTC on the invented day. */
    private val readAt = ZonedDateTime.of(2099, 3, 3, 9, 5, 0, 0, zone).toInstant().toEpochMilli()

    private fun at(day: LocalDate, h: Int, m: Int) = day.atTime(h, m).atZone(zone).toInstant().toEpochMilli()

    private fun event(title: String, day: LocalDate, h: Int, place: String? = null) = Event(
        serverId = null, title = title, startsAt = at(day, h, 0), endsAt = at(day, h + 1, 0), location = place,
        source = "test", updatedAtMs = 0L, kind = EventKind.EVENT,
    )

    private fun task(title: String, day: LocalDate) = DueInput(
        title = title,
        atMs = at(day, 23, 59),
        allDay = false,
        date = day,
        done = false,
        source = DueSource.CALENDAR,
        whenLabel = "23:59",
    )

    private fun window(
        from: LocalDate,
        to: LocalDate,
        events: List<Event> = emptyList(),
        due: List<DueInput> = emptyList(),
    ): CalendarWindowRead =
        CalendarWindowRead(events, DueList.summarize(due, from, to, today, readAt, emptyList()), readAt)

    private val last = today.plusDays(TodaySnapshot.DAYS_AHEAD)

    private fun line(text: String) = TodaySnapshot.Line(text)

    private fun read(
        todayRead: CalendarWindowRead? = window(today, today),
        ahead: CalendarWindowRead? = window(today.plusDays(1), last),
        reminders: List<TodaySnapshot.Line>? = emptyList(),
        todo: TodaySnapshot.ListPart? = TodaySnapshot.ListPart(true, emptyList(), 0),
        groceries: TodaySnapshot.ListPart? = TodaySnapshot.ListPart(true, emptyList(), 0),
        others: List<String>? = emptyList(),
    ) = TodaySnapshot.Read(todayRead, ahead, reminders, todo, groceries, others, readAt)

    @Test
    fun `the header states Kevin's rule, the as-of time, and that changes go through tools`() {
        val block = SnapshotBlock.render(read(), zone)
        assertTrue(block, block.startsWith("TODAY SNAPSHOT, read from the phone's own data at 09:05."))
        assertTrue(block.contains("is answered from it, with no tool call"))
        assertTrue(block.contains("through Monday 2099-03-09"))
        assertTrue(block.contains("Every change (add, amend, tick, complete, move, delete) goes through its tool"))
        // Today's agenda is still there, and sends only days after the snapshot's last day to the tool.
        assertTrue(block.contains("TODAY'S AGENDA, read from the phone's own calendar and to-do list at 09:05"))
        assertTrue(block.contains("Call day read_calendar for any day after 2099-03-09"))
        assertFalse(block.contains("any other day or range (tomorrow, this week)"))
    }

    @Test
    fun `the next six days list events with their day, and work falling due, never overdue twice`() {
        val ahead = window(
            today.plusDays(1),
            last,
            events = listOf(event("Invented programming class", today.plusDays(2), 10, "Room 9")),
            due = listOf(task("Invented essay", today.plusDays(3)), task("Invented old quiz", today.minusDays(2))),
        )
        val block = SnapshotBlock.render(read(ahead = ahead), zone)
        assertTrue(block, block.contains("NEXT 6 DAYS, Wednesday 2099-03-04 to Monday 2099-03-09:"))
        val line = "    * Thu 2099-03-05, 10:00 to 11:00, Invented programming class, at Room 9"
        assertTrue(block.contains("- Calendar events (facts): 1.\n$line"))
        assertTrue(block.contains("- Work due in these days (facts): 1 open and due"))
        assertTrue(block.contains("Invented essay"))
        assertFalse("overdue work is today's block's, not repeated here", block.contains("Invented old quiz"))
    }

    @Test
    fun `empty parts say EMPTY and unread parts say so, never empty`() {
        val empty = SnapshotBlock.render(read(), zone)
        assertTrue(empty, empty.contains("- Calendar events (EMPTY: read, and nothing is on the calendar these days)"))
        assertTrue(empty.contains("- Reminders (open) (EMPTY: read, and no reminder is open)."))
        assertTrue(empty.contains("- To-do list (open items) (EMPTY: read, and nothing on it is open)."))
        assertTrue(empty.contains("names only (call manage_checklist read for a list's items) (EMPTY"))

        val unread = SnapshotBlock.render(
            read(todayRead = null, ahead = null, reminders = null, todo = null, groceries = null, others = null),
            zone,
        )
        assertTrue(unread, unread.contains(AgendaBlock.unavailable(AgendaBlock.READ_FAILED)))
        assertTrue(unread.contains("Wednesday 2099-03-04 to Monday 2099-03-09: COULD NOT BE READ"))
        assertTrue(unread.contains("- Reminders (open): COULD NOT BE READ, which is not the same as empty."))
        assertTrue(unread.contains("- Grocery list (items to buy): COULD NOT BE READ, which is not the same"))
        assertFalse(unread.contains("EMPTY"))
    }

    @Test
    fun `lists give their open items, ticked counts, and a list that does not exist says so`() {
        val block = SnapshotBlock.render(
            read(
                reminders = listOf(TodaySnapshot.Line("Invented call", "Fri 10:00", overdue = true)),
                todo = TodaySnapshot.ListPart(exists = false, open = emptyList(), ticked = 0),
                groceries = TodaySnapshot.ListPart(true, listOf(line("milk"), line("eggs")), 3),
                others = listOf("Camping"),
            ),
            zone,
        )
        assertTrue(block, block.contains("- Reminders (open) (facts): 1: Invented call (due Fri 10:00, OVERDUE)"))
        assertTrue(block.contains("- To-do list (open items): there is no such list yet."))
        assertTrue(block.contains("- Grocery list (items to buy) (facts): 2: milk; eggs. 3 already ticked."))
        assertTrue(block.contains("(call manage_checklist read for a list's items): Camping"))
    }

    @Test
    fun `a long list is capped with the true count, never a silent cut`() {
        val items = (1..40).map { TodaySnapshot.Line("item $it") }
        val block = SnapshotBlock.render(read(groceries = TodaySnapshot.ListPart(true, items, 0)), zone)
        assertTrue(block, block.contains("(facts): 40: item 1;"))
        assertTrue(block.contains("item ${SnapshotBlock.MAX_GROCERIES};"))
        assertFalse(block.contains("item ${SnapshotBlock.MAX_GROCERIES + 1};"))
        val more = 40 - SnapshotBlock.MAX_GROCERIES
        assertTrue(block.contains("and $more more not listed here (call manage_checklist read"))
    }

    @Test
    fun `a kept copy is used only within 30 minutes and on the same day`() {
        val r = read()
        assertTrue(TodaySnapshot.usable(r, readAt + 60_000L, zone))
        assertTrue(TodaySnapshot.usable(r, readAt + AgendaBlock.MAX_AGE_MS, zone))
        assertFalse(TodaySnapshot.usable(r, readAt + AgendaBlock.MAX_AGE_MS + 1, zone))
        assertFalse(TodaySnapshot.usable(null, readAt, zone))
        assertFalse("a read from the future is not used", TodaySnapshot.usable(r, readAt - 1, zone))
        val lateRead = r.copy(readAtMs = at(today, 23, 50))
        val pastMidnight = at(today.plusDays(1), 0, 5)
        assertFalse("past midnight it is another day", TodaySnapshot.usable(lateRead, pastMidnight, zone))
    }

    @Test
    fun `a re-read with the same facts is the same, whatever its read time, and a new item is not`() {
        val before = read(groceries = TodaySnapshot.ListPart(true, listOf(line("milk")), 0))
        assertTrue(before.sameFacts(before.copy(readAtMs = readAt + 5_000L)))
        val after = before.copy(
            groceries = TodaySnapshot.ListPart(true, listOf(line("milk"), line("eggs")), 0),
        )
        assertFalse(before.sameFacts(after))
        assertEquals(before.today, after.today)
    }

    @Test
    fun `the whole block stays bounded with every part full`() {
        val many = (1..40).map { TodaySnapshot.Line("invented line number $it", "Fri 10:00") }
        val events = (1..30).map { event("Invented event $it", today.plusDays(1 + it % 6L), 8 + it % 10) }
        val block = SnapshotBlock.render(
            read(
                ahead = window(today.plusDays(1), last, events = events),
                reminders = many,
                todo = TodaySnapshot.ListPart(true, many, 0),
                groceries = TodaySnapshot.ListPart(true, many, 0),
                others = (1..30).map { "Invented list $it" },
            ),
            zone,
        )
        assertTrue("block is ${block.length} chars", block.length < 12_000)
    }
}
