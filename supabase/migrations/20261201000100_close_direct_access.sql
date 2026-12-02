-- #555: close direct anon/authenticated access to the database. Forward migration, idempotent.
--
-- Why. The first migrations (20260825*) granted the `authenticated` role every table privilege and
-- added a `household_all` policy per table on `private.is_household_member()`. That rule answers
-- "is the caller in ANY household", and since ADR 0045 one database holds more than one household,
-- so any signed-in member of any household could read and write every household's rows through
-- PostgREST. The engine (Django, role `legion_engine`, BYPASSRLS) is the only writer and reader
-- (ADR 0044): no client has any business talking to the tables directly. The same lock-down was
-- applied by hand to production on 2026-12-01 (script reviewed, dry-run proven); this file puts it
-- in the repo so a fresh clone, a rebuilt project or a stranger's clone-and-run ends in that state.
--
-- End state, for every user schema (all except pg_*, information_schema and Supabase-managed ones):
--   * anon and authenticated hold no table, view or sequence privilege and no CREATE;
--   * USAGE on a schema stays only for `public` (keepalive() needs it);
--   * no policy mentions private.is_household_member(); RLS stays ENABLED, so a future accidental
--     GRANT returns zero rows instead of everything;
--   * anon may EXECUTE public.keepalive() and nothing else: no other RPC-callable function is
--     reachable by anon, authenticated or PUBLIC;
--   * new objects created by `postgres` in public are not auto-granted, and new functions created by
--     `legion_engine` get no PUBLIC EXECUTE (a GLOBAL default: a per-schema one cannot remove the
--     built-in PUBLIC grant).
-- It also REPLACES private.apply_household_rls(), the helper every aspect migration called, so no
-- later migration can re-grant or re-create the policy by calling it.
--
-- Safe to run anywhere: every role and object is looked up first (a plain Postgres with no `anon`
-- role, or no `legion_engine`, simply has nothing to revoke), and running it again changes nothing.
-- On a rebuilt project the older 20260825* files still run first and grant; this one runs after and
-- takes it all back. Trigger functions are left alone: PostgREST does not expose them.
-- service_role is out of scope (its key is secret and bypasses RLS by design).
--
-- Not touched, deliberately: the `receipt-photos` storage policies of 20260827000400 (the storage
-- schema is Supabase-managed; ADR 0089 retired receipt photos). tests/test_no_direct_access.py
-- guards everything else.

create schema if not exists private;

-- 1. The helper no longer grants or creates a policy. It only turns RLS on and makes sure the two
--    client roles hold nothing on the table, so a stray caller leaves a table locked, not open.
create or replace function private.apply_household_rls(target regclass)
    returns void
    language plpgsql
    set search_path = ''
as $$
declare
    r text;
begin
    execute format('alter table %s enable row level security', target);
    foreach r in array array['anon', 'authenticated'] loop
        if exists (select 1 from pg_catalog.pg_roles where rolname = r) then
            execute format('revoke all on %s from %I', target, r);
        end if;
    end loop;
end;
$$;

comment on function private.apply_household_rls(regclass) is
    'Enables RLS on a table and revokes anon/authenticated access to it. Replaced by #555: it used to '
    'grant authenticated full access plus a household_all policy, which let any member of any '
    'household read every household. The engine is the only client of the tables (ADR 0044).';

do $$
declare
    r record;
    us oid[];
    owner_role name;
    client_roles name[];
    role_list text;
    bad text;
