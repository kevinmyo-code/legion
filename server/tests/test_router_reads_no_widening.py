"""The narrowed router reads never read where the base read nothing (ADR 0097, 2026-12-05).

Every row of the generated grammar (`router_reads_grammar.py`, 54,798 sentences) goes through
`router.decide` with wide reads off and on. Each read the head picks must be one the base
(b5822c153, before the narrowing) picked for the same row, by the snapshot of the base's picks
`data/router_reads_base_picks.txt`: no read where the base read nothing, no read beside the base's,
no other day. The head may read less. The one accepted difference: the head makes runs of space
one (`router_reads.calm`), so a row is also allowed what the base read for the same words
single-spaced (`grammar.spaced_twin`). The snapshot must be of b5822c153. Regenerate it only
when the grammar changes: `python tools/router_reads_base_snapshot.py` with the server's Python.
No database, no network.
"""

from __future__ import annotations

from pathlib import Path

import pytest

from agents.legion import router
from agents.legion.flags import WIDE_READS_ENV
from tests import router_reads_grammar as grammar

SNAPSHOT = Path(__file__).resolve().parent / "data" / "router_reads_base_picks.txt"
SHOWN = 40
# The rule before the narrowing: the one commit the snapshot may be of.
BASE = "b5822c153"


def _base() -> tuple[str, str, list[tuple[str, str]]]:
    """The commit and the grammar's fingerprint the snapshot was written from, and the base's
    reads per row."""
    lines = SNAPSHOT.read_text(encoding="utf-8").splitlines()
    head = [line for line in lines if line.startswith("#")]
    commit = next(line.split()[2] for line in head if line.startswith("# base:"))
    digest = next(line.split()[2] for line in head if line.startswith("# grammar:"))
    codes = {}
    for line in head:
        if line.startswith("# code "):
            code, reads = line[len("# code ") :].split(" = ", 1)
            codes[code] = reads
    packed = "".join(line for line in lines if not line.startswith("#"))
    return (
        commit,
        digest,
        [(codes[packed[i]], codes[packed[i + 1]]) for i in range(0, len(packed), 2)],
    )


def test_the_snapshot_is_of_the_base_and_this_grammar():
    commit, digest, base = _base()
    rows = grammar.rows()
    assert commit == BASE, f"the snapshot is of {commit}: run tools/router_reads_base_snapshot.py"
    assert digest == grammar.digest(rows), "run tools/router_reads_base_snapshot.py"
    assert len(base) == len(rows)


@pytest.mark.parametrize("wide", ["off", "on"])
def test_every_read_is_one_the_base_made_for_the_same_words(monkeypatch, wide):
    if wide == "on":
        monkeypatch.setenv(WIDE_READS_ENV, "on")
    else:
        monkeypatch.delenv(WIDE_READS_ENV, raising=False)
    monkeypatch.delenv("LEGION_MAIL", raising=False)
    _commit, _digest, base = _base()
    column = 0 if wide == "off" else 1
    rows = grammar.rows()
    by_key = {grammar.key_of(s, f): p[column] for (s, f), p in zip(rows, base, strict=True)}
    wider = []
    for said, flags in rows:
        head = grammar.reads_of(router, said, flags)
        if head == "none":
            continue
        twin = grammar.key_of(grammar.spaced_twin(said), flags)
        assert twin in by_key, f"{said!r}: its single-spaced twin is not a row"
        picks = by_key[grammar.key_of(said, flags)]
        allowed = set(picks.split(" + ")) | set(by_key[twin].split(" + "))
        if not set(head.split(" + ")) <= allowed:
            wider.append(f"{said!r} {flags}: base {picks}, head {head}")
    assert not wider, f"{len(wider)} rows read wider than the base:\n" + "\n".join(wider[:SHOWN])
