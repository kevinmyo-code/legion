"""How the cloud voice's fillers sounded over a run of turns (#521 T1), from a logcat capture.

Reads the phone's LIVE_LATENCY timing lines and LIVE_AUDIT filler lines, numbers and names from the
first, the words from the second:

    backchannel at_ms=<n> clip_ms=<n> word=<i> ...       the acknowledgement (LIVE_LATENCY)
    filler kind=task at_ms=<n> <tool fields> line_key=<key|generic> at=<start|late>
        duplex=.. fallback=<0|1>
    filler kind=wait at_ms=<n> idx=<i> answer_asked=<0|1> <tool fields>
    gap_max_ms=<n> gap_after=<..> fillers=<..> answer_ms=<n> first_sound_ms=<n>
        tts_first_ms=<n|none> first_sentence_at_ms=<n|none> answer_audio_at_ms=<n>
        <tool fields>                                                    one per answered turn
    filler kind=<backchannel|task|wait> text="<the line>"                (LIVE_AUDIT)

<tool fields> is `tool_known_at_ms=<n|none> tool=<name|none> tool_kind=<..> key=<..>`: the turn's
first tool (`TurnFacts.kt`). Every `_ms` is from the phone's end-of-turn decision.

A turn ends at its gap line. A turn that never got answer audio has no gap line, so a new
acknowledgement (or its skip) closes the open turn as unanswered instead.

What it prints:
- fillers per turn by kind (ack, task, wait);
- p10/p25/p50/p75/p90 of end of turn to the answer's first audio, split by tool and no tool, and of
  end of turn to its first text;
- when each kind of filler starts, and the longest silence before the answer (by what preceded it);
- each line's repeat rate: how often it was said when the same words were heard in the 5 turns
  before;
- the generic task-line share: task lines whose tool has no lines of its own (`line_key=generic`),
  and apart from it the fallback share (its own line was not in memory, so a generic one stood in).

    adb logcat -v threadtime -s LIVE_AUDIT LIVE_LATENCY > live.txt
    python tools/filler_report.py live.txt
    python tools/filler_report.py live.txt --json

Stdlib only.
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from collections import Counter
from dataclasses import dataclass, field

REPEAT_WINDOW = 5
PERCENTILES = (10, 25, 50, 75, 90)
KINDS = ("ack", "task", "wait")

_TAGGED = re.compile(r"\b(LIVE_LATENCY|LIVE_AUDIT)\s*:\s?(.*)$")
_FIELD = re.compile(r"(\w+)=(\"(?:[^\"\\]|\\.)*\"|\S+)")


def fields(body: str) -> dict[str, str]:
    """`key=value` pairs of one line; a quoted value unquoted (LiveAudit.quote's escapes undone)."""
    out = {}
    for key, value in _FIELD.findall(body):
        if value.startswith('"'):
            value = json.loads(value) if _json_ok(value) else value[1:-1]
        out[key] = value
    return out


def _json_ok(value: str) -> bool:
    try:
        json.loads(value)
        return True
    except ValueError:
        return False


def number(value: str | None) -> int | None:
    """An `_ms` value, or None for `none`, `-1` or a missing field."""
    if value is None or value in ("none", "-1"):
        return None
    try:
        return int(value)
    except ValueError:
        return None


@dataclass
class Turn:
    fillers: list[dict] = field(default_factory=list)
    words: list[tuple[str, str]] = field(default_factory=list)
    gap: dict[str, str] | None = None
    started: bool = False

    @property
    def answered(self) -> bool:
        return self.gap is not None

    @property
    def tool(self) -> str | None:
        """The turn's first tool, from its gap line or else its filler lines."""
        for f in [self.gap or {}, *self.fillers]:
            name = f.get("tool")
            if name and name != "none":
                return name
        return None

    def count(self, kind: str) -> int:
        return sum(1 for f in self.fillers if f["kind"] == kind)


def parse(lines) -> list[Turn]:
    """The capture's turns, in order."""
    turns: list[Turn] = []
    cur = Turn()

    def close():
        nonlocal cur
        if cur.started or cur.fillers or cur.words or cur.gap:
            turns.append(cur)
        cur = Turn()

    for raw in lines:
        m = _TAGGED.search(raw.rstrip("\r\n"))
        if not m:
            continue
        tag, body = m.groups()
        if tag == "LIVE_AUDIT":
            if body.startswith("filler "):
                f = fields(body)
                cur.words.append((f.get("kind", ""), f.get("text", "")))
            continue
        if body.startswith("backchannel ") or body.startswith("backchannel_skip "):
            if cur.started:
                close()
            cur.started = True
            if body.startswith("backchannel "):
                cur.fillers.append({"kind": "ack", **fields(body)})
        elif body.startswith("filler kind="):
            f = fields(body)
            cur.fillers.append(f)
        elif body.startswith("gap_max_ms="):
            cur.gap = fields(body)
            close()
    close()
    return turns


def percentiles(values: list[int]) -> dict[str, float] | None:
    """p10..p90, linear between ranks; None for no values."""
    if not values:
        return None
    xs = sorted(values)
    out = {}
    for p in PERCENTILES:
        at = (len(xs) - 1) * p / 100
        lo = int(at)
        hi = min(lo + 1, len(xs) - 1)
        out[f"p{p}"] = round(xs[lo] + (xs[hi] - xs[lo]) * (at - lo), 1)
    return out


def repeats(turns: list[Turn], window: int = REPEAT_WINDOW) -> dict[str, dict]:
    """Per line: times said, and times the same words were heard in the `window` turns before."""
    out: dict[str, dict] = {}
    for i, turn in enumerate(turns):
        before = {text for t in turns[max(0, i - window):i] for _k, text in t.words}
        for kind, text in turn.words:
            row = out.setdefault(text, {"kind": kind, "said": 0, "repeats": 0})
            row["said"] += 1
            if text in before:
                row["repeats"] += 1
    for row in out.values():
        row["rate"] = round(row["repeats"] / row["said"], 3)
    return out


def report(turns: list[Turn]) -> dict:
    answered = [t for t in turns if t.answered]
    per_kind = {
        k: {
            "total": sum(t.count(k) for t in turns),
            "per_turn": dict(Counter(t.count(k) for t in turns)),
        }
        for k in KINDS
    }

    def answer_ms(t: Turn) -> int | None:
        audio = number(t.gap.get("answer_audio_at_ms"))
        return audio if audio is not None else number(t.gap.get("answer_ms"))

    with_tool = [answer_ms(t) for t in answered if t.tool]
    no_tool = [answer_ms(t) for t in answered if not t.tool]
    first_text = [number(t.gap.get("first_sentence_at_ms")) for t in answered]
    starts = {
        k: [number(f.get("at_ms")) for t in turns for f in t.fillers if f["kind"] == k]
        for k in KINDS
    }
    gaps: dict[str, list[int]] = {}
    for t in answered:
        g = number(t.gap.get("gap_max_ms"))
        if g is not None:
            gaps.setdefault(t.gap.get("gap_after", "?"), []).append(g)
    tasks = [f for t in turns for f in t.fillers if f["kind"] == "task"]
    said = repeats(turns)
    total_said = sum(r["said"] for r in said.values())
    return {
        "turns": len(turns),
        "answered": len(answered),
        "fillers": per_kind,
        "answer_audio_ms": {
            "tool": percentiles([v for v in with_tool if v is not None]),
            "no_tool": percentiles([v for v in no_tool if v is not None]),
        },
        "first_text_ms": percentiles([v for v in first_text if v is not None]),
        "filler_start_ms": {
            k: percentiles([v for v in vs if v is not None]) for k, vs in starts.items()
        },
        "gap_max_ms": {
            "all": percentiles([v for vs in gaps.values() for v in vs]),
            **{after: percentiles(vs) for after, vs in sorted(gaps.items())},
        },
        "repeats": said,
        "repeat_rate": (
            round(sum(r["repeats"] for r in said.values()) / total_said, 3) if total_said else None
        ),
        "task_lines": len(tasks),
        "generic_task_share": _share(tasks, lambda f: f.get("line_key") == "generic"),
        "fallback_task_share": _share(tasks, lambda f: f.get("fallback") == "1"),
    }


def _share(rows: list[dict], pred) -> float | None:
    return round(sum(1 for r in rows if pred(r)) / len(rows), 3) if rows else None


def _pct(p: dict | None) -> str:
    return " ".join(f"{k}={v:g}" for k, v in p.items()) if p else "no data"


def render(r: dict) -> str:
    out = [f"turns {r['turns']} (answered {r['answered']})", "", "fillers per turn"]
    for kind, row in r["fillers"].items():
        spread = ", ".join(f"{n}: {c}" for n, c in sorted(row["per_turn"].items()))
        out.append(f"  {kind:<5} total {row['total']:<4} turns by count  {spread}")
    out += ["", "end of turn to the answer's first audio (ms)"]
    out.append(f"  tool     {_pct(r['answer_audio_ms']['tool'])}")
    out.append(f"  no tool  {_pct(r['answer_audio_ms']['no_tool'])}")
    out.append(f"end of turn to the answer's first text (ms)  {_pct(r['first_text_ms'])}")
    out += ["", "filler start (ms from end of turn)"]
    for kind, p in r["filler_start_ms"].items():
        out.append(f"  {kind:<5} {_pct(p)}")
    out += ["", "longest silence before the answer (ms), by what came before it"]
    for after, p in r["gap_max_ms"].items():
        out.append(f"  {after:<12} {_pct(p)}")
    out += ["", f"repeats within {REPEAT_WINDOW} turns (overall rate {r['repeat_rate']})"]
    for text, row in sorted(r["repeats"].items(), key=lambda kv: (-kv[1]["rate"], -kv[1]["said"])):
        out.append(f"  {row['rate']:<6} {row['repeats']}/{row['said']:<4} {row['kind']:<12} {text}")
    out += [
        "",
        f"task lines {r['task_lines']}: generic share {r['generic_task_share']} "
        f"(no lines of its own), fallback share {r['fallback_task_share']} "
        "(own line not in memory)",
    ]
    return "\n".join(out)


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("capture", help="logcat text (LIVE_LATENCY and LIVE_AUDIT lines)")
    ap.add_argument("--json", action="store_true", help="print the figures as JSON")
    args = ap.parse_args(argv)
    with open(args.capture, encoding="utf-8", errors="replace") as fh:
        r = report(parse(fh))
    print(json.dumps(r, indent=2) if args.json else render(r))
    return 0


if __name__ == "__main__":
    sys.exit(main())
