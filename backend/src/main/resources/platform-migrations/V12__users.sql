-- Users of the application, their roles and their sign-in sessions. A role is the code of a role requirement,
-- or the built-in ADMIN. Users are never deleted, only deactivated, so a user name is never given to someone else.
create table sec_user (
    id                   bigint generated always as identity primary key,
    username             text not null unique,
    display_name         text not null,
    password_hash        text not null,
    must_change_password boolean not null default true,
    active               boolean not null default true,
    failed_logins        integer not null default 0,
    locked_until         timestamptz,
    last_login_at        timestamptz,
    created_at           timestamptz not null default now()
);

create table sec_user_role (
    user_id bigint not null references sec_user,
    role    text not null,
    primary key (user_id, role)
);

-- Only a hash of the token is kept, so reading this table does not let anyone sign in.
create table sec_session (
    token_hash text primary key,
    user_id    bigint not null references sec_user,
    expires_at timestamptz not null
);

create index sec_session_user on sec_session (user_id);

revoke delete on sec_user from app_runtime;
