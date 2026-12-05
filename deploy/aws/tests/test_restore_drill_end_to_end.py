"""The drill, end to end on a synthetic dump: a real cluster, real pg_dump, real age, no AWS.

aws.yml sets LEGION_REQUIRE_PG=1 and points LEGION_PG_BIN_DIR at the runner's PostgreSQL, so there
this can only pass or fail. Elsewhere it runs when the tools are present and skips otherwise.
"""

from __future__ import annotations

import os
import shutil
import subprocess
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import restore_drill  # noqa: E402

SOURCE_PORT = "55433"
TOOLS = ("initdb", "pg_ctl", "pg_dump", "pg_restore", "psql")


def _have_tools() -> bool:
    try:
        for name in TOOLS:
            restore_drill.tool(name)
    except restore_drill.DrillFailed:
        return False
    return bool(shutil.which("age") and shutil.which("age-keygen"))


pytestmark = pytest.mark.skipif(
    not (os.environ.get("LEGION_REQUIRE_PG") or _have_tools()),
    reason="PostgreSQL binaries or age not installed",
)

SCHEMA = """
create schema private;
create table public.households (id bigint primary key, name text not null);
create table public.events (
  id bigint primary key,
  household_id bigint not null references public.households(id),
  title text not null
);
create table private.notes (
  id bigint primary key,
  event_id bigint references public.events(id)
);
insert into public.households values (1, 'one'), (2, 'two');
insert into public.events select g, 1 + g % 2, 'event ' || g from generate_series(1, 50) g;
insert into private.notes select g, g from generate_series(1, 10) g;
"""


def _sh(*args: str) -> str:
    return subprocess.run(args, check=True, capture_output=True, text=True).stdout


@pytest.fixture
def sealed_copy(tmp_path):
    """A pg_dump -Fc of a small source cluster, age-encrypted, and the key that opens it."""
    cluster = tmp_path / "source"
    tool = restore_drill.tool
    restore_drill.start_cluster(cluster, SOURCE_PORT)
    conn = ["-h", "localhost", "-p", SOURCE_PORT, "-U", "postgres", "-d", "postgres"]
    try:
        _sh(tool("psql"), *conn, "-v", "ON_ERROR_STOP=1", "-c", SCHEMA)
        dump = tmp_path / "legion-2026-12-01.dump"
        schemas = ["--schema=public", "--schema=private"]
        _sh(tool("pg_dump"), *conn, "--format=custom", *schemas, f"--file={dump}")
    finally:
        restore_drill.stop_cluster(cluster)
    identity = tmp_path / "household.agekey"
    _sh("age-keygen", "-o", str(identity))
    recipient = _sh("age-keygen", "-y", str(identity)).strip()
    sealed = tmp_path / "legion-2026-12-01.dump.age"
    _sh("age", "--encrypt", "--recipient", recipient, "--output", str(sealed), str(dump))
    return sealed, identity


def test_a_good_copy_passes_the_drill(sealed_copy, capsys):
    sealed, identity = sealed_copy
    assert restore_drill.main(["--file", str(sealed), "--identity", str(identity)]) == 0
    out = capsys.readouterr().out
    assert "foreign keys: 2 restored, 2 in the dump" in out
    assert "public.events: 50" in out and "private.notes: 10" in out
    assert "DRILL PASSED" in out


def test_the_wrong_key_fails_the_drill(sealed_copy, tmp_path, capsys):
    sealed, _ = sealed_copy
    other = tmp_path / "other.agekey"
    _sh("age-keygen", "-o", str(other))
    assert restore_drill.main(["--file", str(sealed), "--identity", str(other)]) == 1
    assert "DRILL FAILED: age failed" in capsys.readouterr().err
