"""The ship gate on the first sound after Kevin stops speaking (board card voice-first-sound-gate).

Reads the lines `FirstSoundBench` writes (app/src/test/.../service/cascade/FirstSoundBench.kt): the
phone's own end-of-turn path (TurnTaker, the cascade's turn plan, the acknowledgement's skip chain,
AckRun, AckClips.pick) run on the JVM, one line per turn:

    FIRST_SOUND_BENCH begin turns=<N>
    FIRST_SOUND_BENCH scenario=<name> run=<i> speech_ms=<n> eot_after_speech_ms=<n|none>
        handed_ms=<n|none> handed_after_speech_ms=<n|none> kind=<ack|none> skip=<token|->
    FIRST_SOUND_BENCH end turns=<N>

and fails unless every turn the baseline names ran, every one handed an acknowledgement, and every
one's `handed_after_speech_ms` (his last voiced sample to the acknowledgement's first sample handed
to the player) is at most the committed baseline for its scenario plus `margin_ms`. A file with no
turns, a missing turn, an unknown scenario or a `none` fails: a gate that passes on nothing is not a
gate (CLAUDE.md section 4 rule 6).

What the number is, and is not: the end-of-turn part is in audio time (deterministic: chunks of the
mic's size, a Smart Turn verdict at the A25's slowest measured latency), the hand-off part is wall
time on the runner. It is handed, not heard (no audio device in CI), and it is not the A25's CPU.
`tools/voice_eval/first_sound_baseline.json` says how the baseline and margin were measured.

    python tools/first_sound_gate.py <bench.txt>
        [--baseline tools/voice_eval/first_sound_baseline.json]

Stdlib only. Exit 0 pass, 1 fail.
"""

from __future__ import annotations

import argparse
import json
import re
import statistics
import sys
from pathlib import Path

BASELINE = Path(__file__).resolve().parent / "voice_eval" / "first_sound_baseline.json"
TAG = "FIRST_SOUND_BENCH"
_FIELD = re.compile(r"(\w+)=(\S+)")


def parse(text: str) -> tuple[int | None, int | None, list[dict[str, str]]]:
    """The begin and end counts (None when absent) and the turn rows, in order."""
    begin = end = None
    rows: list[dict[str, str]] = []
    for raw in text.splitlines():
        line = raw.strip()
        if not line.startswith(TAG):
            continue
        body = line[len(TAG):].strip()
        fields = dict(_FIELD.findall(body))
        if body.startswith("begin "):
            begin = _int(fields.get("turns"))
        elif body.startswith("end "):
            end = _int(fields.get("turns"))
        elif "scenario" in fields:
            rows.append(fields)
    return begin, end, rows


def _int(value: str | None) -> int | None:
    try:
        return int(value) if value is not None else None
    except ValueError:
        return None


def check(text: str, baseline: dict) -> tuple[bool, list[str]]:
    """(passed, report lines). Every failure is named; nothing is skipped."""
    runs = baseline["runs"]
    margin = baseline["margin_ms"]
    limits: dict[str, int] = baseline["scenarios"]
    expected = runs * len(limits)
    begin, end, rows = parse(text)
    errors: list[str] = []
    if begin is None or end is None:
        errors.append("no begin/end line: the bench did not run to its end")
    if not rows:
        errors.append("no turns measured")
    for name, value in (("begin", begin), ("end", end)):
        if value is not None and value != expected:
            errors.append(f"{name} turns={value}, the baseline names {expected}")
    if rows and len(rows) != expected:
        errors.append(f"{len(rows)} turn lines, the baseline names {expected}")
    unknown = sorted({r["scenario"] for r in rows} - set(limits))
    if unknown:
        errors.append(f"scenarios with no baseline: {', '.join(unknown)}")

    report = [f"{'scenario':<14}{'runs':>5}{'eot_ms':>8}{'handed_ms':>11}{'total p50':>11}"
              f"{'total max':>11}{'limit':>7}  verdict"]
    for name, base in limits.items():
        mine = [r for r in rows if r["scenario"] == name]
        totals = [_int(r.get("handed_after_speech_ms")) for r in mine]
        bad = [r for r in mine
               if r.get("kind") != "ack" or _int(r.get("handed_after_speech_ms")) is None]
        limit = base + margin
        if len(mine) != runs:
            errors.append(f"{name}: {len(mine)} turns, the baseline names {runs}")
        for r in bad:
            errors.append(f"{name} run {r.get('run')}: no acknowledgement handed "
                          f"(kind={r.get('kind')} skip={r.get('skip')})")
        good = [t for t in totals if t is not None]
        slow = [t for t in good if t > limit]
        if slow:
            errors.append(f"{name}: {len(slow)} of {len(mine)} turns over {limit} ms "
                          f"(baseline {base} + margin {margin}): {sorted(slow)}")
        verdict = "FAIL" if (bad or slow or len(mine) != runs) else "ok"
        eot = sorted({r.get("eot_after_speech_ms") for r in mine})
        handed = [h for h in (_int(r.get("handed_ms")) for r in mine) if h is not None]
        report.append(
            f"{name:<14}{len(mine):>5}{'/'.join(eot) or '-':>8}"
            f"{(f'{min(handed)}-{max(handed)}' if handed else '-'):>11}"
            f"{(statistics.median(good) if good else '-'):>11}{(max(good) if good else '-'):>11}"
            f"{limit:>7}  {verdict}"
        )
    report += [f"FAIL: {e}" for e in errors]
    report.append("FIRST SOUND GATE: " + ("PASS" if not errors else f"FAIL ({len(errors)})"))
    return not errors, report


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("bench", help="the file FirstSoundBench wrote (LEGION_FIRST_SOUND_BENCH)")
    ap.add_argument("--baseline", default=str(BASELINE))
    args = ap.parse_args(argv)
    bench = Path(args.bench)
    if not bench.is_file():
        print(f"FIRST SOUND GATE: FAIL (no bench file at {bench}: "
              "the bench never ran or was skipped)")
        return 1
    baseline = json.loads(Path(args.baseline).read_text(encoding="utf-8"))
    ok, report = check(bench.read_text(encoding="utf-8"), baseline)
    print("\n".join(report))
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
