r"""Why a phone voice eval case failed its first try (gates.yml, fail_twice).

Reads only; decides nothing.

    python gate_first_try.py print VOICE_JSON CASE_ID   the first try's failure, for the log
    python gate_first_try.py json RAW_DIR OUT_JSON       every first-try failure, for the artifact

VOICE_JSON is the first run's scorecard (`voice_eval.py --json`). RAW_DIR is gates.yml's gate-raw
folder: voice.json, cases.txt, retried-pass.txt and one retry-<id>.txt per retried case. A
first-try failure is the same predicate the gate retries on: a row that did not pass and is neither
a known limit nor proves nothing, or a requested id with no row. Text is bounded and anything
shaped like the patterns scrub_gate_out.sh refuses is replaced. gates.yml still scrubs this file
alone before the real scrub and drops it on a hit, so a reason can never cost the scorecard its
upload.
Stdlib only. Tests: python -m pytest tools/tests/test_gate_first_try.py
"""

from __future__ import annotations

import json
import os
import re
import sys

# scrub_gate_out.sh's grep -E pattern, matched here on the raw text before it is written.
KEY_LIKE = re.compile(
    r"AIza[0-9A-Za-z_-]{20,}|[Bb]earer [A-Za-z0-9._-]{10,}|[Aa]uthorization:|x-goog-api-key"
    r"|(api[_-]?key|token|secret)[\"']?\s*[:=]\s*[\"']?[A-Za-z0-9._-]{16,}"
    r"|-----BEGIN [A-Z ]*PRIVATE KEY"
)
CONTROL = re.compile(r"[\x00-\x1f\x7f]")
MAX_FAILURES, MAX_FAILURE = 8, 240
MAX_SAID, MAX_TOOLS, MAX_NOTES, MAX_NOTE, MAX_TIMINGS = 400, 160, 4, 160, 12
MAX_TURNS, MAX_HEARD = 6, 160


def clean(text, limit: int) -> str:
    """One line (control characters to spaces, so JSON escapes none and grep sees what was
    checked), key-like text replaced, then cut to `limit` characters. The cut mark starts with a
    space, outside every pattern's character class, so a cut cannot make a new match."""
    s = KEY_LIKE.sub("[redacted]", " ".join(CONTROL.sub(" ", str(text or "")).split()))
    return s if len(s) <= limit else s[: limit - 6] + " [cut]"


def failed_first(rows: list[dict], requested: list[str]) -> list[str]:
    """The ids the gate retries, in its own order: failed rows, then requested ids with no row."""
    ran = {r["id"] for r in rows}
    bad = [
        r["id"] for r in rows if not r["pass"] and not r["known_limit"] and not r["proves_nothing"]
    ]
    return bad + [c for c in requested if c and c not in ran]


def first_try(rows: list[dict], case_id: str) -> dict:
    """The first try of one case: what the checks said, what was heard, the tools, how long."""
    row = next((r for r in rows if r["id"] == case_id), None)
    if row is None:
        return {
            "id": case_id,
            "ran": False,
            "failures": [
                "no row in the first run's scorecard: the case did not run or did not finish"
            ],
        }
    timings = {k: v for k, v in sorted((row.get("timings") or {}).items()) if isinstance(v, int)}
    return {
        "id": case_id,
        "ran": True,
        "failures": [clean(f, MAX_FAILURE) for f in (row.get("failures") or [])[:MAX_FAILURES]]
        or ["failed with no failure line"],
        "more_failures": max(0, len(row.get("failures") or []) - MAX_FAILURES),
        "said": clean(row.get("answer"), MAX_SAID),
        "tools": clean(row.get("tools"), MAX_TOOLS),
        "turn_ms": clean(row.get("ms"), 40),
        "timings": dict(list(timings.items())[:MAX_TIMINGS]),
        "notes": [clean(n, MAX_NOTE) for n in (row.get("notes") or [])[:MAX_NOTES]],
        # Absent from a scorecard written before voice_eval.py kept them (an older sha under test).
        "heard": [clean(h, MAX_HEARD) for h in (row.get("heard") or [])[:MAX_TURNS]],
        "missed": [clean(m, MAX_NOTE) for m in (row.get("missed") or [])[:MAX_TURNS]],
        "voiced_ms": [v for v in (row.get("voiced_ms") or [])[:MAX_TURNS] if isinstance(v, int)],
    }


def lines(ft: dict) -> list[str]:
    if not ft["ran"]:
        return [f"first try of {ft['id']}: {ft['failures'][0]}"]
    out = [f"first try of {ft['id']} failed:"]
    out += [f"  x {f}" for f in ft["failures"]]
    if ft["more_failures"]:
        out.append(f"  x ... and {ft['more_failures']} more")
    for i, h in enumerate(ft["heard"]):
        miss = ft["missed"][i] if i < len(ft["missed"]) else ""
        out.append(
            f"  heard {i + 1}: {h or '(nothing)'}"
            + (f"  (dropped as a miss: {miss})" if miss else "")
        )
    out.append(f"  said: {ft['said'] or '(nothing)'}")
    out.append(
        f"  tools: {ft['tools']}  turn ms: {ft['turn_ms']}"
        + (f"  voiced ms: {'/'.join(str(v) for v in ft['voiced_ms'])}" if ft["voiced_ms"] else "")
    )
    if ft["timings"]:
        out.append("  open: " + " ".join(f"{k}={v}" for k, v in ft["timings"].items()))
    out += [f"  ~ {n}" for n in ft["notes"]]
    return out


def _read(path: str) -> str:
    with open(path, encoding="utf-8") as f:
        return f.read()


def report(raw: str) -> dict:
    rows = json.loads(_read(os.path.join(raw, "voice.json"))).get("cases", [])
    requested = _read(os.path.join(raw, "cases.txt")).strip().split(",")
    passed = set()
    if os.path.exists(os.path.join(raw, "retried-pass.txt")):
        passed = set(_read(os.path.join(raw, "retried-pass.txt")).split())
    out = []
    for cid in failed_first(rows, requested):
        retried = os.path.exists(os.path.join(raw, f"retry-{cid}.txt"))
        retry = "passed" if cid in passed else "failed again" if retried else "not retried"
        out.append({"retry": retry, **first_try(rows, cid)})
    return {"first_try_failed": out}


def main(argv: list[str]) -> int:
    if len(argv) == 3 and argv[0] == "print":
        rows = json.loads(_read(argv[1])).get("cases", [])
        print("\n".join(lines(first_try(rows, argv[2]))))
        return 0
    if len(argv) == 3 and argv[0] == "json":
        with open(argv[2], "w", encoding="utf-8") as f:
            json.dump(report(argv[1]), f, indent=1, ensure_ascii=False)
        return 0
    print(__doc__, file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
