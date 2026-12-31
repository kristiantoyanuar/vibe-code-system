# Quality management in the admin app and MCP

18 December 2026. Proposed implementation plan for review. Sections 1 and 2 were built on 31 December 2026 on branch
`admin-information-architecture`, in part; what is left is listed in
[admin-information-architecture.md](admin-information-architecture.md#10-what-was-built).

QA should be able to start from a release or acceptance criterion, find its test cases, build a reusable regression suite,
run an exact revision of that suite, and trace the outcome back to the tested artifacts and criteria. Build this into
**Admin → Tests** (`#quality`) and expose the same operations through MCP.

## What we can build on

| Existing capability | Gap this plan closes | Source |
| --- | --- | --- |
| The Tests page shows coverage by requirement and criterion, current and stale results, and recent history grouped by screen or service. | A catalog with stable case IDs, named reusable suites, and a run detail page that can be opened from coverage. | [Coverage design](test-coverage-design.md), [Tests page](../admin-frontend/src/Quality.tsx) |
| Screens store named browser scenarios. Services store JSON scenarios and Java test files. Deploys snapshot those tests with the artifact and run a gate. | Independent case and suite revision history, exact test selection, and runs against selected artifact versions. | [Screen scenarios and gate](screens-design.md#tests-and-the-gate), [Service tests](services.md), [Deployment automation](test-automation-design.md) |
| Acceptance criteria link to functional requirements with `verifies`. Release is assigned to requirements. | Cross-artifact regression by requirement or release, with missing coverage visible before and after a run. | [Requirements and releases](requirements-organisation-design.md#4-priority-and-release), [Regression design](development-tooling-design.md#1d-regression-by-requirement-and-a-deploy-gate-partly-built-12-december-2026-awaits-review) |
| The backend records screen and service runs and results. The admin coverage endpoint is read-only and MCP has per-artifact runners. | Shared admin and MCP operations for cases, suites, runs, and coverage. | [Coverage controller](../backend/src/main/java/dev/superengineer/platform/TestCoverageController.java), [Run schema](../backend/src/main/resources/platform-migrations/V15__test_runs.sql) |
| Screen tests block writes. Service tests normally run in a transaction that rolls back. | Browser workflows that commit and verify data in a disposable environment. | [Screen data handling](screens-design.md#what-a-browser-run-does-to-data), [Sandbox proposal](development-tooling-design.md#1c-sandbox-for-tests-that-need-a-commit-after-a-spike) |

## 1. Establish case identity and trustworthy evidence

- Give each case a stable ID. Register screen scenarios by screen and scenario key, service scenarios by service and
  file path, and Java tests by service and test class/method. Track display names separately. Treat a rename as a new
  identity unless QA explicitly maps the new locator to the existing case. Discover Java tests using the existing
  compile and discovery path without invoking test methods. Report discovery errors separately from an empty catalog.
- A case revision records its source locator, the specific definition or file fingerprint, and the functional requirement
  or acceptance criterion versions it is intended to verify. Capture provenance from the artifact version used to
  register it. Multiple artifact versions can contain the same case revision. Record the resolved artifact snapshot on
  each run. For Java tests, fingerprint the test file and pin the whole service snapshot for execution.
- Start by cataloging definitions in deployed snapshots. Show draft definitions in the catalog once they can be pinned as
  immutable run inputs. Include discoverable Java tests with no result as **Not run**. Keep screen and service test files
  as the executable source. Their existing authoring tools and deploy workflow already validate and publish them.
- Expose paginated case and run history, run details and coverage through the backend. Use the same APIs for the
  Tests page and MCP. Proposed read tools are `test_case_list`, `test_case_get`, `test_run_list`, `test_run_get` and
  `test_status`. Keep the existing `/admin-api/test-coverage` response compatible with Overview, Requirements,
  Implementations and Screens. Preserve `#quality` links, including existing `view=suite` and `test=` links.
- Record the actual test origin on new results. [ServiceTester](../backend/src/main/java/dev/superengineer/platform/ServiceTester.java)
  accepts inline scenarios and currently stores the service files' fingerprint for their results too. An inline scenario
  can therefore look like a run of a stored case. Keep it visible as an ad hoc result and exclude it from release
  evidence. Preserve legacy history and label results whose case or requirement revision cannot be verified.

**Done when** QA can find an unrun Java test or stored scenario, inspect a historical result, and distinguish registered
case evidence from an ad hoc scenario with the same name. Existing deploy-gate history and deep links still work.

## 2. Add versioned suites and cross-artifact runs

- Extend Tests with **Coverage**, **Test cases**, **Suites** and **Runs**. Rename the current **By suite** view within
  Coverage to **By screen or service**. Reuse the release and module filters and the existing drawer for details.
- Let QA save a suite with a name, purpose and ordered list of case IDs. Publishing creates an immutable suite revision
  with pinned case revisions. Use an expected draft revision to surface concurrent edits. Archive a suite or case
  with a recorded reason and preserve its history. Restore an earlier suite configuration by publishing a new revision.
- Add `test_suite_list`, `test_suite_get`, `test_suite_save`, `test_suite_publish` and `test_run_start`. Let a run
  target a published suite revision, a requirement or a release. For a requirement or release run, freeze the resolved
  case list and artifact inputs at submission and list criteria with no runnable case. Resolve release membership via
  functional requirements and their agreed `verifies` links. A requirement release is a test scope. Capture the actual
  artifact versions separately because the platform does not currently publish a release as one artifact bundle.
- Resolve installed versions by default. An explicit numbered version can run when its stored definition and bundle
  can be loaded. An explicit draft run must freeze the draft before starting and display that target. Refuse a
  case/artifact mismatch with a reason. Use exact case selectors in a shared runner entry point. The current
  service `only` argument matches a substring and the public test tools load drafts. The new entry point should load
  stored snapshots without deploying them or editing drafts. Record effective dependencies where they are known.
- Use a parent run to track the queued and running states and link to the existing `adm_test_run` and
  `adm_test_result` records for each child execution. Store the resolved manifest, initiator, source and result
  summary. Return a run ID immediately, run work in order within the existing runner limits, and surface compile
  errors, browser unavailability, timeouts and skipped cases in the parent even when a runner produces no child row.
  Make repeated submissions with the same request key return the original run. After interruption, mark unfinished
  work and let QA retry it in a linked run using the pinned manifest. A run with zero executed cases cannot pass.
- Keep the existing per-artifact deployment gates. Extend case authoring in Tests once the catalog and run workflow
  are proven. Reuse the screen scenario and service file validators and storage for JSON scenarios. Java source
  stays with the service. Let QA inspect each revision and update its criterion links with a reason. Publish the
  resulting case revision when its executable definition can be resolved.

**Done when** QA can publish and run a suite containing a screen scenario and a service test, follow the run from the
admin app or MCP, and rerun the same manifest after a draft edit without silently picking up that edit.

## 3. Connect results to release readiness

- In **Coverage**, link each result to its case revision, child run and tested version. In **Runs**, show failed, blocked,
  skipped, timed out, unrun and uncovered cases or criteria separately. Link back to the requirement, screen or service.
- For release readiness, require a passing eligible result that matches both the current artifact fingerprint and
  the current acceptance criterion revision. Continue to use artifact fingerprints for the live match so a deploy
  gate run made before the version number was assigned can count. Match direct functional evidence to the functional
  requirement revision. Record the criterion links used by the run and roll up readiness using current links and
  release membership. Show historical evidence with unknown revision as unverified for release sign-off.
- Implement the evidence decision already documented for [implementation completion](development-tooling-design.md#step-2-evidence-and-bulk-handling-of-requirements).
  For applicable items, show eligible result IDs before marking completion and store them with the completion mark.
  Require passing evidence or an explicit recorded `no_test_reason`. Keep the agreed coverage unit of acceptance
  criteria rolled up to functional requirements. Start with a General Ledger release filter and a suite that exercises
  journal viewing and then service-side journal validation.
- Once manual runs are reliable, use the same run API for scheduled regressions and post-migration checks. Use an
  explicit mapping from migrations to suites until dependency selection is defined. Show each run's source and
  surface failures in the admin app. Choose an alert destination separately.

**Done when** editing a criterion after a passing run makes that evidence stale for release sign-off, and the release
view explains what failed, what has never run, and what has no case.

## 4. Add isolated runs for workflows that commit

Start with the [sandbox spike](development-tooling-design.md#1c-sandbox-for-tests-that-need-a-commit-after-a-spike).
Prove that the app, service data source, browser runner and any process runtime needed by the fixture all use an
isolated database. Use a disposable database with its own `app` schema and dedicated credentials. Start with synthetic
fixtures. Restrict access to the live database and external integrations from sandbox runs. Keep the existing read-only
browser path for live-target tests. Permit writes only on the sandbox endpoint and use short-lived test identities there.

Prove the first workflow by saving a synthetic journal through the browser and reading it back through a subsequent
request. Check that success, failure and timeout all clean up the disposable environment and leave live records
unchanged. Store the outcome and fixture version as sandbox evidence. Show the environment on the run and keep its
result distinct from evidence of a passing run on live artifacts.

## Access, migration and verification

- Start with existing admin access and the existing MCP operator scope. A QA user without `ADMIN` needs a separately
  reviewed permission model covering the admin shell, API routes and MCP tool authorization. Scope that access to
  viewing quality evidence, authoring tests or suites, and running tests as applicable. [Admin access](users-and-sign-in.md#the-admin-api-and-its-sign-in) · [MCP access](mcp-oauth.md#connect-an-openai-client)
- Use additive Flyway migrations for case and suite identities, immutable revisions and run manifests. Register current
  definitions idempotently, preserve existing run IDs, and leave unverified history readable. Check restore of
  platform data with the existing [box export/import](box-migration.md). Keep existing artifact publishing and the
  [Git copy](git-copy-design.md) as the record of deployed test sources.
- Verify with the backend harness in `box/check.sh`, the admin coverage and lifecycle checks, and
  `npm --prefix admin-frontend run build`. Exercise old data, an exact selection where two cases share a name prefix,
  historical reruns, simultaneous edits, missing browser, runner interruption, duplicate requests, and changed criteria.
  Walk through the General Ledger pilot in the signed-in admin app and compare its result IDs with MCP.
