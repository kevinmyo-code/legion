"""Engine twins of the phone's two day reads (engine-brain ticket 02): `read_calendar` and
`read_list`.

They are `EngineTool`s but **kept out of `engine_mcp.tools.TOOLS`** on purpose: the registry feeds
`/mcp`, the web assistant's Live token and the recruiter classification, and this stage changes
nothing for any of them (dark). The agent gateway runs them through `run_engine_tool`, the same
door `assistant.surface.RECRUITER_ONLY_TOOLS` uses, so they get the write fence, the schema check
and the read-through hook like every registry tool.

**`read_calendar`** ports `calendar/DueList.kt` and `DueReader.kt` (2026-11-15 rules, verbatim
wording): everything DUE in the window from both places a due date lives on the engine (calendar
tasks, `kind = task`, and dated reminders, `kind = reminder`), overdue ones from before the
window added whenever the window reaches today (tasks only within `TASK_OVERDUE_LOOKBACK_DAYS`),
one of two same-titled rows on the same day dropped, done ones only counted, and `says`: the
summary in the phone's own sentences. Then the window's rows, open tasks first, every time on
the household's clock. **A repeating row is due on its occurrences, never on its first date:**
each open series is expanded over the window by `api.recurrence` (the engine's one expander, held
to the shared recurrence vectors), skips removed, and each occurrence in the window is an item
like any other. A series that starts after the window, or ended before it, has none. **A read
lists at most `READ_LIMIT_MAX` rows**, one-offs and occurrences together in day order, trimmed to
whole days: the rest are named in `says` as not listed from the day they start, which sends the
turn to the model, and a series is expanded no further than that. `open_items` holds at most
`READ_LIMIT_MAX` in all: the window's, then the newest of those from before it, the rest named.
Open reminders older than the look-back are read only to that bound, the rest counted in SQL and
said as "up to" (two alike count twice there); a ticked task twin settles each one read.
**Nothing is said to be empty past what was read and listed:** on a cut read "nothing open is due"
names the days before the cut, and with a source unread it is not said at all. A Canvas
task is done when ticked or when its `structured_meta` says submitted or excused
(`DueReader.handedIn`).

**`read_list`** ports `LiveToolbox.readList`: the member's reminders (`kind = reminder`), each
with its due day in words (a repeating one's next time) or "no date set", open first; plus the
open lines of the household's "Todo" checklist under `todo_list` (`ListRouting`: "what's on my
to-do list" is ambiguous, both ride along). Reminders past `READ_LIMIT_MAX` are counted and named.

Every read goes through `visible()`: shared rows and the member's own private ones only.
"""

from __future__ import annotations

import calendar
import json
import re
from dataclasses import dataclass, replace
from datetime import UTC, date, datetime, time, timedelta
from zoneinfo import ZoneInfo

from django.db.models import Case, DateField, Q, When
from django.db.models.functions import TruncDate

from api.recurrence import _well_formed, end_from_series, parse_weekdays, rule_from_series
from engine_mcp import tools as reg
from engine_mcp.cards import _expand
from engine_mcp.tools import EngineTool, ok, refused
from household.tenancy import visible
from ingest.canvas_meta import handed_in

TASK_OVERDUE_LOOKBACK_DAYS = 30
# How far ahead `read_list` looks for a repeating reminder's next time.
NEXT_HORIZON_DAYS = 4 * 366
CALENDAR = "calendar"
TODO = "todo"
TODO_KEY = "todo_list"
# `says` adds this only when the read looked for overdue rows (the window reaches today, every
# source read) and found none; code repeats it only on the structured `due.nothing_overdue`
# (`read_words.due_words`), never by finding it in `says`.
NOTHING_OVERDUE = "Nothing is overdue."
# `says` (and `read_list`'s message) name rows that were read but left out with this; code never
# speaks a read that carries it (`read_words`).
NOT_LISTED = "not listed"

_NON_WORD = re.compile(r"[^\w]+", re.UNICODE)


