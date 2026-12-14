# Which requirements are implemented by what

27 November 2026. Requirement plan step 3.

A **link** says that one version of an artifact (a migration, a process, a service or a screen) implements a requirement as it
read at that time. It records what the builder says; **it does not prove the code works.**

## Linking

| How | When |
| --- | --- |
| `migration_apply`, `process_save`, `service_deploy`, `screen_deploy` take `requirements` | Always required, at least one. A service gives the full list at every deploy |
| `implementation_link` | For things built before, or to remove a wrong link |

Unknown, dropped and role codes are refused and nothing is published. The codes are checked first. Since 12 December
2026 `service_deploy` then also runs the service's whole test set and is refused if any test fails (`services.md`,
`test-automation-design.md`); the links are written only when the version is saved, so a refused deploy links nothing.
Linking itself is unchanged: a link still records what the builder says, and a passing gate is evidence, not a link. A migration's links are written right after it
(its SQL runs on another login); the codes are checked before it runs.

## Progress

| Progress | Meaning |
| --- | --- |
| not started | Nothing in use is linked |
| in progress | Something in use is linked |
| complete | The user agreed it is finished (`implementation_complete`) |
| outdated | The requirement's title or description changed after it was linked or completed |

"In use" means: any migration, the newest process version, the running service version, the live screen version. Complete needs at least one
link in use to the requirement as it reads now.

## Where

`adm_implementation`, `adm_completion` and the views `adm_implementation_current`, `adm_progress` (`V11`). Rows are
only added or marked removed, and appear in the requirement's change record. Read with `implementation_list`. The
admin app shows a **Built** column and **Implemented by** on requirements, and the codes on services, processes and
the Data model tab's **Migrations** view. Module and folder rows on the Requirements tab show a roll-up
("7/12 complete"). The **Tracker** tab shows a read-only board (not started, in progress, complete, outdated) of the
built requirement types, optionally in swimlanes by module; cards cannot be dragged, because "complete" is only
recorded with `implementation_complete`.

## Not built

Screens (`V18`, kind `screen`, 13 December 2026): `screen_deploy` names the codes like `service_deploy`, and
`implementation_link` takes the kind `screen` with the screen's name and version. `screen_deploy` has the test gate with browser scenarios (`screens-design.md`, step 6): a passing scenario on the live version that names a code (`proves`) is evidence for it, like a service test. Browser runs are read only, so what a button writes stays proved by the service's tests.

Tests as evidence for `implementation_complete` (step 2 of `development-tooling-design.md`; the Quality tab shows test
results by requirement, but completion does not read them).
