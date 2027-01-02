# Admin app: menu and pages, with Tests and Documentation

31 December 2026. Status: **steps 1 to 7 built on branch `admin-information-architecture`, for review** (see
[What was built](#10-what-was-built)). Sections 1 to 9 are the proposal as written before building.

The admin app follows the life of the product from requirement to build, activity and settings. Two parts are weak:
testing is hidden inside Requirements, and there is no documentation of the product. This document sets out the menu,
the pages and the order of building them.

It was written from the code and design documents, not from a walk through the running app.

## 1. What there is today

| Section | Pages |
| --- | --- |
| Product | Overview, Requirements (views: Tree, Board, Tests) |
| Build | Data model, Processes, Services, Screens |
| Activity | Changes, Git |
| Settings | Permissions, Users, Box |

| Gap | Detail |
| --- | --- |
| Tests are hidden | The coverage page is a view of Requirements (`#quality`). No test case list, saved suites or run pages |
| No product documentation | Descriptions, UX and UI notes, service READMEs, process diagrams and the data model are on separate pages. Nothing assembles them |
| Releases have no page | A filter, and a grouping on Overview. No single answer to "is R1 ready?" |
| Backends without a page | Menu entries (`/api/menus`) and MCP access (`/api/mcp-access`) |

## 2. The menu

`+` new, `→` moved.

```
PRODUCT    Overview
           Requirements            views: Tree · Board
         → Roles & permissions     (was Settings, "Permissions")
         + Releases
BUILD        Data model
             Processes
             Services
             Screens
         + Menus
TEST     → Coverage                (was Requirements, "Tests")
         + Test cases
         + Suites
         + Runs
DOCS     + Specification
         + User guide
         + Technical reference
ACTIVITY     Changes
             Git
SETTINGS     Users
         + MCP access
             Box
```

Rules:

- A menu entry appears only when its page exists. No placeholders.
- Every address that works today keeps working: `#quality`, `#quality/<code>`, `view=suite`, `test=`, `#permissions`,
  `#tracker`.
- Pages keep the present pattern: one toolbar row, filters in the address, a drawer for the chosen row, read only.
- With about 18 entries the menu is near the height of a laptop screen. If it gets too long, Test and Docs can each
  become one entry with views (the Requirements pattern).

| Page | Address | Data |
| --- | --- | --- |
| Releases | `#releases`, `#releases/<code>` | Exists, joined in the browser. Release notes need a new read endpoint or many calls to `/changes` |
| Menus | `#menus` | Exists (`/api/menus`) |
| Coverage | `#quality` | Exists (`/api/test-coverage`) |
| Test cases, Suites, Runs | `#cases`, `#suites`, `#runs` | New tables and endpoints |
| Specification | `#specification` | Exists: requirements, links, modules, releases, roles |
| Technical reference | `#reference` | Exists: tables, services, processes, screens. Check that one call per object is fast enough |
| User guide | `#guide` | New tables, endpoints and MCP tools |
| MCP access | `#access` | Exists (`/api/mcp-access`) |

## 3. Test

This takes over `quality-management-plan.md` (18 December 2026, also proposed and not built) and changes one thing: its
four parts become four menu entries in their own section instead of tabs of one page. Its rules on case identity,
revisions, runs and evidence stand as written there.

**Coverage.** Today's page, unchanged apart from its place. "By suite" is renamed "By screen or service".

**Test cases.** Every stored scenario and Java test, including those never run.

```
[Search] [Module ▾] [Release ▾] [Status ▾] [Kind ▾]
  Status  Case                                 Belongs to          Proves        Last run
  ✓       maker cannot approve own journal     service journal     AC-40         #18, live
  ✗       above limit needs a second approver  service journal     AC-41         #18, live
  ·       JournalRulesTest.testBalanced        service journal     (not run)     never
```

**Suites.** A named, ordered list of cases with a purpose, published as fixed revisions.

**Runs.** Every run, newest first; the drawer shows failing steps, the versions tested and who or what started it.

```
  Run   When          Source    Target               Passed  Failed  Skipped
  #19   30 Dec 14:02  manual    suite R1 regression  41      1       0
  #18   29 Dec 09:10  deploy    service journal      12      0       0
```

The admin app stays read only, so suites are saved and runs are started through MCP. Starting them from the admin app
would be a separate decision.

## 4. Docs

| Page | Made how | Contents |
| --- | --- | --- |
| Specification (the planned BRD) | Generated | Purpose and requirements by module, rules, acceptance criteria, roles, UX and UI notes. Filter by module and release; print or save as PDF from the browser |
| Technical reference | Generated | Tables, service APIs and READMEs, processes, screens, each with the requirement codes it implements |
| User guide | Written through MCP | How to do each task, for the people who use the application |

Generated pages are built from the current data every time, so they cannot go out of date. They are only as good as
what was recorded: a requirement with no description shows as a gap, marked as such.

### Specification

```
[Module ▾] [Release ▾] [Include drafts ☐]                              [Print]
┌ Contents ─────────────┐┌──────────────────────────────────────────────┐
│ 1 Finance             ││ 1.1.3  FR-23 Journal approval     agreed v4  │
│   1.1 General Ledger  ││ Description ...                              │
│     BR-03             ││ Rules: RULE-31 ...                           │
│       FR-23           ││ Acceptance criteria: AC-40, AC-41 ...        │
│ 2 Accounts Payable    ││ Who: ROLE-ACCOUNTANT can, ...                │
└───────────────────────┘└──────────────────────────────────────────────┘
```

A baseline (a frozen copy of the specification for a release) comes later and needs storage.

### User guide

Pages in a tree by module. Each page is Markdown, names the requirement codes it explains, and records the version of
each at the time it was saved.

| Status | Rule |
| --- | --- |
| Current | Every named requirement is still at the recorded version |
| Out of date | A named requirement has a newer version or was dropped |
| Missing | A functional requirement in use that no page names |

The admin app reads the guide as it reads the [documents](documents-reader-plan.md): a tree with the modules as its
branches, search (`GET /api/docs?text=`), "On this page", links between pages (`[text](doc:page-code)`), and revision
history with a comparison against the current version (`?version=`, `/versions`; `doc_get` reads an old one too).

Languages (`V35`): English is the main language, Indonesian the translation (`adm_doc_language`; no tool edits the
list). The main language holds the module, order and requirements. A translation has its own title, text and versions
and records the main version it was made from (`sourceVersion`); it is behind when the main title or text differs from
that version's. Status, missing pages and release warnings follow the main language. In the Git copy a translation is
`guide/<page>.<language>.md`; after a removed page is brought back, its translations return there when next saved.

A change to the screens or services behind a page does not mark it out of date in the first version.

Needed: platform tables for pages and their versions (the next free Flyway file, `V25` when this was written), change
record triggers, endpoints, and MCP tools `doc_list`, `doc_get`, `doc_save`, `doc_remove` in the Rust MCP server. Box
export and import and the Git copy need checking so that pages are carried.

## 5. Releases

A release today has only a code, name and position: no date and no state. Release is set on business, functional and
non-functional requirements; rules and criteria are reached through their links.

```
Releases
  R1  General Ledger     69 requirements    built 40   tested 22   documented 0   ▸

R1 General Ledger
  Defined 69 → Built 40 → Tested 22 → Live 18        Documented 0
  Blocking:  3 failing tests · 14 without criteria · 2 open questions
  Scope (tree) · Release notes (what changed, from the change record)
```

(Numbers in the sketch are made up, apart from the 69.)

## 6. Links between pages

- **Overview** gains a Documented column, and its needs-attention list gains out of date guide pages.
- **A requirement's drawer** links to its test cases and guide pages.
- **A release** links to Coverage and the Specification filtered to it.

## 7. Build order

One step at a time, each reviewed before the next. Branch from `main`, which has the Rust MCP server.

| Step | What | Needs |
| --- | --- | --- |
| 1 | Menu regroup: Test section with Coverage; Roles & permissions to Product; Requirements views become Tree and Board | Frontend only |
| 2 | Releases page, without release notes at first | Frontend only |
| 3 | Specification, then Technical reference | Frontend; endpoints only if loading is too slow |
| 4 | Test cases and Runs | Quality plan section 1: tables, endpoints, MCP tools |
| 5 | Suites and runs across services and screens | Quality plan section 2 |
| 6 | User guide, the Documented column and release notes | Tables, endpoints, MCP tools |
| 7 | Menus and MCP access pages | Frontend only |

Steps 1 to 3 add value with no database change. Each step ends with its check (`box/check.sh` or
`admin-frontend/checks/`), the admin frontend build and an update of the documentation.

## 8. To decide

| # | Question | Recommendation |
| --- | --- | --- |
| 1 | Who reads the user guide? | The application's end users. Then it is shown in the main app too, and the admin app shows what is missing or out of date |
| 2 | Test and Docs as sections, or one entry each with views? | Sections, so they are seen |
| 3 | Must a release be documented to be ready? | A warning at first, not a blocker |
| 4 | Is MCP access changed from its new page, or only shown? | Changed there: its settings already answer only on the admin port, and MCP cannot change its own access. This is an exception to the admin app being read only, like import on the Box page |

## 9. Not in this proposal

Editing requirements or guide pages in the browser, baselines, Word export, service logs and process runs in the admin
app, and tests that commit (quality plan section 4).

## 10. What was built

All seven steps of section 7, with the recommendations of section 8: Test and Docs are sections, a missing guide page is
a warning on a release, and MCP access is changed from its page.

- Tables: `V27` (test catalog), `V28` (suites and runs), `V29` (guide pages). `V26` is the menu header's
  (`tool-changes`).
- MCP tools: `test_case_list`, `test_case_get`, `test_run_list`, `test_run_get`, `test_status`, `test_suite_list`,
  `test_suite_get`, `test_suite_save`, `test_suite_publish`, `test_run_start`, `doc_list`, `doc_get`, `doc_save`,
  `doc_remove`.
- Guide pages are Markdown, versioned, in the change record and in the Git copy under `guide/`. A page records the
  version of each requirement it explains; a newer version or a dropped requirement makes it out of date.
- Release notes are the newest 200 changes to the release's requirements and to the links onto them.

Not built:

- The user guide is **not shown in the main app** (section 8, question 1). That needs a new public path and a decision
  on who sees which page.
- From [quality-management-plan.md](quality-management-plan.md): runs of a draft or of a chosen older version,
  cataloging draft cases, mapping a renamed test to its old case, archiving a case, editing a case's criterion links,
  section 3 (release readiness evidence and completion evidence) and section 4 (sandbox).
- Suite runs of screen scenarios are checked with a stand-in browser runner only, not with Chromium.
