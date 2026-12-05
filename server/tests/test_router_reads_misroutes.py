"""The engine's router reads never fetch the answer to a different question (ADR 0097, narrowed
2026-12-05): `data/router_reads_misroutes.txt` through `router.decide`, wide reads on and off.

The classes the phone's six review rounds found, each with its rows: another day said some other
way, a past tense, an ordinal, a month or a holiday, "after", "before" and ranges, a weekday that is
today's, his clock's small hours, a money question in day words, a list's name, trailing and leading
words, someone else, a negation, a write in the same sentence, two asks, the follow-up after more
than one read. No Django database, no network: `router.decide` reads the specs and nothing else.
"""

from __future__ import annotations

from pathlib import Path

import pytest

from agents.legion import router
from agents.legion.flags import WIDE_READS_ENV

DATA = Path(__file__).resolve().parent / "data" / "router_reads_misroutes.txt"


def _today() -> str:
    for line in DATA.read_text(encoding="utf-8").splitlines():
        if line.startswith("# today:"):
            return line.split(":", 1)[1].split()[0]
    raise AssertionError("router_reads_misroutes.txt names no day")


def _rows() -> list:
    rows = []
    for n, line in enumerate(DATA.read_text(encoding="utf-8").splitlines(), 1):
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        cols = [c.strip() for c in line.split("|")]
        flags = dict(c.split("=", 1) for c in cols[2:])
        right = flags.get("ok", cols[1]).split("/")
        rows.append(pytest.param(cols[0], right, flags, id=f"line{n}"))
    return rows


def _read(said: str, flags: dict) -> str:
    prev = tuple(p for p in flags.get("prev", "").split(",") if p)
    decision = router.decide(
        said,
        "day" if prev else router.GENERALIST,
        False,
        False,
        _today(),
        False,
        prev,
        flags.get("at", "12:00"),
    )
    out = []
    for read in decision.reads:
        args = read["args"]
        if "from" not in args:
            out.append(read["name"])
        elif args["from"] == args["to"]:
            out.append(f"{read['name']} {args['from']}")
        else:
            out.append(f"{read['name']} {args['from']}..{args['to']}")
    return " + ".join(out) or "none"


def test_the_data_is_whole():
    rows = _rows()
    assert len(rows) >= 230
    for row in rows:
        _said, right, flags = row.values
        assert set(flags) <= {"ok", "prev", "at"}, row.id
        assert right, row.id


@pytest.mark.parametrize(("said", "right", "flags"), _rows())
def test_with_wide_reads_on_the_engine_reads_only_the_answer(monkeypatch, said, right, flags):
    monkeypatch.setenv(WIDE_READS_ENV, "on")
    monkeypatch.delenv("LEGION_MAIL", raising=False)
    assert _read(said, flags) in right


@pytest.mark.parametrize(("said", "right", "flags"), _rows())
def test_with_wide_reads_off_it_reads_the_answer_or_nothing(monkeypatch, said, right, flags):
    monkeypatch.delenv(WIDE_READS_ENV, raising=False)
    monkeypatch.delenv("LEGION_MAIL", raising=False)
    assert _read(said, flags) in (*right, "none")
