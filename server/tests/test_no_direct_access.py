"""#555: no client role may reach the database directly, and no migration may reopen it.

The engine is the only client of the tables (ADR 0044) and tenancy is by household (ADR 0045), so
the old `is_household_member()` policies plus `grant ... to authenticated` were a cross-household
hole. `supabase/migrations/20261201000100_close_direct_access.sql` closes it; this file keeps it
closed from two sides.

- **Static.** No migration after the lock-down, and no Django migration or helper at all, may
  grant to `anon`/`authenticated`, create a policy, call the old `apply_household_rls` macro or
  mention `is_household_member()` (the one allowed grant is `keepalive()` to anon). A new migration
  that does fails here by file, not in production.
- **Dynamic.** The lock-down file is run against the test database inside a rolled-back
  transaction, on a database dressed up the way the old migrations leave a Supabase project (the
  two roles, a granted table with a `household_all` policy, a PUBLIC function), twice. The catalog
  is then read, as `test_tenancy.py` reads `information_schema`: no table, sequence or schema
  privilege, no policy, RLS on, anon alone on `keepalive()`, and the replaced helper grants nothing.
"""
from __future__ import annotations

import re
from pathlib import Path

import pytest
from django.db import connection

REPO = Path(__file__).resolve().parents[2]
SUPABASE = REPO / "supabase" / "migrations"
LOCKDOWN = SUPABASE / "20261201000100_close_direct_access.sql"
# Every Supabase migration up to and including this version predates the lock-down and is frozen.
LOCKDOWN_VERSION = LOCKDOWN.name.split("_", 1)[0]

CLIENT_GRANT = re.compile(r"\bgrant\b[^;]*\bto\b[^;]*\b(anon|authenticated)\b", re.I | re.S)
ALLOWED_GRANT = re.compile(r"grant execute on function public\.keepalive\(\) to anon", re.I)
POLICY = re.compile(r"\bcreate\s+policy\b", re.I)
OLD_MACRO = re.compile(r"\bapply_household_rls\s*\(", re.I)
OLD_CHECK = re.compile(r"is_household_member", re.I)


def _sql_without_comments(text: str) -> str:
    return re.sub(r"--[^\n]*", "", text)


def _post_lockdown_supabase_files() -> list[Path]:
    return [p for p in sorted(SUPABASE.glob("*.sql")) if p.name.split("_", 1)[0] > LOCKDOWN_VERSION]


def _django_migration_files() -> list[Path]:
    return sorted((REPO / "server").glob("*/migrations/*.py"))


def _offences(path: Path, *, allow_old_helper_text: bool = False) -> list[str]:
    text = _sql_without_comments(path.read_text(encoding="utf-8"))
    found = []
    for m in CLIENT_GRANT.finditer(text):
        if not ALLOWED_GRANT.search(m.group(0)):
            found.append(f"grant to a client role: {m.group(0)[:80]!r}")
    if POLICY.search(text):
        found.append("create policy")
    if OLD_MACRO.search(text) and not allow_old_helper_text:
        found.append("calls apply_household_rls")
    if OLD_CHECK.search(text) and not allow_old_helper_text:
        found.append("mentions is_household_member")
    return [f"{path.relative_to(REPO)}: {f}" for f in found]


def test_lockdown_migration_exists():
    assert LOCKDOWN.is_file()


def test_no_supabase_migration_after_the_lockdown_reopens_access():
    found = [o for p in _post_lockdown_supabase_files() for o in _offences(p)]
    assert not found, "\n".join(found)


def test_no_django_migration_grants_to_client_roles_or_creates_policies():
    found = [o for p in _django_migration_files() for o in _offences(p)]
    assert not found, "\n".join(found)


def test_the_lockdown_itself_grants_only_keepalive_to_anon():
    """The lock-down is allowed to name the old helper (it replaces it) and nothing else."""
    assert _offences(LOCKDOWN, allow_old_helper_text=True) == []
    assert not POLICY.search(_sql_without_comments(LOCKDOWN.read_text(encoding="utf-8")))


def test_server_code_does_not_issue_client_grants_or_policies():
    """The same shapes in a helper that runs SQL at run time (the `*_sql.py` modules, management
    commands): not under tests/ and not a migration."""
    found = []
    for path in (REPO / "server").rglob("*.py"):
        rel = path.relative_to(REPO / "server")
        skipped = {"tests", "frontend", "node_modules", "migrations"}
        if skipped & set(rel.parts):
            continue
        text = path.read_text(encoding="utf-8")
        for pat in (r"\bgrant\b[^\n;\"']*\bto\s+(anon|authenticated)\b", r"\bcreate\s+policy\b"):
            if re.search(pat, text, re.I):
                found.append(f"server/{rel.as_posix()}: {pat}")
    assert not found, "\n".join(found)


