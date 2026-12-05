"""The narrowed router reads never read where the base read nothing (ADR 0097, 2026-12-05).

Every row of the generated grammar (`router_reads_grammar.py`, some thirty thousand sentences)
goes through `router.decide` with wide reads off and on. Each read the head picks must be one the
base (b5822c153, before the narrowing) picked for the same row, by the snapshot of the base's picks
`data/router_reads_base_picks.txt`: no read where the base read nothing, no read beside the base's,
no other day. The head may read less. Regenerate the snapshot only when the grammar changes:
`python tools/router_reads_base_snapshot.py` with the server's Python. No database, no network.
"""

from __future__ import annotations

from pathlib import Path

import pytest

from agents.legion import router
from agents.legion.flags import WIDE_READS_ENV
from tests import router_reads_grammar as grammar

SNAPSHOT = Path(__file__).resolve().parent / "data" / "router_reads_base_picks.txt"
SHOWN = 40


def _base() -> tuple[str, list[tuple[str, str]]]:
    """The grammar's fingerprint the snapshot was written from, and the base's reads per row."""
    lines = SNAPSHOT.read_text(encoding="utf-8").splitlines()
    head = [line for line in lines if line.startswith("#")]
    digest = next(line.split()[2] for line in head if line.startswith("# grammar:"))
    codes = {}
    for line in head:
        if line.startswith("# code "):
            code, reads = line[len("# code ") :].split(" = ", 1)
            codes[code] = reads
    packed = "".join(line for line in lines if not line.startswith("#"))
    return digest, [(codes[packed[i]], codes[packed[i + 1]]) for i in range(0, len(packed), 2)]


def test_the_snapshot_is_of_this_grammar():
    digest, base = _base()
    rows = grammar.rows()
    assert digest == grammar.digest(rows), "run tools/router_reads_base_snapshot.py"
    assert len(base) == len(rows)


@pytest.mark.parametrize("wide", ["off", "on"])
def test_every_read_is_one_the_base_made_for_the_same_words(monkeypatch, wide):
    if wide == "on":
        monkeypatch.setenv(WIDE_READS_ENV, "on")
    else:
        monkeypatch.delenv(WIDE_READS_ENV, raising=False)
    monkeypatch.delenv("LEGION_MAIL", raising=False)
    _digest, base = _base()
    column = 0 if wide == "off" else 1
    wider = []
    for (said, flags), picks in zip(grammar.rows(), base, strict=True):
        head = grammar.reads_of(router, said, flags)
        if head == "none":
            continue
        allowed = set(picks[column].split(" + "))
        if not set(head.split(" + ")) <= allowed:
            wider.append(f"{said!r} {flags}: base {picks[column]}, head {head}")
    assert not wider, f"{len(wider)} rows read wider than the base:\n" + "\n".join(wider[:SHOWN])