@dataclass(frozen=True)
class DueInput:
    title: str
    at: datetime
    all_day: bool
    date: date
    done: bool
    source: str
    recurring: bool
    when_label: str
    # The row's id, so a follow-up write (`update_event`) can name it.
    id: str = ""
    # A series' rule in words ("every day") on each of its occurrences; empty for a one-off.
    repeats: str = ""


@dataclass(frozen=True)
class DueEntry:
    item: DueInput
    overdue: bool


@dataclass(frozen=True)
class Cut:
    """The window is listed whole only before `day`: `more` rows from it on were read but not
    listed, a lower bound unless `exact`."""

    day: date
    more: int
    exact: bool


@dataclass(frozen=True)
class DueSummary:
    from_day: date
    to_day: date
    open: list
    done_count: int
    # What was not read at all (a repeat rule, series past the cap): anything may be missing.
    unreadable: list
    today: date | None
    cut: Cut | None = None
    # Open items from before the window that were left out by the bound; an upper bound unless
    # `earlier_exact` (rows never read are counted in SQL, before `dedupe`).
    earlier_more: int = 0
    cap: int | None = None
    earlier_exact: bool = True


def normalise(title: str) -> str:
    return _NON_WORD.sub(" ", title.lower()).replace("_", " ").strip()


def is_overdue(item: DueInput, today: date, now: datetime) -> bool:
    if item.done or item.recurring:
        return False
    if item.all_day:
        return item.date < today
    return item.at < now


def dedupe(inputs: list[DueInput]) -> list[DueInput]:
    out: dict[tuple[str, date], DueInput] = {}
    for item in inputs:
        key = (normalise(item.title), item.date)
        seen = out.get(key)
        if seen is None:
            out[key] = item
        elif seen.source == CALENDAR or item.source != CALENDAR:
            out[key] = replace(seen, done=seen.done or item.done)
        else:
            out[key] = replace(item, done=item.done or seen.done)
    return list(out.values())


def summarize(inputs, from_day, to_day, today, now, unreadable=(), *, cut=None, cap=None, unread=0):
    """What is due. With `cap`, `open` holds at most that many: the window's own (already within
    it), then the newest from before the window; the rest are counted in `earlier_more`, with
    `unread`: open rows from before the window, older than every one in `inputs`, never read."""
    task_floor = today - timedelta(days=TASK_OVERDUE_LOOKBACK_DAYS)
    kept: list[DueEntry] = []
    for item in dedupe(inputs):
        overdue = is_overdue(item, today, now)
        in_window = from_day <= item.date <= to_day
        before = (
            item.date < from_day
            and overdue
            and not to_day < today
            and (item.source == TODO or not item.date < task_floor)
        )
        if in_window or before:
            kept.append(DueEntry(item, overdue))
    # Title breaks a tie: two rows due at one instant come back in no set order from the table.
    open_ = sorted(
        (e for e in kept if not e.item.done),
        key=lambda e: (not e.overdue, e.item.at, normalise(e.item.title)),
    )
    done = sum(1 for e in kept if e.item.done and from_day <= e.item.date <= to_day)
    earlier = [e for e in open_ if e.item.date < from_day]
    room = max(0, cap - (len(open_) - len(earlier))) if cap is not None else len(earlier)
    more = len(earlier) - room
    if more > 0:
        newest = sorted(earlier, key=lambda e: (e.item.at, normalise(e.item.title)), reverse=True)
        listed = {id(e) for e in newest[:room]}
        open_ = [e for e in open_ if e.item.date >= from_day or id(e) in listed]
    return DueSummary(
        from_day,
        to_day,
        open_,
        done,
        list(unreadable),
        today,
        cut,
        max(more, 0) + unread,
        cap,
        earlier_exact=unread == 0,
    )


def day_words(d: date, today: date | None) -> str:
    """ "today (Tue 2026-03-10)", or "Fri 2026-05-15" for a day with no word."""
    word = {0: "today", 1: "tomorrow", -1: "yesterday"}.get((d - today).days) if today else None
    return f"{word} ({d:%a} {d.isoformat()})" if word else f"{d:%a} {d.isoformat()}"


def _more(n: int, one: str, many: str) -> str:
    return f"{n} more {one if n == 1 else many}"


