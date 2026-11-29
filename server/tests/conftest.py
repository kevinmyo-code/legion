"""pytest-django wiring, plus the one guardrail ticket 01 asks for by name:
this suite must refuse to run against anything but Postgres.

Section 4's gate depends on exact-equality arithmetic and the
`forbid_mutation_of_facts` trigger that ships as a Django migration; SQLite
has neither the trigger nor Postgres's numeric semantics, so a green run
against SQLite would be testing a database this app never ships against.
"""
from __future__ import annotations

import os

import pytest
from django.conf import settings
from django.core.management.commands import flush as _flush_command
from rest_framework.test import APIClient

from tests.legacy_test_schema import (
    LEGACY_FLEET_TEST_SCHEMA_SQL,
    LEGACY_INGEST_TEST_SCHEMA_SQL,
    LEGACY_LEDGER_PANTRY_CONFIG_TEST_SCHEMA_SQL,
    LEGACY_PHASE5_TEST_SCHEMA_SQL,
)

# ADR 0045's bootstrap household, fixed for the suite.
#
# Set at MODULE IMPORT, which is early enough on purpose: pytest imports this
# file during collection, and `django_db_setup` - which runs `migrate` against
# the throwaway test database, and with it
# `household/migrations/0002_households_are_tenants.py` - does not run until
# the first database test asks for it. That migration refuses in words when
# `LEGION_BOOTSTRAP_HOUSEHOLD_ID` is unset rather than minting a random uuid
# (`household.tenancy.bootstrap_household_id`), so the suite has to supply
# one, and a FIXED one means a failure is reproducible.
#
# `setdefault`, not assignment: a developer who has a real value in
# `deploy/.env` keeps it, and the test database is a throwaway either way.
os.environ.setdefault("LEGION_BOOTSTRAP_HOUSEHOLD_ID", "00000000-0000-4000-8000-00000000ffff")
os.environ.setdefault("LEGION_BOOTSTRAP_HOUSEHOLD_NAME", "Test bootstrap household")


# ADR 0045, and this is a TEST-HARNESS fix for a production constraint that is
# deliberately being kept.
#
# The forty-three legacy tables are `managed = False`, so Django's post-test
# flush - which truncates only the tables belonging to MANAGED models - never
# touches them. That was already true and already worked around here
# (`_clear_events` in test_events_api.py). Tenancy made it fail loudly: those
# tables now carry `household_id REFERENCES django.household_household (id)`,
# and Postgres refuses to TRUNCATE a table that an un-truncated table
# references, empty or not - the check is structural, not row-count based. So
# every `transaction=True` test died in teardown with
#
#     cannot truncate a table referenced in a foreign key constraint
#     DETAIL: Table "events" references "household_household".
#
# **The foreign key stays.** CLAUDE.md section 7: an integrity rule that must
# hold even when Django has a bug is SQL shipped by a migration, and
# "household_id names a household that exists" is exactly that. Dropping the
# REFERENCES clause would make 649 tests pass by making the database weaker,
# which is the wrong direction, and it would leave RLS (ticket 02b) as the only
# thing standing between a bug and a row scoped to a household that never
# existed.
#
# So the flush cascades instead. `allow_cascade=True` is what Django itself
# passes whenever `TransactionTestCase.available_apps` is set; pytest-django
# does not expose that attribute, so the default is forced here instead. It is
# scoped to the test session by living in conftest, it only ever widens what a
# flush of a THROWAWAY test database truncates, and the five tests that need
# `transaction=True` need it for a real reason (a Postgres trigger-clock
# artefact that only appears inside a wrapping transaction - see
# test_events_api.py's own module docstring).
# Patched on the `flush` COMMAND's own imported name, deliberately, and the
# first attempt got this wrong in a way worth recording: patching
# `BaseDatabaseOperations.sql_flush` changed nothing at all, because the
# PostgreSQL backend overrides that method
# (`django/db/backends/postgresql/operations.py`), and this project only ever
# runs against Postgres. `django.core.management.sql.sql_flush` is the one
# function the command actually calls, on any backend, so it is the honest
# place to widen the default.
_ORIGINAL_SQL_FLUSH = _flush_command.sql_flush


