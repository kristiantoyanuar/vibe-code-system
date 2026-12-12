# Tools for the development process: design

11 December 2026, updated 12 December 2026. Status: **partly built**. Step 1a (logs and dry run) is built and installed. Step 1b (test runner, rollback mode) is built and merged. Step 1d is **partly built** (12 December 2026, branch `deploy-test-gate`, awaits review): stored scenarios (`tests/<name>.json`) and the deploy gate with `skip_tests` (below, and `test-automation-design.md`). Not built: step 1c (sandbox), the rest of 1d (run by requirement code or release across services, API shape compare, endpoints no test covers), and steps 2 to 5. Step 1 was revised on 11 December 2026 after the second review.
Decision A (11 December 2026, user): tests first run live in a rolled back transaction (A1). A sandbox database for tests that need a commit is step 1c, after a spike. 11 December 2026, user: help the reviewer reach the goals in the second review.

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
  file (`V16` is the newest).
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

Revised 11 December 2026 after a second review, "Testing tools to develop" in the Claude Doc named above. That review
tried to test a deployed service from the cloud and found: no test runner, no way to reach the server or to act as
other users, append-only tables that keep test data, no sandbox, no logs, and no evidence on completion. The step now
has four parts. Each is reviewed before the next.

**The reviewer's goals, and how this step meets them**

| Goal | Met by |
| --- | --- |
| Run tests from outside, with no network path to the box | Tests run inside the backend, started by an MCP tool (1b) |
| Act as several users (maker-checker, roles) | `as` on each step or test: a chosen username and roles, no real user and no token (1b) |
| Test data must not stay | Rollback mode: the whole run is one transaction that is rolled back. Append-only triggers block deletes, not a rollback (1b) |
| See what the code logged | `service_logs` (1a, built) and the log lines of each run in its result (1b) |
| Check wiring before deploy | Dry run (1a, built), with added and removed APIs (1b) |
| Evidence on completion, by requirement | Tests name the codes they prove; stored in `adm_test_run` (1b); used by step 2 |
| Tests that need a commit, fixtures, snapshots | Sandbox database (1c), after a spike |
| Regression by requirement, release or service; deploy gate | Stored scenarios and a deploy gate (1d, built 12 December 2026) |

#### 1a: Logs and dry run (built, 11 December 2026)

`service_logs` and `service_deploy` with `dry_run`. See `services.md`.

#### 1b: Test runner in rollback mode (built 11 December 2026)

How it works as built: `services.md`, section Tests. Differences from this text: the dry run does not yet list added and
removed APIs (left for 1d); the run also stores the deployed version that equals the draft (`version`) and a file
fingerprint, which step 2 uses as evidence.

**Tool.** `service_test` takes a service name and either of:

- the service's own Java tests (files named `*Test.java`), or
- **scenarios** given in the call (nothing is stored, nothing is deployed).

It returns a run id and a result for each test and each step.

**How a run works.** The draft is started in a throwaway context, as in a dry run. The platform opens one transaction
on the platform transaction manager, runs everything, and always rolls back. The draft's `@Transactional` methods join
it, and the process engine's data source is transaction aware, so process runs roll back too. One run at a time, with
a time limit for each step and for the run. Test classes are compiled for the run but left out of the class loader of
a deploy and of a dry run; they stay in the stored version files, so rollback keeps them.

**Scenario format.** JSON, so an agent can write and read it without Java:

```
{ "name": "second approver is needed above the limit",
  "proves": ["FR-23", "RULE-31"],
  "steps": [
    { "as": { "user": "alice", "roles": ["ROLE-ACCOUNTANT"] },
      "request": "POST /api/s/journal/journals", "body": { ... },
      "expect": { "status": 200, "json": { "$.id": "exists" } },
      "save": { "id": "$.id" } },
    { "as": { "user": "bob", "roles": ["ROLE-APPROVER"] },
      "request": "POST /api/s/journal/journals/{id}/approve",
      "expect": { "status": 200 } },
    { "query": "select status from app.journal where id = {id}",
      "expect": { "value": "waiting" } }
  ] }
```

- A step is a request (method, address under `/api/s/<service>`, optional body and query) or a `query` (one `select`).
- `as` names a username and **role codes**. The roles must exist (`role_list`), so a typo is an error and not a test
  that silently has no rights. The user need not exist in the user table: services see only `Users.current()`.
  A step without `as` uses the one before it.
