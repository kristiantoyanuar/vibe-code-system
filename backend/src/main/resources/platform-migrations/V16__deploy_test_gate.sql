-- The deploy gate (docs/test-automation-design.md): a deploy runs the service's whole test set first.
-- Where a run came from: the gate of a deploy, or asked for with service_test. Existing rows are manual.
-- Adding a column does not touch the rows, so the keep triggers on adm_test_run do not fire.
alter table adm_test_run add column source text not null default 'manual' check (source in ('deploy', 'manual'));

-- What a deployed version says about its tests. A version is still only added, never edited.
-- gate_run_id: the run that let it through (null if the tests were skipped, or the service had none).
-- tests_skipped_reason: why the caller skipped the gate (skip_tests); a version with a reason did not pass the tests.
-- Versions made before this keep both null: nothing is known about their tests.
alter table adm_service_version
    add column gate_run_id bigint references adm_test_run,
    add column tests_skipped_reason text check (tests_skipped_reason is null or length(btrim(tests_skipped_reason)) > 0);