def _sql_flush_with_cascade(style, connection, reset_sequences=True, allow_cascade=False):
    return _ORIGINAL_SQL_FLUSH(
        style, connection, reset_sequences=reset_sequences, allow_cascade=True
    )


_flush_command.sql_flush = _sql_flush_with_cascade

# `legacy` is deliberately `managed = False` with `MIGRATION_MODULES =
# {"legacy": None}` (legion/settings.py) - Supabase's own migrations own
# these 41 tables' DDL, on purpose, so Django never touches it. That is
# exactly right for the LIVE database, and exactly wrong for pytest's own
# ephemeral test database: `django_db_setup` (pytest-django's own fixture)
# creates a brand-new, empty Postgres database and runs ONLY Django's own
# migrations against it - since `legacy` contributes none, a fresh test
# database has no `public.events` at all, confirmed empirically while
# writing `test_events_api.py` (every write came back as a 400 whose
# `save_or_400` message was `relation "events" does not exist`, not a
# genuine validation refusal).
#
# This is a minimal, TEST-DATABASE-ONLY mirror of the columns/constraints
# `supabase/migrations/20260825000400_aspect_dates_notes_merged.sql` and
# its later ALTERs (`.../20260826000400_events_starts_at_nullable.sql`,
# `.../20260827000100_events_structured_meta.sql`,
# `.../20260901000300_events_kind_completable_axis.sql`,
# `.../20260826000100_origin_guid.sql`) already define on the LIVE
# database - it does not touch `legacy`'s `managed = False` status, adds no
# migration to that app, and never runs anywhere but the disposable test
# database `django_db_setup` itself just created (guarded twice: layered on
# top of pytest-django's own fixture, which only ever targets the test
# database, AND by refusing to run at all unless the connected database's
# own name contains "test"). `vehicle_id` is a bare nullable uuid column
# with no `REFERENCES public.vehicles` here - this ticket's serializer
# never reads or writes it, so the `vehicles` table (and its own dependency
# chain) is not part of this mirror at all.
#
# Worth a second pair of eyes: every future ticket that writes to a
# `legacy` table (ledger, pantry, fleet in execution-plan.md's Phase 5)
# hits this exact same wall and will want the same pattern, or a shared
# one. Flagged in this ticket's own final report rather than generalised
# here.
#
# UPDATE, Phase 5 (places, voice notes, body, memory): that shared one now
# exists as `tests/legacy_test_schema.py`, and the fixture below applies it
# right after this constant. The events SQL stays here rather than moving
# into it - this comment is the history of how the wall was found, and
# moving the code away from it would leave the story without its example.
#
# **The sentence above used to end "Ledger, pantry and fleet still owe their
# own blocks in that module."** All three have them now: ledger and pantry in
# two blocks (the gate's five tables and the four authored ones), fleet in a
# fourth covering all twelve of its tables. Nothing is owed; the wall is
# fully walled.
_LEGACY_EVENTS_TEST_SCHEMA_SQL = """
create schema if not exists private;

do $$
begin
    if not exists (select 1 from pg_type where typname = 'provenance') then
        create type public.provenance as enum
            ('DETERMINISTIC', 'LLM_RECONCILED', 'UNRECONCILED', 'USER');
    end if;
end $$;

create or replace function private.touch_updated_at()
    returns trigger
    language plpgsql
    set search_path = ''
as $$
begin
    new.updated_at := now();
    return new;
end;
$$;

create table if not exists public.events (
    id                  uuid primary key,
    title               text        not null check (length(trim(title)) > 0),
    starts_at           timestamptz,
    ends_at             timestamptz,
    all_day             boolean     not null default false,
    location            text,
    notes               text,
    source              text        not null default 'legion'
                        check (source in ('legion', 'google')),
    google_event_id     text,
    done                boolean     not null default false,
    done_at             timestamptz,
    sort_order          integer,
    trigger_place_label text,
    repeat_kind         text
        check (repeat_kind in ('DAILY', 'WEEKLY', 'MONTHLY_ON_DATE', 'YEARLY')),
    repeat_every        integer check (repeat_every is null or repeat_every > 0),
    repeat_days_of_week text,
    repeat_day          integer check (repeat_day is null or repeat_day between 1 and 31),
    repeat_month        integer check (repeat_month is null or repeat_month between 1 and 12),
    repeat_end_kind     text check (repeat_end_kind in ('NEVER', 'ON_DATE', 'AFTER_COUNT')),
    repeat_end_date     date,
    repeat_end_count    integer check (repeat_end_count is null or repeat_end_count > 0),
    exact               boolean     not null default false,
    exact_downgraded    boolean     not null default false,
    missed_at           timestamptz,
    missed_dismissed_at timestamptz,
    logged_at           timestamptz,
    provenance          public.provenance not null default 'USER',
    created_at          timestamptz not null default now(),
    updated_at          timestamptz not null default now(),
    deleted_at          timestamptz,
    origin_guid         text unique,
    structured_meta     jsonb,
    vehicle_id          uuid,
    kind                text not null default 'reminder'
                        check (kind in ('reminder', 'event', 'task')),
    constraint events_recurring_not_done check (repeat_kind is null or done = false),
    constraint events_repeat_end_needs_kind
        check (repeat_end_kind is null or repeat_kind is not null)
);
create unique index if not exists events_google_event_id_idx
    on public.events (google_event_id) where google_event_id is not null;

drop trigger if exists touch_updated_at on public.events;
create trigger touch_updated_at
    before update on public.events
    for each row execute function private.touch_updated_at();

create table if not exists public.event_skips (
    id         uuid primary key default gen_random_uuid(),
    event_id   uuid not null references public.events (id) on delete cascade,
    skip_date  date not null,
    created_at timestamptz not null default now(),
    constraint event_skips_unique unique (event_id, skip_date)
);
"""


