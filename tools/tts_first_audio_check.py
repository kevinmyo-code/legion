"""Which cloud voice model gets to first sound sooner, from a phone logcat capture.

Reads the phone's per-reply line (app/.../service/cascade/TtsFirstAudio.kt), every mark in ms from
the phone's end-of-turn decision:

    LIVE_LATENCY: tts_first_audio model=<id> fallback=<none|model_<why>|voice> text_ms=<n|none>
        sent_ms=<n|none> byte_ms=<n> played_ms=<n|none> voice_ms=<n|none> chars=<n>

and prints, per model: n, then median and p90 of `voice_ms` (the voice's own share: first clip asked
of the voice to its first audio in hand, the number the models are compared on) and of `played_ms`
(end of turn to the answer heard).

Rows left out, and counted as left out:
- a fallback (`fallback` not `none`): the model that spoke is Standard, but the time includes the
  refused request first;
- no model text (`text_ms=none`) or no ask (`voice_ms=none`): a scripted or kept line played from
  memory, whose voice time is about 0 and says nothing about the model.

Fewer than 30 rows for a model is flagged, and a gap between two models' medians under the 60 ms
run-to-run spread measured on the phone (12-04 capture, `tts_cloud first_ms` interquartile range) is
called no difference.

    adb logcat -d -s LIVE_LATENCY > capture.log
    python tools/tts_first_audio_check.py capture.log [more.log ...]

Stdlib only. Exit 0 with a report, 1 when the capture holds no usable row.
"""

from __future__ import annotations

import argparse
import math
import re
import statistics
import sys
from dataclasses import dataclass
from pathlib import Path

TAG = "tts_first_audio "
_FIELD = re.compile(r"(\w+)=(\S+)")
MIN_ROWS = 30
SPREAD_MS = 60


@dataclass(frozen=True)
class Row:
    model: str
    voice_ms: int
    played_ms: int | None


def _int(v: str | None) -> int | None:
    return int(v) if v is not None and re.fullmatch(r"-?\d+", v) else None


def parse(lines: list[str]) -> tuple[list[Row], dict[str, int]]:
    """The usable rows, and how many were left out by reason."""
    rows: list[Row] = []
    left: dict[str, int] = {}
    for line in lines:
        at = line.find(TAG)
        if at < 0:
            continue
        f = dict(_FIELD.findall(line[at:]))
        voice = _int(f.get("voice_ms"))
        if f.get("fallback", "none") != "none":
            why = "fallback"
        elif f.get("text_ms", "none") == "none" or voice is None:
            why = "no_model_text"
        else:
            why = ""
        if why:
            left[why] = left.get(why, 0) + 1
            continue
        rows.append(Row(f.get("model", "?"), voice, _int(f.get("played_ms"))))
    return rows, left


def p90(values: list[int]) -> int:
    """Nearest-rank 90th percentile."""
    s = sorted(values)
    return s[max(0, math.ceil(0.9 * len(s)) - 1)]


def summary(values: list[int]) -> str:
    if not values:
        return "n=0"
    return f"n={len(values)} median={statistics.median(values):g} p90={p90(values)}"


def report(rows: list[Row], left: dict[str, int]) -> list[str]:
    out: list[str] = []
    models = sorted({r.model for r in rows})
    medians: dict[str, float] = {}
    for m in models:
        mine = [r for r in rows if r.model == m]
        voice = [r.voice_ms for r in mine]
        played = [r.played_ms for r in mine if r.played_ms is not None]
        medians[m] = statistics.median(voice)
        flag = f"  (fewer than {MIN_ROWS}: too few to call)" if len(mine) < MIN_ROWS else ""
        out.append(f"{m}: voice_ms {summary(voice)}; played_ms {summary(played)}{flag}")
    if left:
        out.append("left out: " + ", ".join(f"{k}={v}" for k, v in sorted(left.items())))
    if len(models) == 2:
        a, b = models
        gap = medians[a] - medians[b]
        verdict = (
            f"within the {SPREAD_MS} ms spread: no difference"
            if abs(gap) < SPREAD_MS
            else f"{(b if gap > 0 else a)} is sooner"
        )
        out.append(f"median voice_ms {a} minus {b}: {gap:g} ms, {verdict}")
    return out


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("captures", nargs="+", type=Path)
    args = ap.parse_args(argv)
    lines: list[str] = []
    for p in args.captures:
        lines += p.read_text(encoding="utf-8", errors="replace").splitlines()
    rows, left = parse(lines)
    for line in report(rows, left):
        print(line)
    if not rows:
        print("no usable tts_first_audio row in the capture")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
