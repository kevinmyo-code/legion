package com.kevin.legion.service.cascade

import com.kevin.legion.backend.EventKind
import com.kevin.legion.calendar.CalendarWindowRead
import com.kevin.legion.calendar.DueList
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/**
 * The today snapshot as his turns carry it (#572, ADR 0093 amended 2026-12-07): a header with Kevin's
 * rule, today's agenda block as it always was ([AgendaBlock.render]), then the next
 * [TodaySnapshot.DAYS_AHEAD] days' events and due work, open reminders, the open to-do list, the
 * grocery list and the other checklists' names.
 *
 * Kevin, 2026-12-07: *"Only write and amend and delete should tool right after this"*. So a question
 * about anything here is answered from it with no tool call; a read tool is for what is not here,
 * for a part that says it could not be read, and for the rest behind an "and N more" line; every
 * change goes through its tool.
 *
 * Honesty (CLAUDE.md section 1), as the agenda block: each part is facts, EMPTY (read, nothing there)
 * or COULD NOT BE READ, and a list past its cap says how many more. Pure: no clock, no network, no
 * Android. Rides in his turns, never in the cached instruction, so a refresh never changes the cache.
 */
internal object SnapshotBlock {
    const val MAX_AHEAD_EVENTS = 20
    const val MAX_LINES = 12
    const val MAX_GROCERIES = 30
    const val MAX_LIST_NAMES = 15

    private const val CHECKLIST_TOOL = "manage_checklist"

    /** The block for [r], times on [zone]'s clock. */
    fun render(r: TodaySnapshot.Read, zone: ZoneId): String {
        val readAt = Instant.ofEpochMilli(r.readAtMs).atZone(zone)
        val day = readAt.toLocalDate()
        val last = day.plusDays(TodaySnapshot.DAYS_AHEAD)
        val at = hhmm(readAt.toLocalTime())
        val parts = mutableListOf<String>()
        parts += "TODAY SNAPSHOT, read from the phone's own data at $at. Kevin's rule: a question about " +
            "anything in this snapshot (his day, his classes and events through ${dayName(last)} $last, work due, " +
            "his reminders, his to-do list, his grocery list, which checklists he has) is answered from it, " +
            "with no tool call; you may say it is as of $at. Call a read tool only for what is not here, " +
            "for a part below that says it could not be read, or for the rest behind an \"and N more\" line. " +
            "Every change (add, amend, tick, complete, move, delete) goes through its tool, never through " +
            "this snapshot."
        parts += r.today?.let { AgendaBlock.render(AgendaBlock.Snapshot(events(it), it.due, it.readAtMs), zone, last) }
            ?: AgendaBlock.unavailable(AgendaBlock.READ_FAILED)
        parts += ahead(r.ahead, day.plusDays(1), last, zone)
        parts += "OTHER LISTS, same read at $at:\n" + listOf(
            reminders(r.reminders),
            listLine("To-do list (open items)", r.todo, MAX_LINES),
            listLine("Grocery list (items to buy)", r.groceries, MAX_GROCERIES),
            otherLists(r.otherLists),
        ).joinToString("\n")
        return parts.joinToString("\n")
    }

    /** A read's events as the agenda block takes them: events only (tasks are in its due summary). */
    private fun events(read: CalendarWindowRead) =
        read.events.filter { it.kind == EventKind.EVENT && it.startsAt != null }.map {
            val start = it.startsAt ?: 0L
            AgendaBlock.AgendaEvent(it.title, start, it.endsAt ?: start, it.allDay, it.location)
        }

