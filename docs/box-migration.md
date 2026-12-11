# Box to box migration, and admin sign-in

**Status:** design reviewed; steps 2, 3 and 4 built, awaiting review (see the build steps). Step 5 (the move) not done.
**Date:** 10 December 2026

## Goal

Move everything that was built in one box to another box, from the admin app: download an **export** from the old
box, upload it as an **import** to the new one. Docker and native boxes are the same to it.

Because this app can replace a whole box, the admin app gets a **sign-in** first (user decision 2026-12-10: "implement
login for admin, similar to the app's login page"). User decisions of the same day: export and import are built
together, import is a **live restore** (no restart), and the one-off move of the local box to the new VM waits for
this feature.

## What is moved

The whole database `platform`, as `pg_dump -Fc` writes it: the platform tables (requirements, links, modules, roles,
menus, users, process and service versions, the change record, the migration record), schema `app` (the application's
own tables and their data) and jBPM's tables (running process instances).

Not moved:

| Not in the export | Why |
| --- | --- |
| Sign-in sessions (`sec_session`, structure only) | A token of the old box means nothing on the new one. Everyone signs in again, also the person who imported. |
| The Git copy | It is rebuilt from the database (`git-copy-design.md`). After an import it is wiped and rebuilt, so it matches the data. |
| The install password, the public address and certificate | They belong to the machine, not to what was built (`install-password.md`, `public-mcp.md`). |

The export holds **password hashes and all service code**. Whoever has the file has both. The admin app says so on
the download button.

## The file

One `.zip`, named `superengineer-box-<date>.zip`, with two entries:

- `database.dump`: the `pg_dump -Fc` file.
- `manifest.json`: `format` (1), `createdAt`, `postgresMajor`, `platformMigration` (the newest Flyway version in
  `platform_schema_history`), `counts` (requirements, links, modules, users, process versions, service versions,
  migrations, rows per table in schema `app`), and the list of deployed services and saved processes. The manifest
  lets the import refuse early, and lets the screen show what is about to be replaced.

`pg_dump` reads one consistent snapshot, so export is safe while the box is in use. It runs as the platform database
user (`spring.flyway.user`), the same one `DatabaseSetup` uses, because the data belongs to three roles.

## Admin sign-in

### What is protected

Today the admin app and the whole platform API (apart from `/api/s`, `/api/auth`, `/api/menu`, `/api/roles` and
`/api/health`) are behind the install password only (`users-and-sign-in.md`). New: the admin app's API is **separate
from the main app's**, and needs a signed-in user with the role **`ADMIN`** (user decision 2026-12-10: separate the
main app's API and the admin app's API).

The two are told apart by **the port they arrive on**, not by a header:

```
 main app (browser)               admin app (browser)               CLAUDE (MCP client)
        |                                 |                                 |
        v                                 v                                 v
 +--------------------------------------------------------+        +--------------+
 | nginx :8400                                            |        | Caddy :443   |
 |                                                        |        | all but /git/|
 |  /api/auth/ /api/menu /api/roles /api/health /api/s/   |        +------+-------+
 |        -> main app :8080        [open, own sign-in]    |               |
 |  /admin-api/  -> main app :8082 [ADMIN sign-in]        | <-------------+
 |  /admin/      -> admin app files [install password]    |   /mcp -> :8081 [install password]
 |  /api/ (anything else) -> 404, no longer exposed       |
 +--------+----------------------+------------------------+
          |                      |
          v                      v
 +--------------------------------------------+      +----------------+
 | main app (one Java process)                |      | MCP server     |
 |  :8080 main-app API; platform API for MCP  | <----| :8081, calls   |
 |  :8082 admin API: filter needs ADMIN       |      | 127.0.0.1:8080 |
 +--------------------------------------------+      | (not nginx)    |
                                                     +----------------+
```

