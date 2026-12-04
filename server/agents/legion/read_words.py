"""The words code says for a router read whose answer is the read itself (ADR 0097 amended
2026-12-03, only with LEGION_AGENTS_WIDE_READS on): "what's due today", "what reminders do I have".
The router ran the read (`router.run_reads`); these turn its result into the sentences said, and
no model round is asked.

Honesty (CLAUDE.md section 1, section 7): the words state only what the read returned, in words.
Empty is said as empty ("Nothing open is due today."). A read that failed or was refused, a result
that says it could not see something, a shape these do not know, or a list longer than
`MAX_ITEMS` gives None: the model then answers from the result in one round, as it would have.
So does any open row that repeats (`repeats`): its date is a real occurrence (the reads expand
each series), and code could say it; it stays the model's, which has the rule ("every day") to
hand, until a ruling says code may (the 12-04 recording's model did not say the rule).

**One today.** `day` is the turn's own day (the device's when it sent its offset), the day the
router built the window from. The reads count overdue rows and say "today" on the household's
clock (UTC when it has no zone). When the two days differ, a word made here could name the wrong
day, or say nothing is overdue when the read never looked, so these give None and the model
answers: the read's own `due.today` must be `day`, and every "today", "tomorrow" or "yesterday" a
row carries must mean that day for `day`.
Pure functions: no database, no model, no request.
"""

from __future__ import annotations

import re
from collections.abc import Callable
from datetime import date, timedelta

from agents.legion.twins import NOT_LISTED, NOTHING_OVERDUE

# A longer list is the model's to summarise.
MAX_ITEMS = 8

# `twins.due_when`: "today, Tue Mar 10, 2026 23:59", or "Fri Mar 13, 2026" for an all-day row.
_DUE = re.compile(
    r"^(?:(today|tomorrow|yesterday), )?(Mon|Tue|Wed|Thu|Fri|Sat|Sun) ([A-Z][a-z]{2}) (\d{1,2}), "
    r"(\d{4})(?: (\d{2}):(\d{2}))?$"
)
_WEEKDAYS = {
    "Mon": "Monday",
    "Tue": "Tuesday",
    "Wed": "Wednesday",
    "Thu": "Thursday",
    "Fri": "Friday",
    "Sat": "Saturday",
    "Sun": "Sunday",
}
_MONTHS = (
    "January February March April May June July August September October November December"
).split()
_NUMBERS = "zero one two three four five six seven eight nine ten".split()
# The day a row's own word names, counted from the read's today (`twins.due_when`).
_WORD_DAYS = {"today": 0, "tomorrow": 1, "yesterday": -1}
# `twins._read_calendar` says this in `due.says` when a source could not be read, and
# `NOT_LISTED` when rows were read but left out.
_UNREADABLE = "Could not read"


def _number(n: int) -> str:
    return _NUMBERS[n] if 0 <= n < len(_NUMBERS) else str(n)


def _counted(n: int, one: str, many: str) -> str:
    """ "One thing is", "Three things are"."""
    return f"{_number(n).capitalize()} {one if n == 1 else many}"


def _clock(hour: int, minute: int) -> str:
    suffix = "AM" if hour < 12 else "PM"
    twelve = hour % 12 or 12
    return f"{twelve} {suffix}" if minute == 0 else f"{twelve}:{minute:02d} {suffix}"


def _when(due: str, window_day: date | None, day: date) -> str | None:
    """`due` in words: "today at 11:59 PM", "Friday, March 13"; only the time ("at 9 AM", or ""
    for an all-day row) when the row is on `window_day`. None for a shape not `_DUE`, and for a
    row whose word ("today") names another day than it does for `day` (module docstring)."""
    m = _DUE.match(due or "")
    if m is None:
        return None
    word, weekday, month, on_day, year, hour, minute = m.groups()
    if month not in (short := [name[:3] for name in _MONTHS]):
        return None
    on = date(int(year), short.index(month) + 1, int(on_day))
    if word is not None and on - day != timedelta(days=_WORD_DAYS[word]):
        return None
    at = f"at {_clock(int(hour), int(minute))}" if hour is not None else ""
    if on == window_day:
        return at
    named = word or f"{_WEEKDAYS[weekday]}, {_MONTHS[on.month - 1]} {on.day}"
    return f"{named} {at}".strip()


def _repeats(rows: list) -> bool:
    """A row with a repeat rule: left to the model (module docstring)."""
    return any(r.get("repeats") for r in rows)


def _item(title: str, when: str, same_day: bool) -> str:
    if not when:
        return title
    return f"{title} {when}" if same_day else f"{title}, {when}"