begin
    select array_agg(rolname) into client_roles
    from pg_catalog.pg_roles where rolname in ('anon', 'authenticated');
    if client_roles is null then
        return;  -- plain Postgres: no client roles exist, nothing can hold a grant.
    end if;
    select string_agg(quote_ident(x), ', ') into role_list from unnest(client_roles) x;

    select array_agg(oid) into us from pg_catalog.pg_namespace
    where nspname not like 'pg\_%'
      and nspname not in ('information_schema', 'auth', 'storage', 'realtime', 'graphql',
                          'graphql_public', 'vault', 'extensions');

    -- 2. Policies on private.is_household_member(), in every user schema. RLS stays on.
    for r in
        select schemaname, tablename, policyname from pg_catalog.pg_policies
        where schemaname::text::regnamespace::oid = any (us)
          and (coalesce(qual, '') like '%is_household_member%'
               or coalesce(with_check, '') like '%is_household_member%')
    loop
        execute format('alter table %I.%I enable row level security', r.schemaname, r.tablename);
        execute format('drop policy %I on %I.%I', r.policyname, r.schemaname, r.tablename);
    end loop;

    -- 3. Tables, views and sequences whose ACL names anon/authenticated. Only those: a blanket
    --    REVOKE ... ON ALL TABLES would materialise the NULL ACL of every other relation. The
    --    revoke runs as the owner so it removes the entries the owner granted.
    for r in
        select c.oid::regclass as rel, c.relkind, pg_catalog.pg_get_userbyid(c.relowner) as owner
        from pg_catalog.pg_class c
        where c.relnamespace = any (us) and c.relkind in ('r', 'v', 'm', 'p', 'f', 'S')
          and exists (select 1 from aclexplode(c.relacl) a
                      where a.grantee in (select oid from pg_catalog.pg_roles
                                          where rolname = any (client_roles)))
    loop
        if r.owner <> current_user then execute format('set local role %I', r.owner); end if;
        execute format('revoke all on %s %s from %s',
                       case when r.relkind = 'S' then 'sequence' else 'table' end, r.rel, role_list);
        execute 'reset role';
    end loop;

    -- 4. Schemas: no CREATE anywhere, no USAGE except on public (keepalive).
    for r in
        select n.nspname, pg_catalog.pg_get_userbyid(n.nspowner) as owner, x as role_name
        from pg_catalog.pg_namespace n cross join unnest(client_roles) x
        where n.oid = any (us)
          and (has_schema_privilege(x, n.oid, 'CREATE')
               or (n.nspname <> 'public' and has_schema_privilege(x, n.oid, 'USAGE')))
    loop
        if r.owner <> current_user then execute format('set local role %I', r.owner); end if;
        if r.nspname = 'public' then
            execute format('revoke create on schema public from %I', r.role_name);
        else
            execute format('revoke all on schema %I from %I', r.nspname, r.role_name);
        end if;
        execute 'reset role';
    end loop;

    -- 5. RPC-callable functions (not trigger functions, not extension members) a client role can
    --    still reach: revoke from PUBLIC and both roles. Runs after step 4, so only schemas the
    --    roles can still use (public) are in scope: helpers in private stay as they are.
    for r in
        select p.oid::regprocedure as fn, pg_catalog.pg_get_userbyid(p.proowner) as owner
        from pg_catalog.pg_proc p
        where p.pronamespace = any (us) and p.prokind = 'f' and p.prorettype <> 'trigger'::regtype
          and not exists (select 1 from pg_catalog.pg_depend d
                          where d.classid = 'pg_proc'::regclass and d.objid = p.oid
                            and d.deptype = 'e')
          and exists (select 1 from unnest(client_roles) x
                      where has_schema_privilege(x, p.pronamespace, 'USAGE')
                        and has_function_privilege(x, p.oid, 'EXECUTE'))
    loop
        if r.owner <> current_user then execute format('set local role %I', r.owner); end if;
        execute format('revoke execute on function %s from public, %s', r.fn, role_list);
        execute 'reset role';
    end loop;

    -- The old membership check, by name: step 4 may already have hidden it behind schema USAGE.
    if to_regprocedure('private.is_household_member()') is not null then
        select pg_catalog.pg_get_userbyid(proowner) into owner_role
        from pg_catalog.pg_proc where oid = 'private.is_household_member()'::regprocedure;
        if owner_role <> current_user then execute format('set local role %I', owner_role); end if;
        execute format('revoke execute on function private.is_household_member() from public, %s',
                       role_list);
        execute 'reset role';
    end if;

    -- 6. keepalive(): anon alone may call it (the keepalive workflow posts it with the anon key;
    --    it returns the server clock and touches no data).
    if to_regprocedure('public.keepalive()') is not null then
        select pg_catalog.pg_get_userbyid(proowner) into owner_role
        from pg_catalog.pg_proc where oid = 'public.keepalive()'::regprocedure;
        if owner_role <> current_user then execute format('set local role %I', owner_role); end if;
        execute format('revoke execute on function public.keepalive() from public, %s', role_list);
        if 'anon' = any (client_roles) then
            execute 'grant execute on function public.keepalive() to anon';
        end if;
        execute 'reset role';
    end if;

    -- 7. Default privileges. `postgres` creates objects from the dashboard and old migrations: no
    --    auto-grant to the client roles. `legion_engine` creates every Django function: no PUBLIC
    --    EXECUTE on any new one, which only the GLOBAL form can express.
    if exists (select 1 from pg_catalog.pg_roles where rolname = 'postgres')
       and pg_has_role(current_user, 'postgres', 'member') then
        execute format('alter default privileges for role postgres in schema public '
                       'revoke all on tables from %s', role_list);
        execute format('alter default privileges for role postgres in schema public '
                       'revoke all on sequences from %s', role_list);
        execute format('alter default privileges for role postgres in schema public '
                       'revoke execute on functions from %s', role_list);
    end if;
    if exists (select 1 from pg_catalog.pg_roles where rolname = 'legion_engine')
       and pg_has_role(current_user, 'legion_engine', 'member') then
        execute 'alter default privileges for role legion_engine revoke execute on functions from public';
    end if;

    -- 8. Guard: anything left over aborts the whole migration.
    select string_agg(x || ':' || n.nspname || '.' || c.relname || ':' || p, ', ') into bad
    from pg_catalog.pg_class c
    join pg_catalog.pg_namespace n on n.oid = c.relnamespace and n.oid = any (us)
    cross join unnest(client_roles) x
    cross join unnest(array['SELECT','INSERT','UPDATE','DELETE','TRUNCATE','REFERENCES','TRIGGER']) p
    where c.relkind in ('r', 'v', 'm', 'p', 'f')
      and (has_table_privilege(x, c.oid, p)
           or (p in ('SELECT', 'INSERT', 'UPDATE', 'REFERENCES')
               and has_any_column_privilege(x, c.oid, p)));
    if bad is not null then raise exception '#555 guard: table privileges left: %', bad; end if;

    select string_agg(x || ':' || n.nspname || '.' || c.relname, ', ') into bad
    from pg_catalog.pg_class c
    join pg_catalog.pg_namespace n on n.oid = c.relnamespace and n.oid = any (us)
    cross join unnest(client_roles) x
    where c.relkind = 'S'
      and (has_sequence_privilege(x, c.oid, 'USAGE') or has_sequence_privilege(x, c.oid, 'SELECT')
           or has_sequence_privilege(x, c.oid, 'UPDATE'));
    if bad is not null then raise exception '#555 guard: sequence privileges left: %', bad; end if;

    select string_agg(x || ':' || p.oid::regprocedure::text, ', ') into bad
    from pg_catalog.pg_proc p
    cross join unnest(client_roles) x
    where p.pronamespace = any (us) and p.prorettype <> 'trigger'::regtype and p.prokind = 'f'
      and not exists (select 1 from pg_catalog.pg_depend d
                      where d.classid = 'pg_proc'::regclass and d.objid = p.oid
                        and d.deptype = 'e')
      and has_schema_privilege(x, p.pronamespace, 'USAGE')
      and has_function_privilege(x, p.oid, 'EXECUTE')
      and not (x = 'anon' and p.oid = to_regprocedure('public.keepalive()'));
    if bad is not null then raise exception '#555 guard: function EXECUTE left: %', bad; end if;

    if exists (
        select 1 from pg_catalog.pg_policies
        where schemaname::text::regnamespace::oid = any (us)
          and (coalesce(qual, '') like '%is_household_member%'
               or coalesce(with_check, '') like '%is_household_member%')
    ) then
        raise exception '#555 guard: is_household_member() policies still present';
    end if;
end $$;
