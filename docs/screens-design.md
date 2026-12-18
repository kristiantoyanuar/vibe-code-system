# Screens: pages described as data, shown by one renderer

**Status:** steps 1 to 4 built on branch `screens` (13 December 2026), awaiting review. Step 5 (browser add-on spike and
`screen_preview`) built on branch `screens-browser` (13 December 2026), awaiting review; T1, D1 and the separate runner
are accepted by the user. Step 6 (`screen_test`, stored scenarios, the test gate, the Quality tab and Overview rules) built
on branch `screens-test` (13 December 2026), awaiting review: see "As built, step 6". Step 7 (the admin Screens tab) built on
branch `screens-admin` (13 December 2026), awaiting review: see "As built, step 7". **All seven steps are built.** B, E and F
are confirmed by the user.
**Date:** 13 December 2026

For the newer project upload and deploy-time build workflow, see [React project screens](react-screens.md). The design below describes the original JSON screen types.

Answers open decision B of `development-tooling-design.md` (step 3, Screens) and replaces its `page_*` tool names with
`screen_*`. Read that document first for why screens come next.

## Goal

A person can use the application built in the box, not only call its APIs. Today a menu entry opens a placeholder
(`menus.md`) and R1 has 35 items that are API only.

Claude makes a screen through MCP, checks it, tests it as a given role, shows a picture of it, and publishes it on the
user's yes, in the same way as a service (`services.md`). Every screen looks the same.

## Decisions

| | Decision | Status |
| --- | --- | --- |
| B | **Screens are data, not code (B1).** A screen is a JSON page definition shown by one renderer in `frontend/`. No React is written per screen and the box has no Node build step for screens | **Confirmed** |
| B+ | Tool names and life cycle follow `service_*`: draft, check, test, preview, deploy, versions, requirement codes, test gate | **Confirmed** |
| E | Drafts are not copied to Git, only deployed versions (as for services) | **Confirmed** |
| F | The headless browser for `screen_test` and `screen_preview` is an **optional add-on**. Without it, every other tool works and those two answer that no browser is installed | **Confirmed** |

Not chosen here: B2, screens that ship their own React files. It needs Node in the box, no shared look and a much heavier
review of code that runs in the browser. A later "custom component" slot (`PLAN.md` phase 5) is the way out for what the
renderer cannot show; it would be its own decision.

## How it fits

```
AI client ──MCP──► mcp-server ──API only──► main app ──► PostgreSQL
                    screen_*                 ScreenController
                                             adm_screen, adm_screen_version
                                                  │
                      browser ◄── GET /api/screens/{name} ── live version, role checked
                         │
                  frontend/  SideMenu ─► MenuPage ─► PageView.tsx (one renderer)
                                                      │ every data call: /api/s/<service>/...
                                                      ▼
                                              services (Java, in the database)
```

- The MCP server only calls the main app's API, as for every other tool.
- The renderer is built once with the image. A screen goes live at once when deployed, with no restart.
- The services still check roles themselves. **Hiding a screen protects nothing.**

## The page definition

One JSON object per screen. Three page kinds to start, the smallest set that R1 needs:

| Kind | Shows | Example |
| --- | --- | --- |
| `table` | A list with columns, filters, paging and optional row actions | Journals list with a status filter |
| `form` | Create or edit one record, with fields and validation | New journal |
| `detail` | One record read only, with action buttons | A journal with Approve and Reject |

```json
{
  "kind": "table",
  "title": "Journals",
  "source": { "api": "GET /api/s/journal/entries" },
  "columns": [
    { "field": "number", "title": "No." },
    { "field": "date", "title": "Date", "format": "date" },
    { "field": "status", "title": "Status", "format": "tag" }
  ],
  "filters": [ { "field": "status", "type": "select", "options": ["DRAFT", "POSTED"] } ],
  "rowAction": { "open": "journal-detail", "param": "id" },
  "actions": [ { "label": "New", "open": "journal-form" } ]
}
```

Rules, each checked at save:

