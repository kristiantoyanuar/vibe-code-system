# Requirements: dependencies and organisation

**Status:** draft 3. Build steps 1 to 3 are done. Step 4 (admin) is done and awaiting review.
**Date:** 27 November 2026
**Mock-up:** `requirements-organisation-mockup.html` (open it in a browser)

## 1. Goal

1. Record that one requirement cannot work without another.
2. Organise requirements top-down, with module highest, and sort and filter them by priority, release and other aspects.
3. Keep the history of every change, including priority and release.
4. Keep the admin app read-only. All changes go through MCP.

## 2. Structure, top down

```
Module                     Finance
  Sub-module               General Ledger
    Business requirement   BR-03 Approve journals
      Function             FR-08 Approve journal
        Rules, tests, questions
    Non-functional
```

- A rule that applies to several functions appears under each of them.
- A question that blocks a business requirement appears under it.
- A function belongs in the same module as its business requirement. A difference is shown as a warning, not refused.
- Items the tree cannot place are shown under "Not attached" or "No module", never hidden.

## 3. Dependencies

One new relation, `depends_on`. "A depends_on B" means A cannot work without B.

| Allowed | Example |
| --- | --- |
| Functional to functional | Approve journal depends on Submit journal |
| Business to business | Approve journals depends on Record journals |

- Dependencies may cross modules.
- No mixing of levels. Business dependencies are entered, not worked out from functional ones.
- It is not process order (that is BPMN) and not delivery order (that is priority and release).
- It uses the existing links, so it has draft, agreed, dropped, history and a note (`condition`).

**Checks**
- A requirement cannot depend on itself.
- No cycles. The error names the chain, for example `FR-04, FR-07, FR-04`.

**Review flags** (one direction only, unlike other links)

| What changed (previously agreed item) | What gets flagged |
| --- | --- |
| The prerequisite (B) is reworded or dropped | The link and A |
| The dependent (A) is reworded or dropped | Nothing through this link |

Only direct dependents are flagged, as other links do today.

## 4. Priority and release

| Field | Values | On which items |
| --- | --- | --- |
| Priority | `must`, `should`, `could`, `wont`, or not set | Business, functional, non-functional |
| Release | A list you define (code, name, position), or not set | Same |

- Rules, acceptance criteria and questions get none. They are seen through the requirement they link to.
- Changing priority or release does not create a new requirement version and does not return an agreed item to draft.
- Note: the architecture draft also uses "release", for a deployable set of artifacts. We can treat them as the same release later, but this design does not connect them.

Changes to both are kept in the change record (section 5).

**Warnings, worked out and not stored**
- A depends on B, and B has a lower priority.
- A depends on B, and B is in a later release, or has none while A has one.

Warnings never block a save.

## 5. Change record

**Rule:** every change to requirement data is recorded with what changed, the old and new value, why and when. Records are only added, never edited or deleted.

**Today**

| Change | Recorded? |
| --- | --- |
| Item title, description, status | Yes, as versions with reason and time |
| Link added, condition or status changed | Stored as versions, but `requirement_get` and the admin page show only the current link |
| Item moved to another module | **No** |
| Item or link flagged for review, or the flag cleared | **No**, overwritten |
| Module created, renamed or moved | **No**, overwritten |
| Who made the change | **No** |
| Which changes were made together | **No**, only matching times |

**Design**
- Each save call becomes one numbered **change**: reason and time.
- Each change lists its **entries**: what (item, link, module, release), which one, field, old value, new value.
- Entries cover everything: creation, wording, status, links, module, priority, release, review flags, and module and release definitions.
- The existing version tables stay and point to their change.
- `module_save` and `release_save` start asking for a reason.
- The database refuses updates and deletes on the change and version tables.
- Existing versions are loaded into the change record with their reason and time. Earlier module moves, module renames and review flags cannot be recovered.

**Reading it**
- `requirement_get` returns the item's whole timeline, including its links.
- New `change_list`: changes filtered by item, module or time.
- Admin: a timeline in the detail pane and a Changes tab. (Not in the mock-up.)

