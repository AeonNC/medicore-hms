-- The application's own database account: it can use the data but cannot change the structure or rewrite the audit trail.
--
-- Run as the database owner (for example `postgres`), on the application's database, after changing CHANGE_ME below:
--     psql -h <host> -U postgres -d medicore_hms -f tools/db-roles.sql
-- Run it again after any upgrade that adds a schema: it is safe to repeat.
--
-- Then run the application as `medicore_app` (DB_USERNAME / DB_PASSWORD) and keep the owner only for migrations
-- (DB_MIGRATE_USER / DB_MIGRATE_PASSWORD). Migrations then run as the owner and everything else cannot drop protections.

do $$
begin
  if not exists (select from pg_roles where rolname = 'medicore_app') then
    create role medicore_app login password 'CHANGE_ME' nosuperuser nocreatedb nocreaterole noinherit;
  end if;
end $$;

do $$
declare
  s text;
begin
  execute format('grant connect on database %I to medicore_app', current_database());
  -- Everything the application stores. Not: flyway (migration history), audit (below), public (extensions only).
  for s in select nspname from pg_namespace
           where nspname not like 'pg\_%' and nspname not in ('information_schema', 'public', 'flyway', 'audit') loop
    execute format('grant usage on schema %I to medicore_app', s);
    execute format('grant select, insert, update, delete on all tables in schema %I to medicore_app', s);
    execute format('grant usage, select on all sequences in schema %I to medicore_app', s);
    execute format('alter default privileges in schema %I grant select, insert, update, delete on tables to medicore_app', s);
    execute format('alter default privileges in schema %I grant usage, select on sequences to medicore_app', s);
  end loop;
end $$;

-- The audit trail: add rows and read them. Sealing and checking the hash chain run as the owner through two functions.
grant usage on schema audit to medicore_app;
grant select, insert on audit.audit_log to medicore_app;
revoke update, delete, truncate on audit.audit_log from medicore_app;
grant execute on function audit.seal(int), audit.verify() to medicore_app;

grant usage on schema public to medicore_app;
revoke create on schema public from medicore_app;