# ---- dynamic: run the lock-down on a database that looks like an old Supabase project ----------

OLD_STATE = """
do $$ begin
  if not exists (select 1 from pg_roles where rolname = 'anon') then
    create role anon nologin; end if;
  if not exists (select 1 from pg_roles where rolname = 'authenticated') then
    create role authenticated nologin; end if;
end $$;
create schema if not exists private;
create or replace function private.is_household_member() returns boolean language sql
  as 'select true';
grant usage on schema private to authenticated;
grant execute on function private.is_household_member() to authenticated;
create table public.t555_probe (id int);
grant select, insert, update, delete on public.t555_probe to authenticated;
grant select on public.t555_probe to anon;
alter table public.t555_probe enable row level security;
create policy household_all on public.t555_probe for all to authenticated
  using ((select private.is_household_member()));
create sequence public.s555_probe;
grant usage on sequence public.s555_probe to authenticated;
create or replace function public.keepalive() returns timestamptz language sql as 'select now()';
grant execute on function public.keepalive() to anon, authenticated;
create function public.leaky555() returns int language sql as 'select 1';
"""


TABLE_PRIVS = ("select", "insert", "update", "delete", "truncate", "references", "trigger")


def _one(cur, sql: str):
    cur.execute(sql)
    return cur.fetchone()[0]


def _can(cur, kind: str, role: str, obj: str, priv: str) -> bool:
    """`has_<kind>_privilege(role, obj, priv)`: kind is table, sequence, schema or function."""
    return _one(cur, f"select has_{kind}_privilege('{role}', '{obj}', '{priv}')")


def _policies(cur, table: str) -> int:
    return _one(cur, f"select count(*) from pg_policies where tablename = '{table}'")


def _rls(cur, table: str) -> bool:
    return _one(cur, f"select relrowsecurity from pg_class where oid = 'public.{table}'::regclass")


@pytest.mark.django_db
def test_lockdown_leaves_no_client_access_and_is_idempotent():
    with connection.cursor() as cur:
        who = "select rolsuper or rolcreaterole from pg_roles where rolname = current_user"
        if not _one(cur, who):
            pytest.skip("needs a role that may create roles (CI's postgres superuser)")
        cur.execute(OLD_STATE)
        assert _can(cur, "table", "authenticated", "public.t555_probe", "select")
        sql = LOCKDOWN.read_text(encoding="utf-8")
        cur.execute(sql)
        cur.execute(sql)  # idempotent: the applied state changes nothing and still passes its guard

        for role in ("anon", "authenticated"):
            for priv in TABLE_PRIVS:
                assert not _can(cur, "table", role, "public.t555_probe", priv), (role, priv)
            assert not _can(cur, "sequence", role, "public.s555_probe", "usage")
            assert not _can(cur, "function", role, "public.leaky555()", "execute")
        assert not _can(cur, "schema", "authenticated", "private", "usage")
        check = "private.is_household_member()"
        assert not _can(cur, "function", "authenticated", check, "execute")
        assert _can(cur, "function", "anon", "public.keepalive()", "execute")
        assert not _can(cur, "function", "authenticated", "public.keepalive()", "execute")
        assert _policies(cur, "t555_probe") == 0
        assert _rls(cur, "t555_probe")

        # The replaced helper: RLS on, nothing granted, no policy.
        cur.execute("create table public.t555_helper (id int)")
        cur.execute("grant select on public.t555_helper to anon, authenticated")
        cur.execute("select private.apply_household_rls('public.t555_helper')")
        assert _rls(cur, "t555_helper")
        for role in ("anon", "authenticated"):
            assert not _can(cur, "table", role, "public.t555_helper", "select")
        assert _policies(cur, "t555_helper") == 0


@pytest.mark.django_db
def test_lockdown_is_a_no_op_without_client_roles():
    """A plain Postgres (compose, no Supabase roles) has nothing to revoke: it must not fail."""
    with connection.cursor() as cur:
        if _one(cur, "select count(*) from pg_roles where rolname in ('anon', 'authenticated')"):
            pytest.skip("the cluster already has the Supabase client roles")
        cur.execute(LOCKDOWN.read_text(encoding="utf-8"))