- **One process, two ports.** Spring opens a second connector on `127.0.0.1:8082`. The same controllers answer on
  both. A filter on that connector (`request.getLocalPort()`) lets through only a session whose user has `ADMIN`:
  `401` without a session, `403` without the role, `403` from another site (`Sessions.fromElsewhere`, as for
  services), `403` with a temporary password. Port 8080 behaves as today.
- **nginx decides what a browser can reach.** `/admin-api/*` goes to 8082 with the prefix removed. The catch-all
  `/api/` location (install password) is **removed**: through nginx a browser reaches only the five open paths on
  8080 and the admin API on 8082. A new platform endpoint is therefore ADMIN-only for browsers by default.
- **The MCP server does not change.** It calls `127.0.0.1:8080` directly (`MainApi`, `HealthTool`), with no sign-in
  and no nginx in the path, as before (no MCP token of its own: user decision 2026-12-09). Port 8080 is bound to
  loopback (`server.address=127.0.0.1`), so only programs on the box can use it.
- **Install password.** `/admin/` and `/mcp` keep it. `/admin-api/` has it too (two gates: the box, then the user).
- **The admin API is public (user decision 2026-12-10).** Caddy now passes `/admin/` and `/admin-api/` on the
  public address, so **export (the whole database, with password hashes and service code) and import (a live
  restore that replaces everything) are reachable from the internet, behind both gates**: the install password,
  then an `ADMIN` session. Keep the install password long and the number of `ADMIN` users small. Mind the size:
  Caddy sets no body limit, so a large upload or download goes through it unchanged. The tunnel route is as before.

Checked against the code on 2026-12-10:

| Question | Answer |
| --- | --- |
| Does the main app use anything outside its five open paths? | No. `frontend/src/api.ts` calls only `/api/auth/{me,login,logout,password}`, `/api/menu` and `/api/roles`. |
| Does the MCP server ever go through nginx? | No. `MainApi` uses `http://127.0.0.1:8080`; `HealthTool` uses `127.0.0.1:8080/api/health` and, for the frontend, `FRONTEND_URL` (an open page). |
| Does anything else call the removed `/api/` location? | **Yes: `install.sh`**, which creates the first ADMIN with `POST $BOX_URL/api/users` (through nginx, with the install password). It must call `http://127.0.0.1:8080/api/users` instead; it runs on the box, so that works. `/api/auth/login` and `/api/auth/password` in the same script are open paths and stay. |

### In the admin app

All its calls move from `/api/...` to `/admin-api/...` (one base path in `api.ts` and the files that write the path
themselves: about 20 places). A sign-in page like the main app's (`frontend/`): sign-in itself stays `/api/auth/login`
(an open path, the same cookie `session`), never the token in the page. A user without `ADMIN` is told so and signed
out. The header gets the user's name and a sign-out button.
The page asks `/api/auth/me` again when the window changes, so an ended session shows at once. A user with a
temporary password can only replace it.

The cookie is shared with the main app (same address): signing in to one signs in to the other, and signing out ends
both. This is not a problem, but it will be written in `users-and-sign-in.md`.

### Getting the first ADMIN

`install.sh` already creates the first ADMIN (changed to call port 8080 directly, see above). On a box without it (a
developer's machine) the MCP tool `user_save` creates one, as today: no sign-in is needed there. **Checked 2026-12-10: the local box has no ADMIN user** (its users
are `accountant`, `approver` and `kristianto`, role `FINANCE_MANAGER`). One must be made before step 2 is installed
there, or its admin app would lock itself out.

The same matters for import: it replaces the users. **An import is refused if the file has no active user with
`ADMIN`**, because the box it lands on would have no way into its admin app. So the local box needs its ADMIN user
*before* it is exported to the VM; the VM's own `admin` is replaced by the file's users.

### Documents that change

