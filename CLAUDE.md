# Super Engineer MCP

AI-native platform for creating, running and evolving business applications through natural language.
MCP is the interface, BPMN is the behaviour backbone, React renders metadata-driven UI.

Status (2026-11-26): one Docker box with Java 21, Spring Boot 3.5, jBPM 10.2.0, PostgreSQL 17, nginx and a
React app (shell with sign-in and role-based menu, Carbon Design System, 2026-11-28), plus a separate MCP server. The box holds one application. Tools cover health, versioned requirement items
and links (`req_*` tables), and BPMN documents. The data model is the real tables in
schema `app` (the data model document feature was removed on 2026-11-27). Tool names are area first, then action
(`requirement_list`, `process_save`). The main app owns the
data; MCP tools only call its API. Every requirement, link and module change is recorded by database triggers
(`req_change*`, read with `change_list`; no author, user decision). New requirement columns need to be added to
the triggers. BPMN will be loaded while the box runs, not compiled into the image (user decision 2026-11-27;
see `docs/bpmn-deployment-experiment.md`; design in `docs/process-runtime-design.md`: saved version used at once, own condition reader). Build steps 1 (condition reader) and 2 (checks when BPMN is saved, `ProcessReader`) are done and installed;
step 3 (loading at save and startup, `ProcessRegistry`) is done and installed. Nothing starts a run yet. Backend tests are plain programs (`*Check.java`), no test library; run `box/check.sh`.
Before any jBPM work read `docs/process-runtime-handoff.md`. Never use `docker build --no-cache` here.
Requirement plan: step 1 items and links (done), step 2 BRD document and baselines (role matrix is in the admin app), step 3 tracking
which artifacts implement which item version (Claude proposes "complete" and asks the user before recording).
Work one step at a time and let the user review each step.
Ahead of step 2: `docs/requirements-organisation-design.md` (change record, `depends_on`, priority and
release and the admin tree with a Changes tab done 2026-11-27). The user has another agent working on GL content
and the data model, so check recent changes before restarting the box.

- Run: `docker compose up -d --build --wait`, then http://127.0.0.1:8400. New machine, no Docker (user decision 2026-12-09; Ubuntu,
  Debian 13 or Alpine 3.21+): `curl -fsSL https://raw.githubusercontent.com/kristiantoyanuar/vibe-code-system/main/install.sh | bash`
  as root (`docs/installer.md`). Verified on a real Alpine machine (2026-12-09); Ubuntu and Debian not yet run.
- Layout: `box/` (Dockerfile, nginx, start script), `backend/` (main app), `mcp-server/` (separate Java project,
  `/mcp`), `frontend/` (main app UI, `/`, Carbon; side menu from `/api/menu`), `admin-frontend/` (read-only admin UI, `/admin/`, separate on purpose; also Carbon, always light with a dark header and side menu)
- Application tables are in schema `app`, changed only through the MCP migration tools (user decision; see
  `docs/db-migration-design.md`). Never run that SQL on the application's own or the superuser connection.
- Application Java code is in **services**, written through the `service_*` MCP tools, stored in the database and
  swapped without restart (`docs/services.md`). Not in `backend/`. Service code has all rights: review before deploy.
- What is published is also copied to Git, read only: `git clone http://127.0.0.1:8400/git/app.git`
  (`docs/git-copy-design.md`).
- Publishing (`migration_apply`, `process_save`, `service_deploy`) must name requirement codes; see
  `docs/implementations.md`.
- Menu entries (`menu_*` tools, `docs/menus.md`) name requirements: agreed `can` links give who sees them and the
  requirements' module groups them, with an optional section as a heading inside
  the group. Entries open a placeholder; metadata pages come later (user decision 2026-11-28).
- Sign-in protects only `/api/s/...` (user decision 2026-11-27). On a box installed with `install.sh` the admin app,
  platform API, `/mcp` and `/git/` also need the install password (nginx, user decision 2026-12-09; empty means
  none, as on a developer's machine): `docs/install-password.md`. Only `/mcp` may be public (Caddy, HTTPS, domain or
  IP): `docs/public-mcp.md`. Install on a new machine with `install.sh`: `docs/installer.md`.
  Roles are role requirement codes plus `ADMIN`. Services take the user from `dev.superengineer.api.Users`.
  See `docs/users-and-sign-in.md`.
- Platform tables: Flyway files in `backend/src/main/resources/platform-migrations/`. Add new ones, never edit
  applied ones. The user's real requirements are in the database: back up before upgrading.
- Requirements are grouped in modules (two levels; roles have none). Tables and processes are not grouped yet.
- The MCP server is kept separate from the main app. No MCP token of its own; the install password at nginx guards it (user decision 2026-12-09)
- Today jBPM compiles BPMN at build time. Such a BPMN file's `drools:packageName` must be under `dev.superengineer`,
  otherwise the application fails to start.

Phased plan: `PLAN.md`.

Source of truth for vision and architecture:
`docs/super_engineer_mcp_product_architecture_draft.md` (v0.1). Open decisions are in section 19,
the proposed PoC in section 18. Technology choices in it are proposals, not commitments.
