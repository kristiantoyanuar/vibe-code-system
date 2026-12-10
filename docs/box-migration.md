# Box to box migration, and admin sign-in

**Status:** design reviewed; steps 2 and 3 built, awaiting review (see the build steps). Steps 4 and 5 not built.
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

### Steps

1. **Upload.** `PUT /admin-api/import` with the file as the request body (not a form: one stream, no parser). Needs
   `ADMIN`, the same-site check and the typed phrase *replace this box* sent in a header. nginx: `client_max_body_size`
   raised on `/admin-api/` only (default is 1 MB).
2. **Check the file.** Zip with both entries, `format` 1, the same PostgreSQL major version, at least one active
   user with `ADMIN` (the manifest counts them), and the **same newest platform migration** as this box's own code. A file made by newer code is refused ("update this box first"); a file
   from older code too, in this first version ("update the old box first, or export again"). Moving data forward
   through migrations is for later.
3. **Restore beside.** Create database `platform_import`, run `pg_restore` into it as the platform database user with
   owners and grants kept (the roles `app_runtime` and `app_builder` already exist on every box: `DatabaseSetup`).
4. **Check the copy.** The counts in the manifest equal the counts in `platform_import`; the schema history matches. If
   not, drop `platform_import` and stop. **Nothing live has changed yet.** The screen shows why.
5. **Maintenance.** From now every request on both ports except `/api/health` and the import status answers `503`
   "box is being replaced". (The MCP server's calls on 8080 get it too, so Claude sees "being replaced", not odd data.) The import waits (up to 30 seconds) for requests that are already running.
6. **Swap.** Suspend the connection pool and close its connections, end any other connection to `platform`, then in
   one go: rename `platform` to `platform_before_<time>` and `platform_import` to `platform`. Open the pool again;
   it now reaches the new data. Renames are instant, so the box is without data for a moment only.
7. **Reload.** `ProcessRegistry` and `ServiceHost` drop what they hold and load again from the database, as at start
   (a service that no longer compiles shows as broken, as today). The Git copy repository is wiped and rebuilt.
   A line is added to a small record of imports (when, the manifest, the name of the kept database) in the new
   database.
8. **Maintenance off.** The answer says what was loaded and what is broken. The admin app returns to the sign-in page:
   the old sessions are gone and the users are those of the file.

If step 6 or 7 fails in a way the box cannot carry on from, the two names are swapped back and the box is as it was.
A service that is merely broken after the swap is not a failure; the old data is kept to undo it.

### Undo and clean-up

The previous database stays as `platform_before_<time>`. The Box tab lists it with *Go back* (the same swap in the
other direction) and *Delete*. Only one is kept: the next import deletes the older one first. It uses disk of its
own size on the same machine, which the screen says.

### Why not restore in place, and why not restart

- In place: tables are emptied and refilled while the app runs, and a failure halfway leaves a box that is part old,
  part new. Rename is all or nothing.
- Restart: needs the service manager to bring the app up again (systemd, OpenRC, Docker restart) and a start-up step
  that restores before Flyway. More parts, and it hides errors until the next start.

## Things to verify before step 4 (import) is coded

- **Who holds connections to `platform`.** The main pool, jBPM's store, `ServiceHost`'s service contexts (they may
  open their own), Flyway at start. Everything must go through the pool this feature suspends, or be closed by it.
  The pool needs `spring.datasource.hikari.allow-pool-suspension=true`.
- **Does the platform database user have the right to create a database and rename one** on both a Docker and a native
  box (it is a superuser by `DatabaseSetup`, so yes, to be confirmed on each).
- **Does a restored copy keep the grants and default privileges** that `DatabaseSetup` sets; if some are missing,
  run the grant part of `DatabaseSetup` after the swap.
- **Running process instances** (jBPM tables) are moved as they are. Nothing starts a run yet (`CLAUDE.md`), so this is
  empty today; the design treats it as part of the data.

## Build steps (one at a time, review after each)

| Step | What | Check |
| --- | --- | --- |
| 1 | This document | Reviewed |
| 2 | Admin API apart from the main app's: port 8082 and its filter, nginx `/admin-api/` (old `/api/` catch-all removed), `install.sh` fix, sign-in page, header user and sign-out, `api.ts` base; docs updated | **Built 2026-12-10, awaiting review.** `AdminSignInCheck` in `box/check.sh`: on 8082 no session 401, no `ADMIN` 403, `ADMIN` 200; on 8080 as before. Not yet tried on a live box or in a browser. One change to the design: login now sets the cookie for the path `/admin-api` as well as `/api` (the cookie is only sent under its own path) |
| 3 | Export: endpoint, manifest, Box tab with download | **Built 2026-12-10, awaiting review.** `BoxExportCheck` in `box/check.sh`: 401, 403 and 200 on 8082, 404 on 8080, a valid zip, the manifest counts equal the database, `pg_restore --list` accepts the dump, a second export gets 409, no temporary files left, a missing or failing `pg_dump` gives its message. Not yet tried on a live box, through nginx or in a browser. What the file really holds: see "What step 3 built" below |
| 4 | Import: upload, checks, restore beside, swap, reload, undo; Box tab | `BoxImportCheck`: round trip into a scratch database; a refused file changes nothing; a failed swap is undone |
| 5 | Move the local box to the VM at 191.222.32.221 with it | By hand, on the live box |

## Not built

Moving data forward through platform migrations (a file from older code), leaving out users, moving only parts
(one service, one module), a direct box-to-box transfer (the admin app does not call another box: the file goes
through your own machine), scheduled exports, and a record of who exported or imported
(no author is recorded anywhere yet).

## Decided (2026-12-10)

1. The admin API is separate from the main app's: port 8082, path `/admin-api/`, no header mark. It takes the install
   password first and the `ADMIN` sign-in second.
2. A first import version takes only a file with the same newest platform migration.
3. One previous database is kept.
4. An import is refused if the file has no active `ADMIN` user.

## Done before step 2

The local box has an `ADMIN` user: `kristianto` was given the role next to `FINANCE_MANAGER` (2026-12-10).
