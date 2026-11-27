# Super Engineer MCP: Project Plan

**Status:** Phase 0 in progress. The box (Java, PostgreSQL, jBPM, empty frontend) runs, with a separate MCP server for health, requirements and versioned definitions. Deploying and running BPMN is not built.
**Date:** 26 November 2026
**Source:** `docs/super_engineer_mcp_product_architecture_draft.md` (v0.1). Section numbers (§) refer to it.

## How this plan works

- We start with an empty box: a platform with an MCP server and no applications in it. Everything is then done through an MCP client.
- Performance is not a priority for now (decided 26 November 2026). The risk of BPMN being slow for simple operations stays open.
- Each phase ends with something that runs and an exit check. We do not start the next phase until the check passes or we change the plan on purpose.
- The inventory application (§18) is the test case from start to finish.
- No dates or effort estimates yet. We add them after Phase 0.

## Overview

| Phase | Name | Question it answers | Result |
| --- | --- | --- | --- |
| 0 | Empty box with MCP server | Can an MCP client operate the platform in the box? | A process deployed and run through MCP |
| 1 | Thin vertical slice | Does the whole path work for one operation? | Transfer Stock, end to end |
| 2 | Definition manager and MCP | Can an AI build the app from a description? | Inventory app created through MCP |
| 3 | Change and release | Can the app evolve safely while running? | Stock reservations added by ChangeSet |
| 4 | PoC hardening | Does it meet the PoC acceptance criteria? | Demonstrable PoC and go/no-go |
| 5 | Platform foundation | Can someone else run a real app on it? | Single-VM product with security and operations |
| 6 | Scale-out and ecosystem | Can it grow? | Later capabilities, chosen by demand |

Phases 0 to 4 are the proof of concept. Phases 5 and 6 only happen if the PoC succeeds.

## Phase 0: Empty box with MCP server

**Goal:** a Docker container on the Mac that holds the platform and no applications, operated only through MCP.

**In the box**
- Java 21 and Spring Boot 3.5 application. **Done.**
- jBPM 10.2.0 (Apache KIE) embedded in that application. **Done.**
- PostgreSQL 17. **Done.**
- nginx serving an empty React app. **Done.**
- MCP server over HTTP, as a separate Java project (`mcp-server/`) running as its own process on `/mcp`. **Started:** health check only.

**Decided (27 November 2026):** BPMN is loaded while the box runs, not compiled into the image. Not built yet. See `docs/bpmn-deployment-experiment.md`.

**First MCP tools (platform tools only, no shell or file access)**
- Check platform status. **Done** (`server_health`).
- One application per box (decided 26 November 2026), so no application tools.
- Versioned requirement items, links and role permissions. **Done** (brought forward from Phase 2).
- Save and read versioned BPMN text. **Done.** Data model text was removed on 27 November 2026: the real tables are
  the data model, changed by migrations through MCP.
- Modules to group requirements, and a separate read-only admin app including the role matrix. **Done.**
- Change record for requirements, links and modules, with `change_list`. **Done.**
- Dependencies (`depends_on`) with cycle checks, one-way review flags and `requirement_link_list`. **Done.**
- Priority and release on requirements, with `release_list`, `release_save` and warnings. **Done.**
- Admin requirements tree, dependency detail and Changes tab. **Done.**
- Next for requirements: BRD document and baselines; then tracking implementation artifacts.
- Later: group data models and processes by module.
- Validate and deploy a BPMN definition, and list versions.
- Start a process and read its result or state.

**Rules**
- The MCP port is reachable only from this Mac. No token at this stage (decided 26 November 2026); add one before the box is reachable from anywhere else.
- Data survives a container restart.
- Anything the client cannot do with these tools needs a new tool in the platform, followed by an image rebuild.

**Exit check:** starting from a fresh box, an MCP client (Claude Code) records requirements, deploys a BPMN definition, runs it, and still sees it after a restart.

## Phase 1: Thin vertical slice

**Goal:** one operation working through every layer, with definitions written by hand.

**Work**
- Transfer Stock as a BPMN definition with its adapters.
- Process binding registry: `POST /api/transfers` bound to the process.
- First version of the UI metadata schema and a React renderer for form, table, and button.
- Hot reload of the BPMN definition and page metadata.
- Library choice: Ant Design or shadcn/ui, from a small prototype.

