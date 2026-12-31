-- The database logins of an installed box (docs/database-passwords-design.md, step C). Run as "postgres" by
-- box/native-install.sh, and by box/check.sh so that the checks run the way a box does. Safe to run again.
--
-- "platform" is not a superuser: it cannot run operating system commands or read the server's files. It may make and
-- rename databases (an import), and it manages app_runtime and app_builder only (their passwords and grants).
do $$
declare
    name text;
begin
    foreach name in array array['platform', 'app_runtime', 'app_builder'] loop
        if not exists (select from pg_roles where rolname = name) then
            execute format('create role %I login', name);
        end if;
    end loop;
end $$;
alter role platform nosuperuser createdb createrole noreplication nobypassrls;
alter role app_runtime nosuperuser nocreatedb nocreaterole noreplication nobypassrls;
alter role app_builder nosuperuser nocreatedb nocreaterole noreplication nobypassrls;
grant app_runtime, app_builder to platform with admin true, inherit true, set true;