@pytest.fixture(scope="session")
def django_db_setup(django_db_setup, django_db_blocker):
    """Layers `_LEGACY_EVENTS_TEST_SCHEMA_SQL`, then
    `LEGACY_PHASE5_TEST_SCHEMA_SQL`, then `LEGACY_INGEST_TEST_SCHEMA_SQL`,
    then `LEGACY_LEDGER_PANTRY_CONFIG_TEST_SCHEMA_SQL`, then
    `LEGACY_FLEET_TEST_SCHEMA_SQL`
    on top of pytest-django's own `django_db_setup` (which creates and
    migrates the test database) - see the first constant's own module-level
    comment for why this exists at all, and
    `tests/legacy_test_schema.py`'s module doc for what the other four
    cover.

    Order matters only in that all five blocks guard the `provenance` enum
    and four of them create `private.touch_updated_at`; each does so
    idempotently (`create or replace`, `if not exists`), so running them in
    any order, or twice against a `--reuse-db` database, changes nothing.
    The third block was added by django-engine ticket 03 and brings the
    ledger and pantry tables the section 4 gate writes. The fourth was added
    by the ledger/pantry API ticket and brings the four AUTHORED tables of
    those same two aspects - the half the gate never touches, which is why
    they are a separate block and not more rows in the third. The fifth is
    the fleet API ticket's twelve tables.

    **`vehicles` arrives with that fifth block, and it is worth knowing why it
    was not needed before.** `_LEGACY_EVENTS_TEST_SCHEMA_SQL`'s own comment
    says `events.vehicle_id` is "a bare nullable uuid column with no
    `REFERENCES public.vehicles` here - this ticket's serializer never reads
    or writes it, so the `vehicles` table (and its own dependency chain) is
    not part of this mirror at all". That is still true of the events mirror,
    which is left exactly as it was: the fleet block creates the real
    `vehicles`, but the events mirror still does not point at it, so the two
    remain independent and neither block has to run before the other.

    **This docstring counted "three blocks", then four**, and said so in the
    same shape each time; the number is kept accurate rather than generalised
    away, because "all of them" would stop telling a reader whether their own
    table is here.
    """
    from django.db import connection

    db_name = connection.settings_dict.get("NAME", "")
    if "test" not in db_name.lower():
        raise RuntimeError(
            f"Refusing to run the legacy test schema against database "
            f"{db_name!r} - it does not look like a pytest test database, and "
            f"this SQL must never touch anything else."
        )
    with django_db_blocker.unblock():
        with connection.cursor() as cursor:
            cursor.execute(_LEGACY_EVENTS_TEST_SCHEMA_SQL)
            cursor.execute(LEGACY_PHASE5_TEST_SCHEMA_SQL)
            cursor.execute(LEGACY_INGEST_TEST_SCHEMA_SQL)
            cursor.execute(LEGACY_LEDGER_PANTRY_CONFIG_TEST_SCHEMA_SQL)
            cursor.execute(LEGACY_FLEET_TEST_SCHEMA_SQL)
            _apply_tenancy(cursor)
            # backend-etl ticket 14 option 2. AFTER tenancy, because its
            # composite foreign key names `ledger_transactions.household_id`,
            # which `_apply_tenancy` has only just added. The migration's own
            # function, not a copy: `ingest/migrations/0007` is a no-op here.
            from ingest.category_overrides import create_table

            skipped = create_table(cursor)
            assert skipped is None, skipped
            # `ingest/migrations/0016` (merchant aliases), the same way and for
            # the same reason: the migration is a no-op here.
            from ingest.merchant_aliases import create_table as create_merchant_aliases

            skipped = create_merchant_aliases(cursor)
            assert skipped is None, skipped
            # `ingest/migrations/0008`, the same way and for the same reason.
            from ingest.category_flags import add_column

            skipped = add_column(cursor)
            assert skipped is None, skipped
            # `ingest/migrations/0009` (web-revamp ticket 14), the same way.
            from api.event_columns import add_remind_minutes_before

            skipped = add_remind_minutes_before(cursor)
            assert skipped is None, skipped
            # `ingest/migrations/0010` (web-revamp ticket 06, ADR 0052). AFTER
            # tenancy: the owner guard reads `events.household_id`.
            from household.visibility_sql import add_event_columns

            skipped = add_event_columns(cursor)
            assert skipped is None, skipped
            # `ingest/migrations/0014`: the owner key becomes ON DELETE RESTRICT.
            from household.visibility_sql import restrict_event_owner

            skipped = restrict_event_owner(cursor)
            assert skipped is None, skipped
            # `ingest/migrations/0013` (web-revamp ticket 08), the same way.
            from api.event_columns import add_event_skip_sync_columns

            skipped = add_event_skip_sync_columns(cursor)
            assert skipped is None, skipped
            # `ingest/migrations/0017` (places by address), the same way.
            from api.place_columns import add_place_address

            skipped = add_place_address(cursor)
            assert skipped is None, skipped
            # `ingest/migrations/0029` (the place label cap), the same way.
            from api.place_columns import add_place_label_check

            skipped = add_place_label_check(cursor)
            assert skipped is None, skipped
            # `ingest/migrations/0018` (event suggestions), the same way.
            from api.event_columns import add_event_suggestions

            skipped = add_event_suggestions(cursor)
            assert skipped is None, skipped
            # `ingest/migrations/0019` (suggestion pins), the same way. AFTER
            # tenancy and 0018: its composite key names `events.household_id`
            # and its guard reads `events.kind`.
            from api.suggestion_pins import create_table as create_suggestion_pins

            skipped = create_suggestion_pins(cursor)
            assert skipped is None, skipped
            # `ingest/migrations/0020` and `0021` (ADR 0057, bank-feed rows),
            # the same way. 0020 first and on its own statement: the enum value
            # must commit before 0021's constraint can name it. AFTER tenancy:
            # 0021's unique index leads with `household_id`.
            from ingest.bank_api_sql import apply_ledger_bank_rows, ensure_provenance_value

            skipped = ensure_provenance_value(cursor)
            assert skipped is None, skipped
            skipped = apply_ledger_bank_rows(cursor)
            assert skipped is None, skipped
            # `ingest/migrations/0028` (the category evidence Plaid sent with a
            # bank row), the same way. AFTER 0021: its constraint names
            # `provenance = BANK_API`.
            from ingest.bank_api_sql import apply_plaid_category

            skipped = apply_plaid_category(cursor)
            assert skipped is None, skipped
            # `household/migrations/0008` (ADR 0069, the demo-visit delete
            # exemption), the same way. AFTER 0021's call above: that one
            # re-creates the ledger guard without the exemption.
            from household.demo_visit_sql import apply_demo_visit_exemption

            skipped = apply_demo_visit_exemption(cursor)
            assert skipped is None, skipped
            # `ingest/migrations/0023` (obd_samples arrival-order index), the same way.
            from api.obd_arrival_index import create_arrival_index

            skipped = create_arrival_index(cursor)
            assert skipped is None, skipped
            # `ingest/migrations/0025` (vehicles.plate, memory-and-vault ticket 06), the same way.
            from api.vehicle_plate import add_plate_column

            skipped = add_plate_column(cursor)
            assert skipped is None, skipped