def cut_words(cut: Cut, today: date | None) -> str:
    """ "at least 405 more items from Fri 2026-05-15 on"."""
    more = _more(cut.more, "item", "items")
    return f"{'' if cut.exact else 'at least '}{more} from {day_words(cut.day, today)} on"


def _nothing_due_scope(s: DueSummary) -> str | None:
    """The stretch a "nothing open is due" sentence may name: only what was read and listed
    whole. None with a source unread (anything may be missing anywhere) or a cut on day one."""
    if s.unreadable:
        return None
    if s.cut is None:
        return "in this window"
    if s.cut.day <= s.from_day:
        return None
    return f"before {day_words(s.cut.day, s.today)}"


def _looked_for_overdue(s: DueSummary) -> bool:
    """The read saw every overdue row: the window reaches today, every source was read, none
    from before the window was left out, and no cut fell on or before today."""
    return (
        s.today is not None
        and not s.to_day < s.today
        and not s.unreadable
        and s.earlier_more == 0
        and (s.cut is None or s.cut.day > s.today)
    )


def nothing_overdue(s: DueSummary) -> bool:
    """`says` says `NOTHING_OVERDUE`: the read looked for overdue rows and found none."""
    return not any(e.overdue for e in s.open) and _looked_for_overdue(s)


def due_when(item: DueInput, today: date | None) -> str:
    """ "today, Sun Nov 15, 2026 23:59": the weekday always, and the word for the day when it has
    one."""
    word = {0: "today, ", 1: "tomorrow, ", -1: "yesterday, "}.get(
        (item.date - today).days if today else None, ""
    )
    return f"{word}{item.date:%a} {item.when_label}"


def _line(e: DueEntry, today) -> str:
    return f"{e.item.title} (due {due_when(e.item, today)}, {e.item.source})"


def open_says(entries, overdue: bool, today) -> str:
    head = "OVERDUE (past due, not done)" if overdue else "open and due, not done, not overdue yet"
    return f"{len(entries)} {head}: " + "; ".join(_line(e, today) for e in entries) + "."


def says(s: DueSummary) -> str:
    parts: list[str] = []
    overdue = [e for e in s.open if e.overdue]
    not_yet = [e for e in s.open if not e.overdue]
    if overdue:
        parts.append(open_says(overdue, True, s.today))
    if not_yet:
        parts.append(open_says(not_yet, False, s.today))
    elif (scope := _nothing_due_scope(s)) is not None:
        parts.append(f"Nothing {'else ' if overdue else ''}open is due {scope}.")
    if nothing_overdue(s):
        parts.append(NOTHING_OVERDUE)
    if s.done_count > 0:
        parts.append(f"{s.done_count} already done.")
    left_out = [cut_words(s.cut, s.today)] if s.cut is not None else []
    if s.earlier_more:
        more = _more(s.earlier_more, "earlier task or reminder", "earlier tasks and reminders")
        left_out.append(more if s.earlier_exact else f"up to {more}")
    if left_out:
        words = " and ".join(left_out)
        parts.append(
            f"{words[0].upper()}{words[1:]} {NOT_LISTED} (a read lists at most {s.cap}): say so."
        )
    if s.unreadable:
        parts.append(
            f"Could not read {' or '.join(s.unreadable)}, so this may be missing items: say so."
        )
    return " ".join(parts)


def _label(at: datetime, all_day: bool, zone) -> str:
    if all_day:
        return f"{at.astimezone(UTC):%b} {at.astimezone(UTC).day}, {at.astimezone(UTC).year}"
    local = at.astimezone(zone)
    return f"{local:%b} {local.day}, {local.year} {local:%H:%M}"


def _row_date(at: datetime, all_day: bool, zone) -> date:
    # A calendar row's all-day value is UTC midnight of its date; anything else is an instant.
    return at.astimezone(UTC).date() if all_day else at.astimezone(zone).date()


def _due_at(starts_at: datetime, all_day: bool, zone) -> datetime:
    """When a row stops being due: an all-day row at the end of its own day, else its instant."""
    if not all_day:
        return starts_at
    day = _row_date(starts_at, True, zone)
    return datetime.combine(day + timedelta(days=1), datetime.min.time(), zone) - timedelta(
        milliseconds=1
    )


