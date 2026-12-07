package com.kevin.legion.service.cascade

import android.content.Context
import com.kevin.legion.calendar.CalendarWindowRead
import com.kevin.legion.checklists.ChecklistController
import com.kevin.legion.data.local.Checklist
import com.kevin.legion.notes.NotesController
import com.kevin.legion.service.LiveLatency
import com.kevin.legion.service.tools.day.ListRouting
import com.kevin.legion.ui.notes.buildInboxRows
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicLong

/**
 * Alfred's today snapshot (#572, ADR 0093 amended 2026-12-07), kept warm in memory so a
 * conversation never waits for it. Kevin, 2026-12-07: *"prepare the data beforehand ... my day, my
 * classes, my list"*, *"the snapshot should refresh on a schedule too"* and *"Only write and amend and
 * delete should tool right after this"*.
 *
 * What it holds ([Read]): today's read exactly as `day read_calendar` makes it (the agenda block's
 * source), the next [DAYS_AHEAD] days' events and due work (classes are calendar events), open
 * reminders, the open to-do list, the grocery list and the names of the other checklists. Phone data
 * only (Room): no network, nothing anyone else wrote, nothing persisted. Each part is read on its own,
 * so one that fails is said as not read ([SnapshotBlock]) and never as empty.
 *
 * When it is read: at app start, on the greeting timer while the screen is on, at a wake onset, on
 * screen on and unlock, after every conversation ([refresh]), and by a conversation that finds none
 * fresh ([fresh]). After a write the held copy is dropped ([invalidate]) so a refresh begun before the
 * write can never be kept.
 */
internal object TodaySnapshot {
    /** Days after today whose events and due work are in the snapshot. */
    const val DAYS_AHEAD = 6L

    /** A refresh this recent is not repeated (start, onset and unlock can all ask within seconds). */
    const val REFRESH_GAP_MS = 60_000L

    /** One open line of a list, with when it is due where the list has dates. */
    data class Line(val text: String, val due: String? = null, val overdue: Boolean = false)

    /** A checklist's part: whether the list exists, its open lines and how many are ticked. */
    data class ListPart(val exists: Boolean, val open: List<Line>, val ticked: Int)

    /** One read of everything in the snapshot. A null part could not be read. */
    data class Read(
        val today: CalendarWindowRead?,
        val ahead: CalendarWindowRead?,
        val reminders: List<Line>?,
        val todo: ListPart?,
        val groceries: ListPart?,
        val otherLists: List<String>?,
        val readAtMs: Long,
    ) {
        /** Same facts as [other], read times aside: a re-read after a write that changed nothing here. */
        fun sameFacts(other: Read): Boolean =
            today?.events == other.today?.events && today?.due == other.today?.due &&
                ahead?.events == other.ahead?.events && ahead?.due == other.ahead?.due &&
                reminders == other.reminders && todo == other.todo && groceries == other.groceries &&
                otherLists == other.otherLists
    }

    @Volatile private var latest: Read? = null
    @Volatile private var lastStartAtMs = 0L
    @Volatile private var running: Job? = null

    /** Bumped by every [invalidate]: a read begun before it is never kept. */
    private val generation = AtomicLong(0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Pure: may [r] be used at [nowMs] in [zone]? Not older than the agenda's own limit, and from today. */
    fun usable(r: Read?, nowMs: Long, zone: ZoneId): Boolean {
        if (r == null || nowMs - r.readAtMs > AgendaBlock.MAX_AGE_MS || nowMs < r.readAtMs) return false
        val readDay = Instant.ofEpochMilli(r.readAtMs).atZone(zone).toLocalDate()
        return readDay == Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    }

    /** The held snapshot if it may be used now, else null. */
    fun fresh(nowMs: Long, zone: ZoneId): Read? = latest?.takeIf { usable(it, nowMs, zone) }

    /** Something was changed: the held copy is dropped, and a read already under way is not kept. */
    fun invalidate() {
        generation.incrementAndGet()
        latest = null
        lastStartAtMs = 0L
    }

    /** Starts a background read unless one is running or ran in the last [REFRESH_GAP_MS]. Never throws. */
    fun refresh(context: Context, reason: String) {
        val now = System.currentTimeMillis()
        if (running?.isActive == true || now - lastStartAtMs < REFRESH_GAP_MS) return
        lastStartAtMs = now
        val ctx = context.applicationContext
        running = scope.launch {
            val t = System.currentTimeMillis()
            runCatching { read(ctx, ZoneId.systemDefault(), System.currentTimeMillis()) }
                .onSuccess {
                    val ms = System.currentTimeMillis() - t
                    LiveLatency.log(LiveLatency.TAG, "snapshot_refresh_ms=$ms reason=$reason")
                }
                .onFailure {
                    if (it is CancellationException) throw it
                    val error = it.javaClass.simpleName
                    LiveLatency.log(LiveLatency.TAG, "snapshot_refresh failed reason=$reason error=$error")
                }
        }
    }

    /**
     * Reads every part now, keeps it as the held copy unless something was changed while it ran,
     * and returns it. A part that throws is null in the result, never empty.
     */
    suspend fun read(context: Context, zone: ZoneId, nowMs: Long): Read {
        val gen = generation.get()
        val day = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val aheadStart = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val aheadEnd = day.plusDays(DAYS_AHEAD + 1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
        val lists = part { ChecklistController.allChecklists(context) }
        val r = Read(
            today = part { CalendarWindowRead.today(context, zone, nowMs) },
            ahead = part { CalendarWindowRead.read(context, aheadStart, aheadEnd, zone, nowMs) },
            reminders = part { reminders(context, nowMs) },
            todo = part { listPart(context, todo(context)) },
            groceries = part { listPart(context, ChecklistController.builtInGroceries(context)) },
            otherLists = lists?.map { it.name }?.filterNot {
                ListRouting.isTodoName(it) || it.trim().equals(GROCERIES, ignoreCase = true)
            },
            readAtMs = nowMs,
        )
        if (generation.get() == gen) latest = r
        return r
    }

    private const val GROCERIES = "Groceries"

    @Suppress("TooGenericExceptionCaught", "SwallowedException") // a part not read is said in words
    private suspend fun <T> part(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        LiveLatency.log(LiveLatency.TAG, "snapshot_part_unread error=${e.javaClass.simpleName}")
        null
    }

    /** Open reminders, each with when it is due, as `read_list` lists them. */
    private suspend fun reminders(context: Context, nowMs: Long): List<Line> =
        buildInboxRows(NotesController.allItems(context), nowMs).filter { !it.done }
            .map { Line(it.text, it.dateLabel ?: "no date set", it.overdue) }

    /** The Todo checklist, found as `manage_checklist` finds it (archived included). */
    private suspend fun todo(context: Context): Checklist? =
        ChecklistController.allChecklists(context, includeArchived = true)
            .firstOrNull { ListRouting.isTodoName(it.name) }

    /** [list]'s open lines and ticked count, as `manage_checklist read` reads them; a failed read throws. */
    private suspend fun listPart(context: Context, list: Checklist?): ListPart {
        if (list == null) return ListPart(exists = false, open = emptyList(), ticked = 0)
        return when (val loaded = ChecklistController.itemsWithTickState(context, list.id)) {
            is ChecklistController.ChecklistItemsResult.Failed -> error("list not read")
            is ChecklistController.ChecklistItemsResult.Loaded -> ListPart(
                exists = true,
                open = loaded.items.filter { !it.ticked }.map { Line(it.item.text) },
                ticked = loaded.items.count { it.ticked },
            )
        }
    }
}
