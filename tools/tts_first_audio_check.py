"""Which cloud voice model gets to first sound sooner, from a phone logcat capture.

Reads the phone's per-reply line (app/.../service/cascade/TtsFirstAudio.kt), every mark in ms from
the phone's end-of-turn decision:

    LIVE_LATENCY: tts_first_audio model=<id> fallback=<none|model_<why>|voice> text_ms=<n|none>
        sent_ms=<n|none> byte_ms=<n> played_ms=<n|none> voice_ms=<n|none> chars=<n>
        from_memory=<0|1> filler=<0|1>

and prints, per model: n, then median and p90 of `voice_ms` (the reply's first clip asked of the
voice to the answer's first audio in hand: the number the models are compared on) and of
`played_ms` (end of turn to the answer heard).

Rows left out, and counted as left out per model (the model that spoke):
- model_fallback: `fallback=model_<why>`. The model chosen gave way to Standard, which spoke, and
  the time may include the refused request first.
- voice_fallback: `fallback=voice`. The model spoke in Puck, not his voice.
- from_memory: the clip was played from kept audio, no request made; its time says nothing of a
  model.
- filler: a filler or acknowledgement was playing or queued ahead of the answer, so its audio
  reached the player late.
- no_model_text: `text_ms=none` or `voice_ms=none` (a scripted line, or nothing asked).
- old_line: no `from_memory`/`filler` field (a build before they were logged): cannot be judged.
- not_cloud: `model=other`, a voice that is not one of the cloud models (the laptop voice).

A model with lines in the capture but no usable row is named, with why: no comparison.
The verdict needs at least 30 usable rows for each of exactly two models. The bar comes from the
capture itself: a bootstrap 95% interval on the difference of the two medians (resampled with a
fixed seed, so a rerun prints the same thing). An interval that touches zero is no clear difference.

    adb logcat -d -v threadtime -s LIVE_LATENCY > capture.log
    adb logcat -c
    python tools/tts_first_audio_check.py capture.log [more.log ...]

`adb logcat -d` leaves the log as it was, so clear it after each dump: the next dump would hold
this one's rows again. The checker drops exact duplicate lines (within a file and across files,
each stamped to the millisecond with its process and thread) and prints how many it dropped.

That stamp is what tells two real rows apart, so a row with no `-v threadtime` stamp
(`MM-DD HH:MM:SS.mmm pid tid`, as `-v brief` or `-v tag` write it) is refused, never counted. A
capture is read as UTF-8 (a byte-order mark is fine); a UTF-16 one (what PowerShell 5.1's `>`
writes) is refused with a message saying to save it as UTF-8.

Stdlib only. Exit 0 with a report, 1 when the capture holds no usable row or is refused.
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
# `adb logcat -v threadtime`: date, time to the millisecond, pid, tid.
_STAMP = re.compile(r"^\d\d-\d\d \d\d:\d\d:\d\d\.\d{3}\s+\d+\s+\d+\s")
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
    # Rows left out, by the model that spoke, then by why.
    left: dict[str, dict[str, int]]
    # Replies whose chosen model gave way to Standard (`fallback=model_<why>`), by why.
    model_fallbacks: dict[str, int]


# What each reason for leaving a row out says about a model with no usable row.
LEFT_WORDS = {
    "model_fallback": "fell back to Standard",
    "voice_fallback": "fell back to the Puck voice",
    "from_memory": "played from memory",
    "filler": "had a filler ahead",
    "no_model_text": "had no model text",
    "old_line": "came from a build that did not log from_memory and filler",
}


def _int(v: str | None) -> int | None:
    return int(v) if v is not None and re.fullmatch(r"-?\d+", v) else None


def _why_left(f: dict[str, str], voice: int | None) -> str:
    if f.get("model") == NOT_CLOUD:
        return "not_cloud"
    fallback = f.get("fallback", "none")
    if fallback != "none":
        return "model_fallback" if "model_" in fallback else "voice_fallback"
    if "from_memory" not in f or "filler" not in f:
        return "old_line"
    if f["from_memory"] != "0":
        return "from_memory"
    if f["filler"] != "0":
        return "filler"
    if f.get("text_ms", "none") == "none" or voice is None:
        return "no_model_text"
    return ""


def distinct(lines: list[str]) -> tuple[list[str], int]:
    """The `tts_first_audio` lines, each once, and how many exact repeats were dropped."""
    kept: dict[str, None] = {}
    repeats = 0
    for line in lines:
        line = line.rstrip()
        if TAG not in line:
            continue
        repeats += line in kept
        kept[line] = None
    return list(kept), repeats


def parse(lines: list[str]) -> Capture:
    """The usable rows, the rows left out per model by reason, and the model fallbacks by reason."""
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
        model = f.get("model", "?")
        voice = _int(f.get("voice_ms"))
        why = _why_left(f, voice)
        if why:
            mine = cap.left.setdefault(model, {})
            mine[why] = mine.get(why, 0) + 1
            continue
        cap.rows.append(Row(model, voice, _int(f.get("played_ms"))))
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


def unusable(models: list[str], cap: Capture) -> list[str]:
    """Each model that spoke in the capture but gave no usable row, and why."""
    out = []
    for m, left in sorted(cap.left.items()):
        # A Standard row standing in for the chosen model is not Standard in the capture.
        own = {k: v for k, v in left.items() if k not in ("model_fallback", "not_cloud")}
        if m in models or not own:
            continue
        why = ", ".join(f"{v} {LEFT_WORDS[k]}" for k, v in sorted(own.items()))
        if m != STANDARD and cap.model_fallbacks:
            why += f"; {sum(cap.model_fallbacks.values())} more chosen for it fell back to Standard"
        out.append(f"{m} was in the capture but gave no usable row ({why}). No comparison.")
    return out


def verdict(models: list[str], voice: dict[str, list[int]], cap: Capture) -> list[str]:
    """The comparison's closing lines: a winner only when the capture can carry one."""
    silent = unusable(models, cap)
    if silent:
        return silent
    lighter_spoke = any(m != STANDARD for m in models)
    if not lighter_spoke and cap.model_fallbacks:
        why = ", ".join(f"{k}={v}" for k, v in sorted(cap.model_fallbacks.items()))
        return [
            "the lighter model did not speak: every reply chosen for it fell back to Standard "
            f"({why}). No comparison."
        ]
    if not models:
        return []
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
    for m, left in sorted(cap.left.items()):
        out.append(f"left out, {m}: " + ", ".join(f"{k}={v}" for k, v in sorted(left.items())))
    if models or cap.left:
        out += verdict(models, voice, cap)
    return out


