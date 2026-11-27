-- Services: Java code written while the application runs. A draft is edited; a deployed version is kept as it was.
create table adm_service (
    name         text primary key,
    live_version integer,
    created_at   timestamptz not null default now()
);

create table adm_service_file (
    service text not null references adm_service on delete cascade,
    path    text not null,
    content text not null,
    primary key (service, path)
);

create table adm_service_version (
    service    text not null references adm_service,
    version    integer not null,
    files      jsonb not null,
    note       text not null,
    created_at timestamptz not null default now(),
    primary key (service, version)
);

create function adm_service_version_refuse() returns trigger language plpgsql as $$
begin
    raise exception 'deployed service versions cannot be edited or deleted (% on %)', tg_op, tg_table_name;
end
$$;

create trigger keep_service_version before update or delete on adm_service_version
    for each row execute function adm_service_version_refuse();
create trigger keep_all_service_versions before truncate on adm_service_version
    execute function adm_service_version_refuse();

revoke update, delete on adm_service_version from app_runtime;
