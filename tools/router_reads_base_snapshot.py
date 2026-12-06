"""Write the base's router-read picks for the generated grammar (ADR 0097).

    python tools/router_reads_base_snapshot.py            # base b5822c153
    python tools/router_reads_base_snapshot.py --base SHA

Run with the server's Python (`server/.venv`). It exports the base's `server/` with `git archive`
into a temporary folder, runs every row of `server/tests/router_reads_grammar.py` through that
tree's `router.decide` with wide reads off and on, and writes the rows the base read something for
to `server/tests/data/router_reads_base_picks.txt`. `tests/test_router_reads_no_widening.py` fails
on any row the head reads where the base did not. No database and no network: the router reads
its words, its specs and nothing else. Regenerate only when the grammar changes; the base is fixed.
"""

from __future__ import annotations

import argparse
import json
import os
import subprocess
import sys
import tarfile
import tempfile
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
SERVER = REPO / "server"
OUT = SERVER / "tests" / "data" / "router_reads_base_picks.txt"
BASE = "b5822c153"
# One letter for each different read: "." is none.
CODES = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789!$%&()*+-/:;<=>?@[]^_{|}~"
ROW_CHARS = 80
# What `legion.settings` requires to import; nothing here is read by the router.
SETTINGS_ENV = {
    "DJANGO_SETTINGS_MODULE": "legion.settings",
    "SECRET_KEY": "router-reads-snapshot",
    "DJANGO_DEBUG": "0",
    "ALLOWED_HOSTS": "localhost",
    "DATABASE_URL": "postgres://u:p@localhost/unused",
}

# Runs inside the exported base tree: argv = grammar folder, rows file, picks file.
RUNNER = """
import json, os, sys
sys.path.insert(0, os.getcwd())
sys.path.append(sys.argv[1])
import django
django.setup()
from agents.legion import router
import router_reads_grammar as grammar
rows = json.load(open(sys.argv[2], encoding="utf-8"))
out = []
for said, flags in rows:
    picks = []
    for wide in ("off", "on"):
        os.environ.pop("LEGION_MAIL", None)
        if wide == "on":
            os.environ["LEGION_AGENTS_WIDE_READS"] = "on"
        else:
            os.environ.pop("LEGION_AGENTS_WIDE_READS", None)
        picks.append(grammar.reads_of(router, said, flags))
    out.append(picks)
json.dump(out, open(sys.argv[3], "w", encoding="utf-8"))
"""


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--base", default=BASE)
    base = parser.parse_args().base
    # The grammar spells the head's own patterns (`router_reads_grammar.derived_rows`): its rows
    # are made here, in the head's tree, and only read in the base's.
    sys.path[:0] = [str(SERVER), str(SERVER / "tests")]
    for name, value in SETTINGS_ENV.items():
        os.environ.setdefault(name, value)
    os.environ.setdefault("MEDIA_ROOT", tempfile.gettempdir())
    import django

    django.setup()
    import router_reads_grammar as grammar

    rows = grammar.rows()
    with tempfile.TemporaryDirectory() as tmp:
        tree = Path(tmp) / "tree"
        tree.mkdir()
        archive = subprocess.run(
            ["git", "archive", base, "server"], cwd=REPO, check=True, capture_output=True
        ).stdout
        archive_path = Path(tmp) / "base.tar"
        archive_path.write_bytes(archive)
        with tarfile.open(archive_path) as tar:
            tar.extractall(tree, filter="data")
        rows_path, picks_path = Path(tmp) / "rows.json", Path(tmp) / "picks.json"
        rows_path.write_text(json.dumps(rows), encoding="utf-8")
        env = {**SETTINGS_ENV, "MEDIA_ROOT": tmp, **os.environ}
        env.pop("LEGION_AGENTS_WIDE_READS", None)
        subprocess.run(
            [sys.executable, "-c", RUNNER, str(SERVER / "tests"), str(rows_path), str(picks_path)],
            cwd=tree / "server",
            env=env,
            check=True,
        )
        picks = json.loads(picks_path.read_text(encoding="utf-8"))
    codes = {"none": "."}
    for pair in picks:
        for reads in pair:
            if reads not in codes:
                if len(codes) >= len(CODES):
                    raise SystemExit(f"more than {len(CODES)} different reads: widen CODES")
                codes[reads] = CODES[len(codes) - 1]
    packed = "".join(codes[off] + codes[on] for off, on in picks)
    lines = [
        f"# The base's router reads ({base}) for every row of tests/router_reads_grammar.py, in",
        "# its order: two letters a row, the reads with wide reads off then on, by the table",
        "# below.",
        "# Written by tools/router_reads_base_snapshot.py; do not hand-edit.",
        f"# base: {base}",
        f"# grammar: {grammar.digest(rows)} ({len(rows)} rows)",
        *(f"# code {code} = {reads}" for reads, code in codes.items()),
        *(packed[i : i + ROW_CHARS] for i in range(0, len(packed), ROW_CHARS)),
    ]
    OUT.write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")
    read = sum(1 for off, on in picks if (off, on) != ("none", "none"))
    print(f"{len(rows)} rows, {read} read by the base: {OUT.relative_to(REPO)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
