# Services: the application's Java code, swapped without restart

27 November 2026. Based on `module-reload-experiment.md`.

A **service** is a set of Java files in package `service.<name>`: REST APIs, logic, process actions and connectors.
It is written through MCP, stored in the database, compiled in the box and swapped in while the application runs.
"Module" is not used for this: modules are the groups of requirements.

## Tools

| Tool | Does | Changes what runs |
| --- | --- | --- |
| `service_list` | Services, live version, whether the draft differs, problems | No |
| `service_get` | Draft or version files, versions, APIs and actions | No |
| `service_create` | Makes the empty shell as a draft | No |
| `service_file_save` | Adds, replaces or removes one draft file | No |
| `service_check` | Compiles the draft; errors by file and line. Runs no code | No |
| `service_deploy` | Starts the draft, runs all its tests (the gate), saves it as the next version, switches. A failing test refuses it | Yes |
| `service_deploy` with `dry_run` | Starts the draft beside the live version, checks it as a deploy would, throws it away. Saves nothing, runs no tests, says how many a deploy would run | No |
| `service_logs` | The newest log lines of a service, with the version that wrote each | No |
| `service_test` | Runs all the draft's tests (Java tests and stored scenarios), or the scenarios given, in a transaction that is rolled back, and saves the run | No |
| `service_remove` | Unplugs. A never deployed service is deleted | Yes |

To go back, put the old files into the draft (`service_get` with a version) and deploy again.

## Logs and dry run (11 December 2026)

Service code logs with SLF4J (a logger in package `service.<name>`). `ServiceLogs` keeps the last 2000 lines of each
service **in memory**; a restart clears them. Each line has the version that wrote it, found from the name of the
class loader the thread was using (`<name>-v<version>`). Services log at INFO and above unless the application's
`logging.level.service` says otherwise. `service_logs` filters by level and text and returns the newest lines, oldest
first. `GET /api/services/<name>/logs`.

A **dry run** (`POST /api/services/<name>/dry-run`, `service_deploy` with `dry_run`) compiles and starts the draft
beside the live version, runs the checks a deploy runs (it starts, no other service offers the same action, no action
that waiting runs may call is dropped), and discards it. The live version keeps serving and nothing is saved. **The
draft's start-up code does run, with the application's rights, against the real database**, as in a deploy: keep
start-up code free of side effects. A dry run does not check requirement codes. Its log lines show version "dry run".

## Tests (11 December 2026)

`service_test` (`POST /api/services/<name>/test`) runs the tests of the **draft**, not of what is deployed. Design:
`development-tooling-design.md`, steps 1b and 1d. Without `scenarios` in the call it runs **all** the draft's tests: the
`*Test.java` tests and every stored scenario (below). With `scenarios` in the call it runs those alone (and the Java
tests only with `java: true`). `only` filters either by name. A run asked for here is stored with source `manual`.

**How.** The draft is started beside the live version, with its test files. Everything then runs on one thread in one
database transaction that is **always rolled back**; each test or scenario has its own savepoint, so one cannot leave
anything for the next. Append-only tables do not matter: a rollback is not a delete. The process engine's data source
is transaction aware, so process runs roll back too. One run at a time, with a time limit (default 60 s, at most 300).
The results are saved afterwards in `adm_test_run` and `adm_test_result` (`V15`); both only grow. The admin app's Quality tab reads them (`docs/test-coverage-design.md`): which requirement codes are
proved, the steps of a scenario run (`detail`) and the last ten results of each test. Log lines are not stored.

**What it cannot test.** What happens only at commit (such as deferred constraint triggers). Sequence numbers are used
up. Code that commits on its own connection (`REQUIRES_NEW`) writes real data. Tests run on the real tables with the
application's rights, so they should create the rows they need.

**Java tests.** A class named `*Test` in the service (`JournalTest.java`) with public methods `test...(TestContext t)`.
A test fails if it throws. `TestContext` (`dev.superengineer.api`): `bean(Class)`, `jdbc()`, `as(user, roles...)`,
`call(method, address, body)`, `proves(codes...)`, `check(condition, message)`. Test files are compiled for a test run
and for `service_check`, but are left out of what a deploy or a dry run starts. They stay in the stored version files.