- `kind` is one of the three. Unknown keys are refused, so a misspelling is an error and not a silent miss.
- Every API a screen calls is written as `METHOD /api/s/<service>/<path>` and **must exist** in a live or draft service
  (`service_get` lists a service's APIs). A screen cannot call anything else.
- A screen opens another screen only by name, and the name must exist (live or draft).
- Fixed set of `format` values and field types, so the renderer's look stays the same. The list is in the renderer's
  contract file and grows only with the renderer.
- Text has a length limit. No HTML, no script, no URLs outside the box.
- Size limit per screen (to be set; 64 KiB is a starting guess).

**As built (step 1, `Screens.java`).** Keys per kind; anything else is refused with the key named:

| Kind | Keys |
| --- | --- |
| all | `kind`, `title` (up to 80 characters) |
| `table` | `source {api}` (GET), `columns [{field, title, format}]`, `filters [{field, title, type: select or text, options}]` (sent to the API as query parameters), `rowAction {open, param}` (the row's field `param` is passed to the opened screen), `actions [{label, open}]`, `pageSize` (5 to 100). The API answers a list, or an object with a `rows` list |
| `form` | `load {api}` (GET, fills the fields), `fields [{name, label, type, required, options, help, max}]`, `submit {api, label, open}` (POST, PUT or PATCH; the values go as a JSON object; `open` is shown afterwards) |
| `detail` | `source {api}` (GET), `fields [{field, title, format}]`, `actions [{label, api, confirm, open, style}]` (an action calls an API (POST, PUT, PATCH or DELETE), opens a screen, or both) |

`format`: text, number, date, datetime, money, tag, boolean. Field `type`: text, textarea, number, date, select, checkbox.
`{id}` in an API address is filled from the values the screen was opened with (`#s/<name>?id=5`). Limits: a text is up
to 200 characters (title 80, label 60), the whole page up to 64 KiB, 30 columns, 40 fields, 10 filters, 8 actions.
`<`, `>`, `://`, `javascript:`, `data:` and control characters are refused in every text. The page is stored indented, so
Git shows readable changes.

The definition is **data the renderer reads, never code it runs.** That is why review is light: a reviewer reads a
description, not a program.

## Tools

| Tool | Does | Changes what runs |
| --- | --- | --- |
| `screen_list` | Screens, live version, whether the draft differs, the requirements and APIs each uses | No |
| `screen_get` | The draft, or a deployed version | No |
| `screen_save` (reason) | Creates or replaces the draft of one screen. Checks the format on save; a mistake is a 400 that names the key and stores nothing | No |
| `screen_check` | Everything `screen_save` checks, plus every API exists, every opened screen exists, and each field the screen uses is in the API's answer where that is known | No |
| `screen_scenario_save`, `screen_scenario_remove` | Create, replace or remove a stored scenario `tests/<name>.json` of the draft; checked as strictly as a page | No |
| `screen_test` | Runs the draft's stored browser scenarios (all, or named), each signed in as the test user of its role, read only, and stores the run | No |
| `screen_preview` | A screenshot of a draft (or live) screen for a given role and sample data | No |
| `screen_deploy` | On the user's yes: runs the gate, saves the draft as the next version, switches at once. Names requirement codes | Yes |
| `screen_remove` | Unplugs a deployed screen. A never deployed screen is deleted | Yes |

To go back, put an old version into the draft (`screen_get` with a version, then `screen_save`) and deploy again, as for
services.

`screen_deploy` and `screen_remove` follow the publish rules of `implementations.md`: they must name requirement codes.
`screen_deploy` has `dry_run`, which does the checks and the gate's count of tests and saves nothing.

## Life cycle

```
screen_save ─► screen_check ─► screen_test ─► screen_preview ─► user says yes ─► screen_deploy
   draft        format, APIs     browser run     picture for a       (Claude asks      gate, version,
                and links exist  per role        given role           first)           live, Git commit
```

Claude proposes deploying and asks first. A deploy is never done on its own.

## Tests and the gate

**Scenario.** A stored file `tests/<name>.json` of the screen (same name rules as service scenarios). Steps drive the
real renderer in a browser, **read only** (D1). This was the first idea, before D1 was decided; the format as built is in
"As built, step 6" below and has no `click: "Approve"` that writes, nor `expect text`:

```json
{
  "name": "approver-sees-approve-button",
  "role": "APPROVER",
  "proves": ["FR-05"],
  "steps": [
    { "open": "journal-detail", "params": { "id": "seed-1" } },
    { "expect": { "visible": "Approve" } },
    { "click": "Approve" },
    { "expect": { "text": "Posted" } }
  ]
}
```

- A scenario names the requirement codes it proves. A passing run is the evidence for `implementation_complete`, like
  tests of services (`development-tooling-design.md` step 2).
- The run signs in as a given user with a given role, so role limits are tested, not assumed.
- Data comes from the same test contract as service tests (rolled back transactions; the sandbox database of step 1c
  when it exists). The details are decided with the first build step that needs them.
- Runs go in `adm_test_run` and `adm_test_result` with `source` `deploy` or `manual` and count as live by `files_hash`,
  as for services. The Quality tab shows screens with their scenarios, including "Not run".
- **Built (step 6):** the gate below, `screen_test` and the scenario tools. See "As built, step 6".
- **The gate:** a real `screen_deploy` runs all the draft's scenarios. A failure, error, skip or time out refuses it.
  `skip_tests` with `skip_tests_reason` is recorded on the version. A screen with no scenarios deploys with a warning.
  This is the same rule as `service_deploy` (decision C).
- Scenarios need the browser add-on (decision F). A box without it **cannot run the gate**, so there `screen_deploy`
  refuses unless `skip_tests` with a reason is given. This is stated plainly in the answer.

**Preview.** `screen_preview` opens the draft in the browser add-on as a given role, with sample data, and returns a PNG
that Claude shows the user before asking for the yes. It changes nothing and stores nothing, except an optional copy as
evidence on a run.

**What the add-on is.** A headless Chromium driven by Playwright, installed by `install.sh` only when asked and added to
the Docker image as a separate stage. It opens the box's own address on loopback with a short lived test sign-in
(never a real user's password). **Not decided:** the image size cost, and whether Alpine installs can have it (a spike
comes first, as for the sandbox of step 1c).

## Menu and roles

- `menu_save` gets a `screen` field (a screen name). An entry with a screen opens it, an entry without one opens the
  placeholder as today. `menu_list` shows the screen.
- Who sees an entry is unchanged: roles with an agreed `can` link to one of its requirements (`menus.md`).
- The renderer asks `GET /api/screens/live/{name}`. The server answers only for a signed-in user who may see an entry that
  names the screen, or for `ADMIN`. **As built:** a screen that a permitted screen opens (a row action, a button, a
  form's `open`), directly or through others, is also allowed, because a detail or form page has no menu entry of its
  own and would otherwise be closed to everybody but `ADMIN`. The check follows the live versions' `open` names.
- This is a convenience for the user, not security. **The services check roles on every call.**
- A screen's `can` link is not a new kind. The requirements named at deploy are what the menu entry already uses.

## Implementations and requirements

- `implementation_link` gets the kind `screen`, with the screen name and version, so a screen implements a requirement
  like a service or a process does (`implementations.md`).
- `screen_deploy` names the requirement codes it implements, and refuses a code that does not exist, as `process_save`
  does.
- A screen counts as tested when a passing scenario on its live version proves the requirement (Overview and Quality
  tab rules in `lifecycle.ts` and `coverage.ts` get the new kind; no new rule is needed beyond that).

## Git copy

Screens join the copy of `git-copy-design.md`. The database stays the master; Git is only read.

```
screens/journal-detail/page.json         newest deployed version of the definition
screens/journal-detail/tests/<name>.json its stored scenarios
```

A folder from the start, so a later custom component or more files change no layout.

| Publish | In the commit |
| --- | --- |
| `screen_deploy` | That screen's folder becomes the new version |
| `screen_remove` of a deployed screen | Its folder is removed |

```
screen journal-detail v2: <the note given at deploy>

Implements: FR-04, FR-05

Source: screen journal-detail 2
```

- **Not in Git:** drafts (a `screen_save` makes no commit; decision E), menu entries (the link from an entry to a screen
  is not recorded in Git, like the rest of the menu), and requirement links made later.
- A failure in Git never fails a deploy. It shows in `/api/health` and is tried again at the next publish or at startup.
- The history is rebuilt from the database, so **`adm_screen_version` must keep the whole definition, the scenarios, the
  date and the note of every version.** This also keeps the box to box migration complete (`box-migration.md`).
- The Git tab in Veridia HQ gets a **screen** filter next to service and process; blame shows the publish that last
  changed each line.

## Tables (to be written as Flyway files; next free number, never editing applied ones)

| Table | Holds |
| --- | --- |
| `adm_screen` | name, draft definition, draft scenarios, `live_version`, dates |
| `adm_screen_version` | screen, version number, definition, scenarios, note, requirement codes, `gate_run_id`, `tests_skipped_reason`, `files_hash`, date. **Versions are only added, never changed** |
| `adm_menu` | a new nullable `screen` column |
| `adm_implementation` | accepts the kind `screen` |
| `adm_test_run`, `adm_test_result` | `adm_test_run.service` is nullable and `screen` is new, exactly one is set (`V20`, built). `adm_test_result` is unchanged |

**Change record.** Triggers record the creation, removal and each deploy of a screen, shown in the Changes tab and by
`change_list`, like menus and requirements. The new columns go into the triggers.

## APIs

| MCP tool | API | Sign-in |
| --- | --- | --- |
| `screen_list` | `GET /api/screens` | No |
| `screen_get` | `GET /api/screens/{name}` (`?version=`) | No |
| `screen_save` | `PUT /api/screens/{name}/draft` | No |
| `screen_check` | `POST /api/screens/{name}/check` | No |
| `screen_test` | `POST /api/screens/{name}/test` | No |
| `screen_preview` | `POST /api/screens/{name}/preview` | No |
| `screen_deploy` | `POST /api/screens/{name}/deploy` (`dryRun` in the body) | No |
| `screen_remove` | `POST /api/screens/{name}/remove` | No |
| | `GET /api/screens/live/{name}`: live definition for the renderer, role checked | Yes |

"No" is the platform API, reached by the MCP server on `127.0.0.1:8080` and by the admin app on port 8082 as
`/admin-api/`, like the other platform controllers. Through nginx the browser reaches only the sign-in protected one.
`nginx` must allow `/api/screens/live/` for the main app, as it allows `/api/menu` today.

## Security

- The definition is data. The renderer builds the page from a fixed set of components, so a screen cannot run script,
  include HTML or call an address outside `/api/s/`.
- Every call from a screen is the user's own call with the user's cookie, through the same sign-in and the same service
  role checks as any other client.
- `screen_test` and `screen_preview` mint a short-lived test session for the selected role when the add-on is installed.
- Text from the data is shown as text, never as HTML.

## Build steps

Steps 1 to 4 are built. Files: `Screens.java` (reader), `DraftApis.java` (APIs of a draft service, read from its source),
`ScreenController.java`, `ScreenTools.java` in `mcp-server/`, `V18__screens.sql`, and in `frontend/src/` `PageView.tsx`,
`TableView.tsx`, `FormView.tsx`, `DetailView.tsx`, `format.tsx`, `screenData.ts`. Test: `ScreenCheck`.

Each step is reviewed before the next (as always here).

| Step | Content | Done when |
| --- | --- | --- |
| 1 | Page format and its reader, tables, `screen_save`, `screen_get`, `screen_list`, `screen_check` (no renderer yet) | A check (`ScreenCheck`, in `box/check.sh`) saves good pages and refuses bad ones with the key named. **Built** |
| 2 | Renderer `PageView.tsx` for the three kinds; `GET /api/screens/live/{name}`; `menu_save` `screen` field; nginx | A deployed sample screen opens from the side menu for a user with the role and not for one without. **Built** |
| 3 | `screen_deploy`, `screen_remove`, versions, requirement codes, `implementation_link` kind `screen`, change record | A deploy names codes, a version is immutable, the old version can be put back and deployed. **Built** |
| 4 | Git copy: `screens/` folders and commits, the screen filter in the Git tab | `git clone` and `git pull` show a new deploy with its codes; a rebuilt copy has the same screens. **Built** |
| 5 | Browser add-on spike (image size, Alpine, test sign-in); then `screen_preview` | A picture of a draft as a given role comes back. **Built** (branch `screens-browser`) |
| 6 | `screen_test`, stored scenarios, the gate in `screen_deploy`, the Quality tab and Overview rules | A failing scenario refuses a deploy; a passing one counts the requirement as tested. **Built** (branch `screens-test`) |
| 7 | Admin app: Screens next to Services and Processes, with the preview and the versions | A screen's versions, APIs, requirements and last test run can be read. **Built** (branch `screens-admin`) |

Steps 1 to 4 do not need a browser. Steps 5 and 6 depend on the spike; if it fails, steps 1 to 4 and 7 still give a
usable result, with the gate skipped by `skip_tests` and a stated reason.

### Notes from building steps 1 to 4

- **Draft APIs.** A draft service is not compiled by `screen_check`, so its APIs are read from the mapping annotations
  in its source (`DraftApis`). An address built in code and not written in an annotation is not found; the running
  service's own list is exact. `screen_check` names the APIs the service does offer.
- **No test gate.** True for steps 1 to 5; step 6 built the gate.
- **Two checks.** `screen_save` checks the format only (a mistake stores nothing); `screen_check` and `screen_deploy`
  also check that APIs and opened screens exist. A screen may therefore be saved before the screens it opens.
- **Menu.** `menu_save` refuses a screen name that does not exist (draft or live). An entry whose screen is not live (or
  was removed) shows "Not available" in the renderer. `screen_remove` of a live screen says which entries name it.
- **`adm_test_run` subject** was settled in step 6 (`V20`).
- **Git tab.** Needs no change: its "what was published" filter lists each subject, so `screen <name>` appears next to
  `service <name>` and `process <name>`.
- **Box migration.** The dump holds the new tables; the manifest counts `screenVersions`; the Git copy is rebuilt after
  an import like the rest.

## Browser add-on and test sign-in (step 5a, 13 December 2026, for review)

A reading of `box/Dockerfile`, `install.sh`, `box/native-install.sh`, `Sessions.java` and `V12` (nothing was installed or
run). Sizes are **estimates, not measured**: step 5b measures them.

### Where a browser would run

| Install | What it is today | What the add-on needs |
| --- | --- | --- |
| Docker box | One image, `postgres:17` (Debian, glibc) plus Java, nginx, git | Chromium and its libraries, about 400 to 600 MB more (estimate), a **separate image target** so the normal image stays as it is |
| Ubuntu 22.04/24.04, Debian 13 | `native-install.sh`, apt | `chromium` from the distribution, or Playwright's own browser download |
| Alpine 3.21+ | `native-install.sh`, apk, musl | Playwright's bundled browsers are not made for musl, so the Alpine package `chromium` would be driven instead. **Expected to work, not tried** |

**Recommendation: one runner, not a library in the main app.** A small separate program (`screen-runner`, Node with
Playwright, or Java with Playwright if we want no Node at runtime; the spike picks) that the main app calls on loopback
only. The box already builds with Node in image stages, but the running box has none, so the Docker target adds Node
only to the add-on target. The runner:

- gets a job (screen name, draft or live, role, scenario or "just a picture") and returns PNGs and a step result;
- opens only `http://127.0.0.1:8400` (nginx, so the real cookie and role path is tested), never another address;
- has no database access and no secrets, only the one test token of its job (below);
- runs one job at a time with a time limit (60 s as for service tests), as one more process the start script and the
  OpenRC and systemd units manage when the add-on is on.

**Switch.** Docker: `docker compose --profile browser up -d --build`, or an `.env` flag that selects the target.
The native installer includes the browser runner by default. Pass `--without-browser` to skip setup.
`/api/health` reports `browser: "off" | "UP" | "DOWN"`. Off means `screen_test` and
`screen_preview` answer "no browser is installed here" and `screen_deploy` needs `skip_tests` with a reason, as in the
design above.

### Test sign-in

Needs: sign in as a role with **no real password**, only for one job, and never as a real person.

What exists: `Sessions.create(userId)` makes a token (stored as a SHA-256 hash in `sec_session`) and `find` accepts a
bearer token or the `session` cookie, if the user is active. Users are never deleted (`sec_user`). `service_test` already
runs as a named user with `t.as("name")`.

**Options**

| Option | How | Good | Bad |
| --- | --- | --- | --- |
| T1. Mint a session for a **test user per role** (recommended) | One user per role, `test.<role>`, with a hash that no password can match, the role in `sec_user_role`, flagged as a test user. The main app mints a session that lasts **10 minutes**, hands the token to the runner, and deletes it when the job ends. The runner sets it as the `session` cookie | No password anywhere, no real user's identity, same code path as a real sign-in, role changes apply at once | Needs a `test_user` flag, and the user must be active during the run, so a test user is visible in the user list (it is marked, and kept out of counts) |
| T2. Sign in as a real user the caller names | `screen_test` with a user name, session minted for them | Tests what that person really sees | Acts as a real person (their name in `sec_user_event`, their data), and reads another user's view without their consent. **Not recommended** |
| T3. Real login with a stored test password | Test users with a password in the database or a file | Needs no new code | A password to keep and leak, and the lock after five wrong tries applies. **Not recommended** |

T1 rules:

- Only the main app mints the token, only when the add-on is on, only for a **role that exists** (`ADMIN` allowed), and
  only on the loopback platform API (never reachable through nginx). The MCP server cannot ask for a token, only for a
  job. The token never goes back to Claude, the MCP client or any log.
- A test user is created by the first job that needs it (a user event `created`, with the reason "screen test"), kept,
  and not removable by tools. Its sessions are recorded in `sec_user_event` like any sign-in, so a run is traceable.
- The sign-in rate limit and the five-tries lock are about the login page and do not touch a minted token.
- A test user with the role `ADMIN` can use the admin app. Jobs for `ADMIN` are allowed, but the runner may only open
  addresses that the screens use, not `/admin/`.
- Expired test sessions are deleted at the start of the next job and at startup.
- One new Flyway file: `sec_user.test_user boolean not null default false`, and the user list and counts skip these.

### Drafts for the renderer

The browser can reach the **live** screen only (`/api/screens/live/{name}`). A draft or a preview needs a second
endpoint for a signed-in **test session only**: `GET /api/screens/draft/{name}`, refused for every other session, and the
renderer opens `#s/<name>?draft=1`. It sees the same draft that `screen_check` checks. Not exposed through nginx for
normal users: the nginx allow-list gets this one path, and the server refuses non-test sessions.

### What a browser run does to data

This is the hard part. A scenario clicks in a real renderer, which calls the services through real HTTP requests, so
**a click that saves writes real rows.** A rolled back transaction (as `service_test` uses) cannot span separate requests.

| Option | How | Good | Bad |
| --- | --- | --- | --- |
| D1. **Read only first** (recommended for step 6) | Step 6 scenarios may open pages, filter, and check what is shown, and may fill forms and press buttons, but the runner **blocks every request that is not a GET** to `/api/s/` and says which step needed one. So tests of lists, details, field checks, validation text and role visibility work, and nothing is written | Safe on a box with real data, no new infrastructure | Cannot test "Approve changes the status" or "Save creates a record" |
| D2. Pinned transaction | A test session is bound to one database connection with an open transaction, rolled back at the end of the job; all requests with that token run on it | Writes can be tested on real data and leave nothing | Holds locks and a connection for the whole run, other users can wait on rows the test touched, a service that uses its own connections or threads escapes the rollback. Needs a spike |
| D3. Sandbox database | The sandbox of step 1c (a copy of the database, thrown away). The runner is pointed at a second instance of the platform on it | Writes are real and harmless, no locks on live data | Needs 1c first and a second app instance, which is the biggest piece |

**Recommendation:** D1 for step 6, and decide D2 or D3 together with step 1c, which is open already. Until then a
screen with a button that writes is tested up to the button, and the writing is covered by the service's own tests
(`service_test`), which do run rolled back. The design above says a passing scenario proves a requirement: for write
requirements, the proof stays with the service tests, and the screen's scenario proves only that the button and the page
exist for that role.

### Preview

`screen_preview` is read only by nature, so it works in D1. Sample data is the **real data** of the box, read with the
test user's role (D1 has no seed). If the box has no data, the picture shows empty lists, and the answer says so. A seed
set per screen waits for the sandbox.

### What step 5b is (the spike)

Throwaway work on a branch, after you approve this section:

1. A Docker target with Chromium and a runner that opens `http://127.0.0.1:8400`, signs in with a minted test session,
   opens a sample screen from the draft endpoint and returns a PNG. Measure the image size and the time of one picture.
2. The same on one Debian or Ubuntu machine and one Alpine machine, if you have them (a VM is enough). If Alpine does not
   work, that is stated in `docs/installer.md` and the add-on is Docker, Debian and Ubuntu only.
3. Report: sizes, times, what failed. Then `screen_preview` is built for real.

Nothing from 5a changes code. 5b adds the test user flag, the minting call, the draft endpoint, the runner and the
switch, and each is reviewed with the spike.

## Results of the spike and what step 5 built (step 5b, 13 December 2026, branch `screens-browser`)

Built as designed above (T1, D1, a separate runner). Run on an Apple silicon Mac (Docker, **linux/arm64**): sizes on
amd64 will differ, times on a server will too.

| What | Result |
| --- | --- |
| Normal image (`veridia-finance-box`, target `box`) | **895 MB**, the same as before; its build does not run the add-on stages |
| Add-on image (target `box-browser`) | **1.58 GB**, +689 MB (Debian `chromium`, `nodejs`, fonts: 675 MB; `playwright-core`: 14 MB) |
| One picture, **cold** (first job after the box started) | about 1.0 s (runner says 0.95 s) |
| One picture, **warm** | about 0.85 s (0.8 s); a second job at once gets "busy" (429) in 46 ms |
| Debian 13 container | Node 20.19 and Chromium 156 from apt, playwright-core: a page and a PNG in 0.2 s |
| Alpine 3.21 container | Node 22 and Chromium 136 from apk, same runner: worked in 0.3 s. **The first attempt failed** (its output was hidden, cause not found, probably the package download); the second passed. Not a real machine |

What was built:

| Part | Where |
| --- | --- |
| `sec_user.test_user` (V19), hash `!` kept by a constraint; `/api/auth/login` refuses test users; lists, counts (`BoxManifest`), the service user API and the admin Users view skip them; changes and password resets of a test user are refused; the prefix `test.` is kept | `V19__test_users.sql`, `AuthController`, `UserController`, `UserApi`, `UserAdmin`, `Passwords` |
| Mint and end a test session (10 min, role must exist or be ADMIN, user events "screen test", expired ones deleted at a job and at start-up); loopback only, refused on the admin port, refused when the add-on is off; only test sessions can be ended | `TestSessions`, `TestSessionController` |
| `GET /api/screens/draft/{name}` for test sessions only (403 to all others, ADMIN included); `#s/<name>?draft=1` | `ScreenController`, `frontend/src/pages.ts`, `PageView.tsx`, nginx |
| `POST /api/screens/{name}/preview` (platform API) calls the runner | `ScreenController`, `Browser` |
| The runner: Node and `playwright-core` (no browser download) driving the distribution's Chromium. Chosen because the Docker add-on needs Node for the Java route as well (Playwright for Java ships a Node driver), and the box image has none, so Node costs 14 MB of library plus the Debian package, and the same program runs on Debian, Alpine and Ubuntu | `screen-runner/` |
| Docker: stages `runner`, `box-browser` and a last stage `box` in `box/Dockerfile`; compose service `box-browser`, profile `browser` | `box/Dockerfile`, `compose.yaml`, `box/start-browser.sh` |
| `/api/health` field `browser`: `off`, `UP` or `DOWN` | `HealthController` |
| MCP `screen_preview` (screen, version, role, params): an image and a note, or plainly "No browser is installed here" | `ScreenTools` |
| Native installer with default browser support and a `--without-browser` option. **Not run end to end** | `install.sh`, `box/native-install.sh` |
| Check: `TestSessionCheck` in `box/check.sh` | |

Run end to end (Docker, a throwaway project `sespike` on port 8499, a sample service and table screen): draft as CLERK
(three rows), draft as VIEWER (the service's 403 text shown), live as ADMIN, a screen that does not exist ("Not
available" note), through nginx `GET /api/screens/draft/..` answers 401 and the test-session, preview, list and get
paths 404, `screen_preview` through `/mcp` returned the PNG, and with the normal image it answered "No browser is
installed here" and health said `browser: off`.

**Switch.** `docker compose stop box`, then `docker compose --profile browser up -d --build --wait box-browser` (same
data volumes, same port). A plain `docker compose up -d --build --wait` is unchanged and does not build the add-on.

### Where the design above was wrong or changed

- **Compose cannot build "on top of" another service** (Compose 2.29 has no `service:` build context), so the add-on is
  a stage of `box/Dockerfile`, not a file of its own. The default stage stays last and is the normal box.
- **nginx listens on 80 inside the container,** 8400 only on the host and on a native install: the runner takes its
  address from `RUNNER_SITE`.
- **Ubuntu's `chromium` package is a snap stub.** `native-install.sh` therefore uses Playwright's own download on
  Ubuntu (not run), the Debian and Alpine packages elsewhere.
- **The draft endpoint skips the "reachable from a menu entry" check** of the live page: a draft has no menu entry yet.
  The services still check the roles, as the picture shows. A screen opened from a draft shows the live one.
- **The runner blocks every request that is not a GET** (not only to `/api/s/`), and any address but the box's.
  That blocking was **not exercised by a real job** (the preview presses nothing); it is read, not tested.
- The preview answer also says when a list is empty or the page was not available to the role.
- Chromium runs with `--no-sandbox` (the container has no user namespaces to spare); the pages it opens are the box's own.

## As built, step 6 (13 December 2026, branch `screens-test`, for review)

### The scenario

`tests/<name>.json` of a screen's draft; **one scenario object**, the file's name is the scenario's (`name` must equal it;
lower case letters, digits, `-` and `_`, up to 60). Stored in `adm_screen.scenarios` as `{"<name>": "<text>"}`, copied into
`adm_screen_version.scenarios` at deploy, so it is versioned, part of `files_hash` and of the Git copy
(`screens/<screen>/tests/<name>.json`, byte for byte). Up to 20 per screen, 30 steps, 16 KiB. Read by `ScreenScenarios`
as strictly as a page: an unknown key, step or value is a 400 `nothing was saved: tests/<name>.json: <key>: ...`.

| Field | Meaning |
| --- | --- |
| `name`, `role` | The name, and the role code (or `ADMIN`) the browser signs in as (the test user of the role, T1). The role must be an agreed role |
| `proves` | Requirement codes (may be empty) that must exist. A passing scenario is the evidence for them |
| `params` | Values the screen under test is opened with. The screen is open, as its **draft**, before the first step (shown as step 0) |
| `steps` | A list of steps, each with exactly one of `open`, `expect`, `click` |

| Step | Does |
| --- | --- |
| `{"open": "<screen>", "params": {...}}` | Opens a screen. The screen under test opens as its draft, any other screen as its live version. The screen must exist |
| `{"expect": {"visible": "text"}}` / `{"notVisible": "text"}` | The text is (is not) in what the page shows |
| `{"expect": {"rows": {"min": 1, "max": 10}}}` | The number of table rows |
| `{"expect": {"column": "Header"}}` | A column header is there |
| `{"expect": {"available": true}}` | The page was available to the role (`false`: it was refused, "Not available") |
| `{"click": {"row": 1}}` | Presses the nth row of a list: opens the `rowAction` screen |
| `{"click": {"button": "Label"}}` | Presses a button that only opens a screen |

**Read only.** A button that calls an API (a detail action with `api`, a form's submit) is **not pressed**: the step is
**blocked (read only)**. A blocked step that is not `"optional": true` ends the scenario (the steps after it are `skipped`)
and the scenario is **not passed**: it is stored as `skipped`, which the Quality tab counts as **Not run**, and the gate
refuses it. A step with `"optional": true` (clicks only) is blocked, the scenario goes on and can pass, and the deploy answer
warns that the step was not proved. **What this means for proof:** a passing scenario proves what the role sees and can
open (pages, columns, rows, text, navigation), never that a button writes: that is the service's `service_test`. Any
request the page makes that is not a GET is also stopped by the runner (as in step 5); a click during which one was stopped
is blocked too.

### The run

`POST /api/screens/{name}/test` (`screen_test`, optional `scenarios`: names) runs the draft's scenarios one at a time, each
in its own browser session as its role, 60 s each (the runner's limit), 300 s for the whole run (later scenarios are
`skipped`, which refuses the gate). Per step `passed`, `failed`, `blocked` or `skipped`, with `what` and a short `message`;
a failed step (or a screen that could not be opened) also returns a **PNG** (base64; MCP returns it as an image). Pictures
are **not stored**: runs are kept for good. The run is stored in `adm_test_run` (`screen`, source `manual` or `deploy`,
`files_hash` of the page and scenarios, `version` when they equal a deployed version) and `adm_test_result` (kind
`scenario`, the steps in `detail`). Without the browser add-on: `ran: false`, `browser: "off"`, and a plain note, nothing
stored. A run that cannot be made (runner busy, not answering) is an error and stores nothing; a scenario that times out
is stored as `error` and the run as `timed out`.

### The gate in `screen_deploy`

| Case | Result |
| --- | --- |
| All scenarios pass | 201. The run (source `deploy`) is the version's `gate_run_id`; `files_hash` of run and version are equal, so it counts as live |
| Any fail, error, blocked (not optional), skipped or timed out | 409 `nothing was changed`, each failing step listed. Nothing saved or switched. The run is stored (source `deploy`) |
| `skip_tests` with a non-empty `skip_tests_reason` | Nothing runs. The reason is stored on the version (`tests_skipped_reason`) and repeated as a warning, with how many scenarios did not run, and that no browser is installed if so |
| `skip_tests` without a reason | 400 |
| No scenarios | 201 with a warning |
| Scenarios and no browser add-on | 409 saying plainly that no browser is installed, unless `skip_tests` with a reason |
| `dry_run` | Counts (`tests.scenarios`, `wouldRun`), runs nothing, stores nothing; warns when a real deploy would be refused |

### Files

`ScreenScenarios` (reader), `ScreenTester` (runs, stores, the gate), `ScreenTestController` (`PUT .../tests/{name}`,
`POST .../tests/{name}/remove`, `POST .../test`), `ScreenController` (deploy), `Browser.send`, `TestCoverageController`,
`V20__screen_tests.sql` (test run subject; the scenarios join the change record as `tests/<name>.json`), `runner.mjs`
(job `kind: "scenario"`), `ScreenTools`, `frontend/src/PageView.tsx` (`data-screen` marker), `admin-frontend/src/coverage.ts`
and `Quality.tsx`. Checks: `ScreenTestCheck` (stub runner), `ScreenCheck`, `coverage.check.ts`, `lifecycle.check.ts`.

### Run and measured

Real run through the add-on (Docker `box-browser`, linux/arm64 on a Mac, a throwaway project, 2 service rows, a list and a
detail screen): one scenario of 9 steps 1.4 s the first time and 0.9 s warm (0.65 s of it is starting Chromium and opening the
screen); five scenarios 5.5 s; a gate of three scenarios 4.3 s. Times on a server will differ.

### Where the design above was wrong or changed

- The example scenario had a click that writes and `expect text`; D1 forbids the first and the second is `visible`.
- `adm_test_run.service` could not simply be renamed: the subject is two nullable columns (no reference to `adm_screen`,
  so a never deployed screen can still be deleted).
- Scenarios were already a column and in the Git copy from step 4; step 6 only filled them and extended the trigger.
- A blocked scenario is stored as `skipped`, not `failed`: it did not fail, it proved nothing.
- **A fixed race:** Playwright's `networkidle` is already reached when the renderer changes screen by the address, so a step
  after a click could read the screen before it. The renderer now marks the screen on show (`data-screen`, written only once
  that screen has been read) and the runner waits for it, then for the page's own requests to end.
- The runner's blocking of writes is still exercised only through blocked button steps (decided from the page definition,
  before the click). The request filter itself, which would stop a write the definition did not announce, has not been
  provoked by a real page.

## As built, step 7 (13 December 2026, branch `screens-admin`, for review)

The admin app has a read-only **Screens** page in the Build section of the menu, after Services. It reads
`GET /admin-api/screens`, `GET /admin-api/screens/{name}` and `GET /admin-api/test-coverage`. The preview controls
read `GET /admin-api/roles` and `GET /admin-api/health`.

- **List.** One row per screen: name and title, kind, live version (and "draft differs"), the requirement codes of the live
  version, the APIs of the draft, the menu entries that open it, and the last test result. The toolbar is one row: search,
  kind, test status, and "Draft differs" under More filters. The filters are kept in the address
  (`#screens?kind=table&status=failed`); the chosen screen is `#screens/<name>`, and `?show=<version>` or `?show=draft`
  picks the page shown in the drawer.
- **Test result.** Uses the Quality tab's status rules from `coverage.ts` for the scenarios stored in the running version.
  The list shows their worst status and most recent run. A screen with no live scenarios says "no scenarios", and one
  without a running version says "not deployed". Historical runs remain in Quality.
- **Drawer** (right, Esc or the close button): the requirements the running version implements (with their test
  status); a picture on request; the versions (number, date, note, codes, the gate: passed with its run, skipped with
  its reason, or no scenarios); the page definition of the chosen version as formatted JSON with the APIs it calls; if
  the draft differs, the draft against the running version line by line (the page, and each stored scenario that is
  added, changed or removed); the stored scenarios of the running version, each with its last run, the result of each
  step, the recent runs, and a link to its row in the Quality tab (`#quality?view=suite&test=...`).
- **Picture.** Choose ADMIN or an agreed role and select the running version or draft. If its loading API uses path
  parameters such as `{id}`, enter the values before choosing "Show a picture". That button calls
  `POST /admin-api/screens/{name}/preview`. The picture is held in the page's memory.
  Without the add-on, the health endpoint says `browser: "off"` and the drawer says in plain words that no browser is installed
  here (no error styling); a 409 from the server says the same. Other failures (runner busy, not answering) are errors.
- **Links.** A requirement's page shows a screen's link as `screen <name> vN` and opens it here
  (`Implementations.tsx`); the Quality tab names a screen as a link to this page.
- **Read only API field.** The versions in `GET /api/screens/{name}` now also have `gateRunId` (the test run that let the
  version through), which the gate column needs to tell "passed" from "no scenarios". No table or Flyway file changed.
- **Not changed.** The routes `#tracker` and `#quality`, the Overview and `lifecycle.ts` (the needs-attention list names
  services with a draft; screens are not added without a need). The menu has no counts for Services or Processes, so
  none were added for Screens.

Files: `admin-frontend/src/Screens.tsx`, `screenRules.ts` (the rules, no React; the file is not called `screens.ts`
because `Screens.tsx` would differ only in case on a Mac), `checks/screens.check.ts` (in `box/check.sh`), small edits to
`Shell.tsx`, `main.tsx`, `api.ts`, `Quality.tsx` (exports and a link), `coverage.ts` (`testKey` moved here),
`Implementations.tsx`, `style.scss`, and `ScreenController.java` (one field).

## Open points

1. **More page kinds and custom components.** Add them as R1 screens call for capabilities beyond tables, forms and
   details, such as dashboards, reports with totals or multistep forms.
2. **Order against step 4 of the tooling plan** (rollback, diff, backup) remains open.
3. **Field level checks in `screen_check`.** Whether a field the screen shows must be in the API's answer needs the
   services to describe their answers. Today they only list addresses. Start with addresses only.
4. **Write coverage.** Decide whether service tests alone can provide write evidence for a screen. Under D1, a scenario
   can pass after an optional write step is blocked. That run provides evidence for the read-only steps. D2 and D3
   remain options for testing writes in the browser.
5. **Native browser add-on.** The native installers still need end-to-end validation.

## Where it will live

`ScreenController.java`, `Screens.java` (page reader and checks), `ScreenTools.java` in `mcp-server/`, and
`frontend/src/PageView.tsx` with one file per page kind. Test: `ScreenCheck` in `box/check.sh`. This document is updated
as each step is built.
