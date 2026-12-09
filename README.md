# Super Engineer MCP

One Docker container with Java 21, jBPM 10.2.0 (embedded in a Spring Boot app), PostgreSQL 17, nginx and
a React app. A separate Java app, the MCP server, runs in the same box.

## Run

```sh
docker compose up -d --build --wait
```

Open <http://127.0.0.1:8400>. It is reachable only from this Mac.

The main app (`frontend/`, React with IBM's Carbon Design System) is a shell so far: sign in, replace a temporary
password, change the password, sign out, a side menu and a Home page with the user's roles. Users are made with the
MCP tools (see `docs/users-and-sign-in.md`). Carbon's packages report usage to IBM from an install script, so
`frontend/.npmrc` turns install scripts off; keep it that way.

## Check

```sh
curl http://127.0.0.1:8400/api/health
docker compose exec box java -version
docker compose exec box psql -h 127.0.0.1 -U platform -d platform -c '\dt'
```

## Connect Claude Code

URL: `http://127.0.0.1:8400/mcp`

```sh
claude mcp add --transport http super-engineer http://127.0.0.1:8400/mcp
```

The box holds one application. Requirements are grouped in modules, two levels at most
(Finance, then General Ledger).

| Tool | What it does |
| --- | --- |
| `server_health` | Main app, database and frontend status |
| `module_list`, `module_save` | List, create, rename and move modules, with a reason |
| `requirement_list`, `requirement_get` | Search requirements; read one with its links, history and timeline |
| `requirement_link_list` | Links, by relation or module |
| `release_list`, `release_save` | Releases and their order, with a reason |
| `change_list` | What changed, when and why, by item, module or time |
| `requirement_save` | Add or change requirements and links, with a reason |
| `role_list`, `user_list`, `user_save`, `user_password_reset` | The application's users and their roles; see `docs/users-and-sign-in.md` |
| `menu_list`, `menu_save`, `menu_remove` | The main app's side menu; see `docs/menus.md` |
| `process_list`, `process_get`, `process_save`, `process_versions` | BPMN process documents |
| `db_schema`, `migration_list`, `migration_check`, `migration_apply` | The application's real tables (schema `app`) and the SQL migrations that change them; see `docs/db-migration-design.md` |

Requirement rules: new or reworded content is a draft and is agreed in a separate step. Every change adds a
version. Nothing is deleted, only marked dropped. Rewording or dropping something once agreed flags what is
linked to it. The data model is the application's real tables; only migrations change them.

BPMN saved with `process_save` is checked and refused with the reason if wrong. Otherwise it is loaded at once,
without a restart; nothing can start a run yet. Saved process versions cannot be edited or deleted.
`/api/health` lists the loaded versions and any that could not be loaded. Only
processes the application has code for are accepted (now `journal-approval`), with a note. Rules:
`docs/process-runtime-design.md` section 5; example: `backend/src/test/resources/journal-approval.bpmn`.

`depends_on` means one requirement cannot work without another: functional to functional, or business to
business. Self-dependencies and cycles are refused. Its review flag goes one way: changing the prerequisite
flags what depends on it, not the reverse.

Business, functional and non-functional requirements can have a priority (`must`, `should`, `could`, `wont`)
and a release. Changing either makes no new version and leaves an agreed item agreed; the change record keeps
the history. `requirement_get` warns when a prerequisite has a lower priority or a later release.

Every change to requirements, links, modules and review flags is recorded with old value, new value, reason
and time (not who: there is no sign-in). Database triggers write the record and refuse to edit or delete it.

## Admin app

<http://127.0.0.1:8400/admin/> shows requirements, role permissions, users, the data model (a diagram and a table list of the application's real tables, each with its structure and its rows), processes and changes. A saved
process is drawn as a diagram with every route listed, from what the application reads (`GET
/api/definitions/bpmn/{name}/flow`), not from any layout in the file. It
only reads. Requirements are a tree (module, business requirement, function, then rules, tests and questions)
that can be rearranged by priority, release or status inside each module, filtered and sorted. The view is
kept in the address. It is a separate React project (`admin-frontend/`) from the main app (`frontend/`).

## Database changes and backup

Platform tables are changed with Flyway: add a numbered file in
`backend/src/main/resources/platform-migrations/`, and never edit one that has been applied.

```sh
mkdir -p backups
docker compose exec -T box pg_dump -U platform -d platform --clean --if-exists > backups/platform.sql
docker compose exec -T box psql -q -v ON_ERROR_STOP=1 -h 127.0.0.1 -U platform -d platform < backups/platform.sql
```

The second command backs up, the third overwrites the database with the backup. A backup taken before a
later migration does not load over the newer tables: first run
`drop schema public cascade; create schema public;`, load it, then restart the box.

## Stop or reset

```sh
docker compose stop        # keep data
docker compose down -v     # delete the database
```

## Limits

- Sign-in protects only the application's services (`/api/s/...`). On a box installed with `install.sh`, the admin
  app, the platform API (including user management), the MCP server and the Git copy also need the install
  password (`docs/install-password.md`). Without it (started with plain `docker compose`) they rely on being
  reachable from this Mac only. The MCP server rejects requests from web pages.
- TLS only in front of `/mcp`, with the installer's Caddy (`docs/public-mcp.md`). No backups.
- If the main app or the MCP server exits, the whole box stops.
- The main web app has no business screens yet.
- BPMN saved with `process_save` is loaded while the box runs. A BPMN file put in `backend/src/main/resources`
  is still compiled into the application when the image is built, and needs a `drools:packageName` under
  `dev.superengineer`.
- If the box fails to start, Docker retries three times and then leaves it stopped.
  See why with `docker compose logs box`.
