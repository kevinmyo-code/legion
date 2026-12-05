"""Restore the newest off-cloud backup copy into a throwaway local Postgres and check it (ADR 0106).

    python deploy/aws/restore_drill.py --bucket <bucket> --identity <household age key file> [--key legion/...]

Runs on the household's own machine, never on the engine and never in CI: the age private key
lives only there. Needs the AWS CLI signed in (`aws sso login`), `age`, and PostgreSQL 17's client
and server binaries (`initdb`, `pg_ctl`, `pg_restore`, `psql`; set LEGION_PG_BIN_DIR when they
are not on PATH). Touches no live database: it makes its own cluster in a temporary folder, on
port 55432, and deletes it at the end (`--keep` leaves it, and says where).

The verdict, mirroring `manage.py restore_backup` (server/ingest/backup.py) where it can without
a live database to compare against:
  1. pg_restore reports no error except `schema "public" already exists`, which every healthy
     restore of these schemas makes;
  2. every foreign key the dump's own table of contents lists is in the restored database (the
     failure equal row counts cannot show);
  3. the restore holds rows at all. Row counts per table are printed for a person to read.
docs/aws-backup-restore.md walks through the same steps by hand.
"""

from __future__ import annotations

import argparse
import os
import re
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

PORT = "55432"
DB = "drill"
SCHEMAS = ("django", "public", "private")
_BENIGN = re.compile(r'schema "[^"]+" already exists')
_ERROR = "pg_restore: error:"

ROW_COUNTS = f"""
select n.nspname || '.' || c.relname,
       (xpath('/row/c/text()', query_to_xml(
          format('select count(*) as c from %I.%I', n.nspname, c.relname), false, true, '')))[1]::text
from pg_class c join pg_namespace n on n.oid = c.relnamespace
where c.relkind in ('r', 'p') and n.nspname in ({", ".join(f"'{s}'" for s in SCHEMAS)})
order by 1
"""
RESTORED_FKS = f"""
select count(*) from pg_constraint c join pg_namespace n on n.oid = c.connamespace
where c.contype = 'f' and n.nspname in ({", ".join(f"'{s}'" for s in SCHEMAS)})
"""


class DrillFailed(Exception):
    pass


def real_errors(stderr: str) -> list[str]:
    """pg_restore's error lines, less the one a healthy restore always makes."""
    lines = [ln.strip() for ln in stderr.splitlines() if ln.strip().startswith(_ERROR)]
    return [ln for ln in lines if not _BENIGN.search(ln)]


def toc_foreign_keys(toc: str) -> int:
    """Foreign keys in a `pg_restore -l` listing. Lines starting with ';' are comments."""
    return sum(1 for ln in toc.splitlines() if not ln.startswith(";") and " FK CONSTRAINT " in ln)


def parse_counts(psql_out: str) -> dict[str, int]:
    counts = {}
    for line in psql_out.splitlines():
        if "|" in line:
            table, count = line.rsplit("|", 1)
            counts[table] = int(count)
    return counts


def tool(name: str) -> str:
    directory = os.environ.get("LEGION_PG_BIN_DIR") or None
    found = shutil.which(name, path=directory) if directory else shutil.which(name)
    if not found:
        raise DrillFailed(f"{name} is not on PATH (or in LEGION_PG_BIN_DIR). Nothing was touched.")
    return found


def run(args: list[str], **kwargs) -> subprocess.CompletedProcess:
    return subprocess.run(args, capture_output=True, text=True, **kwargs)


def must(args: list[str], what: str) -> str:
    done = run(args)
    if done.returncode != 0:
        raise DrillFailed(f"{what} failed (exit {done.returncode}): {done.stderr.strip()[-600:]}")
    return done.stdout


def psql(sql: str, db: str = DB) -> str:
    return must(
        [
            tool("psql"),
            "-h",
            "localhost",
            "-p",
            PORT,
            "-U",
            "postgres",
            "-d",
            db,
            "-v",
            "ON_ERROR_STOP=1",
            "-At",
            "-c",
            sql,
        ],
        "psql",
    )


