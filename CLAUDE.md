# Super Engineer MCP

AI-native platform for creating, running and evolving business applications through natural language.
MCP is the interface, BPMN is the behaviour backbone, React renders metadata-driven UI.

Status (2026-11-26): one Docker box with Java 21, Spring Boot 3.5, jBPM 10.2.0, PostgreSQL 17, nginx and a
React app (shell with sign-in and role-based menu, Carbon Design System, 2026-11-28), plus a separate MCP server (Rust since 2026-12-22). The box holds one application. Tools cover health, versioned requirement items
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
Box to box migration (`docs/box-migration.md`, 2026-12-10): steps 2 (admin API on port 8082, admin sign-in), 3 (export,
the admin app's Box tab) and 4 (import: stage, then apply, live swap by renaming databases, rollback) are built and
await review; step 5 (the move) is not. `native-install.sh` rewrites its `pg_hba.conf` block on every run (trusts the
platform user on all databases, adds `app_builder`: fixes a likely failure of the migration tools on Debian/Ubuntu,
not yet run there).
Admin app Quality tab (`docs/test-coverage-design.md`, built 2026-12-12; `/api/test-coverage`, rules in `admin-frontend/src/coverage.ts`):
acceptance criteria and requirements by test status, and a by-suite view with steps and run history; read only.
Admin app navigation (branch `admin-navigation`, 2026-12-12, awaits review): menu in sections (Product, Build, Activity, Settings);
Overview is the landing page (Defined, Built, Tested, Live per module or release, and a needs-attention list; rules in
`admin-frontend/src/lifecycle.ts`, checked by `admin-frontend/checks/lifecycle.check.ts`); Tree, Board (was Tracker) and Tests (was Quality)
are views of Requirements that keep their filters; `lens=` in the address narrows Requirements; a built requirement's page opens
with its four-step strip; the chosen row opens in a drawer from the right (`Drawer.tsx`, closes with Esc or ✕); one toolbar row per view (`Toolbar.tsx`). Routes `#tracker` and `#quality` are unchanged.
Admin app pages (`docs/admin-information-architecture.md` section 10, branch `admin-information-architecture`,
2026-12-31, awaits review): menu sections Product, Build, Test, Docs, Activity, Settings; Releases; Specification, User guide
and Technical reference; Test cases, Suites and Runs (`V27`, `V28`; `test_*` tools); guide pages (`V29`; `doc_*` tools);
Menus and MCP access (the one page besides Box that changes something). The Quality tab is now Coverage.
Screens (`docs/screens-design.md`, steps 1 to 4 built 2026-12-13, branch `screens`, awaits review): pages as JSON data shown by one renderer (`frontend/src/PageView.tsx`; kinds table, form, detail);
`screen_list`, `screen_get`, `screen_save`, `screen_check`, `screen_deploy`, `screen_remove`; `menu_save` has a `screen`; versions, requirement codes and Git copy as for services; `V18`; NO test gate, preview or admin tab yet (steps 5 to 7).
Browser add-on (`docs/screens-design.md` step 5, branch `screens-browser`, 2026-12-13, awaits review; optional, off by default): `screen-runner/` (Node, playwright-core, distro Chromium), Docker `--profile browser` service `box-browser`, `install.sh --with-browser` NOT RUN; `screen_preview`, test users `test.<role>` (`V19`, no password, 10 minute sessions), `/api/health` `browser`; read only (D1); `screen_test` and the gate: see the next line.
Screen tests (`docs/screens-design.md` step 6, branch `screens-test`, 2026-12-13, awaits review): `screen_scenario_save`/`_remove`, `screen_test` (read only browser runs, blocked write steps are not a pass), the gate in `screen_deploy` (same rules as `service_deploy`; no browser add-on means refused unless `skip_tests` with a reason), `V20` (`adm_test_run.screen`), Quality tab and Overview count a screen's passing scenario on its live version; `ScreenTestCheck` uses a stub runner, so `box/check.sh` needs no Chromium.
Admin app Screens tab (`docs/screens-design.md` step 7, branch `screens-admin`, 2026-12-13, awaits review): Build section; list, drawer with versions and gate, page JSON, draft diff, scenarios and a click-only picture (`screenRules.ts`, checked by `checks/screens.check.ts`); read only, one API field added (`gateRunId`).
SSH tools (`docs/ssh-tools-design.md`, 2026-12-31, awaits review): `ssh_run`, `ssh_job_start`,
`ssh_job_list`, `ssh_job_get`, `ssh_job_output`, `ssh_job_stop` on one remote server (user decision), full MCP access only;
jobs run detached there, records in `adm_ssh_job` (`V25`), scripts in `backend/src/main/resources/ssh/`; off until the
three files are in `/etc/super-engineer/ssh`. Not yet run against the user's server.
Tool changes (`docs/tool-changes-design.md`, branch `tool-changes`, 2026-12-31, awaits review): `screen_save` without
`files` keeps them, `screen_file_save` takes `files`, `screen_get` has `path` and `files`; `menu_save` has `place`
(`header` shows the screen in the top bar; `V26`).
Customization (`docs/customization-design.md`, branch `customization`, 2027-01-01, awaits review): steps 1 and 2: the app name,
theme, colours, font, corners and sign-in page as settings with history (`V30`, `appearance_*` tools, public
`GET /api/appearance`). Step 3: logo, favicon, sign-in picture (`V31`, `appearance_image_save`) and custom CSS.
Step 4: no-reply email (`V32`, user email address, `mail_*` tools, service API `Mail`,
passwords encrypted with `SETTINGS_KEY` from `db.env`); no real mail server tried.
The admin app has an Email page (Settings; Gmail or any mail server, test message, log, history). Steps 5 to 7 are not built.
Changes page (branch `changes-redesign`, 2027-01-01, awaits review; mockup `docs/changes-page-mockup.html`): a card per
change under day headings, entries grouped by object with titles and created/changed/removed, changed words marked in long
text; the same list (`ChangeList.tsx`) is in the requirement drawer and on a release; rules in `changeRules.ts`, checked by
`checks/changes.check.ts`; `/api/changes` entries gained `title`. Every admin page now has the
grey background with white tables, fields and sheets (`style.scss`).
Documents reader (`docs/documents-reader-plan.md`, 2027-01-02, awaits review): Docs → Documents renders with
`react-markdown` (also user guide, technical reference, service READMEs), draws Mermaid, shows pictures (`https`, or
stored: `V34`, `document_image_save`, public `PUT /api/document-images/upload/<token>`, no install password), keeps the
tree's open branches and has a floating, pinnable "On this page". A real `curl` upload to a running box is not tried.
User guide (branch `user-guide-reader`, 2027-01-02, awaits review): read like Documents (`PageTree.tsx`,
`Revisions.tsx` shared): module tree, search, "On this page", `doc:` links, revision history and compare; `doc_get`
takes `version` and `language`. Languages (`V35`): English main, Indonesian translation with its own versions, "behind"
when the main text changes; `doc_save` takes `language` and `sourceVersion`. The main app still does not show the guide.
Ahead of step 2: `docs/requirements-organisation-design.md` (change record, `depends_on`, priority and
release and the admin tree with a Changes tab done 2026-11-27). The user has another agent working on GL content
and the data model, so check recent changes before restarting the box.

- Run: `docker compose up -d --build --wait`, then http://127.0.0.1:8400. New machine, no Docker (user decision 2026-12-09; Ubuntu,
  Debian 13 or Alpine 3.21+): `curl -fsSL https://raw.githubusercontent.com/kristiantoyanuar/vibe-code-system/main/install.sh | bash`
  as root (`docs/installer.md`). Verified on a real Alpine machine (2026-12-09); Ubuntu and Debian not yet run.
