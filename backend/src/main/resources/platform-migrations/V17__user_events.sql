-- What happened to users: created, deactivated, locked, password reset and changed, sessions ended, sign-ins.
-- For the audit and access review of the application (service API, docs/users-and-sign-in.md).
-- Never holds a password, a hash or a token. Only added, never edited or deleted, like the test runs.
-- username is text, not a reference: it names a user that exists (sign-ins of unknown names are not recorded).
-- actor: who did it (a user name, or 'platform-admin' for the admin tools, which know no user).
-- source: where it came from: 'admin-tool' (MCP tools), 'sign-in' (the sign-in itself), 'service:<name>' (service code).
create table sec_user_event (
    id       bigint generated always as identity primary key,
    at       timestamptz not null default now(),
    kind     text not null check (kind in ('created', 'updated', 'deactivated', 'reactivated', 'roles-changed',
                 'locked', 'unlocked', 'password-reset', 'password-changed', 'sessions-ended',
                 'sign-in', 'sign-in-failed', 'sign-out')),
    username text not null,
    actor    text not null,
    source   text not null,
    detail   text check (detail is null or length(detail) <= 500)
);
create index sec_user_event_user on sec_user_event (username, id desc);
create index sec_user_event_kind on sec_user_event (kind, id desc);

create function sec_user_event_refuse() returns trigger language plpgsql as $$
begin
    raise exception 'user events cannot be edited or deleted (% on %)', tg_op, tg_table_name;
end
$$;

create trigger keep before update or delete on sec_user_event for each row execute function sec_user_event_refuse();
create trigger keep_all before truncate on sec_user_event execute function sec_user_event_refuse();

-- The platform and service code connect as the same role, so insert stays; the API is the only intended writer.
revoke update, delete on sec_user_event from app_runtime;