def _apply_tenancy(cursor) -> None:
    """ADR 0045's `household_id` column and re-keyed unique indexes, applied
    to the tables the five blocks above have just created.

    **This runs the migration's OWN code, not a copy of it.**
    `household/migrations/0002_households_are_tenants.py` calls exactly this
    function on exactly this list; so does `manage.py tenancy_sql`. The
    alternative was to hand-write `household_id uuid not null` into forty
    `create table` statements in `tests/legacy_test_schema.py` - which would
    have left the planner (the part that reads each table's unique keys off
    the catalog and rebuilds them) exercised by nothing at all, while the
    suite went green against DDL that merely looked like its output.

    It has to happen HERE rather than in the migration because the forty
    legacy tables do not exist when `migrate` runs: they are
    `managed = False` with `MIGRATION_MODULES = {"legacy": None}`, so a fresh
    test database has none of them until the block above creates them. The
    migration's own loop reaches them, finds nothing, and records a note
    saying so (`plan_table`'s "no such table" branch); on the live database,
    where all forty exist, that branch is never taken and this call is not
    needed.

    `tests/test_tenancy.py` is what proves the result, from the outside:
    `information_schema` must show `household_id` on exactly the tables
    `TENANT_TABLES` names, and the re-keyed unique indexes must be the ones
    expected there by name.
    """
    from household.tenancy import TENANT_TABLES, bootstrap_household_id
    from household.tenancy_sql import apply_all

    apply_all(cursor, TENANT_TABLES, bootstrap_household_id())