def read_capture(path: Path, into: list[str]) -> str | None:
    """Adds [path]'s lines to [into]; or why it is refused (UTF-16, or a row with no stamp)."""
    raw = path.read_bytes()
    if raw[:2] in (b"\xff\xfe", b"\xfe\xff") or raw[1:2] == b"\x00":
        return (f"{path}: this file is UTF-16 (PowerShell 5.1's `>` writes that). "
                "Save it as UTF-8 and run again: `adb logcat -d -v threadtime -s LIVE_LATENCY "
                "| Out-File -Encoding utf8 capture.log`.")
    lines = raw.decode("utf-8-sig", errors="replace").splitlines()
    for n, line in enumerate(lines, 1):
        if TAG in line and not _STAMP.match(line):
            return (f"{path}: line {n} is a tts_first_audio row with no threadtime stamp "
                    "(MM-DD HH:MM:SS.mmm pid tid), so two real rows could not be told apart. "
                    "Dump with `adb logcat -d -v threadtime -s LIVE_LATENCY`.")
    into += lines
    return None


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("captures", nargs="+", type=Path)
    args = ap.parse_args(argv)
    lines: list[str] = []
    for p in args.captures:
        refused = read_capture(p, lines)
        if refused:
            print(refused)
            return 1
    lines, repeats = distinct(lines)
    if repeats:
        print(f"dropped {repeats} duplicate lines: the same row read twice "
              "(clear the log after each dump)")
    cap = parse(lines)
    for line in report(cap):
        print(line)
    if not cap.rows:
        print("no usable tts_first_audio row in the capture")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