`users-and-sign-in.md` ("What is protected": no longer only `/api/s`), `install-password.md`, `CLAUDE.md` (the
2026-11-27 decision line), `installer.md` (what the installer prints), `box/nginx.conf` (the new location, the old one
removed), `install.sh` (first ADMIN through port 8080), the Spring configuration (second connector) and
`admin-frontend/src/api.ts` with every file that writes `/api/` itself.

## Export

`GET /admin-api/export` (port 8082, needs `ADMIN`). The backend runs `pg_dump` into a temporary file, writes the zip, streams it
and removes the file. The admin app's new tab **Box** has a *Download export* button and shows the counts that go
in. It is read only and the first thing to be built.

nginx needs a longer `proxy_read_timeout` on `/admin-api/` for a large database.

### What step 3 built (differences from the text above)

- **Port 8082 only.** `/admin-api/export` and `/admin-api/export/summary` are answered by the controller only when the
  request arrived on the admin port; on 8080 they are `404`, so the MCP server and local programs cannot read the
  database through them.
- **`manifest.json`** is the summary plus `format` and `createdAt`: `format` (1), `createdAt` (ISO, UTC),
  `postgresMajor`, `platformMigration` (newest successful version in `platform_schema_history`, as text), `counts`
  (`requirements`, `links`, `modules`, `users`, `activeAdmins`, `processVersions`, `serviceVersions`, `migrations`,
  `appTables`: rows per table in schema `app`), `services` (name, live version; only deployed ones) and `processes`
  (name, newest version).
- **Same snapshot.** The counts are read in a read-only `REPEATABLE READ` transaction that exports its snapshot, and
  `pg_dump --snapshot=` reads that same one, so the manifest describes exactly the dump even while the box is used.
- **pg_dump options:** `-Fc --no-password --exclude-table-data=sec_session`, host, port and database from
  `spring.datasource.url`, the user and `PGPASSWORD` from `spring.flyway.user` and its password. Properties:
  `export.pg-dump` (program, default `pg_dump`), `export.timeout-minutes` (default 30).
- **Temporary files:** a directory `superengineer-export-*` under `java.io.tmpdir` (mode 700, the dump 600), removed in
  every case. The zip is streamed from it with no length (chunked); the dump is stored, not compressed again.
- **Errors:** `409` while another export runs; `500` with the text "pg_dump not found", "pg_dump failed (exit N): <stderr,
  up to 2000 characters>" or "did not finish within N minutes".
- **The Box tab** downloads with `fetch` and a blob (so that it can show `401`, `403`, `409` and `500`), which a browser
  keeps on disk when large.
- A cookie-based `GET` from another site is not refused (the rule in `Sessions.fromElsewhere` is for changes only, and
  the cookie is `SameSite=Strict`); a page of another site cannot read the answer either way.

## Import: live restore

The running application holds the database open, and keeps what it loaded in memory (`ProcessRegistry`,
`ServiceHost`, the Git copy). Restoring tables under it would leave all three wrong. So the new data is built **beside**
the old and swapped in by name; nothing is changed in place.

**Two phases (user decision 2026-12-10, after the first design):** the user sees what will be replaced before it is.
Phase 1 (*stage*) changes nothing live. Phase 2 (*apply*) replaces the box and needs the typed phrase. All of it is
answered on the admin port 8082 only (`404` on 8080, as for export) and needs a signed-in `ADMIN`, except
`GET /api/import/status`, which tells anybody only `{state, step}`.

### Phase 1: stage, `PUT /admin-api/import`

The zip is the raw request body, `Content-Type: application/zip`, no form. nginx: `client_max_body_size 2g` and
`proxy_request_buffering off` on `/admin-api/` (nothing else changed there).

1. **Receive** into a private temporary directory (`superengineer-import-*`, mode 700, files 600), at most
   `import.max-bytes` (default 2 GiB; `413` at once for a larger `Content-Length`, and reading stops at the limit for
   a body with none). Another content type is `415`.
