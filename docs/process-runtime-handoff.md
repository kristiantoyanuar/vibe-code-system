# Handoff: running processes (jBPM)

27 November 2026. For whoever continues this work. Read `process-runtime-design.md` first (agreed with the
user), then `bpmn-deployment-experiment.md` (what was tested, and the traps found).

## State

| Step | State |
| --- | --- |
| 0. Java library cache | Done |
| 1. Condition reader (`Condition.java`) | Done and installed. The user has not said they reviewed it |
| 2. Checks when BPMN is saved (`ProcessReader.java`, `ProcessContract.java`) | Done and installed. Same |
| 3. Loading at save and startup (`ProcessRegistry.java`, `V6`) | Done and installed (V6 applied) |
| 4. Journal tables, submit, approve, reject, post | **Next** |
| 5. A simple screen | |

`journal-approval` version 1 is saved in the real box. Nothing runs processes. The test case is General Ledger journal
approval, not the inventory example still named in `PLAN.md`.

## Application tables

There is no data model document any more: the tables are the data model. The design text last proposed is
`gl-data-model-v3.md`. Create tables with the MCP tools `migration_check` and `migration_apply`, not with platform
migrations. They are in
the database schema `app`; Java reads and writes them as `app_runtime`. See `db-migration-design.md`.

## Services (added 27 November 2026)

Step 4 code is no longer part of the platform: write it as a service with the `service_*` tools (`services.md`).
A service supplies `PostJournal` and `ReturnToDraft` and uses `dev.superengineer.api.Processes`.

## Step 3 as built

- `ProcessRegistry`: `newest(name)` is for a new submission, `get(name, version)` for an existing run. Both refuse
  with the reason if the version cannot be used. A broken newest version is never replaced by an older one.
- A save builds the process before storing the text and offers it after the commit.
- Step 4 supplies `PostJournal` and `ReturnToDraft` as `ProcessAction` beans. Without one, the run gets an engine
  error.
- `/api/health` has `processes` (loaded and broken). `processDefinitions` now counts loaded saved processes too.
- `V6` refuses update and delete of saved BPMN, and any truncate of `adm_definition`.
- `RegistryCheck` runs in `box/check.sh` against a throwaway PostgreSQL, before and after a restart. A `BigDecimal`
  amount survives `JDBCProcessInstances` exactly.

## Processes tab in the admin app

Added on 27 November 2026, before step 4: `ProcessReader.flow`, `GET /api/definitions/bpmn/{name}/flow`, and
`FlowView.tsx` with its own layout in `flow.ts`. It shows saved versions only (user choice, no preview). The user
also wants monitoring charts later: the engine drops finished runs, so ask the user whether step 4 should write an
activity record (journal, step, waiting since, who, outcome). Not decided yet.

## Traps found in testing

- Give `JDBCProcessInstances` a `TransactionAwareDataSourceProxy`, or the engine saves outside the
  application's transaction.
- The engine catches errors from actions and returns normally. Check `instance.error()` after every call and
  fail the transaction, or a journal can be posted while its process is in error.
- Lock the business row (`for update`) before reading the process, then check the step still waits. Without the
  lock, two approvals posted the same journal twice.
- Call `activate()`, not only `configure()`, and pass a `StaticApplication`.
- The library constant is spelled `Addons.EMTPY`.
- Never give an author's BPMN or condition text to jBPM, MVEL or FEEL: all of them can run Java. Go through
  `ProcessReader`.
- Spring Boot experiment code is in `experiments/bpmn-runtime/spring/`. It uses MVEL and is for reference only.

## Working here

- Test: `box/check.sh` (offline, does not touch the running box). Test programs are `*Check.java`; there is no
  test library.
- Try changes in a separate container or port before the real box. Records in the real box cannot be removed.
- Before installing: ask the user, `pg_dump` into `backups/`, tag the current image, then
  `docker compose up -d --build --wait`, and compare the data before and after.
- **Never `--no-cache` or `--no-cache-filter`.** Maven Central refuses this network's IPv4 address as an open
  proxy. Do not work around the block; ask the user. See `backups/restore-maven-cache.md`.
- Git: local repository, no remote, first commit on 27 November 2026. Run `git status` before you start and
  show the user `git diff` for review. Commit only when the user asks.
- The user reviews each step before the next, wants simple explanations, and dislikes em dashes.
