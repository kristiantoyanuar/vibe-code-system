-- Regression suites and runs that cross services and screens (docs/quality-management-plan.md, section 2).

-- A suite's draft: what will be in the next revision. Archived, never deleted.
create table adm_test_suite (
    id             bigserial primary key,
    name           text not null unique,
    purpose        text not null,
    cases          bigint[] not null default '{}',
    draft_revision integer not null default 1,
    archived_at    timestamptz,
    archive_reason text,
    created_at     timestamptz not null default now()
);

-- A published revision pins the revision of each case. cases: [{"caseId": 1, "revision": 2}], in order.
create table adm_test_suite_revision (
    suite_id   bigint not null references adm_test_suite,
    revision   integer not null check (revision > 0),
    name       text not null,
    purpose    text not null,
    cases      jsonb not null,
    created_at timestamptz not null default now(),
    primary key (suite_id, revision)
);

-- The parent of a run of several services and screens. The manifest is fixed when it is asked for. Its number comes
-- from the same sequence as a run's, so that "run #19" means one thing.
create table adm_test_batch (
    id             bigint primary key default nextval('adm_test_run_id_seq'),
    request_key    text unique,
    target_kind    text not null check (target_kind in ('suite', 'requirement', 'release')),
    target         text not null,
    suite_revision integer,
    manifest       jsonb not null,
    uncovered      jsonb not null default '[]',
    state          text not null default 'queued' check (state in ('queued', 'running', 'done', 'interrupted')),
    outcome        text check (outcome in ('passed', 'failed')),
    passed         integer not null default 0,
    failed         integer not null default 0,
    skipped        integer not null default 0,
    problems       jsonb not null default '[]',
    started_by     text,
    retry_of       bigint references adm_test_batch,
    created_at     timestamptz not null default now(),
    finished_at    timestamptz
);

-- on_live: the child ran what was live when it ran. One that ran an older version (a retry of a pinned list) says
-- nothing about what runs now, so it never becomes a test's latest result.
create table adm_test_batch_run (
    batch_id bigint not null references adm_test_batch,
    run_id   bigint not null references adm_test_run,
    on_live  boolean not null,
    primary key (batch_id, run_id)
);

create trigger keep before update or delete on adm_test_suite_revision for each row execute function adm_test_refuse();
create trigger keep before update or delete on adm_test_batch_run for each row execute function adm_test_refuse();
revoke update, delete on adm_test_suite_revision, adm_test_batch_run from app_runtime;
