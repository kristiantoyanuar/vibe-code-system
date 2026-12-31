-- Test cases with a lasting identity, and who started a run (docs/quality-management-plan.md, section 1).
-- Screen and service test files stay the executable source: the catalog only says which case is which over time.

-- Who started a run with service_test or screen_test. Null for a deploy gate and for runs made before this.
alter table adm_test_run add column started_by text;
-- True for a scenario typed into the call, not stored with the service: it can carry the name of a stored case, so it
-- is not evidence. Results made before this keep false: nothing is known about them.
alter table adm_test_result add column adhoc boolean not null default false;

-- One case. The locator says where it is defined: a screen scenario by name, a service scenario by file path, a Java
-- test by class and method. A rename is a new case.
create table adm_test_case (
    id           bigserial primary key,
    subject_kind text not null check (subject_kind in ('service', 'screen')),
    subject      text not null,
    kind         text not null check (kind in ('java', 'scenario')),
    locator      text not null,
    created_at   timestamptz not null default now(),
    unique (subject_kind, subject, kind, locator)
);

-- What the case was, each time its definition changed in a deployed version. requirement_versions holds the version
-- of each code it names, as it read when this revision was catalogued.
create table adm_test_case_revision (
    case_id              bigint not null references adm_test_case,
    revision             integer not null check (revision > 0),
    name                 text not null,
    fingerprint          text not null,
    proves               text[] not null default '{}',
    requirement_versions jsonb not null default '{}',
    artifact_version     integer not null,
    created_at           timestamptz not null default now(),
    primary key (case_id, revision)
);

-- A deployed version that has been read into the catalog, with the fingerprint a run of exactly its files carries.
-- error: why its tests could not be found (for Java, the files do not compile), so that it is not an empty catalog.
create table adm_test_scan (
    subject_kind text not null check (subject_kind in ('service', 'screen')),
    subject      text not null,
    version      integer not null,
    files_hash   text not null,
    error        text,
    created_at   timestamptz not null default now(),
    primary key (subject_kind, subject, version)
);

create table adm_test_scan_case (
    subject_kind text not null,
    subject      text not null,
    version      integer not null,
    case_id      bigint not null,
    revision     integer not null,
    primary key (subject_kind, subject, version, case_id),
    foreign key (subject_kind, subject, version) references adm_test_scan,
    foreign key (case_id, revision) references adm_test_case_revision
);

create trigger keep before update or delete on adm_test_case for each row execute function adm_test_refuse();
create trigger keep before update or delete on adm_test_case_revision for each row execute function adm_test_refuse();
create trigger keep_all before truncate on adm_test_case execute function adm_test_refuse();
create trigger keep_all before truncate on adm_test_case_revision execute function adm_test_refuse();
revoke update, delete on adm_test_case, adm_test_case_revision, adm_test_scan, adm_test_scan_case from app_runtime;