@pytest.fixture(autouse=True, scope="session")
def _require_postgres():
    engine = settings.DATABASES["default"]["ENGINE"]
    if "postgresql" not in engine:
        pytest.exit(
            f"This suite requires Postgres; DATABASES['default']['ENGINE'] is "
            f"{engine!r}. There is no SQLite fallback (CLAUDE.md section 4/5, "
            f"ticket 01's own instruction not to substitute one)."
        )
    yield


@pytest.fixture
def bootstrap_household(db):
    """The household `household/migrations/0002_households_are_tenants.py`
    created, looked up by the id this module pinned at import.

    Every pre-tenancy fixture below hangs off this one rather than making its
    own, so the 589 tests that existed before ADR 0045 keep working with no
    per-test edit: they ask for `household_user` or `auth_client` exactly as
    they did, and get a member of this household.

    **`get_or_create`, not `get`, and the "or create" half is load-bearing.**
    The migration makes this row once, at test-database creation. A
    `transaction=True` test tears down by TRUNCATE rather than rollback, and
    that truncation now CASCADEs (see the `sql_flush` patch at the top of this
    file), so it takes `household_household` with it - including the row the
    migration made. Every test after the first such teardown then found
    nothing and failed with `Household.DoesNotExist` at setup, which reads like
    a tenancy bug and is really a teardown artefact.

    Recreating it is exact rather than approximate: the household is defined
    entirely by `LEGION_BOOTSTRAP_HOUSEHOLD_ID` and
    `LEGION_BOOTSTRAP_HOUSEHOLD_NAME`, both pinned at this module's import, so
    the row this rebuilds is the row the migration built, id included.
    """
    from household.models import Household
    from household.tenancy import bootstrap_household_id, bootstrap_household_name

    household, _ = Household.objects.get_or_create(
        id=bootstrap_household_id(), defaults={"name": bootstrap_household_name()}
    )
    return household


