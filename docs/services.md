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
| `service_deploy` | Starts the draft, saves it as the next version, switches | Yes |
| `service_deploy` with `dry_run` | Starts the draft beside the live version, checks it as a deploy would, throws it away. Saves nothing | No |
| `service_logs` | The newest log lines of a service, with the version that wrote each | No |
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
  with `dev.superengineer.api.Users`. See `users-and-sign-in.md`.
- Only the application's own libraries. No new ones without rebuilding the box.
- Process actions are beans of type `dev.superengineer.api.Action`, named after the action. Runs are started and
  completed with `dev.superengineer.api.Processes`, inside a transaction.
- Deploy is refused if it does not compile or start, if another service offers the same action, or if it drops an
  action that waiting runs may call. The old version keeps serving.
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

The master copy is in the box's database, and database backups include it. Each deploy is also committed to a
read-only Git repository: see `git-copy-design.md`.

## Not built

Service tests (planned: `development-tooling-design.md`, step 1b), settings and secrets for outside systems, services calling each other, extra
libraries, and detection of old versions that stay in memory.
