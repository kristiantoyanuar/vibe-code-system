-- Who may use MCP and how they sign in, set in the admin app (docs/mcp-access-design.md).

create table adm_mcp_setting (
    id            boolean primary key default true check (id),
    token_sign_in boolean not null default true,
    oauth_sign_in boolean not null default true,
    -- The OAuth clients switched on, comma separated. The ids are fixed in McpAccess.
    oauth_clients text not null default 'chatgpt,codex'
);
insert into adm_mcp_setting default values;

-- No row: an ADMIN has full access, anyone else none.
create table adm_mcp_user (
    user_id bigint primary key references sec_user (id),
    level   text not null check (level in ('none', 'read', 'full'))
);

create table adm_mcp_token (
    id         bigint generated always as identity primary key,
    user_id    bigint not null references sec_user (id),
    name       text not null check (length(name) between 1 and 100),
    token_hash text not null unique,
    created_at timestamptz not null default now(),
    created_by text not null,
    expires_at timestamptz not null,
    revoked_at timestamptz,
    last_used_at timestamptz
);

create table adm_mcp_use (
    user_id      bigint primary key references sec_user (id),
    last_used_at timestamptz not null
);

-- Who changed access. Never holds a token or its hash. Only added.
create table adm_mcp_event (
    id       bigint generated always as identity primary key,
    at       timestamptz not null default now(),
    actor    text not null,
    kind     text not null check (kind in ('settings', 'level', 'token-created', 'token-revoked')),
    username text,
    detail   text not null check (length(detail) <= 500)
);

create function adm_mcp_event_refuse() returns trigger language plpgsql as $$
begin
    raise exception 'MCP access events cannot be edited or deleted (% on %)', tg_op, tg_table_name;
end
$$;

create trigger keep before update or delete on adm_mcp_event for each row execute function adm_mcp_event_refuse();
create trigger keep_all before truncate on adm_mcp_event execute function adm_mcp_event_refuse();
revoke update, delete on adm_mcp_event from app_runtime;