2. **Open the zip safely.** Exactly two entries, named `database.dump` and `manifest.json`, no directories, no
   others; the names are only compared, never used as paths, so a path like `../x` is simply an entry that should not
   be there. Each entry is cut off at a limit while it is unpacked (the manifest 1 MiB, the dump `import.max-bytes`),
   so a small zip that unpacks huge is refused. `ZipFile` does not check checksums, so the program checks the CRC of
   both entries itself.
3. **Check the manifest.** `format` 1; `postgresMajor` equal to this server's; `platformMigration` equal to this box's
   newest successful Flyway version (both older and newer files are refused, "update the older box first"); every
   count present; **at least one active `ADMIN` in `counts.activeAdmins`**.
4. **Restore beside.** A leftover `platform_import` is dropped, the database is created, and `pg_restore
   --exit-on-error --single-transaction` runs into it as the platform user (owners and grants kept; the password goes in
   `PGPASSWORD`, never on the command line). `import.pg-restore` names another program (for the check);
   `import.timeout-minutes` (default 60) stops it.
5. **Check the copy.** `app_runtime` and `app_builder` exist; the restored `sec_session` rows (there should be none)
   are deleted; the counts, the newest migration and the lists of services and processes counted in `platform_import`
   equal the manifest. The two are made by the same code (`BoxManifest`), as the export's manifest is.
6. **Answer** `{file: <manifest>, live: <manifest of this box now>, stagedAt, bytes}` and stop. On any failure:
   `platform_import` is dropped, the temporary directory is deleted, and the answer is a clear message (`400` for a file
   that is refused or cannot be restored, with `pg_restore`'s error text trimmed to 2000 characters; `500` for the
   program missing or timing out). The log gets the step and the status, not the text, which can hold a row.

`POST /admin-api/import/cancel` (JSON `{}`) drops the staged copy, or a `platform_import` left from before a restart.
The staged state is held in memory; after a restart the database is only a leftover, and the status says so.

### Phase 2: apply, `POST /admin-api/import/apply`

JSON body `{}` and the header `X-Confirm: replace this box`, exactly (else `400`). Valid only while a copy is staged
(else `409`). One of stage, apply, rollback and export runs at a time (`409` otherwise; `BoxOperations`).

1. **Check again.** The staged database is still there with the same id, and its counts still equal the file's
   manifest. Gone or changed: `409`, nothing changed.
2. **Grants, on the copy.** `DatabaseSetup.run` (the start-up code, refactored so that it can be called again) runs on
   `platform_import`: logins, schema `app`, default privileges, the grants and revokes, `run_migration`. *Difference
   from the plan:* done **before** the swap, not after, so that a failure here changes nothing.
3. **Maintenance** (`BoxMaintenance`, a servlet filter on both ports, in front of the admin sign-in). Every request
   except exactly `/api/health` and `/api/import/status` answers `503 {"error":"box is being replaced"}`. Requests that
   are running are counted; the apply waits for them (up to 30 s, property `import.wait-millis` for the check). If
   they do not finish it turns maintenance off and answers `409` with nothing changed.
4. **Swap** (`BoxImport.exchange`), always in a `try/finally` that resumes the pool and ends maintenance:
   suspend the Hikari pool (`spring.datasource.hikari.allow-pool-suspension=true`), soft-evict, wait until no
   connection is in use (30 s, else resume and `409`), connect as the platform user to the database `postgres`, end
   every other session on `platform` (`pg_terminate_backend`), and in **one transaction** rename `platform` to
   `platform_before_<yyyyMMddHHmmss>` (UTC) and `platform_import` to `platform`. Both or neither: PostgreSQL allows
   `ALTER DATABASE ... RENAME` inside a transaction, so the "rename the first one back" step of the plan is not
   needed. Hikari tops its pool up in the background even while suspended, so a new session can appear between ending
   the sessions and the rename; that gives "database is being accessed" (`55006`), and the step ends the sessions again
   and tries up to ten times. Then resume the pool.
