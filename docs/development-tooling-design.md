# Tools for the development process: design

11 December 2026. Status: **proposal**. Step 1a (logs and dry run) is built and awaits review (11 December 2026). Nothing else is built.
Decision A (11 December 2026, user): tests run live in a rolled back transaction (A1), not on a scratch database.

## Why

A review of the box's MCP tools against release R1 (General Ledger, 69 requirements) found that the tools can build
the back end (tables, APIs, rules) but not finish R1 as a usable application. The review is the Claude Doc
"Veridia Finance tool readiness review (R1)" of 11 December 2026. This document turns its gaps into build steps.

The goal is simple: **when the user updates the box and starts development, the tools must be enough to build, test,
show and finish R1 without leaving MCP.**

## What the review found

| Gap | Effect |
| --- | --- |
| No screens: an entry opens a placeholder, `menu_save` has no target | 35 API only R1 items cannot be used by a person |
| No tests or logs for services: `service_check` only compiles | Mistakes show at `service_deploy`, on the real app. Nothing can honestly be marked complete |
| `implementation_complete` takes only a code and a reason; `implementation_list` has no filters | 0 of 918 items complete, and the full list is too large to read |
| No rollback call, no deploy dry run | A bad deploy is repaired by hand |
| Roles are global; services get only `username` and `roles` | NFR-18 (access per company) needs a workaround |
| Only `journal-approval` exists as a process | Other approvals (users, periods, limits) must be hand coded |
| No backup tool over MCP | `migration_apply` depends on a backup done outside |
| `change_list` misses users, migrations and processes | The history is incomplete |
| Reports return JSON only | No export |

## What the repo already has (checked 11 December 2026)

- A tool is three pieces: a small class in `mcp-server/` that calls the main app's API, an endpoint in
  `backend/.../platform/`, and a `*Check.java` program in `box/check.sh`. Platform tables come from a new Flyway
  file (`V15` is next).
- `ServiceHost` gives every service version its own class loader, Spring context and servlet, and starts a new
  version beside the old one. This is the base for tests and a deploy dry run.
- `docs/services.md` already lists "service logs, service tests" as not built.
- `docs/implementations.md` already lists "tests as evidence" as not built.
- Export and import of a whole box exist (admin app, `BoxExportController`, `BoxImport`), but not as MCP tools.
- The process runtime is half built (`docs/process-runtime-handoff.md`: step 4, journal submit/approve/post, is next).

## Rules for this work

- One step at a time. The user reviews each step before the next starts.
- No tool changes what runs without the user agreeing, as today. New tools follow the existing wording:
  read only tools say so, tools that change things take a `reason`.
- Every new table is a Flyway file, never an edit of an applied one. New change record entries are made by triggers.
- Each step ends with a `*Check.java` in `box/check.sh`, an update of the matching doc, and a line in `CLAUDE.md`.
- The user's real data is in the box: back up before the user installs a step.
- Another agent works on GL content and the data model. Check recent changes before touching shared files.

## The steps

Order: first what lets us **see and test**, because everything after it needs evidence; then **screens**, the
biggest blocker; then safety; then the platform gaps.

### Step 1: See and test services

**Tools**

| Tool | Does |
| --- | --- |
| `service_logs` | Reads recent log lines of one running service: time, level, message. Filters by level and by text. Read only |
| `service_test` | Runs the tests of a service's draft and returns one result per test: name, passed or failed, message, time |
| `service_deploy` with `dry_run` | Starts the draft beside the live version, checks it answers, then throws it away. The live version is not touched |

**How logs work.** Each service version already has its own context. Log lines whose logger name starts with
`service.<name>` go into a bounded in memory buffer per service (for example the last 2,000 lines), tagged with the
version. Nothing is stored in the database in the first version. A restart clears it. This is enough to find a
failure after a test or a deploy.