- Publish a version (only when the user asks; build on the Mac, the public box is too small to compile quickly):
  1. Run `box/check.sh` (and `box/prebuilt-check.sh` after changing the installer's download), commit, merge into `main`.
  2. `git push origin main`.
  3. `box/build-release.sh --publish`: builds the pushed commit and makes the public GitHub release `build-<commit>`
     (needs `zig` and `cargo-zigbuild`; x86_64 Linux only; uncommitted changes are left out).
  4. On the box, as root: back up (`su postgres -c pg_dumpall > /root/before-upgrade.sql`), then run the `curl` line
     above. It uses the release of the commit it checks out; with none, it compiles on the box, which is very slow.
  Every new commit on `main` needs its own release, a documentation-only one too. `docs/installer.md`.
- Layout: `box/` (Dockerfile, nginx, start script), `backend/` (main app), `mcp-server-rs/` (MCP server, Rust, `/mcp`;
  user decision 2026-12-22 to use little memory). Add or change a tool there: its definition in `reference/tools.json`,
  what it calls in `src/tools.rs`. `mcp-server/` is the earlier Java one, not built into the box any more, kept for
  `compare-with-java.py`; do not add tools to it, `frontend/` (main app UI, `/`, Carbon; side menu from `/api/menu`), `admin-frontend/` (read-only admin UI, `/admin/`, separate on purpose; also Carbon, always light with a dark header and side menu)
- Application tables are in schema `app`, changed only through the MCP migration tools (user decision; see
  `docs/db-migration-design.md`). Never run that SQL on the application's own or the superuser connection.
- Application Java code is in **services**, written through the `service_*` MCP tools, stored in the database and
  swapped without restart (`docs/services.md`). Not in `backend/`. Service code has all rights: review before deploy.
  `service_logs`, `service_deploy` with `dry_run` and `service_test` (rolled back test runs, `V15`; 2026-12-11).
  Deploy gate (2026-12-12, `V16`, branch `deploy-test-gate`, awaits review): `service_deploy` first runs all of the
  draft's tests (`*Test.java` and stored scenarios `tests/<name>.json`) and a failure, error, skip or time out refuses it;
  `skip_tests` with `skip_tests_reason` is recorded; no tests deploys with a warning; runs have a `source`
  (`deploy`/`manual`) and count as live by `files_hash`; the Quality tab shows "Not run" for stored scenarios
  (`docs/test-automation-design.md`; nightly runs, alerts and `test_status` not built). Plan for testing, evidence, screens and
  safety tools: `docs/development-tooling-design.md` (step 1c is a sandbox for tests that need a commit, after a spike).
- What is published is also copied to Git, read only: `git clone http://127.0.0.1:8400/git/app.git`
  (`docs/git-copy-design.md`).
- Publishing (`migration_apply`, `process_save`, `service_deploy`) must name requirement codes; see
  `docs/implementations.md`.
- Menu entries (`menu_*` tools, `docs/menus.md`) name requirements: agreed `can` links give who sees them and the
  requirements' module groups them, with an optional section as a heading inside
  the group. Entries open a placeholder; metadata pages come later (user decision 2026-11-28).
- Sign-in protects `/api/s/...` (user decision 2026-11-27). The admin app has its own API (user decision 2026-12-10):
  the same controllers on port 8082 (loopback), reached as `/admin-api/`, open only to a signed-in `ADMIN`
  (`AdminSignIn`, admin sign-in page). Through nginx a browser reaches only `/api/s/`, `/api/auth/`, `/api/menu`,
  `/api/roles`, `/api/health`, `GET` on `/api/screens/live/` and `/api/screens/draft/`, and `/admin-api/`; other `/api/...` answers 404.
  Port 8080 checks nobody, so public nginx locations go to port 8083, which serves only the routes named in
  `PublicPort.java`: a new public path is added there, in `box/nginx.conf` and in `box/nginx-check.sh`
  (`docs/security-baseline.md`, 2026-12-31). The MCP server and `install.sh` use
  `127.0.0.1:8080` directly. On a box installed with `install.sh` the admin app,
  `/admin-api/` and `/git/` also need the install password (nginx, user decision 2026-12-09; empty means
  none, as on a developer's machine): `docs/install-password.md`. Public on every install with an address (Caddy, HTTPS,
  domain or IP; user decision 2026-12-10): `/mcp` (access token or OAuth), the admin app (install password, then ADMIN sign-in) and the main app
  (its own sign-in only, no install password); `/git/` stays private (tunnel). Sign-in: one try per 12 s per visitor
  (nginx), 5 wrong passwords lock a user 15 minutes, cookie `Secure` over HTTPS: `docs/public-mcp.md`. Install on a new machine with `install.sh`: `docs/installer.md`.
  Roles are role requirement codes plus `ADMIN`. Services take the user from `dev.superengineer.api.Users`, which also creates, locks,
  resets and reads users and their events (`sec_user_event`, `V17`; branch `user-service-api`, 2026-12-13, awaits review).
  See `docs/users-and-sign-in.md`. A box needs an ADMIN user before its admin app can be used (`user_save`).
- Platform tables: Flyway files in `backend/src/main/resources/platform-migrations/`. Add new ones, never edit
  applied ones. The user's real requirements are in the database: back up before upgrading.
  On an installed box `platform` is not a superuser and every login has a password (`box/db-roles.sql`,
  `docs/database-passwords-design.md`): a migration that needs superuser fails there, and in `box/check.sh`.
- Requirements are grouped in modules (two levels; roles have none). Tables and processes are not grouped yet.
- The MCP server is kept separate from the main app. It checks an access token (admin page, `docs/mcp-access-design.md`) or OAuth on every request; nginx passes
  `Authorization` on and asks for no install password on `/mcp` (user decision 2026-12-22).
- Today jBPM compiles BPMN at build time. Such a BPMN file's `drools:packageName` must be under `dev.superengineer`,
  otherwise the application fails to start.

Phased plan: `PLAN.md`.

Source of truth for vision and architecture:
`docs/super_engineer_mcp_product_architecture_draft.md` (v0.1). Open decisions are in section 19,
the proposed PoC in section 18. Technology choices in it are proposals, not commitments.