def _input(event, zone, now, starts_at: datetime | None = None) -> DueInput | None:
    """A one-off row, or one occurrence (`starts_at`) of a series: a series is never read at its
    own first date. An occurrence is never overdue (`is_overdue`): no tick is kept per day."""
    starts_at = starts_at or event.starts_at
    if starts_at is None or event.deleted_at is not None:
        return None
    if event.kind not in ("task", "reminder"):
        return None
    day = _row_date(starts_at, event.all_day, zone)
    source = CALENDAR if event.kind == "task" else TODO
    at = _due_at(starts_at, event.all_day, zone)
    return DueInput(
        title=event.title,
        at=at,
        all_day=event.all_day,
        date=day,
        done=bool(event.done)
        or (source == CALENDAR and handed_in(event.structured_meta, past_due=now >= at)),
        source=source,
        recurring=event.repeat_kind is not None,
        when_label=_label(starts_at, event.all_day, zone),
        id=str(event.id),
        repeats=_repeat_words(event) if event.repeat_kind is not None else "",
    )


_UNITS = {"DAILY": "day", "WEEKLY": "week", "MONTHLY_ON_DATE": "month", "YEARLY": "year"}


def _repeat_words(event) -> str:
    """A series' rule in words, never its start date: "every day", "every 2 weeks on Monday"."""
    unit = _UNITS.get(event.repeat_kind)
    if unit is None:
        return "repeats"
    every = event.repeat_every or 1
    words = f"every {unit}" if every == 1 or unit == "year" else f"every {every} {unit}s"
    days = parse_weekdays(event.repeat_days_of_week) if unit == "week" else None
    if days:
        words += " on " + ", ".join(calendar.day_name[d] for d in days)
    elif unit == "month" and event.repeat_day:
        words += f" on day {event.repeat_day}"
    elif unit == "year" and event.repeat_month and event.repeat_day:
        words += f" on {calendar.month_name[event.repeat_month]} {event.repeat_day}"
    return words


def _unreadable_rule(series) -> bool:
    rule = rule_from_series(series)
    return rule is None or not _well_formed(rule)


def _ended(series, horizon: datetime, zone) -> bool:
    """A series with no time left after `horizon`: its end date comes first, or every one of its
    counted times falls before it."""
    end = end_from_series(series)
    if end.kind == "ON_DATE":
        return end.on_date <= horizon.date()
    if end.kind == "AFTER_COUNT":
        return len(list(_expand(series, {}, series.starts_at, horizon, zone))) >= end.count
    return False


def _whole_days(rows, cap: int, zone) -> tuple[list, date | None]:
    """The first `cap` of `rows` (in day order), trimmed to whole days, and the first day left
    out (None when none is). One day alone past the cap keeps its first `cap`."""
    if len(rows) <= cap:
        return rows, None
    cut_day = _row_date(rows[cap][1], rows[cap][0].all_day, zone)
    kept = [w for w in rows[:cap] if _row_date(w[1], w[0].all_day, zone) < cut_day]
    return kept or rows[:cap], cut_day


def _skips(ids) -> dict:
    """Each series' skipped LOCAL dates, by event id (`push.dispatch`'s reader)."""
    from legacy.models.dates import EventSkip

    out: dict = {}
    for event_id, day in EventSkip.objects.filter(
        event_id__in=ids, deleted_at__isnull=True
    ).values_list("event_id", "skip_date"):
        out.setdefault(event_id, set()).add(day)
    return out


def _ticked_twins(one_offs, reminders, zone) -> set:
    """(title, day) of each ticked task with one of `reminders`' titles on its day: at most a
    few per reminder (a day on the household's clock spans two UTC dates), never a row built.
    A title is matched exactly, not by `normalise`, and a task handed in but not ticked is not
    one."""
    near = Q()
    for e in reminders:
        d = _row_date(e.starts_at, e.all_day, zone)
        edges = [
            datetime.combine(d + timedelta(days=n), time.min, tz)
            for n in (0, 1)
            for tz in (UTC, zone)
        ]
        near |= Q(title=e.title, starts_at__gte=min(edges), starts_at__lt=max(edges))
    if not near:
        return set()
    day = Case(
        When(all_day=True, then=TruncDate("starts_at", tzinfo=UTC)),
        default=TruncDate("starts_at", tzinfo=zone),
        output_field=DateField(),
    )
    return set(
        one_offs.filter(near, kind="task", done=True)
        .annotate(day=day)
        .order_by()
        .values_list("title", "day")
        .distinct()
    )


