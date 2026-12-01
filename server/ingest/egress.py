"""The engine's own egress meter, and the sentence that warns before the cap (#505).

**Why this exists.** The Supabase free tier has no usage alert: the project simply stopped
serving once the monthly egress ran out. This counts, per day and per source (an HTTP route or a
scheduled job), the bytes the engine pulled out of the database, and says so in words in the
operator's brief at 70 and 90 percent of the cap.

**What the Management API could and could not give (checked 2026-11-30).** Supabase's public
Management API (`api.supabase.com/api/v1-json`) has no billing-cycle egress. Its analytics
endpoints (`usage.api-counts`, `usage.api-requests-count`) count REST/auth/storage/realtime
requests, not bytes, and say nothing about the pooler traffic that dominates here. The dashboard's
usage figure comes from internal platform routes that a personal access token is not documented to
reach. So no token is needed or requested: the meter is ours.

**What the meter is.** An ESTIMATE of bytes returned by SELECT and RETURNING statements through
Django's connection, read off the result Postgres sent (up to `SAMPLE_ROWS` rows measured, scaled
to the row count), plus, for the monthly backup, the size of the dumped schemas' tables (the
`pg_dump` subprocess is not on Django's connection). Counts only: a label, a day, a byte total and a
query count, never a row, a parameter or a statement. It does not see what the phone pulls
straight from Supabase (Storage, Realtime) and says so in the sentence. Supabase's usage page
stays the exact figure.

**Off in the test suite** unless `LEGION_EGRESS_METER=on` (a flush is a write, and tests count
queries). `LEGION_EGRESS_METER=off` is the kill switch in production. `LEGION_EGRESS_CAP_GB`
(default 5) and `LEGION_EGRESS_CYCLE_DAY` (default 25; the day of the month Supabase's billing
cycle starts, shown on its usage page) are plain numbers, not secrets.
The cap is counted in GiB (1024^3). If Supabase's "5 GB" turns out to be decimal, set
`LEGION_EGRESS_CAP_GB=4.65` (unchecked 2026-12-01; the usage page's own figure settles it).
"""

from __future__ import annotations

import atexit
import contextvars
import datetime as dt
import logging
import os
import threading
import time
from calendar import monthrange
from dataclasses import dataclass

from django.db import connection
from django.db.models import Sum
from django.utils import timezone

logger = logging.getLogger(__name__)

GIB = 1024**3
MIB = 1024**2
DEFAULT_CAP_BYTES = 5 * GIB
DB_CAP_BYTES = 500 * MIB
WARN_AT = (70, 90)
FLUSH_EVERY_SECONDS = 60
SAMPLE_ROWS = 64
TOP_SHOWN = 3
# Kevin's Supabase billing cycle runs 25th to 25th (usage page, checked 2026-11-30).
DEFAULT_CYCLE_DAY = 25
BACKUP_LABEL = "job:backup_dump"
METER_LABEL = "egress_meter"

METER_ENV = "LEGION_EGRESS_METER"
CAP_ENV = "LEGION_EGRESS_CAP_GB"
CYCLE_ENV = "LEGION_EGRESS_CYCLE_DAY"


def enabled() -> bool:
    raw = os.environ.get(METER_ENV, "").strip().lower()
    if raw:
        return raw == "on"
    return "PYTEST_CURRENT_TEST" not in os.environ


def cap_bytes() -> int:
    try:
        gb = float(os.environ.get(CAP_ENV, "").strip() or 5)
    except ValueError:
        return DEFAULT_CAP_BYTES
    return int(gb * GIB) if gb > 0 else DEFAULT_CAP_BYTES


def cycle_day() -> int:
    try:
        day = int(os.environ.get(CYCLE_ENV, "").strip() or DEFAULT_CYCLE_DAY)
    except ValueError:
        return DEFAULT_CYCLE_DAY
    return min(max(day, 1), 31)


# =============================================================================
# Pure pieces
# =============================================================================


def cycle_start(today: dt.date, day: int) -> dt.date:
    """The latest billing-cycle start on or before `today`. A cycle day past
    the end of a short month starts on that month's last day."""

    def start_in(year: int, month: int) -> dt.date:
        return dt.date(year, month, min(day, monthrange(year, month)[1]))

    this = start_in(today.year, today.month)
    if this <= today:
        return this
    year, month = (today.year - 1, 12) if today.month == 1 else (today.year, today.month - 1)
    return start_in(year, month)


