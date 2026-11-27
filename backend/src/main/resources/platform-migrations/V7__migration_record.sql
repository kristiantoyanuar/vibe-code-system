-- The application's own migrations, applied while the box runs. Rows are only ever added.
create table adm_migration (
    number             integer primary key,
    name               text not null unique,
    script             text not null,
    note               text not null,
    data_model         text not null,
    data_model_version integer not null,
    applied_at         timestamptz not null default now()
);

create function adm_migration_refuse() returns trigger language plpgsql as $$
begin
    raise exception 'the migration record cannot be edited or deleted (% on %)', tg_op, tg_table_name;
end
$$;

create trigger keep_migration before update or delete on adm_migration
    for each row execute function adm_migration_refuse();
create trigger keep_all_migrations before truncate on adm_migration
    execute function adm_migration_refuse();

-- The roles are made by DatabaseSetup before migrations run.
revoke insert, update, delete on adm_migration from app_runtime;
revoke insert, update, delete on platform_schema_history from app_runtime;
-- app_builder writes the record in the same transaction as the migration itself.
grant select, insert on adm_migration to app_builder;