def _zone_and_now(request):
    zone = reg._household_zone(request) or ZoneInfo("UTC")
    return zone, reg._now()


def _day(raw, zone, name) -> date:
    if not isinstance(raw, str) or not raw.strip():
        raise reg.BadArgument(f"`{name}` is required, as YYYY-MM-DD")
    day = reg._named_day(raw, zone)
    if day is None:
        raise reg.BadArgument(f"`{name}` must be a day, YYYY-MM-DD (or today / tomorrow)")
    return day


def _read_calendar(request, args) -> object:
    from legacy.models.dates import Event

    zone, now = _zone_and_now(request)
    try:
        from_day = _day(args.get("from"), zone, "from")
        to_day = _day(args.get("to"), zone, "to")
    except reg.BadArgument as exc:
        return refused(f"Nothing was read. {exc}.")
    if to_day < from_day:
        return refused("Nothing was read. `to` must be on or after `from`.")
    today = now.astimezone(zone).date()
    cap = reg.READ_LIMIT_MAX

    # The window, per kind of row: an all-day row is stored at UTC midnight of its date.
    window_start = datetime.combine(from_day, time.min, zone)
    window_end = datetime.combine(to_day + timedelta(days=1), time.min, zone) - timedelta(
        microseconds=1
    )
    from_utc = datetime.combine(from_day, time.min, UTC)
    to_utc = datetime.combine(to_day + timedelta(days=1), time.min, UTC)
    one_offs = (
        visible(Event, request)
        .filter(deleted_at__isnull=True, repeat_kind__isnull=True)
        .exclude(kind="suggestion")
    )
    # Within each query `starts_at` order is day order, so its first `cap + 1` rows hold every
    # one that can be among the window's first `cap`.
    queries = (
        one_offs.filter(all_day=True, starts_at__gte=from_utc, starts_at__lt=to_utc),
        one_offs.filter(all_day=False, starts_at__gte=window_start, starts_at__lte=window_end),
    )
    fetched = [list(q.order_by("starts_at")[: cap + 1]) for q in queries]
    total = sum(
        len(f) if len(f) <= cap else q.count() for f, q in zip(fetched, queries, strict=True)
    )
    # Each open series, expanded over the window: its occurrences are its only due dates. One
    # that starts after the window or ended (ON_DATE, inclusive) before it has none; the filter
    # only keeps them out of the cap. A series stops at `cap + 1`: no more can be kept.
    hi = datetime.combine(to_day + timedelta(days=2), time.min, UTC)
    open_series = (
        visible(Event, request)
        .filter(deleted_at__isnull=True, done=False, repeat_kind__isnull=False, starts_at__lt=hi)
        .exclude(kind="suggestion")
        .exclude(repeat_end_kind="ON_DATE", repeat_end_date__lt=from_day)
    )
    series = list(open_series.order_by("starts_at")[:cap])
    skips = _skips([s.id for s in series])
    expanded = [
        [
            (s, start, end or start)
            for start, end in _expand(s, skips, window_start, window_end, zone, cap + 1)
        ]
        for s in series
    ]
    counted = all(len(occurs) <= cap for occurs in expanded)
    total += sum(len(occurs) for occurs in expanded)
    rows = sorted(
        [(e, e.starts_at, e.ends_at or e.starts_at) for f in fetched for e in f]
        + [occurrence for occurs in expanded for occurrence in occurs],
        key=lambda w: (_row_date(w[1], w[0].all_day, zone), w[1], normalise(w[0].title)),
    )
    unreadable = [f"the repeat rule of {s.title!r}" for s in series if _unreadable_rule(s)]
    if len(series) == cap and (more := open_series.count()) > len(series):
        unreadable.append(f"{more - len(series)} more repeating series")
    kept, cut_day = _whole_days(rows, cap, zone)
    # The count is a lower bound when any series was not expanded whole: one stopped at the cap,
    # one past the series cap, or one whose rule could not be read.
    cut = (
        Cut(cut_day, total - len(kept), exact=counted and not unreadable)
        if cut_day is not None
        else None
    )
    # Open tasks and reminders from before the window are due too while the window reaches
    # today (tasks only from the look-back floor, as `summarize` keeps them). From the floor on,
    # every task and reminder is read: done and handed-in rows count only for `dedupe`. Open
    # reminders older than the floor are read newest first, at most `cap + 1` per kind of row
    # (`starts_at` is `at` order only within one): `summarize` lists at most `cap` of them, the
    # newest, and the rows left unread are counted in SQL.
    earlier = []
    unread = 0
    if not to_day < today:
        floor = today - timedelta(days=TASK_OVERDUE_LOOKBACK_DAYS)
        floor_utc = datetime.combine(floor, time.min, UTC)
        floor_local = datetime.combine(floor, time.min, zone)
        today_utc = datetime.combine(today, time.min, UTC)
        before = one_offs.filter(kind__in=("task", "reminder")).filter(
            Q(all_day=True, starts_at__lt=min(from_utc, today_utc))
            | Q(all_day=False, starts_at__lt=min(window_start, now))
        )
        earlier = list(
            before.filter(
                Q(all_day=True, starts_at__gte=floor_utc)
                | Q(all_day=False, starts_at__gte=floor_local)
            )
        )
        old = before.filter(kind="reminder", done=False)
        old_rows = []
        for q in (
            old.filter(all_day=True, starts_at__lt=floor_utc),
            old.filter(all_day=False, starts_at__lt=floor_local),
        ):
            rows = list(q.order_by("-starts_at")[: cap + 1])
            old_rows += rows
            if len(rows) > cap:
                unread += q.count() - len(rows)
        # A ticked task twin settles its reminder, as `dedupe` does from the floor on.
        ticked = _ticked_twins(one_offs, old_rows, zone)
        earlier += [
            e for e in old_rows if (e.title, _row_date(e.starts_at, e.all_day, zone)) not in ticked
        ]
        # Newest first, as one query gave them: `dedupe` keeps the first of two alike.
        earlier.sort(key=lambda e: e.starts_at, reverse=True)
    inputs = [
        i
        for i in (
            *(_input(e, zone, now) for e in earlier),
            *(_input(e, zone, now, start) for e, start, _ in kept),
        )
        if i is not None
    ]
    summary = summarize(
        inputs, from_day, to_day, today, now, unreadable, cut=cut, cap=cap, unread=unread
    )
    window = [w for w in kept if w[0].kind != "reminder"]
    window.sort(key=lambda w: (not (w[0].kind == "task" and not w[0].done), w[1]))
    out_rows = []
    for e, start, end in window:
        row = {
            "id": str(e.id),
            "title": e.title,
            "start": _label(start, e.all_day, zone),
            "end": _label(end, e.all_day, zone),
            "all_day": e.all_day,
            "kind": e.kind,
        }
        if e.kind == "task":
            past_due = now >= _due_at(start, e.all_day, zone)
            row["done"] = bool(e.done) or handed_in(e.structured_meta, past_due=past_due)
        if e.repeat_kind is not None:
            row["repeats"] = _repeat_words(e)
        if e.location:
            row["location"] = e.location
        out_rows.append(row)
    due = {
        "open": len(summary.open),
        "overdue": sum(1 for e in summary.open if e.overdue),
        "done": summary.done_count,
        "today": f"{today:%A} {today.isoformat()}",
        "says": says(summary),
        "open_items": [
            {
                "id": e.item.id,
                "title": e.item.title,
                "due": due_when(e.item, today),
                "source": e.item.source,
                "overdue": e.overdue,
                **({"repeats": e.item.repeats} if e.item.repeats else {}),
            }
            for e in summary.open
        ],
    }

    window_words = day_words(from_day, today) + (
        "" if from_day == to_day else f" to {day_words(to_day, today)}"
    )
    result = {
        "success": True,
        "window": window_words,
        "due": due,
        "events_count": sum(1 for w in window if w[0].kind == "event"),
        "count": len(out_rows),
        "events": out_rows,
    }
    if cut is not None:
        # The counts above are of the rows listed; an empty `events` is not an empty calendar.
        result["message"] = (
            f"Not everything in this window is listed: {cut_words(cut, today)} "
            f"(a read lists at most {cap}). Say so."
        )
    elif unreadable and not out_rows:
        result["message"] = "Not everything in this window could be read: answer from `due.says`."
    elif not out_rows:
        result["message"] = (
            "No calendar rows in this window. Answer what is due from `due`."
            if summary.open
            else "Nothing on the calendar in this window and nothing open is due."
        )
    text = json.dumps(result, ensure_ascii=False)
    # For code only (`read_words`), so it never reads the sentence out of `says`, where a title
    # can carry it too; the model has `says`.
    due["nothing_overdue"] = nothing_overdue(summary)
    return ok(text, structured=result)


