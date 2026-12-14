# Test coverage page for the admin app: design

11 December 2026. Status: **built** (12 December 2026, steps 1 to 5; awaiting review). "Not run" for stored scenarios and matching by `files_hash` are built (12 December 2026, branch `deploy-test-gate`); evidence in `implementation_complete` is not. It rests on step 1b of `development-tooling-design.md`
(`adm_test_run`, `adm_test_result`; built on branch `service-test`, awaiting review). The Screens tab (`screens-design.md`, step 7) shows a screen's last test result from the same data and the same rules (`coverage.ts`), with a link to its row here.

## Why

The admin app shows how far requirements are built (Tracker) but not how well they are tested. An admin cannot see which
acceptance criteria are covered by a test, which tests pass or fail, and so cannot judge the quality of the product or
the readiness of a release. This page answers that on one screen.

## What exists (checked 11 December 2026)

- An **acceptance criterion** is a requirement item of type `acceptance_criterion`. It links to a functional
  requirement with `verifies` (`V1__initial.sql`). 14 of 21 active functional requirements have no criteria
  (`requirements-organisation-design.md`). Criteria have no module; the tree places them through their links.
- **Test runs** (`V15`): `adm_test_run` (service, mode, `files_hash`, deployed `version`, outcome, counts) and
  `adm_test_result` (name, kind `java` or `scenario`, outcome, message, `proves text[]`, detail). Rows are only added.
  Only a passing test proves anything.
- `proves` accepts any requirement code that is not a role, dropped or unknown (`Implementations.targets`). A criterion
  code such as `AC-12` is already valid.
- The Tracker tab (`Tracker.tsx`) and the roll-up on the Requirements tree (`Requirements.tsx`) give the layout and the
  filter style to follow.

## Gaps that shape the design

1. **No test catalog.** A test is known only after it has run, so "never run" cannot be shown. Stored scenarios
   (`tests/*.json`, step 1d) are the catalog (built 12 December 2026). Java tests are not in it: they are known only
   once they have run.
2. **Tests do not yet name criteria.** The docs speak of functional requirements only. Convention to add: a test names
   the acceptance criteria it proves; the requirement is reached through `verifies`. A test may also name a requirement
   directly (direct coverage).
3. **Results go stale.** A pass on service version 3 says little about version 5. Built first by comparing
   `adm_test_run.version` with the service's live version; since 12 December 2026 by the files' fingerprint (below).

## The page: a "Quality" tab after Tracker

Read only, like the Tracker. Nothing is edited or marked here.

### Status of a node

| Status | Rule |
| --- | --- |
| Passed | The latest result of a test that names it is a pass, on the live version of the service |
| Failed | The latest result is a failure or error on the live version |
| Stale | The latest pass was on an older version than the one running (or the service is not running) |
| Not run | A catalog case names it but has no result (only once stored scenarios exist) |
| Not covered | No test names it |
| No criteria | A functional requirement with no active criteria. A different problem from "not tested" |

- A criterion with several tests: failed if any latest result failed; else stale if any is stale; else passed.
- A requirement's status is its worst child. Parents show counts: "8/12 criteria passed, 2 failed, 2 not covered".
- Dropped criteria and dropped requirements are left out.
- A test naming a requirement directly counts as direct coverage of it, shown apart from its criteria.

Order of badness for the worst-of rule: failed, stale, not run, not covered, passed.

### Layout

```
┌─ Veridia HQ ───────────────────────────────────────────────────────────── Kris  ⟳  ⎋ ┐
├──────────┬───────────────────────────────────────────────────────────────────────────┤
│ ☰ Reqs   │  Quality                                                                  │
│ ▣ Tracker│                                                                           │
│ ▶Quality │  ┌────────────┐┌────────────┐┌────────────┐┌────────────┐┌────────────┐   │
│ ...      │  │ AC covered ││ Pass rate  ││ Failed     ││ Stale      ││ FR w/o AC  │   │
│          │  │   64 %     ││   88 %     ││     3      ││     5      ││   14 / 21  │   │
│          │  │ 32 / 50    ││ 28 / 32    ││            ││            ││            │   │
│          │  └────────────┘└────────────┘└────────────┘└────────────┘└────────────┘   │
│          │  Coverage [██████████████░░░░░░░░░░] passed 28 · failed 3 · stale 1       │
│          │            not covered 18                                                  │
│          │  [Module ▾] [Release ▾] [Priority ▾] [Status ▾] [🔍 search]               │
│          │  View: (● By requirement) (○ By suite)                                    │
│          │ ┌──────────────────────────────────────┬────────────────────────────────┤
│          │ │ ▾ General Ledger          ✗ 7/12 pass│ FR-23 Journal approval         │
│          │ │   ▾ Journals              ✗ 5/8      │ Status: ✗ FAILED               │
│          │ │     ▾ FR-23 Journal approval ✗ 2/4   │ Criteria: 4 · passed 2 ·       │
│          │ │         ✓ AC-40 Maker ≠ checker      │   failed 1 · not covered 1     │
│          │ │         ✗ AC-41 Above limit needs 2nd│                                │
│          │ │         ░ AC-43 Audit entry written  │ AC-41 ✗ failed                 │
│          │ │   ▸ Periods                  ░ 0/3   │  ✗ second approver is needed   │
│          │ │ ▾ Accounts Payable                   │    suite: journal · scenario   │
│          │ │     ○ FR-60 Pay supplier  no criteria│    run #18 · v5 (live) · 41 ms │
│          │ │                                      │    step 3 expected 200, got 403│
│          │ │                                      │    [open service] [open run]   │
│          │ └──────────────────────────────────────┴────────────────────────────────┘
└──────────┴───────────────────────────────────────────────────────────────────────────┘
```

