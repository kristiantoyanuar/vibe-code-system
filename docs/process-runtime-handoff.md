# Handoff: running processes (jBPM)

27 November 2026. For whoever continues this work. Read `process-runtime-design.md` first (agreed with the
user), then `bpmn-deployment-experiment.md` (what was tested, and the traps found).

## State

| Step | State |
| --- | --- |
| 0. Java library cache | Done |
| 1. Condition reader (`Condition.java`) | Done and installed. The user has not said they reviewed it |
| 2. Checks when BPMN is saved (`ProcessReader.java`, `ProcessContract.java`) | Done and installed. Same |
| 3. Loading at save and startup | **Next** |
| 4. Journal tables, submit, approve, reject, post | |
| 5. A simple screen | |

No BPMN process is saved in the real box. Nothing runs processes. The test case is General Ledger journal
approval, not the inventory example still named in `PLAN.md`.

## Step 3

- A registry of loaded processes by name and version. Load on save, and at startup load the newest version and
  every version with waiting runs. One version failing to load must not stop the application; report it in health.
- `ProcessReader.read(name, version, text)` already returns the process with conditions attached.
  `ProcessCheck.load` shows how to make a `BpmnProcess` from it.
- Version 1 of a new save must be loaded only after its transaction commits.
- Protect saved BPMN versions from update and delete (new Flyway file, `V6__...`).
- Test: save version 2 without restart, restart, and **store a `BigDecimal` value (`amount`) through
  `JDBCProcessInstances`**. Only `Long` has been stored so far.
- The `process_save` description in the MCP server and `README.md` say nothing runs yet. Update them.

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