def _read_list(request, args) -> object:
    from checklists.models import Checklist, ChecklistItem, ChecklistTick
    from legacy.models.dates import Event

    zone, now = _zone_and_now(request)
    today = now.astimezone(zone).date()
    cap = reg.READ_LIMIT_MAX
    every = visible(Event, request).filter(deleted_at__isnull=True, kind="reminder")
    reminders = list(every.order_by("done", "starts_at")[: cap + 1])
    left_out = ""
    if len(reminders) > cap:
        reminders = reminders[:cap]
        more = every.count() - cap
        open_more = every.filter(done=False).count() - sum(1 for e in reminders if not e.done)
        left_out = (
            f"{_more(more, 'reminder', 'reminders')} {NOT_LISTED}, {open_more} of them open "
            f"(a read lists at most {cap}). Say so."
        )
    # A repeating reminder is said at its next time from the start of today, never its first date.
    skips = _skips([e.id for e in reminders if e.repeat_kind is not None])
    day_start = datetime.combine(today, time.min, zone)
    horizon = day_start + timedelta(days=NEXT_HORIZON_DAYS)
    items = []
    for e in reminders:
        row = {"id": str(e.id), "text": e.title, "done": bool(e.done)}
        start = e.starts_at
        if start is not None and e.repeat_kind is not None:
            start = next((at for at, _ in _expand(e, skips, day_start, horizon, zone, 1)), None)
        if e.starts_at is None:
            row["due"] = "no date set"
        elif start is None:
            if _unreadable_rule(e):
                row["due"] = "could not read its repeat rule"
            elif _ended(e, horizon, zone):
                row["due"] = "ended, no more dates"
            else:
                row["due"] = "no date in the next four years"
        else:
            d = _row_date(start, e.all_day, zone)
            row["due"] = due_when(
                DueInput(
                    e.title,
                    start,
                    e.all_day,
                    d,
                    e.done,
                    TODO,
                    e.repeat_kind is not None,
                    _label(start, e.all_day, zone),
                ),
                today,
            )
            if (
                not e.done
                and e.repeat_kind is None
                and ((e.all_day and d < today) or (not e.all_day and start < now))
            ):
                row["overdue"] = True
        if e.trigger_place_label:
            row["place"] = e.trigger_place_label
        if e.repeat_kind:
            row["repeats"] = _repeat_words(e)
        items.append((start, row))
    # Open first, then by the day each is next due; one with no next date last.
    items.sort(key=lambda r: (r[1]["done"], r[0] is None, r[0] or now))
    items = [row for _, row in items]
    out = {
        "success": True,
        "count": len(items),
        "open_count": sum(1 for i in items if not i["done"]),
        "items": items,
    }
    todo = (
        visible(Checklist, request)
        .filter(deleted_at__isnull=True, archived=False, name__iexact="todo")
        .first()
    )
    if todo is not None:
        ticked = set(
            ChecklistTick.objects.filter(item__checklist=todo, deleted_at__isnull=True).values_list(
                "item_id", flat=True
            )
        )
        lines = [
            {"item_id": str(i.id), "text": i.text}
            for i in ChecklistItem.objects.filter(checklist=todo, deleted_at__isnull=True).order_by(
                "sort_order", "created_at"
            )
            if i.id not in ticked
        ]
        if lines:
            out[TODO_KEY] = lines
            out["todo_checklist_id"] = str(todo.id)
    if left_out:
        out["message"] = left_out
    elif not items and TODO_KEY not in out:
        out["message"] = "No reminders and no open to-dos. That is a real empty result."
    return ok(json.dumps(out, ensure_ascii=False), structured=out)