- `expect` can test the status, JSON fields (a small path form: `$.a.b[0]`, with equals, exists, matches, contains),
  and the text of the body. `save` keeps a value for later steps, used as `{name}`.
- All steps share one transaction, so a maker-checker flow with several users works. It also means a scenario cannot
  test what happens only at commit (1c).
- `proves` lists requirement codes. A scenario or Java test that passes proves them for that service version.

**Java tests.** For logic that is easier in code. A class in the service, named `*Test`, with public methods named
`test*(TestContext t)`, where `TestContext` (in `dev.superengineer.api`) offers `bean(Class)`, `jdbc()`, `as(user,
roles)`, `call(method, address, body)`, `proves(codes...)` and a failure is any thrown error.

**The request bridge.** The backend has no `spring-test`, and a new dependency means a box rebuild that needs Maven
Central, which this network refuses. A small bridge (JDK proxies over the servlet request and response) calls the
draft's own `DispatcherServlet` in the same thread, with the chosen user in place of the sign-in filter. It is tested
in `ServiceCheck`. If it turns out fragile, the first version ships with bean-level Java tests and no REST calls, and
we say so.

**Results.** For each step: the request, the status, the answer (cut at a size), what was expected, whether it passed
and the time. The run also returns the **log lines written during the run**, and the draft's APIs.

**Stored.** `V15` adds `adm_test_run` (service, the draft or the version it ran on, who asked, time, mode, outcome) and
`adm_test_result` (one row per test or step, with the requirement codes it proved). Rows are only added, as with
`adm_service_version`. The admin app's Quality tab shows them (`test-coverage-design.md`, built 12 December 2026); it
reads `adm_test_result.detail` for steps, which holds scenario steps only, so log lines of a run are not shown there.

**Dry run, extended.** The answer also lists **added and removed APIs** compared with the live version, which covers
the common breaking change. Parameters and response fields are not compared (1d).

**What rollback mode cannot test, and what it leaves behind** (stated in the tool description)

- Anything that happens only at commit, such as deferred constraint triggers on posted journals.
- Sequence numbers are used up. Numbering that must have no gaps is rolled back with the rest, but sequences are not.
- Service code that commits on its own connection, or uses `REQUIRES_NEW`, writes real data. A scenario can tell this
  happened only by looking.
- Tests run against the real tables with the application's rights, so a scenario should create the rows it needs.

**Check.** `ServiceCheck` gains passing, failing, throwing and timing out Java tests and scenarios; steps as two
users; save and expect; proof that nothing is left behind (including in an append-only table) and that a test file never
reaches a deployed version; and the added and removed APIs.

#### 1c: Sandbox for tests that need a commit (after a spike)

The reviewer asked for a disposable schema cloned from the live table structure. **That does not work here:** service
code writes `app.<table>`, with the schema in the name (the rule in `service_file_save`), so a cloned schema is not
reached by changing a setting, and the process engine's tables are in the platform database. The sandbox has to be a
separate **database** with its own copy of the tables and the engine's tables, and the draft's context has to use its
data source. `BoxDatabases` and the import code already create, copy and swap databases.

The spike answers: can the draft's context and the process engine be pointed at a copy, how long does a copy take at the
size of the real data, and can the copy be taken while the box runs. What it would add:

- `sandbox_create`, `sandbox_snapshot`, `sandbox_restore` and `sandbox_drop`. Restore is "drop and recreate from the
  snapshot". Append-only triggers stay on, because the whole database is dropped instead of deleting rows.
- `service_test` with `mode: committed`, run against a sandbox. Same scenarios and tests; commits really happen.
- `test_seed`: named fixtures (a company, accounts, periods, users with balances) loaded into a sandbox, tagged with
  the run id. Fixtures are data files, saved and reviewed like scenarios.
