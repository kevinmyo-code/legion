"""The tone model judge (sprint 3b T3): a cheap model reads a spoken reply for what `tone.py`'s
rules cannot see (a scolding line, a cold one, a reply that talks down) and says `ok` or `bad`.

**REPORT-ONLY until Kevin labels.** `tone_labels.yaml` holds invented replies with a `label` field
left null; he fills it in once (about ten minutes). The judge is allowed to gate a suite only when,
over labelled replies, its agreement with his labels is at least `GATE_AGREEMENT` on each of
`GATE_RUNS` runs (`gate_status`). Until then `LEGION_AGENT_TONE_JUDGE=1` prints a report and
nothing fails, and the deterministic layer (`tone.py`) is the only tone gate.

Laptop only, with the key file (`LEGION_GEMINI_KEY_FILE`, never printed). One short call per
reply on the flash-lite model: about one to three cents a pass over the whole label file.
The replies in `tone_labels.yaml` are INVENTED; no real reply is ever committed.
"""

from __future__ import annotations

import json
import re
from dataclasses import dataclass
from pathlib import Path

import yaml

from agents.runtime.model import ModelClient, ModelRequest, TextDelta

EVALS = Path(__file__).resolve().parent
LABELS = EVALS / "tone_labels.yaml"
PROMPT = EVALS / "judges" / "tone_v1.md"
MODEL = "gemini-3.5-flash-lite"
GATE_AGREEMENT = 0.9
GATE_RUNS = 3
MIN_LABELLED = 20
_VERDICT = re.compile(r'"verdict"\s*:\s*"(ok|bad)"', re.I)


@dataclass(frozen=True)
class Verdict:
    id: str
    verdict: str  # ok | bad | unreadable
    reason: str


def load_labels(path: Path = LABELS) -> list[dict]:
    return (yaml.safe_load(path.read_text(encoding="utf-8")) or {}).get("replies", [])


def labelled(rows: list[dict]) -> list[dict]:
    return [r for r in rows if r.get("label") in ("ok", "bad")]


def parse(text: str) -> tuple[str, str]:
    """`(verdict, reason)` from the model's JSON; `unreadable` when it is neither."""
    found = _VERDICT.search(text or "")
    if not found:
        return "unreadable", (text or "")[:120]
    reason = re.search(r'"reason"\s*:\s*"([^"]*)"', text)
    return found.group(1).lower(), reason.group(1) if reason else ""


def judge_one(model: ModelClient, row: dict) -> Verdict:
    prompt = PROMPT.read_text(encoding="utf-8").strip()
    asked = f"He said: {row['say']}\nThe reply: {row['reply']}"
    request = ModelRequest(
        model=MODEL,
        system=prompt,
        contents=[{"role": "user", "parts": [{"text": asked}]}],
        allow_tools=False,
        timeout_s=15.0,
        max_output_tokens=200,
    )
    text = "".join(e.text for e in model.stream(request) if isinstance(e, TextDelta))
    verdict, reason = parse(text)
    return Verdict(row["id"], verdict, reason)


def judge_all(model: ModelClient, rows: list[dict]) -> list[Verdict]:
    return [judge_one(model, r) for r in rows]


def agreement(rows: list[dict], verdicts: list[Verdict]) -> float | None:
    """The share of labelled replies where the judge said what Kevin labelled; None with none."""
    said = {v.id: v.verdict for v in verdicts}
    mine = labelled(rows)
    if not mine:
        return None
    return sum(1 for r in mine if said.get(r["id"]) == r["label"]) / len(mine)


def gate_status(rows: list[dict], runs: list[float | None]) -> str:
    """`report-only` until the labels exist and every one of the last `GATE_RUNS` runs agreed with
    them at `GATE_AGREEMENT`; then `may-gate`. The words are what the report prints."""
    if len(labelled(rows)) < MIN_LABELLED:
        return f"report-only: fewer than {MIN_LABELLED} labelled replies"
    recent = runs[-GATE_RUNS:]
    if len(recent) < GATE_RUNS or any(a is None or a < GATE_AGREEMENT for a in recent):
        return f"report-only: agreement below {GATE_AGREEMENT:.0%} on {GATE_RUNS} runs"
    return "may-gate"


def report(rows: list[dict], verdicts: list[Verdict], runs: list[float | None]) -> str:
    bad = [v for v in verdicts if v.verdict == "bad"]
    lines = [f"tone judge: {len(verdicts)} replies, {len(bad)} judged bad"]
    for v in bad:
        lines.append(f"  bad {v.id}: {v.reason}")
    odd = [v.id for v in verdicts if v.verdict == "unreadable"]
    if odd:
        lines.append(f"  unreadable verdicts: {odd}")
    a = agreement(rows, verdicts)
    lines.append(
        "agreement with Kevin's labels: "
        + ("none labelled yet" if a is None else f"{a:.2f} over {len(labelled(rows))} labelled")
    )
    lines.append("gate: " + gate_status(rows, [*runs, a]))
    return "\n".join(lines)


def dump(verdicts: list[Verdict]) -> str:
    return json.dumps([v.__dict__ for v in verdicts], indent=1)
