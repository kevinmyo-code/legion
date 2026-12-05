"""Which cloud voice model gets to first sound sooner, from a phone logcat capture.

Reads the phone's per-reply line (app/.../service/cascade/TtsFirstAudio.kt), every mark in ms from
the phone's end-of-turn decision:

    LIVE_LATENCY: tts_first_audio model=<id> fallback=<none|model_<why>|voice> text_ms=<n|none>
        sent_ms=<n|none> byte_ms=<n> played_ms=<n|none> voice_ms=<n|none> chars=<n>
        from_memory=<0|1> filler=<0|1>

and prints, per model: n, then median and p90 of `voice_ms` (the reply's first clip asked of the
voice to the answer's first audio in hand: the number the models are compared on) and of
`played_ms` (end of turn to the answer heard).

Rows left out, and counted as left out:
- fallback: `fallback` is not `none`. The model that spoke is Standard (or Puck) and the time may
  include the refused request first.
- from_memory: the clip was played from kept audio, no request made; its time says nothing of a
  model.
- filler: a filler or acknowledgement was playing or queued ahead of the answer, so its audio
  reached the player late.
- no_model_text: `text_ms=none` or `voice_ms=none` (a scripted line, or nothing asked).
- old_line: no `from_memory`/`filler` field (a build before they were logged): cannot be judged.
- not_cloud: `model=other`, a voice that is not one of the cloud models (the laptop voice).

The verdict needs at least 30 usable rows for each of exactly two models. The bar comes from the
capture itself: a bootstrap 95% interval on the difference of the two medians (resampled with a
fixed seed, so a rerun prints the same thing). An interval that touches zero is no clear difference.

    adb logcat -d -s LIVE_LATENCY > capture.log
    python tools/tts_first_audio_check.py capture.log [more.log ...]

Stdlib only. Exit 0 with a report, 1 when the capture holds no usable row.
"""

from __future__ import annotations

import argparse
import math
import random
import re
import statistics
import sys
from dataclasses import dataclass
from pathlib import Path

TAG = "tts_first_audio "
_FIELD = re.compile(r"(\w+)=(\S+)")
STANDARD = "gemini-3.8-flash-tts"
NOT_CLOUD = "other"
MIN_ROWS = 30
RESAMPLES = 2000
SEED = 20261204
LEVEL = 0.95


@dataclass(frozen=True)
class Row:
    model: str
    voice_ms: int
    played_ms: int | None


@dataclass
class Capture:
    rows: list[Row]
    left: dict[str, int]
    # Replies whose chosen model gave way to Standard (`fallback=model_<why>`), by why.
    model_fallbacks: dict[str, int]
    # Replies the lighter model spoke, but in the fallback voice only (`fallback=voice`).
    voice_fallbacks: int = 0


def _int(v: str | None) -> int | None:
    return int(v) if v is not None and re.fullmatch(r"-?\d+", v) else None


def _why_left(f: dict[str, str], voice: int | None) -> str:
    if f.get("model") == NOT_CLOUD:
        return "not_cloud"
    if f.get("fallback", "none") != "none":
        return "fallback"
    if "from_memory" not in f or "filler" not in f:
        return "old_line"
    if f["from_memory"] != "0":
        return "from_memory"
    if f["filler"] != "0":
        return "filler"
    if f.get("text_ms", "none") == "none" or voice is None:
        return "no_model_text"
    return ""


def parse(lines: list[str]) -> Capture:
    """The usable rows, how many were left out by reason, and the model fallbacks by reason."""
    cap = Capture([], {}, {})
    for line in lines:
        at = line.find(TAG)
        if at < 0:
            continue
        f = dict(_FIELD.findall(line[at:]))
        for part in f.get("fallback", "none").split("+"):
            if part.startswith("model_"):
                why = part.removeprefix("model_")
                cap.model_fallbacks[why] = cap.model_fallbacks.get(why, 0) + 1
        if f.get("fallback") == "voice" and f.get("model", STANDARD) != STANDARD:
            cap.voice_fallbacks += 1
        voice = _int(f.get("voice_ms"))
        why = _why_left(f, voice)
        if why:
            cap.left[why] = cap.left.get(why, 0) + 1
            continue
        cap.rows.append(Row(f.get("model", "?"), voice, _int(f.get("played_ms"))))
    return cap