READ_CALENDAR = EngineTool(
    name="read_calendar",
    title="What is on the calendar and what is due",
    description=(
        "Read the calendar over a date range - LEGION's own calendar, the only one there is. "
        'Returns TWO kinds of row and the difference matters: a `kind` of "event" is '
        'something that HAPPENS at a time and simply passes, while "task" is something DUE '
        "that has to be done - an assignment, a quiz, a homework deadline - and carries `done`. "
        "**Coursework deadlines are tasks, so use this tool for 'what's due', 'what do I have "
        "due Sunday', 'what's due for school this week', not only for 'what's on my "
        "calendar'.** A `due` block comes first: everything due in the window from calendar "
        "tasks and dated reminders, overdue ones marked, done ones only counted; answer what is "
        "due from `due.says`. A repeating task, reminder or event is listed once for each day "
        "it falls in the window and on no other, with `repeats` saying its rule. Every row "
        "and open item carries its `id`: pass it to update_event to mark a task done. Undated "
        "reminders are `read_list`, checklists `list_checklists`. Read-only."
    ),
    input_schema={
        "type": "object",
        "properties": {
            "from": {
                "type": "string",
                "description": "First day of the window, YYYY-MM-DD (or today / tomorrow).",
            },
            "to": {
                "type": "string",
                "description": "Last day, YYYY-MM-DD, inclusive. One day: the same as from.",
            },
        },
        "required": ["from", "to"],
        "additionalProperties": False,
    },
    handler=_read_calendar,
    writes=False,
)

