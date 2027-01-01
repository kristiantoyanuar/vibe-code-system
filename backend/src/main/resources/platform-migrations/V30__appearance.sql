-- How the platform looks, set through MCP (docs/customization-design.md). Each save is a version holding every
-- setting that differs from the default; the highest version is the one in use. Versions are only added.

create table adm_appearance_version (
    version    integer primary key check (version > 0),
    settings   jsonb not null,
    reason     text not null,
    changed_by text,
    created_at timestamptz not null default now()
);

create trigger keep before update or delete on adm_appearance_version for each row execute function req_refuse();
create trigger keep_all before truncate on adm_appearance_version execute function req_refuse();
revoke update, delete on adm_appearance_version from app_runtime;