def level(used: int, cap: int) -> int:
    """0, 70 or 90: the highest warning line `used` has reached."""
    if cap <= 0:
        return 0
    percent = used * 100 // cap
    return max((line for line in WARN_AT if percent >= line), default=0)


def estimate_result_bytes(result) -> int:
    """Wire bytes of one result set: per row 7 bytes of framing, per column 4 of length and the
    text itself. `result` is a psycopg `PGresult`. Large sets are sampled."""
    rows, cols = result.ntuples, result.nfields
    if rows <= 0 or cols <= 0:
        return 0
    step = -(-rows // SAMPLE_ROWS)
    picked = range(0, rows, step)
    total = 0
    for row in picked:
        total += 7 + 4 * cols
        for col in range(cols):
            value = result.get_value(row, col)
            total += len(value) if value else 0
    return int(total * rows / len(picked))


def size_words(nbytes: int) -> str:
    if nbytes >= GIB:
        return f"{nbytes / GIB:.2f} GB"
    return f"{nbytes / MIB:.0f} MB"


# =============================================================================
# The meter
# =============================================================================

_label: contextvars.ContextVar[str] = contextvars.ContextVar("egress_label", default="other")
_lock = threading.Lock()
_pending: dict[tuple[dt.date, str], list[int]] = {}
_last_flush = time.monotonic()


def set_label(label: str) -> contextvars.Token:
    return _label.set(label[:120])


def finish_label(token: contextvars.Token) -> None:
    """End a job's label and push what it counted, so a short-lived job process does not exit
    with it still in memory."""
    _label.reset(token)
    flush(force=True)


def add(label: str, nbytes: int, queries: int = 1) -> None:
    key = (timezone.now().date(), label)
    with _lock:
        entry = _pending.setdefault(key, [0, 0])
        entry[0] += nbytes
        entry[1] += queries


def _wrapper(execute, sql, params, many, context):
    result = execute(sql, params, many, context)
    if not many and enabled() and _label.get() != METER_LABEL:
        try:
            pgresult = context["cursor"].cursor.pgresult
            if pgresult is not None:
                add(_label.get(), estimate_result_bytes(pgresult))
        except Exception:  # noqa: BLE001 - a meter must never fail a query
            logger.debug("egress meter could not size a result", exc_info=True)
    return result


def install(sender=None, connection=None, **kwargs) -> None:
    """`connection_created` receiver: every new database connection counts through `_wrapper`."""
    if connection is not None and _wrapper not in connection.execute_wrappers:
        connection.execute_wrappers.append(_wrapper)


_UPSERT = (
    "insert into egress_day (day, label, bytes, queries) values (%s, %s, %s, %s) "
    "on conflict (day, label) do update set bytes = egress_day.bytes + excluded.bytes, "
    "queries = egress_day.queries + excluded.queries"
)


def flush(force: bool = False) -> int:
    """Write what has been counted. At most once a minute unless forced; never inside a
    transaction (a rollback would take the counts with it); on failure the counts stay in
    memory for the next try. Returns the number of labels written."""
    global _last_flush
    if not enabled() or connection.in_atomic_block:
        return 0
    if not force and time.monotonic() - _last_flush < FLUSH_EVERY_SECONDS:
        return 0
    with _lock:
        drained = {key: list(value) for key, value in _pending.items()}
        _pending.clear()
    _last_flush = time.monotonic()
    if not drained:
        return 0
    token = _label.set(METER_LABEL)
    try:
        with connection.cursor() as cursor:
            cursor.executemany(
                _UPSERT, [(day, label, b, q) for (day, label), (b, q) in drained.items()]
            )
    except Exception:  # noqa: BLE001 - never fail the request or the job over the meter
        logger.warning("egress meter could not write its counts; keeping them", exc_info=True)
        for (day, label), (b, q) in drained.items():
            add_back(day, label, b, q)
        return 0
    finally:
        _label.reset(token)
    return len(drained)


def flush_at_exit() -> None:
    """Last write before the process ends: commands that bypass `run_job` (the prune jobs) and
    an instance Cloud Run stops would otherwise lose what they counted since the last flush."""
    flush(force=True)


atexit.register(flush_at_exit)


def add_back(day: dt.date, label: str, nbytes: int, queries: int) -> None:
    with _lock:
        entry = _pending.setdefault((day, label), [0, 0])
        entry[0] += nbytes
        entry[1] += queries


class EgressMiddleware:
    """Labels each request by its URL pattern and flushes after the response."""

    def __init__(self, get_response):
        self.get_response = get_response

    def __call__(self, request):
        if not enabled():
            return self.get_response(request)
        token = _label.set("http:unrouted")
        try:
            return self.get_response(request)
        finally:
            _label.reset(token)
            flush()

    def process_view(self, request, view_func, view_args, view_kwargs):
        match = request.resolver_match
        if enabled() and match is not None:
            _label.set(f"http:{match.route or match.view_name or 'unknown'}"[:120])


# =============================================================================
# The backup's share
# =============================================================================


def dumped_table_bytes(schema_names) -> int:
    """Bytes of the tables `pg_dump` reads (heap plus TOAST, not indexes): the wire size of the
    dump is of this order, since COPY sends the rows uncompressed."""
    with connection.cursor() as cursor:
        cursor.execute(
            "select coalesce(sum(pg_table_size(c.oid)), 0) from pg_class c "
            "join pg_namespace n on n.oid = c.relnamespace "
            "where c.relkind in ('r', 'm') and n.nspname = any(%s)",
            [list(schema_names)],
        )
        return int(cursor.fetchone()[0])


def record_backup(schema_names) -> None:
    if not enabled():
        return
    try:
        add(BACKUP_LABEL, dumped_table_bytes(schema_names))
        flush(force=True)
    except Exception:  # noqa: BLE001 - the backup already succeeded
        logger.warning("egress meter could not record the backup's size", exc_info=True)


# =============================================================================
# The report, in words
# =============================================================================


@dataclass(frozen=True)
class Report:
    cycle_start: dt.date
    used: int
    cap: int
    top: tuple[tuple[str, int], ...]
    db_bytes: int
    db_cap: int = DB_CAP_BYTES

    @property
    def egress_level(self) -> int:
        return level(self.used, self.cap)

    @property
    def db_level(self) -> int:
        return level(self.db_bytes, self.db_cap)


def build_report(today: dt.date | None = None) -> Report:
    from ingest.models import EgressDay

    today = today or timezone.now().date()
    start = cycle_start(today, cycle_day())
    rows = EgressDay.objects.filter(day__gte=start)
    used = rows.aggregate(total=Sum("bytes"))["total"] or 0
    top = tuple(
        (row["label"], row["total"])
        for row in rows.values("label").annotate(total=Sum("bytes")).order_by("-total")[:TOP_SHOWN]
    )
    with connection.cursor() as cursor:
        cursor.execute("select pg_database_size(current_database())")
        db_bytes = int(cursor.fetchone()[0])
    return Report(start, used, cap_bytes(), top, db_bytes)


def warning_lines(report: Report) -> list[str]:
    """Plain sentences for the brief, empty when both figures are under 70 percent."""
    lines = []
    if report.egress_level:
        percent = report.used * 100 // report.cap
        said = (
            "The free allowance is almost gone."
            if report.egress_level >= 90
            else "That is past the 70 percent warning line."
        )
        biggest = "; ".join(f"{label} {size_words(size)}" for label, size in report.top)
        lines.append(
            f"The engine has pulled about {size_words(report.used)} out of the database since "
            f"{report.cycle_start:%b} {report.cycle_start.day}, {percent} percent of the "
            f"{size_words(report.cap)} free monthly egress. {said} Biggest sources: "
            f"{biggest or 'none recorded'}. This is an estimate and leaves out what the phone "
            f"pulls straight from Supabase; the Supabase usage page has the exact figure."
        )
    if report.db_level:
        percent = report.db_bytes * 100 // report.db_cap
        lines.append(
            f"The database is {size_words(report.db_bytes)} of the {size_words(report.db_cap)} "
            f"free limit ({percent} percent)."
        )
    return lines