READ_LIST = EngineTool(
    name="read_list",
    title="Reminders and the to-do list",
    description=(
        "Read back the open REMINDERS - each with the day or place that triggers it, soonest "
        "first - and the open lines of the Todo checklist under `todo_list` (each "
        "with its `item_id`, and `todo_checklist_id`: what tick_checklist_item and "
        "add_checklist_item need). A repeating reminder's `due` is its next time and "
        "`repeats` its rule ('every day'). Use for 'what reminders do I have', 'what's on "
        "my to-do list'. What's due is read_calendar."
    ),
    input_schema={"type": "object", "properties": {}, "additionalProperties": False},
    handler=_read_list,
    writes=False,
)

# Engine-brain ticket 03 adds the homes' tools (`homes/tools.py`): goals, pending transactions,
# advice and raises, the phone's Room-only data now on the engine. Kept out of the registry alike.
# Sprint 3b T7: the phone's `watch` voice tool, as engine tools (watches live on the engine).
from agents.legion.car_twins import CAR_TOOLS  # noqa: E402
from agents.legion.claude_twins import CLAUDE_TOOLS  # noqa: E402
from agents.legion.watch_twins import WATCH_TOOLS  # noqa: E402
from homes.tools import HOME_TOOLS  # noqa: E402

# Sprint 3b T7 prerequisites: the car's stored history (`car_twins.py`, the fleet spec's) and the
# Claude session (`claude_twins.py`, the generalist's). The car's LIVE-link tools are relayed, not
# twinned (`car_twins.py` docstring).
TWINS: dict[str, EngineTool] = {
    READ_CALENDAR.name: READ_CALENDAR,
    READ_LIST.name: READ_LIST,
    **{tool.name: tool for tool in HOME_TOOLS},
    **{tool.name: tool for tool in CAR_TOOLS},
    **{tool.name: tool for tool in CLAUDE_TOOLS},
    **{tool.name: tool for tool in WATCH_TOOLS},
}