**How tests work.** A test is a Java file in the service, named `*Test.java`, with methods that return normally or
throw. The platform has no test library (a decision of this project), so a small contract is added to
`dev.superengineer.api`: a `ServiceTest` interface with a `run(TestContext)` method, where the context offers a
`JdbcTemplate`, a way to call the service's own REST addresses, and a signed in test user with chosen roles.
Test files are compiled with the draft but **not** put in the deployed version's context, so they never run in
production traffic.

**Open decision A (user): where do tests run?**

| Option | Good | Bad |
| --- | --- | --- |
| A1. Live, in a rolled back transaction: tests run on the real database inside a transaction that is always rolled back | Cheap, uses real data and real tables, no copy | A bug in a test, or code that commits on its own connection, can change real data. Cannot test things that need a commit |
| A2. A scratch database copy: the platform copies the `app` schema (and data if asked) into a throwaway database, runs the draft against it, drops it | Safe. Real data is never touched. Can test commits | Needs the copy step, more disk and time. The box already has code for working with several databases (`BoxDatabases`), which helps |

Recommendation: **A2**, with the schema only by default and data on request. It costs more, but R1 handles money and
posted journals are protected by triggers, so a test must be able to commit and fail like the real thing. A1 can
come later as a cheap mode.

**Evidence.** Every `service_test` run is stored (table `adm_test_run`, with one row per test) with the service,
draft or version number, who asked and the time. A run has an id. This is what step 2 uses as evidence.

**Check:** `ServiceCheck` is extended to deploy a test service, run a passing and a failing test, and read the logs.

### Step 2: Evidence and bulk handling of requirements

**Changes**

- `implementation_complete` takes `evidence`: a list of test run ids and an optional note. If given, the platform
  checks that each run passed and belongs to a service version that implements the requirement. It is **not**
  required in the first version (the user may still agree on other grounds), but the evidence is shown to the
  user when asking, and stored with the mark.
- `implementation_list` gets filters `release`, `module`, `progress` and `summary=true`, which returns counts
  only. Without filters the answer stays as today.
- A bulk form: `implementation_complete` with `codes` (many) instead of `code`, for the case where the user has
  agreed to finish a whole group. It is one call, one reason, one record per requirement. Still only after the
  user agrees.
- `requirement_save` already takes many items. Add the same filter style to `requirement_list` for `release` and
  `module` if missing (to be checked in the code).

**Needs** `V15` for the evidence table (`adm_completion_evidence`). Rows are only added.

**Check:** `ImplementationCheck` or an extension of the existing check.

### Step 3: Screens

This is the largest step and needs a design decision before code. It gets its own document,
`docs/screens-design.md`, once the decision is made. Here is the choice.

**Open decision B (user): how does a screen come to exist?**

| Option | What it is | Good | Bad |
| --- | --- | --- | --- |
| B1. Metadata pages (the vision in `CLAUDE.md`) | A service or a tool saves a page described as data (form, table, buttons, which API each uses). `frontend/` has one renderer using Carbon | One renderer, same look everywhere, the AI writes data not React, the menu can protect pages by role, easy to test | The page format must be designed. Limited to what the renderer knows. Needs an escape for special cases |
| B2. Services ship their own front end | A service holds static files or React code that the box serves | No limits | Needs a build step in the box (Node), no shared look, code review is much heavier, and it conflicts with the project goal |

Recommendation: **B1**, starting with the smallest set that R1 needs: a **table** page (list with filters and a row
action), a **form** page (create and edit with validation), and a **detail with actions** page (for example a
journal with Approve and Reject). This matches R1's 35 API only items. Special cases can use a later "custom
component" slot, as `PLAN.md` Phase 5 already notes.

**Parts of B1 (to be designed in `screens-design.md`)**

- A page definition, stored and versioned like a process (`adm_page`, `adm_page_version`, versions cannot be
  edited). Saved through a `page_save` tool that **must name requirement codes**, like `process_save`.
- The page names the API addresses it calls (under `/api/s/<service>`). `page_save` checks they exist in the
  running service.
- `menu_save` gets a `page` field. An entry with a page opens it instead of the placeholder.
- Roles: a page is visible to the roles of its menu entry, and the services still check roles themselves
  (hiding protects nothing, as today).
