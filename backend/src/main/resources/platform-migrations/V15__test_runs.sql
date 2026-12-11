-- Test runs of services (docs/development-tooling-design.md, step 1b). A run and its results are only added, never
-- edited or deleted: they are the evidence that a requirement was proved.
create table adm_test_run (
    id          bigserial primary key,
    service     text not null references adm_service,
    -- rollback: the whole run is one transaction that is rolled back. committed: against a sandbox (later).
    mode        text not null check (mode in ('rollback', 'committed')),
    -- A fingerprint of all the draft's files at the time, and the deployed version with exactly these files, if any.
    files_hash  text not null,
    version     integer,
    outcome     text not null check (outcome in ('passed', 'failed', 'timed out')),
    passed      integer not null,
    failed      integer not null,
    duration_ms integer not null,
    created_at  timestamptz not null default now(),
    foreign key (service, version) references adm_service_version
);

create table adm_test_result (
    run_id      bigint not null references adm_test_run,
    seq         integer not null,
    name        text not null,
    kind        text not null check (kind in ('java', 'scenario')),
    outcome     text not null check (outcome in ('passed', 'failed', 'error', 'skipped')),
    message     text,
    -- Requirement codes this test proved. Only a passing test proves anything.
    proves      text[] not null default '{}',
    duration_ms integer not null,
    detail      jsonb,
    primary key (run_id, seq)
);
create index adm_test_run_service on adm_test_run (service, id desc);

create function adm_test_refuse() returns trigger language plpgsql as $$
begin
    raise exception 'test runs and their results cannot be edited or deleted (% on %)', tg_op, tg_table_name;
end
$$;

create trigger keep before update or delete on adm_test_run for each row execute function adm_test_refuse();
create trigger keep before update or delete on adm_test_result for each row execute function adm_test_refuse();
create trigger keep_all before truncate on adm_test_run execute function adm_test_refuse();
create trigger keep_all before truncate on adm_test_result execute function adm_test_refuse();

revoke update, delete on adm_test_run, adm_test_result from app_runtime;