5. **Prove.** A new connection through the pool must reach the swapped-in database (its id from
   `pg_stat_activity`), and `BoxManifest` counted through the pool must equal the manifest.
6. **Reload** (still in maintenance): `delete from sec_session`; `ProcessRegistry.reloadAll()` and
   `ServiceHost.loadAll()` (stop every running service, start what the new database says is live; a service that does
   not start shows as broken, as at start, and is listed in `warnings`, not a failure); `GitCopy.rebuild()` (empties
   the repository directory, keeping the directory itself, only if it is empty or a bare repository; then rebuilds).
7. **Undo if 5 or 6 throw.** The same swap in the other direction, the proof against the old counts, a reload of the
   old state (without signing anybody out). The answer says it failed and the box was put back; the staged copy is
   staged again. If the undo itself fails the answer names both databases, and the box needs a person.
8. **Clean up.** Every `platform_before_*` except the one just made is dropped (a failure is a warning). Maintenance
   ends. The answer: `{action, previousDatabase, signedOut: true, processes, services, git, warnings}`.

Sessions are in the database and `sec_session` is exported without rows: **everyone is signed out afterwards,
including the importing admin**, who signs in with a user from the file.

### Status, rollback and delete

- `GET /admin-api/import/status`: to anybody `{state, step}`, with `state` one of `idle`, `staging`, `staged`,
  `applying`, `done`, `failed` (`staging` is the one more than the plan listed: the upload and check take a while).
  Nothing in it reads the database, so it also answers during the swap. For an `ADMIN` (and outside maintenance) it
  adds `staged` (the same summary the stage answered), `previous` (kept databases: name, when, bytes), `error`,
  `result`, `busy`, `maxBytes` and `leftoverStagedDatabase`.
- `POST /admin-api/import/rollback` (JSON `{}`, `X-Confirm`): the newest `platform_before_*` becomes `platform` and the
  live one becomes the new `platform_before_<time>`; same steps 3 to 8 (refused with `409` if there is none, or if it
  has no active `ADMIN`). Sessions are cleared here too: the old ones belong to a database that was live earlier.
- `DELETE /admin-api/import/previous` (`X-Confirm`): drops the kept database(s).
- The kept databases are found by listing `<live>_before_<14 digits>` in `pg_database`.

**No record of imports and no new Flyway migration** (user decision 2026-12-10): the "record of imports" of the first
design is dropped. Each action writes one log line (`import: apply on <host:port> database platform`, no data).

### What it works on

The database server and database named by `spring.datasource.url`, and the databases whose names are made from that
name (`<name>_import`, `<name>_before_<time>`), and nothing else. The names are put into SQL as identifiers, so a name
that is not `[a-z_][a-z0-9_]*` makes an import refuse (the application itself starts as before). `drop` refuses any name that is not one of
those two forms. The check refuses a URL that is not a throwaway one and prints which it acts on.

### Undo and clean-up

The previous database stays as `platform_before_<time>`. The Box tab lists it with *Go back* and *Delete* (both need
the typed phrase). Only one is kept: a later import deletes the older one. It uses disk of its own size on the same
machine, which the screen says.

### Why not restore in place, and why not restart

- In place: tables are emptied and refilled while the app runs, and a failure halfway leaves a box that is part old,
  part new. Rename is all or nothing.
- Restart: needs the service manager to bring the app up again (systemd, OpenRC, Docker restart) and a start-up step
  that restores before Flyway. More parts, and it hides errors until the next start.

## Things to verify before step 4 (import) was coded

- **Who holds connections to `platform`.** The main pool, jBPM's store, `ServiceHost`'s service contexts (they may
  open their own), Flyway at start. Everything must go through the pool this feature suspends, or be closed by it.
  The pool needs `spring.datasource.hikari.allow-pool-suspension=true`.