**Who is not recorded** (decided 27 November 2026), because there is no sign-in or token. Changes made before identity exists will never have a name.

**Not covered:** edits made by someone with direct database administrator access, and data model and BPMN documents, which already keep versions with a note.

## 6. MCP and API

| Change | Detail |
| --- | --- |
| `requirement_save` | Accepts `depends_on` links, `priority` and `release`. Empty removes, left out keeps. The existing `reason` goes into the change record |
| `requirement_list` | Returns and filters by `priority` and `release` |
| `requirement_get` | Adds the full dependency chain both ways, and the full timeline |
| `change_list` (new) | Changes filtered by item, module or time |
| `requirement_link_list` (new) | All links, filtered by relation or module |
| `release_list`, `release_save` (new) | Manage releases |
| Server instructions | Explain dependencies; ask the user before setting priority or release |

Database: new migrations with the two relation rules, a no-self-dependency check, a `release` table, `priority` and `release_id` on `req_item`, the change and entry tables, and the updated view. Cycle checking is in the application.

## 7. Admin page

**UX, UI and design**

Functional requirements can capture an optional `experience` object through `requirement_save`. Its `ux`, `ui`
and `design` sections contain optional text properties. For example, this updates flow and feedback for journal
submission while preserving any existing design details.

```json
{
  "reason": "Define how preparers recover from an unbalanced journal",
  "items": [{
    "code": "FR-07",
    "expectedVersion": 7,
    "expectedExperienceVersion": 0,
    "experience": {
      "ux": { "exceptionsRecovery": "Keep all entered lines available to edit after a rejected submission." },
      "ui": { "feedbackFocus": "Display the imbalance amount and explain how to correct it." }
    }
  }]
}
```

Omitted or null experience section properties keep their values. Blank text clears a property. Experience
changes create a separate design draft and leave the functional version, agreement and dependency review
flags intact. Record any change to business behavior separately in the functional scope, rules, acceptance
criteria or permissions. Keep observable acceptance criteria as separate items linked through `verifies`.

`requirement_get` returns the current design in `experience`, alongside its `version`, `status` and
`basedOnRequirementVersion`. Use `experience_history` to compare full revisions and `last_agreed_experience`
to find the most recent independently approved design. The timeline includes individual field changes. The
functional `history` and `last_agreed` continue to show the experience snapshot from each functional revision.
Existing experience changes are imported as design drafts with their original reasons and timestamps.

Use `experience_validate` with the requirement code and patch to check it before saving. When the user approves a
saved draft, call `requirement_save` with `experienceStatus: "agreed"`. Include the versions read before editing or
approving as `expectedVersion` and `expectedExperienceVersion`. Use experience version `0` when there is no design.
These guards are optional for compatibility. A stale version rejects the entire save, including other items and links.

**Screen component tree**

Use `experience.ui.componentTree` to record an ordered screen hierarchy. Every item has a unique stable `id`
and a `type`. Use `children` for nesting, `content` for labels and data bindings, and `visibility.when`
for the condition that shows an item. A state names its condition and may specify feedback and appearance.
An interaction has a trigger and observable effect, with an optional condition. `appearance` describes the
item itself, `layout` describes how it arranges its children, and `accessibility` records details such as focus
and announcements. A repeated item declares a collection `source` and stable item `key`. Nodes also accept
`label`, `binding`, `visibleWhen` and `enabledWhen` as text, `actions` as an ordered text array, and `props`
and `accessibility` as JSON objects. Unknown node properties are rejected with their location in the tree.
Supported fields and empty arrays are preserved.

```json
{
  "componentTree": [{
    "id": "invoice-detail",
    "type": "page",
    "content": { "label": "Invoice detail" },
    "children": [{
      "id": "record-payment",
      "type": "button",
      "content": { "label": "Record payment" },
      "visibility": { "when": "Invoice has an outstanding balance and the user can record payments." },
      "states": [{ "name": "disabled", "when": "Payment submission is in progress." }],
      "appearance": { "variant": "primary", "size": "medium", "width": "fit-content" },
      "interactions": [{ "trigger": "activate", "effect": "Open the Record payment dialog for this invoice." }],
      "accessibility": { "focusOnOpen": "Payment amount field" }
    }]
  }]
}
```