@pytest.fixture
def household_a(bootstrap_household):
    """Household A in every tenancy test, and the household every OTHER test
    in this suite implicitly runs in. Deliberately the bootstrap household
    rather than a third one: it means a leak test and a plain API test are
    looking at the same rows, so a scoping bug cannot hide in the difference
    between them."""
    return bootstrap_household


@pytest.fixture
def household_b(db):
    """The other family. Exists only to be invisible to household A."""
    from household.models import Household

    return Household.objects.create(name="Household B")


def _member(household, email: str):
    from household.models import HouseholdMember, User

    user = User.objects.create_user(email=email, password="correct horse battery")
    HouseholdMember.objects.create(
        user=user, household=household, role=HouseholdMember.OWNER
    )
    return user


def _client_for(user):
    from household.models import DeviceToken

    _token, raw_key = DeviceToken.issue(user, "Test client")
    client = APIClient()
    client.credentials(HTTP_AUTHORIZATION=f"Token {raw_key}")
    return client


@pytest.fixture
def household_user(household_a):
    """One household member with a working password - the same shape
    `test_auth_endpoints.py`'s own `_make_member` builds, promoted here so
    ticket 04's API tests do not each hand-roll it.

    **It takes `household_a` rather than `db` now** (ADR 0045): a
    `HouseholdMember` row has to name a household, and this is the seam that
    keeps every test written before tenancy working unchanged.
    """
    return _member(household_a, "kevin@example.com")


@pytest.fixture
def user_b(household_b):
    return _member(household_b, "parent@example.com")


@pytest.fixture
def token_a(auth_client):
    """An `APIClient` authenticated as a member of household A.

    An alias for `auth_client`, and named for what the tenancy tests are
    about rather than for what it is: `token_a` beside `token_b` reads as a
    pair, `auth_client` beside `token_b` reads as an accident.
    """
    return auth_client


@pytest.fixture
def token_b(user_b):
    """An `APIClient` authenticated as a member of household B."""
    return _client_for(user_b)


@pytest.fixture
def auth_client(household_user):
    """An `APIClient` carrying a live device token for `household_user` -
    every domain-API test in this ticket authenticates this way rather than
    against `AllowAny`, since `DeviceTokenAuthentication` +
    `IsHouseholdMember` are this project's real default
    (`REST_FRAMEWORK` in `legion/settings.py`), not an opt-in a test should
    have to arrange by hand each time."""
    return _client_for(household_user)


