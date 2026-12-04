"""`tools/first_sound_gate.py` passes a full, fast bench and fails every way a bench says nothing.

    python -m pytest tools/tests/test_first_sound_gate.py -p no:cacheprovider
"""

from __future__ import annotations

import sys
from pathlib import Path

TOOLS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(TOOLS))

import first_sound_gate as g  # noqa: E402

BASE = {"runs": 2, "margin_ms": 20, "scenarios": {"clear": 400, "done": 600}}


def row(scenario, run, total=410, kind="ack", skip="-"):
    t = "none" if total is None else str(total)
    return (f"FIRST_SOUND_BENCH scenario={scenario} run={run} speech_ms=1500 "
            f"eot_after_speech_ms=400 handed_ms=10 handed_after_speech_ms={t} "
            f"kind={kind} skip={skip}")


def bench(rows, begin=4, end=4):
    lines = [] if begin is None else [f"FIRST_SOUND_BENCH begin turns={begin}"]
    lines += rows
    lines += [] if end is None else [f"FIRST_SOUND_BENCH end turns={end}"]
    return "\n".join(lines)


FULL = [row("clear", 1), row("clear", 2), row("done", 1, 600), row("done", 2, 615)]


def test_a_full_bench_within_the_limits_passes():
    ok, report = g.check(bench(FULL), BASE)
    assert ok, report
    assert report[-1] == "FIRST SOUND GATE: PASS"


def test_one_turn_over_baseline_plus_margin_fails():
    rows = FULL[:3] + [row("done", 2, 621)]
    ok, report = g.check(bench(rows), BASE)
    assert not ok
    assert any("done: 1 of 2 turns over 620 ms" in r for r in report)


def test_an_empty_file_fails():
    ok, report = g.check("", BASE)
    assert not ok
    assert any("no turns measured" in r for r in report)


def test_begin_and_end_with_no_turns_fails():
    ok, _ = g.check(bench([], begin=0, end=0), BASE)
    assert not ok


def test_a_missing_turn_fails():
    ok, report = g.check(bench(FULL[:3], begin=3, end=3), BASE)
    assert not ok
    assert any("done: 1 turns, the baseline names 2" in r for r in report)


def test_a_bench_cut_short_fails():
    ok, report = g.check(bench(FULL, end=None), BASE)
    assert not ok
    assert any("no begin/end line" in r for r in report)


def test_a_skipped_acknowledgement_fails_even_when_fast():
    rows = FULL[:3] + [row("done", 2, None, kind="none", skip="short_noise")]
    ok, report = g.check(bench(rows), BASE)
    assert not ok
    assert any("no acknowledgement handed (kind=none skip=short_noise)" in r for r in report)


def test_a_scenario_with_no_baseline_fails():
    ok, report = g.check(bench(FULL + [row("new", 1)], begin=5, end=5), BASE)
    assert not ok
    assert any("scenarios with no baseline: new" in r for r in report)


def test_a_missing_bench_file_fails(tmp_path):
    assert g.main([str(tmp_path / "nothing.txt")]) == 1


def test_the_committed_baseline_names_the_bench_scenarios():
    import json

    base = json.loads(g.BASELINE.read_text(encoding="utf-8"))
    assert base["runs"] >= 5
    assert set(base["scenarios"]) == {"clear", "done", "silence_only", "short_yes"}