    private fun ahead(read: CalendarWindowRead?, first: LocalDate, last: LocalDate, zone: ZoneId): String {
        val head = "NEXT ${TodaySnapshot.DAYS_AHEAD} DAYS, ${dayName(first)} $first to ${dayName(last)} $last"
        if (read == null) {
            return "$head: COULD NOT BE READ, which is not the same as empty. For these days call day read_calendar."
        }
        val events = events(read)
        val eventsPart = if (events.isEmpty()) {
            "- Calendar events (EMPTY: read, and nothing is on the calendar these days)."
        } else {
            val shown = events.take(MAX_AHEAD_EVENTS).map { "    * ${eventLine(it, zone)}" }
            val more = events.size - MAX_AHEAD_EVENTS
            val tail = if (more > 0) listOf("    * ${DueList.moreLine(more)}") else emptyList()
            (listOf("- Calendar events (facts): ${events.size}.") + shown + tail).joinToString("\n")
        }
        // Overdue work is already in today's block; here only what falls due in these days.
        val due = read.due.open.filter { !it.overdue }
        val unread = DueList.unreadableSays(read.due)
        val duePart = when {
            due.isNotEmpty() -> "- Work due in these days (facts${unread?.let { "; PARTLY READ: $it" }.orEmpty()}): " +
                DueList.openSays(due, overdue = false, today = read.due.today, maxListed = AgendaBlock.MAX_DUE_LISTED)
            unread != null -> "- Work due in these days (COULD NOT BE READ, which is not the same as empty): $unread"
            else -> "- Work due in these days (EMPTY: read, and nothing open falls due these days)."
        }
        return "$head:\n$eventsPart\n$duePart"
    }

    private fun reminders(lines: List<TodaySnapshot.Line>?): String {
        val label = "- Reminders (open)"
        return when {
            lines == null -> "$label: COULD NOT BE READ, which is not the same as empty. Call day read_list."
            lines.isEmpty() -> "$label (EMPTY: read, and no reminder is open)."
            else -> "$label (facts): ${lines.size}: " + capped(lines, MAX_LINES, "day read_list") {
                val late = if (it.overdue) ", OVERDUE" else ""
                "${it.text} (due ${it.due ?: "no date set"}$late)"
            }
        }
    }

    private fun listLine(label: String, part: TodaySnapshot.ListPart?, cap: Int): String {
        val ticked = part?.ticked?.takeIf { it > 0 }?.let { " $it already ticked." }.orEmpty()
        return when {
            part == null -> "- $label: COULD NOT BE READ, which is not the same as empty. Call $CHECKLIST_TOOL read."
            !part.exists -> "- $label: there is no such list yet."
            part.open.isEmpty() -> "- $label (EMPTY: read, and nothing on it is open).$ticked"
            else -> "- $label (facts): ${part.open.size}: " +
                capped(part.open, cap, "$CHECKLIST_TOOL read") { it.text } + "." + ticked
        }
    }

    private fun otherLists(names: List<String>?): String {
        val label = "- His other checklists, names only (call $CHECKLIST_TOOL read for a list's items)"
        return when {
            names == null -> "$label: COULD NOT BE READ."
            names.isEmpty() -> "$label (EMPTY: he has no other checklists)."
            else -> "$label: " + capped(names, MAX_LIST_NAMES, "$CHECKLIST_TOOL lists") { it }
        }
    }

    /** [items] joined, past [cap] ending "and N more", never a silent cut. */
    private fun <T> capped(items: List<T>, cap: Int, tool: String, say: (T) -> String): String {
        val shown = items.take(cap).joinToString("; ", transform = say)
        val more = items.size - cap
        return if (more > 0) "$shown; and $more more not listed here (call $tool for the full list)" else shown
    }

    private fun eventLine(e: AgendaBlock.AgendaEvent, zone: ZoneId): String {
        val start = Instant.ofEpochMilli(e.startMs).atZone(zone)
        val date = "${dayName(start.toLocalDate()).take(DAY_ABBREV)} ${start.toLocalDate()}"
        val time = if (e.allDay) {
            "all day"
        } else {
            val from = hhmm(start.toLocalTime())
            val to = hhmm(Instant.ofEpochMilli(e.endMs).atZone(zone).toLocalTime())
            if (e.endMs > e.startMs) "$from to $to" else from
        }
        val place = e.location?.takeIf { it.isNotBlank() }?.let { ", at $it" }.orEmpty()
        return "$date, $time, ${e.title}$place"
    }

    private const val DAY_ABBREV = 3

    private fun dayName(d: LocalDate) = d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.US)

    private fun hhmm(t: LocalTime) = "%02d:%02d".format(t.hour, t.minute)
}