- **Does the platform database user have the right to create a database and rename one** on both a Docker and a native
  box (it is a superuser by `DatabaseSetup`, so yes, to be confirmed on each).
- **Does a restored copy keep the grants and default privileges** that `DatabaseSetup` sets; if some are missing,
  run the grant part of `DatabaseSetup` after the swap.
- **Running process instances** (jBPM tables) are moved as they are. Nothing starts a run yet (`CLAUDE.md`), so this is
  empty today; the design treats it as part of the data.

## Investigation for step 4 (10 December 2026)

Read from the code, not yet tried on a running box. It answers the four points above and finds three things the design
did not have.

### Who holds connections to `platform`

| Holder | How | For the swap |
| --- | --- | --- |
| The main pool (HikariCP, user `app_runtime`) | Spring's `DataSource`: every `JdbcTemplate`, `ProcessRegistry`, jBPM's store (`kogito.persistence.type=jdbc`), `BoxManifest` | Suspend the pool and evict. `spring.datasource.hikari.allow-pool-suspension=true` is **not set today** and must be. |
| `Migrations` | Its own short connections as `app_builder` (`DriverManager`, closed with try-with-resources) | Gone once running requests have drained (maintenance state). |
| Flyway, KIE Flyway, `DatabaseSetup` | At start only | Not a holder at swap time. |
| `ServiceHost` | Injected `JdbcTemplate`: the pool above. No pool of its own | Nothing extra. But service code has all rights and may open its own connections, so stragglers are ended with `pg_terminate_backend` before the rename. |
| The MCP server | No database connection (it calls port 8080) | Nothing. |

So the swap is: suspend the pool, evict, wait until no connection is in use (with a limit), end any other session on
`platform`, rename, resume, then check that a new connection answers from the new database.

### Rights, and a gap in the native install

- The platform user is a superuser everywhere: `POSTGRES_USER=platform` in the Docker image, `createuser --superuser
  platform` in `native-install.sh`. It can create and rename databases.
- **A rename must be run from another database**, and the restore connects to `platform_import`. Docker allows every
  login (`trust`). The native install writes only two lines to `pg_hba.conf`: `platform` user and `app_runtime`, both
  **for database `platform`**. A login to `postgres` or `platform_import` falls to the distribution's own rules.
  Alpine's default allows 127.0.0.1 without a password; Debian and Ubuntu's default asks for a password (scram), so it
  would fail.
- Change for step 4: the native install trusts `platform` on **all** databases from 127.0.0.1 (it is a superuser that
  can already do everything on `platform`, so this adds nothing). The installer today writes its block only once
  (`grep -q '^# super-engineer'`), so a box installed earlier would not get it: the installer must replace its own
  block between markers.
- **Latent bug found on the way:** `Migrations` logs in as `app_builder` over 127.0.0.1 with no password, and the
  native `pg_hba.conf` has no line for `app_builder`. On Alpine the default rule lets it in (that is why the live VM
  works). On Debian and Ubuntu it is likely refused, which would break the migration tools there. The same block fixes
  it (`host platform app_builder 127.0.0.1/32 trust`). Not yet run on Debian or Ubuntu.

### Grants after a restore

`pg_dump -Fc` and `pg_restore` as superuser carry ownership, `GRANT`s, `ALTER DEFAULT PRIVILEGES` and the function
`public.run_migration`, provided the roles exist; they do on every box (`DatabaseSetup`). Role settings
(`app_builder` search path) belong to the cluster and stay. To be safe the grant statements of `DatabaseSetup` are
run again after the swap: it needs a small refactor so they can be called as a method (today they run only at
start). `BoxImportCheck` compares the privileges of a scratch database before and after a restore.

### What the application keeps in memory

Nearly everything reads the database on each request (menu, changes, implementations, sessions), so it follows the
swap by itself. Three things do not and are reloaded:

- `ProcessRegistry`: three maps (`loaded`, `broken`, `newest`), filled at start. Needs a `reloadAll()`.
- `ServiceHost`: the running service contexts, started in `afterSingletonsInstantiated`. Needs a `loadAll()` that
  stops the running ones and starts those the new database says are live.
- `GitCopy`: wipe the repository, then `update()` rebuilds it.

jBPM's process instances are in the database and move with it; nothing starts a run yet.

### What this changes in the build

| Where | Change |
| --- | --- |
| `application.properties` | `spring.datasource.hikari.allow-pool-suspension=true` |
| `DatabaseSetup` | grants callable as a method |
| `ProcessRegistry`, `ServiceHost`, `GitCopy` | `reloadAll()` / `loadAll()` / wipe and rebuild |
| `box/native-install.sh` | the `pg_hba.conf` block rewritten on every run, trusting `platform` on all databases and `app_builder` on `platform` |
| `docs/installer.md`, `CLAUDE.md` | the `pg_hba` change; the Debian/Ubuntu `app_builder` finding |

Still open: how big an export gets (the box is small today: 4 MB), and disk for the second database during a swap.

### What building step 4 found (10 December 2026)

Checked on a throwaway PostgreSQL 17 cluster with `BoxImportCheck`, and once end to end through the real
`box/nginx.conf`, the real application jar and the same cluster (see "Build steps"). Each line says what the
investigation above claimed and what turned out.

- **Held connections.** The claim stands for the application's own code. Two additions: Hikari tops its pool up in the
  background even while suspended (suspension only blocks `getConnection`), so a new session can appear between ending
  the sessions and the rename: the rename is retried (see apply, step 4). And a connection that was open to a renamed
  database stays attached to that database's data, whatever it is called now, so the swap ends every session first
  and the proof compares the database id, not only the name.
- **Rename.** `ALTER DATABASE ... RENAME` works inside a transaction, so both renames are one atomic step. A session
  on the staged copy makes the second rename fail and the first is rolled back with it (tried: `BoxImportCheck` holds
  a connection to `platform_import` during an apply).
- **Rights.** The platform user could create, rename and drop databases in every test. Only the native install's
  `pg_hba.conf` needed a change (block rewritten on every run). That the new block lets `app_builder` in on Debian
  and Ubuntu is not run there.
- **Grants.** After a plain `pg_restore` the owners and the privileges of `app_runtime` and `app_builder` on every
  table and sequence, the default privileges and the schema privileges are the same as in the exported database
  (`BoxImportCheck` compares a query result of the staged copy with the one taken before the export). Running
  `DatabaseSetup` on the copy is therefore a safety net, as planned, and it runs before the swap, not after.
- **In memory.** What was found to hold database content: `ProcessRegistry` (three maps), `ServiceHost` (running
  contexts and the broken list), `GitCopy` (the repository). What was looked at (a search for fields that hold state, then reading) and holds none: `Sessions`, `AuthController`
  (failed-login counts are columns of `sec_user`), `RunningProcesses`, `RequirementService`, `Migrations`,
  `ServiceSignIn` (a thread-local of the current request), `Dependencies`, the controllers, jBPM's
  `JDBCProcessInstances` (reads the database on each call; the `BpmnProcess` objects are rebuilt by `reloadAll`). The
  frontends hold nothing: the old page asks again and finds itself signed out.
- **After a reload only the newest version of each process is loaded** (older ones only while runs are on them), as at
  start; before the import a running application may have loaded more versions.
- **The 503 on the MCP server.** Its calls to 8080 get the maintenance answer, so `server_health` shows an error for a
  few seconds during an apply.
- **`consumes = JSON` does not stop a body-less POST** when `@RequestBody(required = false)`: an early version of the
  check applied an import by accident through a request with no body. The body is now required.