def newest_key(bucket: str) -> str:
    key = must(
        [
            "aws",
            "s3api",
            "list-objects-v2",
            "--bucket",
            bucket,
            "--prefix",
            "legion/",
            "--query",
            "sort_by(Contents, &LastModified)[-1].Key",
            "--output",
            "text",
        ],
        "listing the bucket",
    ).strip()
    if not key or key == "None":
        raise DrillFailed(f"s3://{bucket}/legion/ holds no backup copy.")
    return key


def drill(bucket: str, identity: Path, key: str | None, work: Path) -> None:
    key = key or newest_key(bucket)
    sealed, dump = work / "legion.dump.age", work / "legion.dump"
    print(f"1. Downloading s3://{bucket}/{key}")
    must(["aws", "s3", "cp", f"s3://{bucket}/{key}", str(sealed), "--only-show-errors"], "download")
    print("2. Decrypting with the household key")
    must(
        ["age", "--decrypt", "--identity", str(identity), "--output", str(dump), str(sealed)], "age"
    )
    if dump.read_bytes()[:5] != b"PGDMP":
        raise DrillFailed("The decrypted file is not a pg_dump custom-format archive.")

    print(f"3. Throwaway Postgres cluster in {work / 'pg'} on port {PORT}")
    must(
        [
            tool("initdb"),
            "-D",
            str(work / "pg"),
            "-U",
            "postgres",
            "-A",
            "trust",
            "-E",
            "UTF8",
            "--no-sync",
        ],
        "initdb",
    )
    must(
        [
            tool("pg_ctl"),
            "-D",
            str(work / "pg"),
            "-l",
            str(work / "pg.log"),
            "-w",
            "-o",
            f"-p {PORT} -c listen_addresses=localhost",
            "start",
        ],
        "starting Postgres",
    )
    try:
        psql(f"create database {DB}", db="postgres")
        # Live keeps these two in Supabase's `extensions` schema (read 2026-12-05).
        psql(
            'create schema extensions; create extension "uuid-ossp" with schema extensions; '
            "create extension pgcrypto with schema extensions"
        )

        print("4. pg_restore")
        done = run(
            [
                tool("pg_restore"),
                "--no-owner",
                "--no-privileges",
                "-h",
                "localhost",
                "-p",
                PORT,
                "-U",
                "postgres",
                "-d",
                DB,
                str(dump),
            ]
        )
        errors = real_errors(done.stderr)
        if done.returncode != 0 and (errors or _ERROR not in done.stderr):
            raise DrillFailed("pg_restore reported errors:\n" + (done.stderr.strip() or "(none)"))

        print("5. Checks")
        listed = toc_foreign_keys(must([tool("pg_restore"), "-l", str(dump)], "reading the TOC"))
        restored = int(psql(RESTORED_FKS).strip())
        print(f"   foreign keys: {restored} restored, {listed} in the dump")
        counts = parse_counts(psql(ROW_COUNTS))
        for table, count in counts.items():
            print(f"   {table}: {count}")
        total = sum(counts.values())
        print(f"   {len(counts)} tables, {total} rows")
        if restored != listed:
            raise DrillFailed(f"{listed - restored} foreign key(s) in the dump did not restore.")
        if total == 0:
            raise DrillFailed("The restore holds no rows at all; that is not a backup.")
    finally:
        run([tool("pg_ctl"), "-D", str(work / "pg"), "-m", "fast", "-w", "stop"])


def main() -> int:
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawTextHelpFormatter
    )
    parser.add_argument("--bucket", required=True)
    parser.add_argument("--identity", required=True, type=Path, help="the household's age key file")
    parser.add_argument("--key", default=None, help="an object key; default: the newest copy")
    parser.add_argument("--keep", action="store_true", help="keep the decrypted dump and cluster")
    args = parser.parse_args()
    work = Path(tempfile.mkdtemp(prefix="legion-drill-"))
    try:
        drill(args.bucket, args.identity, args.key, work)
    except DrillFailed as exc:
        print(f"DRILL FAILED: {exc}", file=sys.stderr)
        return 1
    finally:
        if args.keep:
            print(f"Kept {work}. It holds the DECRYPTED dump: delete it when done.")
        else:
            shutil.rmtree(work, ignore_errors=True)
    print(
        "DRILL PASSED: the newest off-cloud copy decrypts and restores, every foreign key intact."
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
