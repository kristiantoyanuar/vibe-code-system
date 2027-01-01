-- No-reply email (docs/customization-design.md, section 2).

alter table sec_user add column email text;
create unique index sec_user_email on sec_user (lower(email));

-- Passwords of outside systems, encrypted with a key that is not in the database (Secrets.java). Only the one in use
-- is kept: history holds no secret.
create table adm_secret (
    name       text primary key,
    sealed     text not null,
    updated_at timestamptz not null default now()
);

-- Each save is a version; the highest is in use. Versions are only added.
create table adm_mail_settings_version (
    version    integer primary key check (version > 0),
    settings   jsonb not null,
    reason     text not null,
    changed_by text,
    created_at timestamptz not null default now()
);

create table adm_mail_template_version (
    name       text not null check (name ~ '^[a-z][a-z0-9-]{1,49}$'),
    version    integer not null check (version > 0),
    subject    text not null,
    body       text not null,
    reason     text not null,
    changed_by text,
    created_at timestamptz not null default now(),
    primary key (name, version)
);

create trigger keep before update or delete on adm_mail_settings_version for each row execute function req_refuse();
create trigger keep_all before truncate on adm_mail_settings_version execute function req_refuse();
create trigger keep before update or delete on adm_mail_template_version for each row execute function req_refuse();
create trigger keep_all before truncate on adm_mail_template_version execute function req_refuse();
revoke update, delete on adm_mail_settings_version, adm_mail_template_version from app_runtime;

-- The outbox and the send log. A message is written in the caller's transaction and sent after it commits. The text
-- is cleared once it is sent: the log keeps who, what subject and when.
create table adm_mail (
    id              bigint generated always as identity primary key,
    recipient       text not null,
    subject         text not null,
    body            text,
    source          text not null,
    state           text not null default 'queued' check (state in ('queued', 'sent', 'failed')),
    attempts        integer not null default 0,
    next_attempt_at timestamptz not null default now(),
    last_error      text,
    created_at      timestamptz not null default now(),
    sent_at         timestamptz
);

create index adm_mail_due on adm_mail (next_attempt_at) where state = 'queued';
