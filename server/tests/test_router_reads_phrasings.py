"""The phone's router-read phrasings through the engine's own router (wide reads on).

`shared/router-reads/phrasings.txt` is the phone's rule as data: each sentence with the read the
phone runs for it, or `none`. The phone test runs every row through `RouterReads.pick`; this one
runs the same rows through `router.decide`, so the two copies of the rule cannot drift apart
silently. A row the engine decides differently today carries `engine=<what it reads>`: asserted
exactly, so an engine fix and any new drift both fail here until the row is updated.

Only the day specialist's read is compared (the calendar or the list); the phone's own rules
(a named list, the brief, memory, money asks) must read neither here, unless a row says otherwise.
The phone says each row to the companion the `# companion:` line names; the engine takes no name.
Every sentence is invented.
"""

from __future__ import annotations

import datetime as dt
from pathlib import Path

import pytest

from agents.legion import router
from agents.legion.flags import WIDE_READS_ENV

FIXTURE = Path(__file__).resolve().parents[2] / "shared" / "router-reads" / "phrasings.txt"
CALENDAR_RULES = ("day", "window", "due", "follow_up")
# The phone's own rules: the engine reads neither the calendar nor the list for them. The same set
# as RouterReadsPhrasingsTest.RULES, less `none` and the rules above.
PHONE_RULES = (
    "groceries", "list", "brief", "memories", "budget_names", "balance", "left", "spend", "budget",
)
KNOWN_RULES = ("none", *CALENDAR_RULES, "todo", "reminders", *PHONE_RULES)


def _today() -> str:
    for line in FIXTURE.read_text(encoding="utf-8").splitlines():
        if line.startswith("# today:"):
            return line.split(":", 1)[1].split()[0]
    raise AssertionError("phrasings.txt names no day")


def _companion() -> str:
    for line in FIXTURE.read_text(encoding="utf-8").splitlines():
        if line.startswith("# companion:"):
            return line.split(":", 1)[1].strip()
    raise AssertionError("phrasings.txt names no companion")


def _rows() -> list:
    rows = []
    for n, line in enumerate(FIXTURE.read_text(encoding="utf-8").splitlines(), 1):
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        cols = [c.strip() for c in line.split("|")]
        flags = dict(c.split("=", 1) for c in cols[2:])
        rows.append(pytest.param(cols[0], cols[1], flags, id=f"line{n}"))
    return rows


def _calendar(window: str) -> str:
    start, _, end = window.partition("..")
    return f"read_calendar {start}" if not end or end == start else f"read_calendar {start}..{end}"


def _engine_should(expected: str, flags: dict) -> str:
    """What the engine must read for the row: its known gap, else the phone's read in its terms."""
    if "engine" in flags:
        return flags["engine"]
    rule, _, window = expected.partition(" ")
    if rule in CALENDAR_RULES:
        return _calendar(window)
    if rule in ("todo", "reminders"):
        return "read_list"
    assert rule == "none" or rule in PHONE_RULES, f"unknown rule {rule}"
    return "none"


def _engine_read(said: str, flags: dict, today: str) -> str:
    prev = tuple(p for p in flags.get("prev", "").split(",") if p)
    decision = router.decide(
        said,
        "day" if prev else router.GENERALIST,
        False,
        False,
        today,
        False,
        prev,
        flags.get("at", "12:00"),
    )
    for read in decision.reads:
        if read["name"] == "read_calendar":
            return _calendar(f"{read['args']['from']}..{read['args']['to']}")
        if read["name"] == "read_list":
            return "read_list"
    return "none"


@pytest.fixture
def wide(monkeypatch):
    monkeypatch.setenv(WIDE_READS_ENV, "on")
    monkeypatch.delenv("LEGION_MAIL", raising=False)


def test_the_fixture_is_whole():
    rows = _rows()
    assert len(rows) >= 200
    dt.date.fromisoformat(_today())
    assert _companion()
    for row in rows:
        said, expected, flags = row.values
        assert said and expected, row.id
        assert set(flags) <= {"prev", "at", "engine"}, row.id
        rule = expected.split()[0]
        assert rule in KNOWN_RULES, row.id


@pytest.mark.parametrize(("said", "expected", "flags"), _rows())
def test_the_engine_reads_what_the_phone_reads(wide, said, expected, flags):
    assert _engine_read(said, flags, _today()) == _engine_should(expected, flags)