def worker_client(client, name="claude-session-Alienware"):
    """A SECOND device token for the member `client` speaks for: the Claude laptop's own.

    `claude_session.views._touch_machine` binds the heartbeating token to its `ClaudeMachine`,
    and a token the engine can tie to a Claude machine may not create a task, assign, cancel or
    ask for a file (`claude_session.views._not_the_worker`, 2026-11-24: a helper session that
    read the token off the laptop must not be able to author Kevin's requests or forge his yes).
    The real world has two tokens here, so a test that both heartbeats as a machine and writes as
    Kevin needs two as well. **Since 2026-11-24 every worker verb goes through this client**
    (`claude_session.fences`): claim, finish, upload and the session hooks are refused for
    anything but the token bound to that machine, so the modules here route them through
    their own `_wk` wrapper over this function rather than sending them as Kevin's app token.

    Cached on the client per machine name, so a module that does route a claim here keeps one
    identity across the heartbeat and the claim, which `maybe_mint_workflow` and the memory review
    both require of the claiming token.
    """
    from household.models import DeviceToken, hash_device_key

    cache = getattr(client, "_legion_worker_clients", None)
    if cache is None:
        cache = {}
        client._legion_worker_clients = cache
    if name not in cache:
        raw = client._credentials["HTTP_AUTHORIZATION"].split()[1]
        user = DeviceToken.objects.get(key_hash=hash_device_key(raw)).user
        _token, worker_raw = DeviceToken.issue(user, name)
        worker = APIClient()
        worker.credentials(HTTP_AUTHORIZATION=f"Token {worker_raw}")
        cache[name] = worker
    return cache[name]


@pytest.fixture(autouse=True)
def _web_voice_on_live(monkeypatch):
    """ADR 0102: the web assistant's default engine is the cascade for every role. The suite
    written for the Live path (mint, tool door, record, budget, write guard) pins Live, which
    stays whole behind the switch; `tests/test_assistant_cascade.py` clears this and tests the
    defaults and the cascade itself."""
    monkeypatch.setenv("LEGION_WEB_VOICE", "live")
    monkeypatch.setenv("LEGION_WEB_VOICE_RECRUITER", "live")


@pytest.fixture(params=["live", "cascade"])
def both_web_engines(request, monkeypatch):
    """Blind review 2026-11-17, finding 11: a suite that uses this runs once per web voice engine,
    so it is tested on the production default (cascade) as well as on Live. On the cascade run a
    test that asks for a Live token (`POST /api/assistant/session`, refused 409 there by design)
    is skipped at that point: what it checks is Live's mint, covered by the live run."""
    monkeypatch.setenv("LEGION_WEB_VOICE", request.param)
    monkeypatch.setenv("LEGION_WEB_VOICE_RECRUITER", request.param)
    if request.param == "cascade":
        from rest_framework.test import APIClient

        post = APIClient.post

        def guarded(self, path, *args, **kwargs):
            if str(path).rstrip("/") == "/api/assistant/session":
                pytest.skip("asks for a Live token: covered by the live run")
            return post(self, path, *args, **kwargs)

        monkeypatch.setattr(APIClient, "post", guarded)
    return request.param


@pytest.fixture(autouse=True)
def _no_nhtsa(monkeypatch):
    """No test reaches the network: `vehicle_recalls`' one call to NHTSA fails
    in words unless a test hands it an answer (`tests/test_parity_tools.py`)."""
    from engine_mcp import recalls

    def _offline(make, model, year):
        raise recalls.RecallLookupFailed("the network is off in tests")

    monkeypatch.setattr(recalls, "fetch_recalls", _offline)


@pytest.fixture(autouse=True)
def _no_spare_pool(settings):
    """No spare demo visit households unless a test asks (`demo.spares`): every visit seeds
    inline, as it did before the pool, and a prune seeds none. `tests/test_demo_spares.py` turns
    the pool on and calls the refill itself."""
    settings.LEGION_DEMO_SPARE_POOL = 0


@pytest.fixture(autouse=True)
def _no_conditions_network(monkeypatch):
    """No test reaches NWS, USGS, NHC, DriveTexas or FIRMS: `check_conditions`' one fetch fails
    in words unless a test hands it answers (`tests/test_conditions.py`), and no ambient key
    configures DriveTexas or FIRMS."""
    from conditions import sources

    def _offline(url, headers=None):
        raise sources.SourceFailed("could not be reached (the network is off in tests)")

    monkeypatch.setattr(sources, "_fetch", _offline)
    monkeypatch.delenv(sources.DRIVETEXAS_KEY_ENV, raising=False)
    monkeypatch.delenv(sources.FIRMS_KEY_ENV, raising=False)