Send the complete tree to replace it and keep existing component IDs when revising it. Omit the tree to
preserve it or send an empty array to clear it. Other UI text properties follow their existing patch rules.
The requirement drawer shows component details in expandable rows, and tree edits appear in its timeline.

**Tree (default)**
- The structure of section 2, with expand and collapse, and "open to" modules, business, functions or everything.
- Inside each module you can arrange by business requirement (default), priority, release or status. Module stays highest.
- Filter by priority, release and search. Parents of a match stay visible.
- Click a column header to sort items that share a parent.
- Columns: requirement, priority, release, status, needs, open questions, tests, roles.
- The view choice is kept in the address, so refresh and bookmarks work. (Not in the mock-up.)

**Detail**
- Sections: depends on, needed by, rules, tests, permissions, open questions, answered questions, change timeline.

**Changes tab:** changes newest first, with reason, time and old and new values.

**Not now:** dependency diagram, paging, manual ordering, editing in the browser.

**Permissions tab:** one role at a time (list of roles, then what it can do, with the others who can), rows grouped
by module and business requirement.

## 8. Proposed dependencies (not confirmed)

You are not sure about these yet. They would be saved as drafts in step 2 and reviewed one by one. Drop any you disagree with.

| A depends on B | Why | Confidence |
| --- | --- | --- |
| FR-02, FR-03 on FR-01 | An account must exist before it is changed or deactivated | High |
| FR-04 on FR-01 | Journal lines need accounts | High |
| FR-05, FR-06, FR-07 on FR-04 | A draft must exist | High |
| FR-09 on FR-07 | Only a submitted journal can be rejected | High |
| FR-08 on FR-07 | Only a submitted journal can be approved | High |
| FR-08 on FR-12 | Posting needs an open period (RULE-04) | High |
| FR-11 on FR-08 | Only a posted journal can be reversed | High |
| FR-13 on FR-12, FR-14 on FR-13 | A period is opened, closed, then reopened | High |
| FR-15 on FR-13 | Year-end close needs closed periods | Medium |
| FR-17 on FR-16, FR-08 | Revaluation needs rates and posted balances | High |
| FR-18 to FR-21 on FR-08 | Reports show posted amounts | Medium: they work without data, but show nothing |
| BR-02 on BR-01 | Journals need a chart of accounts | High |
| BR-02 on BR-05 | Journals are dated in a period | Low: only posting needs an open period |
| BR-03 on BR-02 | Approval needs recorded journals | High |
| BR-04 on BR-03 | Corrections apply to posted journals | High |
| BR-07 on BR-03 | Reports show posted amounts | Medium |

## 9. Data to tidy (no code)

- 17 acceptance criteria and Q-10 to Q-13 have no module. The tree places them through their links, but filtering by module on today's page hides them.
- 14 of 21 active functional requirements have no acceptance criteria.
- Business and functional requirements have no descriptions.

## 10. Build steps

Each step is reviewed before the next. Back up the database before steps 1 to 3. The change record comes first, so everything after it is recorded.

| Step | Content | Done when |
| --- | --- | --- |
| 1 | Change record, `change_list`, full timeline | Every kind of change in section 5 appears in the record, and editing a record is refused |
| 2 | `depends_on`, checks, flags, MCP tools | Accepted dependencies are entered, and a cycle is refused |
| 3 | Priority and release | Set through MCP on GL items without changing their status, and each change is recorded |
| 4 | Admin tree, detail and Changes tab | Matches the agreed mock-up and sections 5 and 7 |

This goes ahead of the planned BRD and baselines work.

## 11. Decided (27 November 2026)

- Requirement changes are fully recorded.
- Priority values are must, should, could, wont.
- The delivery field is called "release".
- Requirements are organised top-down, with module highest.
- Dependencies exist at business and functional level.
