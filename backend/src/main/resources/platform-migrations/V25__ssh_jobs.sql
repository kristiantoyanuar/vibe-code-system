-- Every command sent to the remote server over SSH (docs/ssh-tools-design.md). A row is written before the server is
-- contacted and is never deleted. Output stays on the remote server.
create table adm_ssh_job (
    id          text primary key,
    label       text,
    command     text not null,
    cwd         text,
    max_seconds integer not null,
    state       text not null default 'not_started'
                check (state in ('not_started', 'running', 'done', 'failed', 'stopped', 'timed_out', 'lost')),
    exit_code   integer,
    started_by  text not null,
    started_at  timestamptz not null default now(),
    ended_at    timestamptz
);