- **An early refusal of a large body** (`413`, or a file whose zip is refused after the first megabytes) is sent while
  the client is still sending. Tomcat reads and throws away up to 2 MB of the rest; beyond that it closes the
  connection, and the client may then see a reset connection instead of the `413` (the Java HTTP client in the check
  did, once in several runs, with a 9 MB body). The check therefore uses a 1 MiB limit and 1.5 MB bodies. A browser
  talking to a 2 GiB limit through nginx can see the same for a file far over it; nginx's own `413` for a declared size
  over `2g` is answered by nginx before the backend.
- **Spring's JSON-only rule is not a CSRF defence by itself.** What guards a cross-site request is the `SameSite=Strict`
  cookie, the `Sec-Fetch-Site` check on changes, and the `X-Confirm` header (which a browser cannot add cross-site
  without a permission it will not get).

## Build steps (one at a time, review after each)

| Step | What | Check |
| --- | --- | --- |
| 1 | This document | Reviewed |
| 2 | Admin API apart from the main app's: port 8082 and its filter, nginx `/admin-api/` (old `/api/` catch-all removed), `install.sh` fix, sign-in page, header user and sign-out, `api.ts` base; docs updated | **Built 2026-12-10, awaiting review.** `AdminSignInCheck` in `box/check.sh`: on 8082 no session 401, no `ADMIN` 403, `ADMIN` 200; on 8080 as before. Not yet tried on a live box or in a browser. One change to the design: login now sets the cookie for the path `/admin-api` as well as `/api` (the cookie is only sent under its own path) |
| 3 | Export: endpoint, manifest, Box tab with download | **Built 2026-12-10, awaiting review.** `BoxExportCheck` in `box/check.sh`: 401, 403 and 200 on 8082, 404 on 8080, a valid zip, the manifest counts equal the database, `pg_restore --list` accepts the dump, a second export gets 409, no temporary files left, a missing or failing `pg_dump` gives its message. Not yet tried on a live box, through nginx or in a browser. What the file really holds: see "What step 3 built" below |
| 4 | Import in two phases: stage (upload, checks, restore beside), apply (maintenance, swap by rename, reload), rollback, delete previous; Box tab | **Built 2026-12-10, awaiting review.** `BoxImportCheck` in `box/check.sh`, on a throwaway cluster: a round trip (export, change, import: the first state returns in the database, process registry, services and Git copy; the previous database is kept; rollback; a second import keeps one; delete), 19 files that are refused with nothing changed, the access rules, the phrase, a failed apply (copy gone, a session on the copy so the rename fails, a request that does not end, a failure after the swap) leaves the box working and unchanged, `503` during the swap while `/api/health` answers, identical privileges of `app_runtime` and `app_builder`. Not yet tried on a live box, in a browser or in the Docker check image. Also run once through the real nginx.conf and application jar with `curl` |
| 5 | Move the local box to the VM at 191.222.32.221 with it | By hand, on the live box |

## Not built

Moving data forward through platform migrations (a file from older code), leaving out users, moving only parts
(one service, one module), a direct box-to-box transfer (the admin app does not call another box: the file goes
through your own machine), scheduled exports, and a record of who exported or imported
(no author is recorded anywhere yet; an import writes one log line, no data), and a check of free disk space before an
import (the upload, the unpacked dump and the restored copy are on disk at the same time, about three times the file).

## Decided (2026-12-10)

1. The admin API is separate from the main app's: port 8082, path `/admin-api/`, no header mark. It takes the install
   password first and the `ADMIN` sign-in second.
2. A first import version takes only a file with the same newest platform migration.
3. One previous database is kept.
4. An import is refused if the file has no active `ADMIN` user.
5. Import is a live restore (no restart), in two phases: stage, then apply with the typed phrase; same version only;
   everything on port 8082 only. No record table and no new Flyway migration for imports; the kept databases are found
   by their names.

## Done before step 2

The local box has an `ADMIN` user: `kristianto` was given the role next to `FINANCE_MANAGER` (2026-12-10).