@pytest.fixture(autouse=True)
def _no_github(monkeypatch):
    """No test reaches GitHub: `github_status`'s one GET fails in words unless a test hands it
    answers (`tests/test_github_status.py`), and no ambient token configures it."""
    from engine_mcp import github_status

    def _offline(cfg, path):
        raise github_status.GitHubFailed("the network is off in tests")

    monkeypatch.setattr(github_status, "_get", _offline)
    monkeypatch.delenv(github_status.TOKEN_ENV, raising=False)
    monkeypatch.delenv(github_status.REPOS_ENV, raising=False)


@pytest.fixture(autouse=True)
def _no_decide_model(monkeypatch):
    """No test reaches Google from a procedure's `decide` step: its one call fails as
    unreachable unless a test hands it a transport (`tests/test_procedures_runner.py`)."""
    from procedures import decide

    def _offline(method, url, headers, body):
        raise OSError("tests do not reach Google")

    monkeypatch.setattr(decide, "_transport", _offline)


@pytest.fixture(autouse=True)
def _no_idea_scoring_model(monkeypatch):
    """No test reaches Google from backlog intake's scoring call: it fails as unreachable (the
    idea is kept, unscored) unless a test hands it a transport (`tests/test_board_ideas.py`)."""
    from board import rubric

    def _offline(method, url, headers, body):
        raise OSError("tests do not reach Google")

    monkeypatch.setattr(rubric, "_transport", _offline)


@pytest.fixture(autouse=True)
def _no_consolidation_model(monkeypatch):
    """No test reaches Google from the memory consolidation job: its call fails as unreachable
    unless a test hands it a transport (`tests/test_member_memory_consolidate.py`)."""
    from member_memory import consolidate

    def _offline(method, url, headers, body):
        raise OSError("tests do not reach Google")

    monkeypatch.setattr(consolidate, "_transport", _offline)


@pytest.fixture(autouse=True)
def _no_memory_embeddings(monkeypatch):
    """No test reaches Google from hybrid recall (#272): every embedding call fails as
    unreachable, so recall is lexical, unless a test hands in a fake embedder
    (`tests/test_memory_embeddings.py`)."""
    from member_memory import embeddings

    def _offline(method, url, headers, body, **kwargs):
        raise OSError("tests do not reach Google")

    monkeypatch.setattr(embeddings, "_transport", _offline)
    # A failure trips the cooldown; one test's failure must not change the next test's recall.
    embeddings.reset_cooldown()
    yield
    embeddings.reset_cooldown()


@pytest.fixture(autouse=True)
def _no_web_search(monkeypatch):
    """No test reaches Google: `web_search`'s one call fails as unreachable
    unless a test hands it a transport (`tests/test_web_search.py`)."""
    from engine_mcp import web_search

    def _offline(method, url, headers, body):
        raise OSError("the network is off in tests")

    monkeypatch.setattr(web_search, "_transport", _offline)


@pytest.fixture
def no_builtins(db):
    """The repo's built-in procedures (`procedures/builtin/*.yaml`, procedures ticket 15) are
    loaded on `migrate`, so the test database starts with them. A test about the loader or about
    an empty procedure list asks for this to start from none."""
    from procedures.models import Procedure

    Procedure.objects.filter(household__isnull=True).delete()


def pytest_configure(config):
    config.addinivalue_line(
        "markers", "live_model: reaches the real Gemini API (the live eval only; off by default)"
    )


@pytest.fixture(autouse=True)
def _no_agent_model(request, monkeypatch):
    """No agent test reaches Google (engine-brain ticket 02): the agent runtime's only transport
    fails as unreachable, unless the test is the live eval (`@pytest.mark.live_model`, itself
    skipped unless LEGION_AGENT_EVAL_LIVE is set)."""
    if request.node.get_closest_marker("live_model"):
        return
    from agents.runtime import model

    def _offline(*args, **kwargs):
        raise model.ModelFailure("the network is off in tests")

    monkeypatch.setattr(model.UrllibTransport, "lines", _offline)
    monkeypatch.setattr(model.UrllibTransport, "request", _offline)
