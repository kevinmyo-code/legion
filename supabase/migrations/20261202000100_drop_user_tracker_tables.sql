-- Drop the four retired user-tracker tables: user_records, user_field_defs, user_record_types,
-- user_aspects (engine-brain ticket 15's generic tracker, cut 2026-11-24).
--
-- Why a hand SQL file and not a Django migration. Django's migration state already forgot the four
-- models (homes 0003, state only), so there is no model left to DeleteModel. A RunSQL DROP TABLE
-- would be a destructive migration, and deploy/ship_checks.py refuses those on purpose. Kevin
-- approved this drop on 2026-12-02 after the production row counts read 0 / 0 / 0 / 0; this file is
-- the reviewed script, applied by hand (never by the engine ship), like the lock-down of
-- 20261201000100_close_direct_access.sql.
--
-- Safety, in order:
--   * one transaction: any failure leaves all four tables in place;
--   * a pre-check aborts the whole thing if any of the four holds a row, so a table that gained
--     data since the count was taken is never dropped;
--   * children before parents (the FK chain is user_aspects <- user_record_types <-
--     user_field_defs / user_records), no CASCADE, so Postgres also refuses if anything else still
--     depends on one of them;
--   * IF EXISTS makes a second run, or a project that never had them, a no-op.
--
-- The model-less tables are still created by homes 0002 on a fresh database (never edit an applied
-- migration), so a clone-and-run database has them until this file runs. They are empty and
-- unreachable by any route, tool or model either way.
--
-- ROLLBACK. The tables were empty, so nothing is lost by the drop and nothing needs restoring but the
-- shape. Authoritative DDL: `python manage.py sqlmigrate homes 0002_user_records`. Its shape, from
-- server/homes/migrations/0002_user_records.py (each also has `household_id uuid not null` with a
-- foreign key to the Django household table, and created_at / updated_at `timestamptz not null
-- default now()`, deleted_at `timestamptz null`, created_at_client / updated_at_client
-- `timestamptz not null`, origin_guid `text not null`, id `uuid primary key`):
--   user_aspects      name text, icon text default '', color text default '', position integer default 0,
--                     archived boolean default false, archived_at timestamptz null
--   user_record_types aspect_id uuid -> user_aspects, name text, primary_amount_field text null,
--                     primary_due_date_field text null
--   user_records      record_type_id uuid -> user_record_types, due_at timestamptz null,
--                     amount_cents bigint null, search_text text default '', provenance text default 'USER',
--                     payload jsonb default '{}', trashed_at timestamptz null
--   user_field_defs   record_type_id uuid -> user_record_types, name text, type text,
--                     required boolean default false, position integer default 0, config text null
-- Indexes: (household_id, updated_at) on all four, (household_id, record_type_id) on user_records,
-- and a unique (household_id, origin_guid) on all four.

begin;

do $$
declare
    t text;
    n bigint;
begin
    foreach t in array array['user_records', 'user_field_defs', 'user_record_types', 'user_aspects']
    loop
        if to_regclass(format('public.%I', t)) is not null then
            execute format('select count(*) from public.%I', t) into n;
            if n > 0 then
                raise exception 'refusing to drop public.%: it holds % row(s)', t, n;
            end if;
        end if;
    end loop;
end
$$;

drop table if exists public.user_records;
drop table if exists public.user_field_defs;
drop table if exists public.user_record_types;
drop table if exists public.user_aspects;

commit;