def p90(values: list[int]) -> int:
    """Nearest-rank 90th percentile."""
    s = sorted(values)
    return s[max(0, math.ceil(0.9 * len(s)) - 1)]


def summary(values: list[int]) -> str:
    if not values:
        return "n=0"
    return f"n={len(values)} median={statistics.median(values):g} p90={p90(values)}"


def median_gap_interval(a: list[int], b: list[int]) -> tuple[float, float]:
    """Bootstrap interval (LEVEL) on median(a) minus median(b); input order does not matter."""
    rng = random.Random(SEED)
    sa, sb = sorted(a), sorted(b)
    def resampled_median(values: list[int]) -> float:
        return statistics.median(rng.choices(values, k=len(values)))

    gaps = sorted(resampled_median(sa) - resampled_median(sb) for _ in range(RESAMPLES))
    tail = (1 - LEVEL) / 2
    return gaps[int(tail * RESAMPLES)], gaps[min(RESAMPLES - 1, int((1 - tail) * RESAMPLES))]


def verdict(models: list[str], voice: dict[str, list[int]], cap: Capture) -> list[str]:
    """The comparison's closing lines: a winner only when the capture can carry one."""
    lighter_spoke = any(m != STANDARD for m in models)
    if not lighter_spoke and (cap.voice_fallbacks or cap.model_fallbacks):
        why = ", ".join(f"{k}={v}" for k, v in sorted(cap.model_fallbacks.items()))
        if not cap.voice_fallbacks:
            return [
                "the lighter model did not speak: every reply chosen for it fell back to Standard "
                f"({why}). No comparison."
            ]
        n_moved = sum(cap.model_fallbacks.values())
        moved = f"; {n_moved} fell back to Standard ({why})" if why else ""
        return [
            f"the lighter model gave no usable row: {cap.voice_fallbacks} replies it spoke were in "
            f"the fallback voice, left out{moved}. No comparison."
        ]
    if len(models) == 1:
        return [f"only {models[0]} in the capture: no comparison"]
    if len(models) > 2:
        named = ", ".join(models)
        return [f"{len(models)} models in the capture ({named}): no verdict; capture two at a time"]
    a, b = models
    short = [m for m in models if len(voice[m]) < MIN_ROWS]
    if short:
        have = ", ".join(f"{m}={len(voice[m])}" for m in models)
        return [f"too few rows to call: need {MIN_ROWS} usable per model, have {have}"]
    gap = statistics.median(voice[a]) - statistics.median(voice[b])
    lo, hi = median_gap_interval(voice[a], voice[b])
    if lo <= 0 <= hi:
        call = "no clear difference"
    else:
        call = f"{a if hi < 0 else b} is sooner"
    return [
        f"median voice_ms {a} minus {b}: {gap:g} ms, {LEVEL:.0%} interval {lo:g} to {hi:g} "
        f"(bootstrap, {RESAMPLES} resamples, seed {SEED}): {call}"
    ]


def report(cap: Capture) -> list[str]:
    out: list[str] = []
    models = sorted({r.model for r in cap.rows})
    voice: dict[str, list[int]] = {}
    for m in models:
        mine = [r for r in cap.rows if r.model == m]
        voice[m] = [r.voice_ms for r in mine]
        played = [r.played_ms for r in mine if r.played_ms is not None]
        flag = f"  (fewer than {MIN_ROWS}: too few to call)" if len(mine) < MIN_ROWS else ""
        out.append(f"{m}: voice_ms {summary(voice[m])}; played_ms {summary(played)}{flag}")
    if cap.left:
        out.append("left out: " + ", ".join(f"{k}={v}" for k, v in sorted(cap.left.items())))
    if models or cap.model_fallbacks or cap.voice_fallbacks:
        out += verdict(models, voice, cap)
    return out


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("captures", nargs="+", type=Path)
    args = ap.parse_args(argv)
    lines: list[str] = []
    for p in args.captures:
        lines += p.read_text(encoding="utf-8", errors="replace").splitlines()
    cap = parse(lines)
    for line in report(cap):
        print(line)
    if not cap.rows:
        print("no usable tts_first_audio row in the capture")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