Marks: `✓` passed, `✗` failed, `▒` stale, `░` not covered, `○` requirement with no criteria.

### Views

- **By requirement (default).** Module, requirement, criterion, then the test cases that prove it.
- **By suite.** Service, then test class or scenario, then cases, each with the codes it proves. The detail shows the
  steps of the last run, its log lines and the history of recent runs (`#18 ✗ #17 ✓ #15 ✓`).

### Top of the page

Tiles: criteria covered (%), pass rate, failed, stale, functional requirements without criteria. A stacked bar shows
passed, failed, stale and not covered. Filters follow the Tracker: module, release, priority, status, search, and the
address keeps the view after `?`.

### What success looks like

Every criterion of a release is covered, passing and current: 100 % covered, 0 failed, 0 stale, 0 requirements without
criteria. The admin can then:

- judge **release readiness** (R1, 69 requirements) at a glance;
- find **which failure matters**: the row names the requirement, the test and the step that broke;
- trust **"complete"**: `implementation_complete` can cite green criteria as evidence (step 2 of the tooling design);
- see **gaps**: `░` and `○` rows show what nobody has tested or specified.

## Backend

One read-only endpoint, for example `GET /api/test-coverage` (reached as `/admin-api/test-coverage`; same controller
pattern as the others, so it is open only to a signed-in `ADMIN`). No new tables.

It joins:

- `req_item_current` and the agreed `verifies` links (criterion to requirement) and module, release, priority;
- for each (service, test name, kind), the latest `adm_test_result` and its run, with the run's `version` compared with
  the service's live version;
- `proves` expanded to one row per code (`unnest`), only for results that name a code.

It returns the tree inputs and the per-code evidence; the status rules and roll-ups are computed in
`admin-frontend/src/` (a `coverage.ts`, as `tree.ts` does for the requirements tree), so the rules are testable
without the server. The server may later also give the roll-ups (`Implementations` already does for progress).

Frontend: `Quality.tsx`, a `quality` entry in `TABS` (`Shell.tsx`), a line in `main.tsx`, styles in `style.scss`.

## Check

A `*Check.java` in `box/check.sh` for the endpoint (latest result wins, stale against the live version, a failed
result does not prove, dropped criteria left out, a test naming a requirement directly). A small check of the status
and roll-up rules in `coverage.ts`.

## Decisions (user, 12 December 2026)

The user confirmed all four recommendations.

1. **Catalog later.** The page is built on run history, with no new tables. "Not run" arrives with stored scenarios (1d;
   built 12 December 2026).
2. **Coverage unit.** The criterion, rolled up to the requirement. Business rules and non-functional requirements stay
   out of v1 (they are allowed in `proves`).
3. **Staleness for v1.** The last run was on an older live version of the service. `files_hash` is not used.
   **Changed 12 December 2026 (user decision, option "by files hash"):** a run is on the live version when its
   `files_hash` equals the fingerprint of the live version's files, because the gate run of a deploy happens before the
   switch and so has no `version`. See "Deploy gate" below.
4. **Placement.** A top-level "Quality" tab after Tracker, not a sub-view of Requirements.

## As built

- `GET /api/test-coverage` also returns `suites`: one entry per (service, test, kind) with its latest result in full
  (message, `proves`, scenario `steps` from `adm_test_result.detail`, duration) and `history`, the last 10 results,
  newest first. Java tests have no steps. Log lines of a run are not stored, so they are not shown.
- `coverage.ts` has the rules (`groupSuites`, `filterSuites`, `historyLine`, `failingSteps`, `suiteOf`); a test's
  status is the same rule as a code's. (Earlier a failed result was stored without its codes; the runner now stores
  them whatever the outcome.)
- Quality has a "By requirement | By suite" switch (`view=suite` after `?`; the open test is `test=`). The by-requirement
  detail shows the failing step and the run history of each test.