def _window(args: dict, today: date) -> tuple[str, date | None] | None:
    """The router's window (`router_reads._window`) in words, and its one day when it is one."""
    try:
        start, end = date.fromisoformat(args["from"]), date.fromisoformat(args["to"])
    except (KeyError, TypeError, ValueError):
        return None
    if start == end:
        if start == today:
            return "today", start
        if start == today + timedelta(days=1):
            return "tomorrow", start
        return f"on {_WEEKDAYS[f'{start:%a}']}", start
    if start == today and end == today + timedelta(days=6):
        return "this week", None
    return None


def due_words(result: dict, args: dict, day: date) -> tuple[str, ...] | None:
    """`read_calendar`'s answer to a "what's due" ask: what is overdue, what is due in the window,
    or that nothing is, and how many are already done. None unless the read's today is `day`."""
    due = result.get("due") if result.get("success") is True else None
    says = str(due.get("says", "")) if isinstance(due, dict) else ""
    if not isinstance(due, dict) or _UNREADABLE in says or NOT_LISTED in says:
        return None
    items = due.get("open_items")
    if not isinstance(items, list) or len(items) > MAX_ITEMS or _repeats(items):
        return None
    try:
        today = date.fromisoformat(str(due.get("today", "")).split()[-1])
    except (IndexError, ValueError):
        return None
    if today != day:
        return None
    window = _window(args, today)
    if window is None:
        return None
    words, window_day = window
    said = {"overdue": [], "open": []}
    for item in items:
        title = str(item.get("title") or "").strip()
        when = _when(str(item.get("due") or ""), None if item.get("overdue") else window_day, day)
        if not title or when is None:
            return None
        same_day = not item.get("overdue") and window_day is not None
        said["overdue" if item.get("overdue") else "open"].append(_item(title, when, same_day))
    lines = []
    if said["overdue"]:
        head = _counted(len(said["overdue"]), "thing is", "things are")
        lines.append(f"{head} overdue: {'; '.join(said['overdue'])}.")
    if said["open"]:
        head = _counted(len(said["open"]), "thing is", "things are")
        lines.append(f"{head} due {words}: {'; '.join(said['open'])}.")
    else:
        lines.append(f"Nothing open is due {words}.")
    if not said["overdue"] and NOTHING_OVERDUE in str(due.get("says", "")):
        # Only the read knows it looked for overdue rows; with none it says so in `says`.
        lines.append(NOTHING_OVERDUE)
    done = due.get("done")
    if isinstance(done, int) and not isinstance(done, bool) and done > 0:
        lines.append(f"{_counted(done, 'is', 'are')} already done.")
    return tuple(lines)


def list_words(result: dict, args: dict, day: date) -> tuple[str, ...] | None:
    """`read_list`'s answer: the open reminders, each with its day, place or "no date set", then
    the open lines of the to-do list; each said empty when it is. None when a reminder's "today"
    is not `day`'s (module docstring)."""
    if result.get("success") is not True or NOT_LISTED in str(result.get("message", "")):
        return None
    reminders, todo = result.get("items"), result.get("todo_list") or []
    if not isinstance(reminders, list) or not isinstance(todo, list):
        return None
    open_ = [r for r in reminders if not r.get("done")]
    if len(open_) + len(todo) > MAX_ITEMS or _repeats(open_):
        return None
    parts = []
    for row in open_:
        text, due = str(row.get("text") or "").strip(), str(row.get("due") or "")
        when = "no date set" if due == "no date set" else _when(due, None, day)
        if not text or when is None:
            return None
        part = f"{text}, {when}"
        if row.get("place"):
            part += f", when you get to {row['place']}"
        if row.get("overdue"):
            part += ", overdue"
        parts.append(part)
    lines = []
    if parts:
        head = _counted(len(parts), "open reminder", "open reminders")
        lines.append(f"{head}: {'; '.join(parts)}.")
    else:
        lines.append("No open reminders.")
    lines_todo = [str(t.get("text") or "").strip() for t in todo]
    if any(not t for t in lines_todo):
        return None
    if lines_todo:
        lines.append(f"On your to-do list: {'; '.join(lines_todo)}.")
    else:
        lines.append("Nothing is open on your to-do list.")
    return tuple(lines)


# The tools a router read may speak (`router_reads.ReadRule.speaks`), and their word-makers.
WORDS: dict[str, Callable[[dict, dict, date], tuple[str, ...] | None]] = {
    "read_calendar": due_words,
    "read_list": list_words,
}