- `frontend/` gets the renderer (`PageView.tsx`) and the admin app shows pages next to services and processes.
- `implementation_link` gets the kind `page`, so a page can implement a requirement.

**Check:** a page check on the page format and the checks at save; browser checks of the renderer by hand at first.

### Step 4: Safety

| Tool | Does |
| --- | --- |
| `service_rollback` | Puts the files of version N into the draft and deploys them as the next version (a roll forward, so versions are never deleted). Needs a note and the user's agreement, like deploy |
| `service_diff` | Differences between the draft and the live version, or two versions, by file and line |
| `backup_create`, `backup_list` | Makes and lists a dump of the application's database (schema `app` and the platform tables). Built on the export that the admin app already has. Read and create only |
| `backup_restore` | **Not built.** Restoring through MCP is too dangerous to hand to an agent. Restore stays an admin app step (import) |

`migration_apply` also records the id of the backup the user says they took, as a text note (not enforced).
Making the platform take a backup by itself before every migration is possible later.

**Check:** extend `ServiceCheck` for rollback and diff; reuse `BoxExportCheck` for the backup.

### Step 5: Gaps in what the application can model

These are the most dependent on other work, so they come last.

1. **Company scope in users** (NFR-18). Platform Flyway change: `sec_user_role` gets a company (or "all companies"),
   a reason and an end date (the gap list is in `docs/r1-data-model-gaps.md` section 2). `user_save` takes it.
   `Users.current()` gets `companies()`. Services stay in charge of checking.
2. **Approvals beyond journals.** Depends on the process runtime (`process-runtime-handoff.md` step 4 and the
   open question in its design about who may save a process). The first thing to do is to read `ProcessReader`
   and `ProcessTools` and confirm whether `process_save` really accepts only the processes the application has
   code for, as the review says. Then decide: allow new processes with actions written as services (the existing
   design already says services supply actions), or a built in "approve a change" flow.
3. **Audit coverage.** `change_list` also shows users, migrations and processes (triggers and a new filter).
4. **Report export.** CSV from a service is already possible. A small helper in `dev.superengineer.api` for CSV
   and a print layout page type (after step 3) covers R1. PDF is later.

## Summary of what changes

| Step | New MCP tools | Changed MCP tools | New tables | Main backend parts |
| --- | --- | --- | --- | --- |
| 1 | `service_logs`, `service_test` | `service_deploy` (dry run) | `adm_test_run` | log buffer in `ServiceHost`, test contract in `api/`, scratch database |
| 2 | none | `implementation_complete`, `implementation_list` | `adm_completion_evidence` | `Implementations` |
| 3 | `page_save`, `page_get`, `page_list` | `menu_save`, `implementation_link` | `adm_page`, `adm_page_version`, a column on `adm_menu` | page checks, `frontend/` renderer |
| 4 | `service_rollback`, `service_diff`, `backup_create`, `backup_list` | `migration_apply` (backup note) | none, or a small backup record | `ServiceController`, `BoxExportController` |
| 5 | none known yet | `user_save`, `change_list` | changes to `sec_user_role` | `UserController`, `ChangeLog` |

## What is not decided

- **A** (user): where tests run. Recommendation A2.
- **B** (user): how screens are made. Recommendation B1.
- Whether step 4 should come before step 3. The screens are the bigger blocker, but rollback and diff are small and
  could be done first for safety while the screen design is reviewed.
- Whether backups through MCP are wanted at all, or the admin app is enough.
- The size of the first page format. Proposal: table, form, and detail with actions.

## What stays out

Services calling each other, settings and secrets for outside systems, extra libraries, restore by MCP, and PDF.
They are not needed for R1 and are listed as not built in `services.md`.

## How each step will be handled

1. Read the code that the step touches and write down what is different from this proposal.
2. State the plan for the step and wait for the user's agreement.
3. Build it on a branch, run `box/check.sh`, and show `git diff`.
4. The user reviews. Only then does the user update the box (back up first, never `--no-cache`).
5. Update the docs and `CLAUDE.md`. Commit only when the user asks.