- Deviations from the design above:
  - A failure on an older version is also stale (the code has changed since), not only a pass.
  - The by-suite view stops at service, then test. Java test cases are not split from their class.
  - There is no "open run" link and no log lines: neither is stored.
  - A skipped test counts as not run.
  - Criteria that verify nothing active appear under "Not attached to a requirement".
  - The runner now stores the codes a test names whatever its outcome (see `services.md`), so a failed test shows the
    codes it names.
  - The "Requirements without criteria" tile and the roll-up count every requirement with no active criteria, as in
    the design (14 / 21), whether or not a test names it directly. Only the status mark "no criteria" is kept for a
    requirement with neither criteria nor a direct test; with a direct test it shows that test's status.
- Access: `GET /api/test-coverage` is checked on the admin port in `TestCoverageCheck`: 401 without a sign-in, 403 for a
  signed-in user without `ADMIN`, 200 for an `ADMIN`.

## Deploy gate: files hash, source and "Not run" (12 December 2026)

Built on branch `deploy-test-gate`; design of the gate: `test-automation-design.md`.

- **Live by files hash.** `on_live_version` is no longer `run_version = live_version`. `TestCoverageController` computes,
  for each running service, the fingerprint of the live version's stored files (`ServiceTester.hash`, the one the runner
  stores in `files_hash`; it can be recomputed because it depends only on the stored paths and contents) and a run is
  on the live version when its `files_hash` equals it. So the gate run of a deploy (no `version`) counts, a manual run
  of a draft that equals what runs counts, and a draft that differs is still stale. Rolling back to old files makes the
  runs of those files live again, by design. `run_version` is still returned, as information. `files_hash` is not
  returned. This applies to `evidence`, `unattributed`, `suites` and each entry of `history`.
- **Source.** Each run, and each history entry, has `run_source`: `deploy` (the gate of a deploy) or `manual`
  (`service_test`). The detail shows it ("run #18 (deploy gate)"); a gate run shows the version that runs now.
- **Not run.** `catalog` lists, for each running service, the stored scenarios of its live version (name, kind
  `scenario`, file, the codes in `proves`, `live_version`). `coverage.ts` turns a catalogued scenario that has **no result
  at all** into a suite and into evidence with outcome `notrun` for each code it names (`notRunSuites`, `notRunEvidence`,
  `allSuites`); `resultStatus` reads `notrun` as Not run. A scenario that has run on any version has a result, which is
  passed, failed or stale as before. Not run ranks below stale and above not covered, as in the order of badness. A stored
  file that cannot be read is left out of the catalog (the gate refuses it). Java tests are not catalogued. The by-suite
  view lists never-run scenarios, and their detail says it has no result yet.

## Screens (13 December 2026, `screens-design.md` step 6, `V20`)

A run of `adm_test_run` belongs to a **service or a screen** (`service` is now nullable, `screen` is new, a check keeps
exactly one). The answer keeps the field name `service` for the subject's name and adds `subject_kind` (`service` or
`screen`) to `evidence`, `unattributed`, `suites`, each history entry and `catalog`, so a service and a screen may share a
name. `screens` lists the screens with their live version.

| Part | How a screen differs |
| --- | --- |
| Live by fingerprint | The screen version's stored `files_hash` (its page and its scenarios, `ScreenController.hash`) is compared with the run's, not recomputed |
| Catalog | The stored scenarios (`scenarios` of the live version, named by their file `tests/<name>.json`), so a scenario with no result is "Not run" |
| `coverage.ts` | `subjectKey` (`kind:name`) keys suites, groups, `suiteOf` and `notRunSuites`; services come before screens; a blocked step (browser runs are read only) counts as not passed in `failingSteps` |
| Quality tab | A group reads `screen <name>`; a step shows `what` and its message; a screen has no page to link to until the Screens tab (step 7) |
| Overview | No new rule: the evidence feeds `buildCoverage`, so a passing scenario on the live version makes the requirement tested, an older one stale, a blocked or never-run one not run (`lifecycle.check.ts`) |

A scenario with a blocked step that is not optional is stored as `skipped` (outcome of the result) and so counts as
**Not run**, never as a pass. A failure picture is returned by `screen_test` but not stored.

## Build steps (each reviewed before the next)

1. Endpoint and its check.
2. `coverage.ts` rules and roll-ups, with a check.
3. `Quality.tsx`, by requirement, with tiles, filters and detail.
4. The by-suite view.
5. Docs and `CLAUDE.md` line. Later: evidence in `implementation_complete` (step 2). "Not run" from stored scenarios:
   built 12 December 2026 (above).

## What stays out

Running tests from this page, editing or marking anything, drag and drop, history charts, and coverage of code lines.