**Decisions:** §19 items 3, 4.

**Exit check:** a user transfers stock from a rendered page, and both the process and the page can be changed without restarting the application.

## Phase 2: Definition manager and MCP

**Goal:** the application definition becomes the source of truth, and an AI can create it.

**Work**
- ADM storing requirements, data model, BPMN, API contracts, UI metadata, rules, and tests, with versions.
- Traceability links between requirements and artifacts (§6.2).
- Validation that checks the artifacts agree with each other.
- Versioned database migrations generated from the data model.
- Extend the Phase 0 MCP tools to cover all definition types.
- Generate the initial inventory app: products, warehouses, receive, transfer, view balances.

**Proposal:** use an existing MCP client (for example Claude Code) as the agent. Do not build our own agent orchestrator, specialised agents (§5), or chat interface during the PoC.

**Decisions:** §19 items 6, 7.

**Exit check:** from an empty definition and a natural-language description, the inventory app is generated, runs, and each requirement traces to its artifacts and tests.

## Phase 3: Change and release

**Goal:** evolve the running app in a controlled way.

**Work**
- Impact analysis over the dependency graph.
- ChangeSet: proposed, reviewed, approved, activated (§10).
- Release sets with pinned artifact versions, activated together (§9.7).
- New process instances use the new version; running instances stay on theirs (§9.2).
- Rollback to the previous release, with a stated plan for database changes.
- Automated tests as a gate before activation.

**Decisions:** §19 item 8.

**Exit check:** adding stock reservations produces a ChangeSet naming the affected artifacts, passes tests, activates without restart, blocks transfer of reserved stock (including concurrent requests), and leaves existing instances unchanged.

**Note:** receive and transfer finish immediately, so version pinning needs a long-running process to test it. Add a transfer approval step (§10.4).

## Phase 4: PoC hardening

**Goal:** show the PoC meets §18 and decide whether to continue.

**Work**
- Basic logs, metrics, and audit history.
- Load test and record a performance baseline.
- Run every §18 acceptance criterion from a clean machine.
- Write down what did not work.

**Exit check:** all acceptance criteria pass, with a recorded go, change direction, or stop decision.

## Phase 5: Platform foundation

**Goal:** a single-VM product that can host a real application.

**Work**
- Identity, roles, permissions, and permission-aware UI (§12.4). Decides §19 item 9.
- Secrets handling, approval gates, sandboxing for generated code (§17.7).
- Environments (development, staging, production) and Git integration.
- Deployment, TLS, backup and restore.
- Observability and alerts.
- Custom React component extension mechanism (§8.4).

**Exit check:** one real application, other than the inventory demo, runs in production and goes through at least one change cycle, including a restore from backup.

## Phase 6: Scale-out and ecosystem

Chosen by real demand, not built in advance: specialised agents and orchestrator, our own conversational UI, process instance migration tools, polyglot adapters, SAML/LDAP/MFA, performance tuning, and running on more than one machine.

## Cross-cutting from Phase 0

- Every operation carries a correlation ID.
- AI-proposed changes never modify an active definition directly. Exception (user decision, 27 November 2026):
  a saved BPMN version is used at once. See `docs/process-runtime-design.md`.
- Idempotency and transaction boundaries are designed with each adapter, not added later.
- Secrets never go into definitions or Git.
- Even before Phase 5, the PoC is not exposed to the public internet, because it has no real authentication.

## Main risks

| Risk | Where it is tested |
| --- | --- |
| BPMN too slow or awkward for simple operations | Phase 1 (awkwardness), Phase 4 (speed) |
| UI metadata too limited | Phase 1, then Phase 5 |
| Generated definitions are inconsistent or wrong | Phase 2 |
| Hot reload creates incompatible versions | Phase 3 |
| jBPM build-time compilation conflicts with changing processes while running | Phase 0, before the MCP server |
| Database changes cannot be rolled back | Phase 3 |
| Scope too large for the people available | Review at every exit check |

## Answered (26 November 2026)

- Purpose: learning and experiment.
- Backend: Java 21 and Spring Boot 3.5 (changed from Java 25 to suit jBPM).
- BPMN engine: jBPM.
- Frontend: React, served by nginx in the same container.

## Still to be answered

- Who builds this, and how much time per week?
- Does it build on any part of Accel ERP, or start fresh?
