# Test automation: the deploy gate

12 December 2026. Status: **gate built** (branch `deploy-test-gate`, awaits review); the automation around it is not.
Part of step 1d of `development-tooling-design.md`; user decision C (11 December 2026): when a service is deployed, its
whole test set runs first and a failure stops the deploy.

## Why

Tests that nobody runs prove nothing. Before this, a test ran only when someone called `service_test`, and a deploy
switched code on the real application after a compile and a start. The gate puts the tests in the way of the switch, so a
version that breaks a test never runs, and the Quality tab's "passed on the live version" means the version had passed its
tests before it went live.

## The flow of `service_deploy`

1. Check the note, `skip_tests` (a reason is needed) and the requirement codes. Nothing has started.
2. Compile and start the draft beside the live version, as before. A failure refuses the deploy; the old version serves.
3. Check that no other service offers the same action and that no needed action is dropped, as before.
4. **The gate**, with `ServiceTester` (rollback mode, one run at a time, 60 s limit, the draft started again with its
   test files):
   - `skip_tests` with a reason: nothing runs; the reason is kept.
   - No tests (no `*Test.java`, no `tests/*.json`): nothing runs; a warning goes in the answer.
   - Otherwise all of them run: the Java tests and every stored scenario. The run is stored with source `deploy`, whether
     it passed or not.
   - Any test that failed, errored, was skipped or timed out, or a test file that does not compile, or a stored scenario
     that no longer reads (a role or code changed): **409, nothing saved or switched**, with a list of each failing test,
     its message and its failing step.
5. Save the version (with `gate_run_id`, or `tests_skipped_reason`), write the links, switch, update the Git copy.
6. The answer says what ran (`tests`) and carries `warnings`.

Because the gate run happens before the switch it has no `version`. The Quality tab matches a run to the live version by
the fingerprint of its files (`test-coverage-design.md`), so after the switch the gate run counts as a pass on the live
version.

## Screens use the same gate (13 December 2026)

`screen_deploy` has the same gate with browser scenarios (`screens-design.md`, "As built, step 6"): all the draft's scenarios
run first; a failure, error, blocked step, skip or time out is a 409 that lists each failing step, with nothing saved;
the run is stored with source `deploy` and a passing one is the version's `gate_run_id`; `skip_tests` needs a reason, which is
kept and repeated as a warning; a screen with no scenarios deploys with a warning. Without the browser add-on a screen that
has scenarios is refused unless it is skipped with a reason. Runs of screens share `adm_test_run` (`V20`).

## What is recorded

| Where | What |
| --- | --- |
| `adm_test_run.source` | `deploy` for the gate, `manual` for `service_test` (`V16`) |
| `adm_service_version.gate_run_id` | The run that let this version through. Null if the tests were skipped or there were none |
| `adm_service_version.tests_skipped_reason` | The reason given with `skip_tests`. Non-empty when set |
| Answer of `service_deploy` | `tests`, `warnings`; a refusal lists the failing tests |

Versions and runs are only added, as before (`V16` adds columns, not updates).

## Assumptions made without the user's answer

The user left these open on 11 December 2026. Both are easy to change; say so if the other way is wanted.

- **A service with zero tests deploys, with a warning.** Refusing would block every new service and every service written
  before tests existed. The warning is in the answer and the Quality tab shows its criteria as not covered.
- **A time out refuses.** A test that does not finish in 60 s gives no evidence, so the deploy waits for the cause to be
  found. `skip_tests` is the way out. The time limit is the runner's default; there is no per-deploy setting.

Others, smaller:

- The refusal is a 409; compile and start errors stay 400.
- A stored scenario file is one scenario object, named by its `name` (not the file), and names must be unique in a service.
- "Not run" lists stored scenarios of the live version only; Java tests are known only after they ran.
- A deploy runs the tests on the draft being deployed, so a test may pass on files that are then saved unchanged: the gate
  tests exactly the files that become the version.
- The gate starts the draft a second time (once for the deploy, once for the test run). Start-up code runs twice, as it
  already does for a dry run and a test run; keep it free of side effects.

## Not built (next steps)

- **Nightly timer.** Run every running service's tests on a schedule and store them (`source` would gain a value such as
  `scheduled`), so a test that fails because something else changed (data, another service) shows up without a deploy.
- **Post-migration runs.** Run the tests of the services that use a table after `migration_apply`.
- **Alerts.** Tell someone when a scheduled run fails, or when a service has no passing run on its live version. Nothing
  is sent anywhere today.
- **A `test_status` tool.** One MCP call: for a service, a requirement code or a release, the latest results, what is stale
  and what has never run, as the Quality tab shows.
- Run by requirement code or release across services, API shape compare, and the sandbox (1c): `development-tooling-design.md`.
- Evidence in `implementation_complete` (decision D, step 2): it should read the gate run.
- A per-deploy time limit, and a gate that runs only the tests touched by the change.
