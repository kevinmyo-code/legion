"""One source for the test counts the docs state (QA sweep 2026-12-01, #531).

`tools/test_counts.json` holds the numbers read from the newest CI run's JUnit XML
(`ci.sh totals <run-id>`). This rewrites the rows that state them, in README.md and
docs/working-with-agents.md, and `--check` fails on drift.

    python tools/test_counts.py            # rewrite the rows
    python tools/test_counts.py --check    # report drift, exit 1
    python tools/test_counts.py --page     # the floored figures for the recruiter page's content

To record a new run, edit tools/test_counts.json from `ci.sh totals`, then run this. The recruiter
page's own figure lives in the private content folder (never in git): `--page` prints what to
put there ("9,100+": a floor, so a count that grows stays true).
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCE = Path("tools") / "test_counts.json"
ROWS = {"android": "Android unit tests", "server": "Server tests"}


def fmt(n: int) -> str:
    return f"{n:,}"


def page_figure(n: int) -> str:
    """The count floored to the hundred, for a "N+" claim that stays true as the count grows."""
    return f"{fmt(n // 100 * 100)}+"


def _readme_status(kind: str, c: dict) -> str:
    when = f"{c['date']}, CI run {c['run']}"
    if kind == "android":
        return f"{fmt(c['tests'])} tests, {c['failures']} failures, {c['skipped']} skipped ({when})"
    passed = c["tests"] - c["skipped"] - c["failures"]
    return (
        f"{fmt(passed)} passed, {c['skipped']} skipped, {c['failures']} failures, "
        f"against real Postgres ({when})"
    )


def _guide_cells(kind: str, c: dict) -> str:
    when = f"README status table, {c['date']}"
    if kind == "android":
        return f"{fmt(c['tests'])}, {c['failures']} failures | {when}"
    passed = c["tests"] - c["skipped"] - c["failures"]
    return (
        f"{fmt(passed)} passed, {c['skipped']} skipped, against real Postgres | {when}"
    )


def _rewrite(text: str, label: str, new_tail: str) -> tuple[str, bool]:
    """Replace the row `| label | ...` with `| label | new_tail |`; (text, found)."""
    pattern = re.compile(rf"^\| {re.escape(label)} \|.*$", re.MULTILINE)
    return pattern.subn(lambda _m: f"| {label} | {new_tail} |", text, count=1)[0], bool(
        pattern.search(text)
    )


def sync(root: Path, write: bool) -> list[str]:
    """Drift between the source and the rows that state it, one line each; with `write`, fix them
    (and return what was fixed)."""
    counts = json.loads((root / SOURCE).read_text(encoding="utf-8"))
    drift = []
    for rel, tail in (
        ("README.md", _readme_status),
        ("docs/working-with-agents.md", _guide_cells),
    ):
        path = root / rel
        original = text = path.read_text(encoding="utf-8")
        for kind, label in ROWS.items():
            before = text
            text, found = _rewrite(text, label, tail(kind, counts[kind]))
            if not found:
                drift.append(f"{rel}: no '{label}' row")
            elif text != before:
                drift.append(
                    f"{rel}: the '{label}' row differs from {SOURCE.as_posix()}"
                )
        if write and text != original:
            path.write_text(text, encoding="utf-8")
    return drift


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--check", action="store_true")
    parser.add_argument("--page", action="store_true")
    args = parser.parse_args()
    counts = json.loads((ROOT / SOURCE).read_text(encoding="utf-8"))
    if args.page:
        for kind in ROWS:
            print(f"{kind}: {page_figure(counts[kind]['tests'])}")
        return 0
    drift = sync(ROOT, write=not args.check)
    for line in drift:
        print(("fixed: " if not args.check else "drift: ") + line)
    return 1 if args.check and drift else 0


if __name__ == "__main__":
    sys.exit(main())