- Test tokens (the reviewer's `test_user_token`) only if the spike shows that committed runs need real HTTP. In
  rollback mode `as` replaces them. If built: only for users flagged as test users, never a real user, short lived,
  every token recorded.

If the spike says no, rollback mode stays the only mode, and tests of commit-time behaviour stay with the user.

#### 1d: Regression by requirement, and a deploy gate (partly built, 12 December 2026, awaits review)

**Built** (`services.md`, section Stored scenarios and the deploy gate; `test-automation-design.md`):

- Scenarios are **stored** with the service as `tests/<name>.json` (one scenario object per file, checked on save with
  the scenario reader), so they are versioned, appear in the Git copy and the admin app's Services tab, and survive
  rollback. They are not compiled and not in what is deployed.
- `service_test` without `scenarios` runs all the draft's tests: the `*Test.java` tests and every stored scenario.
- `service_deploy` runs the service's **whole** test set in rollback mode before it switches and refuses on any
  failure, error, skip or time out, unless the caller gives `skip_tests` with a `skip_tests_reason` (recorded on the
  version). **Decision C (user, 11 December 2026): the gate is on by default.** A service with no tests deploys with a
  warning, and a time out refuses (both assumed, the user left them open).
- `adm_test_run.source` (`deploy` or `manual`); the Quality tab counts a run as on the live version by the fingerprint
  of its files, and lists a stored scenario that has no result as "Not run" (`test-coverage-design.md`).
- The dry run reports how many tests a deploy would run. It does not list added and removed APIs (still open).

**Not built:**

- `service_test` **by requirement code or release**, across services, returning a pass or fail for each requirement.
- **API shape compare** between draft and live (parameters, response fields), read from the controllers, and a list of
  endpoints that no requirement and no test covers.
- The sandbox for tests that need a commit (1c), and the automation around the gate (`test-automation-design.md`).
- Java tests in the catalog: "Not run" covers stored scenarios only, as a Java test is known only once it has run.

### Step 2: Evidence and bulk handling of requirements

**Changes**

- `implementation_complete` shows, for the requirement, the **passing tests that proved its code** on the service
  version now running (from `adm_test_result`, step 1b), and stores their ids with the mark. The user sees them
  when asked to agree.
- **Decision D (user, 11 December 2026): refuse.** `implementation_complete` refuses unless a passing test proved the
  code on the running service version, or the caller gives `no_test_reason`, which is recorded with the mark. For
  kinds that code cannot prove (roles, questions) it only shows what is linked, as today.
- `implementation_list` gets filters `release`, `module`, `progress` and `summary=true`, which returns counts
  only. Without filters the answer stays as today.
- A bulk form: `implementation_complete` with `codes` (many) instead of `code`, for the case where the user has
  agreed to finish a whole group. It is one call, one reason, one record per requirement. Still only after the
  user agrees.
- `requirement_save` already takes many items. Add the same filter style to `requirement_list` for `release` and
  `module` if missing (to be checked in the code).

**Needs** a new Flyway file (the next free number) for the evidence table (`adm_completion_evidence`). Rows are only added.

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
| 1a | `service_logs` | `service_deploy` (dry run) | none | `ServiceLogs`, `ServiceController` (built) |
| 1b | `service_test` | `service_deploy` dry run (API changes) | `adm_test_run`, `adm_test_result` | runner, request bridge, scenario reader, test contract in `api/` |
| 1c | `sandbox_*`, `test_seed`, maybe test tokens | `service_test` (mode) | none, or a record of sandboxes | `BoxDatabases`, context on another data source (after a spike) |
| 1d | none | `service_test` (stored scenarios; by code, release not built), `service_deploy` (gate, `skip_tests`; built) | `V16`: `adm_test_run.source`, gate columns on `adm_service_version` | stored scenarios (`tests/*.json`, built), API shape compare (not built) |
| 2 | none | `implementation_complete`, `implementation_list` | `adm_completion_evidence` | `Implementations` |
| 3 | `page_save`, `page_get`, `page_list` | `menu_save`, `implementation_link` | `adm_page`, `adm_page_version`, a column on `adm_menu` | page checks, `frontend/` renderer |
| 4 | `service_rollback`, `service_diff`, `backup_create`, `backup_list` | `migration_apply` (backup note) | none, or a small backup record | `ServiceController`, `BoxExportController` |
| 5 | none known yet | `user_save`, `change_list` | changes to `sec_user_role` | `UserController`, `ChangeLog` |

## What is not decided

- **A** (user, decided): tests run first in a rolled back transaction. A sandbox database is step 1c, after a spike.
- **B** (user): how screens are made. Recommendation B1.
- **C** (user, decided): `service_deploy` runs the whole test set of the service by default (step 1d, built 12 December 2026), with `skip_tests` and
  a recorded reason as the way out.
- **D** (user, decided): `implementation_complete` refuses without a passing test, with `no_test_reason` as the way out
  (step 2).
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