**Scenarios.** JSON given in the call, or stored with the service (next section). `{name, proves: [codes], steps: [...]}`; a step is a request
(`"request": "POST /api/s/journal/journals"`, `body`) or a `query` (one `select`), with `as` (a username and agreed
role codes or `ADMIN`; the user need not exist; kept until the next `as`), `expect` and `save`.

| In a step | Meaning |
| --- | --- |
| `expect.status` | The answer's status. Without it, a request must answer 2xx |
| `expect.json` | Map of path to a check. A plain value means equals; or an object with `exists`, `equals`, `contains`, `matches` (regex), `gt`, `lt`, `size`. Paths: `$`, `.name`, `[0]` |
| `expect.bodyContains`, `rows`, `value` | Text in the answer; number of rows of a query; the first cell of a query |
| `save` | `{"id": "$.id"}` keeps a value for later steps. A query's answer is a list of row objects: `$[0].status` |
| `{name}` | In an address, a body string or a query it is the saved value. In a query it is a bind value, so it cannot change the statement. A string that is only `{name}` keeps the saved value's type |

Steps stop at the first failure; the rest are marked skipped. A scenario is checked before anything runs (steps, roles,
requirement codes), and a mistake is a 400 that stores nothing. Requests go through the draft's own mappings, JSON and
error handling by a small stand-in for the servlet request and response (`TestRequests`), without the application's
sign-in: `as` sets what `Users.current()` answers (and the user API's caller; its changes are rolled back too).

**Proof.** A passing test or scenario proves the requirement codes it names (`proves`) for the draft's files at that
time. The run stores a fingerprint of the files and the deployed version that has exactly these files, if any. A
failing test proves nothing. Step 2 uses this as evidence for `implementation_complete`. Since 11 December 2026 the stored
`proves` of a result holds the codes the test **names**, whatever its outcome (a scenario's declared codes, or the codes a
Java test reached before it failed), so the admin app can trace a failure to its requirements. Only `outcome = 'passed'`
proves: anything that reads `adm_test_result` as evidence must filter on it. The answer of `service_test` still lists
`proves` only for passing tests.

**Log lines.** Lines logged during a run are returned with it, and `service_logs` shows them as version "test run".

## Stored scenarios and the deploy gate (12 December 2026)

Design: `test-automation-design.md`; user decision C of `development-tooling-design.md`.

**Stored scenarios.** A scenario is saved with the service as `tests/<name>.json` (`service_file_save`; the name is lower
case letters, digits, `-` and `_`; no other folders). The file is **one scenario object**, in the format above. It is
checked on save with the same reader as a scenario in a call (steps, roles, requirement codes) and a mistake is a 400
that names the file and stores nothing; two files may not use the same scenario name. Like `README.md` and `*Test.java`
it is part of the version's stored files, so it is versioned, appears in the Git copy, and comes back with a rollback
(the files of an old version are put into the draft and deployed again). It is **not compiled and not in the classes** of
what a deploy or dry run starts. The scenario's result is named after its `name`, not the file.

**The gate.** `service_deploy` (a real one) runs, after the draft has compiled and started, the actions clash check and
the check for dropped actions, and just before the version is saved and switched: **all** the draft's tests, with the
runner of `service_test` (rollback mode, one run at a time, 60 s limit). Any test that fails, errors, is skipped or does
not finish in time, or a test file that does not compile, **refuses the deploy**: 409, nothing is saved or switched, and
the answer lists each failing test with its message and the failing step. The run is stored (source `deploy`) whether it
passed or not. A service with **no tests** deploys, with a warning in the answer (`warnings`) and no run. The answer's
`tests` says what ran (`runId`, `passed`) or was skipped.

**Skipping.** `skip_tests: true` with a non-empty `skip_tests_reason` skips the gate. The reason is stored on the
version (`adm_service_version.tests_skipped_reason`; the version has no `gate_run_id`) and repeated as a warning. `skip_tests`
without a reason is a 400. A passing gate stores the run's id on the version (`gate_run_id`). `V16`; versions are still
only added.

**Source.** `adm_test_run.source` is `deploy` (the gate) or `manual` (`service_test`, the default). The gate run has no
`version` (it ran before the switch). The Quality tab counts a run as on the live version when its `files_hash` equals the
fingerprint of the live version's files (`ServiceTester.hash`, computed again from the stored files), so the gate run, and
a manual run of a draft that equals what runs, count, and a changed draft is stale. The tab shows the source of a run and
lists stored scenarios that have no result as "Not run".

## Documentation

Each service has a `README.md` beside its Java files (not compiled, versioned with them): what it does, requirement
codes, APIs, process actions and tables. The admin app's **Services** tab shows it with the running APIs, the code and
the versions. Deploy does not require it.

## Requirements

`migration_apply`, `process_save` and `service_deploy` must name the requirement codes they implement. See
`implementations.md`.

## Change record

Services are in the change record with requirements (`V10`), written by triggers: creation and deletion, every draft
file as it was and as it became, and which version runs. `service_create`, `service_file_save` and `service_remove`
need a reason; deploy uses its note. The admin app's **Changes** tab shows them, with the changed lines of a file on
request. `change_list` lists a file only by its number of lines.

## Rules

- REST addresses are under `/api/s/<name>`. All need a signed-in user; the service checks the roles itself,
  with `dev.superengineer.api.Users`, which also manages and reads users. See `users-and-sign-in.md`.
- Email: inject `dev.superengineer.api.Mail` (`send`, `sendToUser`, `sendTemplate`, `sendTemplateToUser`). A message is
  sent after the transaction commits, so a test run sends nothing. Set the server with the `mail_*` tools.
- Only the application's own libraries. No new ones without rebuilding the box.
- Process actions are beans of type `dev.superengineer.api.Action`, named after the action. Runs are started and
  completed with `dev.superengineer.api.Processes`, inside a transaction.
- Deploy is refused if it does not compile or start, if another service offers the same action, if it drops an
  action that waiting runs may call, or if any of its tests does not pass (unless `skip_tests` with a reason). The old
  version keeps serving.
- Requests already running finish on the old version. Table changes must work with both: add first, remove later.
- A service that cannot start after a restart does not stop the application. `/api/health` shows it.

## Security

**Service code can do anything the application can, and more than the database logins suggest.** The box's
PostgreSQL accepts local connections without a password, so code could log in as the superuser and change or delete
records that are otherwise protected, or run commands as the database's system user. Reviewing the code before
`service_deploy` is the only protection. Passwords for the database logins would narrow this; not done.

Because the platform API can deploy code and has no sign-in, nginx accepts only the names `127.0.0.1` and `localhost`.

## Where it lives

| Part | Where |
| --- | --- |
| Drafts and versions | `adm_service`, `adm_service_file`, `adm_service_version` (`V9`). Versions cannot be edited or deleted |
| Compile, run, swap | `ServiceCompiler.java`, `ServiceHost.java` |
| API and empty shell | `ServiceController.java`, `ServiceShell.java` |
| What service code may use of the platform | `backend/src/main/java/dev/superengineer/api/` |
| Tests | `ServiceCheck.java` in `box/check.sh` |
| Test runs | `ServiceTester.java`, `TestRequests.java`, `api/TestContext.java`, `V15` |

The master copy is in the box's database, and database backups include it. Each deploy is also committed to a
read-only Git repository: see `git-copy-design.md`.

## Not built

Tests that need a commit (a sandbox: `development-tooling-design.md`, step 1c), running tests by requirement code or
release across services and comparing the shape of an API (rest of step 1d), tests on a timer or after a migration
(`test-automation-design.md`), settings and secrets for outside systems, services calling each other, extra
libraries, and detection of old versions that stay in memory.
