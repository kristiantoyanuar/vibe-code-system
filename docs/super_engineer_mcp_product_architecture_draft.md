# Super Engineer MCP

## Product Vision and Architecture --- Working Draft

**Status:** Concept / architecture exploration\
**Version:** 0.1\
**Date:** 26 November 2026

------------------------------------------------------------------------

## 1. Executive Summary

Super Engineer MCP is an AI-native platform for creating, operating, and
continuously improving complete business applications through
natural-language interaction.

The platform is designed for a system administrator, product owner, or
"super engineer" who wants to describe business requirements and
presentation outcomes without manually assembling the full technical
stack.

The user should primarily focus on:

1.  **Business logic** --- what the application must do.
2.  **Presentation** --- how users should interact with and experience
    it.

The platform handles the underlying engineering work: application
structure, BPMN orchestration, APIs, data models, frontend
implementation, integrations, testing, deployment, monitoring,
versioning, and controlled evolution.

The central architectural principle is:

> **The application definition is the source of truth; the running
> application is an executable version of that definition.**

The system uses MCP as its primary AI interaction and tool interface,
BPMN as the application behavior and orchestration backbone, and a
modern React-based frontend for rendering the user experience.

------------------------------------------------------------------------

## 2. Product Vision

Build a platform where a user can create and evolve an application by
describing business needs conversationally.

For example:

> "Build an inventory application where warehouse operators can receive
> stock, transfer stock between warehouses, and view inventory
> balances."

The platform should translate this into a complete application
definition, including:

-   Business requirements and rules
-   Data models and relationships
-   BPMN process definitions
-   REST API contracts and endpoint bindings
-   React UI pages and component metadata
-   Authentication and authorization rules
-   Automated tests
-   Deployment configuration
-   Monitoring and operational requirements

The user should not need to manually configure frameworks, wire database
connections, create API scaffolding, or assemble deployment pipelines
for every new project.

The experience should feel like working with an AI engineering team that
can understand the application as a whole and safely make changes over
time.

### Product principles

-   **Business-first:** users describe outcomes and business behavior,
    not infrastructure.
-   **BPMN-centered:** application behavior is represented and governed
    through BPMN.
-   **Metadata-driven UI:** presentation is declarative and dynamically
    renderable.
-   **MCP-first:** AI agents interact with the platform through
    well-defined tools and resources.
-   **Continuous evolution:** requirements can change throughout the
    application's lifetime.
-   **Safe by default:** proposed changes are analyzed, validated,
    tested, versioned, and approved before activation.
-   **Observable:** application behavior and performance can be measured
    and traced.
-   **Extensible:** specialized adapters and modules can support
    different languages, services, and infrastructure.

------------------------------------------------------------------------

## 3. Product Scope and User Experience

### 3.1 Primary user

The primary user is a system administrator or super engineer responsible
for creating and managing business applications.

The platform should support both technical and less technical users, but
its core workflow should not require users to be full-time software
developers.

### 3.2 Primary interaction model

The main interface is conversational and MCP-driven.

A user can ask the system to:

-   Create a new application.
-   Explain or inspect an existing application.
-   Add or modify a business requirement.
-   Change a workflow.
-   Add a page, form, table, or dashboard.
-   Add an API or integration.
-   Investigate an error or performance issue.
-   Run tests.
-   Prepare and deploy a release.
-   Roll back an application version.

The AI should understand the application definition and its dependencies
before making changes.

### 3.3 What users should focus on

The platform should abstract away repetitive engineering setup.

Users primarily define:

-   Business requirements
-   Business rules
-   Processes and approval policies
-   Data and information needs
-   User roles and permissions
-   UI layout and interaction preferences
-   Integration requirements

The platform manages the implementation details and exposes them when
the user needs to inspect or control them.

------------------------------------------------------------------------

## 4. High-Level Architecture

The architecture is organized around five major areas:

1.  **MCP and AI orchestration layer**
2.  **Application Definition Manager (ADM)**
3.  **BPMN-centered application runtime**
4.  **React-based UI runtime**
5.  **Infrastructure and engineering operations**

``` text
                         USER
                          |
                  Conversational UI
                          |
                    MCP Interface
                          |
                AI Agent Orchestrator
                          |
             Application Definition Manager
          _____________|________________
         |       |       |       |       |
        BRD    BPMN    Data     API      UI
         |       |      Model  Contracts Metadata
         |_______|_______|_______|_______|
                          |
                 Versioned Definition
                          |
                  Validation / Tests
                          |
                 Approval / Activation
                          |
              Application Runtime Layer
          _____________|________________
         |              |               |
      BPMN Runtime   API Runtime     React UI Runtime
         |              |               |
      Adapters       Services       Metadata Renderer
         |              |               |
         |______________|_______________|
                          |
               Database / Integrations
                          |
              Infrastructure / DevOps
```

The diagram is conceptual. The final implementation may split these
responsibilities into independently deployable services or modules as
scale and operational needs become clearer.

------------------------------------------------------------------------

## 5. MCP and AI Agent Orchestration

MCP is the primary interface through which AI agents inspect and operate
the platform.

The AI orchestration layer coordinates specialized engineering roles.

Potential agents include:

-   **Business Analyst:** clarifies requirements and creates BRD-level
    definitions.
-   **Process Analyst:** translates business behavior into BPMN.
-   **Solution Architect:** designs application boundaries,
    dependencies, and technical decisions.
-   **Data Architect:** designs entities, relationships, indexes, and
    migrations.
-   **Backend Engineer:** implements services and adapters.
-   **Frontend Engineer:** defines pages, components, and presentation
    metadata.
-   **QA Engineer:** creates and executes test plans.
-   **DevOps Engineer:** manages build, deployment, environments, and
    rollback.
-   **Security Engineer:** reviews identity, permissions, secrets, and
    vulnerabilities.
-   **Performance Engineer:** investigates bottlenecks and validates
    performance targets.

An orchestrator coordinates these roles, maintains shared context,
tracks work, and requests user approval where necessary.

### MCP responsibilities

The MCP interface should expose tools and resources for:

-   Application discovery and inspection
-   Requirement management
-   Definition and version management
-   BPMN modeling and deployment
-   UI and API definition management
-   Data model and migration management
-   Test execution and result retrieval
-   Git and artifact operations
-   Environment and deployment operations
-   Monitoring, logs, and diagnostics
-   ChangeSet creation, review, approval, and activation

MCP tools should have explicit permissions and auditable outcomes.
High-impact operations, especially production changes, should use
approval gates.

------------------------------------------------------------------------

## 6. Application Definition Manager (ADM)

The Application Definition Manager is the central system of record for
an application's intended design and behavior.

It stores the complete, versioned application definition and the
relationships between its parts.

### 6.1 Managed artifacts

ADM manages:

  -----------------------------------------------------------------------
  Artifact                            Purpose
  ----------------------------------- -----------------------------------
  BRD / Requirements                  Business goals, user needs,
                                      constraints, acceptance criteria

  BPMN definitions                    Processes, events, gateways, tasks,
                                      and orchestration

  Data model                          Entities, relationships,
                                      constraints, indexes, and
                                      migrations

  API contracts                       Routes, methods, schemas,
                                      endpoint-to-process bindings

  UI metadata                         Pages, layouts, components, forms,
                                      tables, and navigation

  Business rules                      Validations, calculations,
                                      policies, and decision logic

  Security metadata                   Users, roles, permissions, and
                                      access policies

  Integration metadata                External systems, events,
                                      credentials references, and
                                      mappings

  Test definitions                    Unit, integration, API, UI,
                                      regression, and performance tests

  Dependency graph                    Relationships and impact paths
                                      between artifacts

  Release definitions                 Compatible artifact versions and
                                      deployment configuration
  -----------------------------------------------------------------------

### 6.2 Traceability

Requirements should be traceable to the technical artifacts that
implement and verify them.

Example:

``` text
BRD-015: Warehouse operators cannot transfer reserved stock
    |
    +--> BPMN-008: Transfer Stock Process
    |
    +--> RULE-004: Available Stock Calculation
    |
    +--> API-012: Transfer Stock Endpoint
    |
    +--> UI-006: Transfer Stock Form
    |
    +--> TEST-024: Reserved Stock Transfer Rejection
```

This traceability enables impact analysis when a requirement changes.

### 6.3 Definition versus runtime

ADM is not the runtime itself.

-   ADM stores and versions the intended application definition.
-   Validation services check whether definitions are consistent and
    deployable.
-   The runtime executes an approved and activated definition.
-   Runtime observations can inform future improvement proposals.

AI-generated changes should first become proposed changes in ADM. They
should not silently mutate production runtime state.

------------------------------------------------------------------------

## 7. BPMN as the Application Behavior Backbone

BPMN is a foundational architectural decision.

The application is not merely a conventional application with a workflow
engine attached. BPMN is the primary representation of application
behavior and orchestration.

### 7.1 BPMN responsibilities

BPMN definitions should represent or orchestrate:

-   Business processes
-   Business operations
-   User actions
-   Approval flows
-   API operation behavior
-   Data operation sequences
-   Business rules and decision points
-   Events and external integrations
-   Background jobs
-   Error handling and compensation paths

Specialized adapters execute concrete operations such as SQL queries,
Java services, HTTP calls, messaging, and UI actions.

### 7.2 BPMN and UI responsibilities

The selected approach separates behavior from visual presentation:

-   **BPMN controls behavior:** actions, navigation decisions,
    validation flow, process state, API calls, and transitions.
-   **UI metadata controls appearance:** page structure, component
    types, layout, styling, field definitions, and visual properties.
-   **React renders the UI:** a metadata-driven renderer turns UI
    definitions into actual React components.

This avoids forcing visual details such as spacing, colors, and column
widths into BPMN.

### 7.3 REST API integration

Every application endpoint should be registered and bound to a BPMN
operation or process.

Example bindings:

  -----------------------------------------------------------------------
  Endpoint                            BPMN interaction
  ----------------------------------- -----------------------------------
  `POST /api/orders`                  Start an order process

  `GET /api/orders/{id}`              Execute a BPMN-bound query
                                      operation or read model

  `POST /api/orders/{id}/approve`     Complete a user task or correlate a
                                      message

  `POST /api/orders/{id}/cancel`      Invoke a cancellation operation or
                                      correlate an event

  External webhook                    Correlate an event with the
                                      relevant process
  -----------------------------------------------------------------------

A process binding registry maps HTTP methods and routes to BPMN
operations.

The runtime should support: - Starting process instances - Querying
process state - Completing user tasks - Correlating messages and
events - Returning synchronous operation results - Handling asynchronous
operations - Tracking correlation IDs and execution history

### 7.4 Efficient execution

Not every API request needs to become a long-running, persistent
workflow instance.

The architecture should distinguish:

1.  **Short-lived synchronous execution:** for simple reads,
    validations, and CRUD operations.
2.  **Durable process execution:** for long-running workflows,
    approvals, timers, and external events.
3.  **Hybrid execution:** for synchronous API work that also starts or
    interacts with a durable process.

All operations remain represented and governed through BPMN definitions
and bindings. The runtime may compile or optimize definitions into
efficient execution plans while preserving BPMN as the source of truth.

This is important for API throughput, latency, database efficiency, and
resource usage.

### 7.5 BPMN runtime responsibilities

The runtime must handle:

-   Process definitions and versions
-   Process instances and state persistence
-   User tasks and task assignment
-   Event and message correlation
-   Timers and scheduled work
-   Retry and timeout policies
-   Error handling and compensation
-   Transaction boundaries
-   Idempotency
-   Execution history and audit trails
-   Identity and authorization context
-   Process migration where explicitly supported

------------------------------------------------------------------------

## 8. Modern React-Based UI Architecture

The frontend should use a modern React-based framework and a
metadata-driven rendering model.

### 8.1 Recommended starting stack

  Layer                       Proposed technology
  --------------------------- ----------------------------------------
  UI framework                React
  Language                    TypeScript
  Development/build tooling   Vite
  Component system            Ant Design or shadcn/ui
  Styling                     Tailwind CSS, where appropriate
  UI definition format        JSON-based metadata
  Server communication        REST and WebSocket/SSE
  Dynamic page loading        React lazy loading and module registry

The component library should be selected after a small design-system
prototype. Ant Design offers a broad enterprise component set; shadcn/ui
offers more control over the component implementation and visual
language.

### 8.2 Metadata-driven rendering

The user should be able to describe a page without manually writing a
React component.

Example conceptual UI metadata:

``` json
{
  "page": "inventory",
  "title": "Inventory",
  "layout": "standard",
  "components": [
    {
      "type": "search",
      "id": "product-search",
      "label": "Search products"
    },
    {
      "type": "data-table",
      "id": "inventory-table",
      "dataSource": "inventory.list",
      "columns": [
        { "field": "sku", "label": "SKU" },
        { "field": "productName", "label": "Product" },
        { "field": "availableQuantity", "label": "Available" }
      ]
    },
    {
      "type": "button",
      "id": "adjust-stock",
      "label": "Adjust stock",
      "action": "inventory.adjust"
    }
  ]
}
```

This is illustrative, not a finalized schema.

The React renderer maps supported metadata component types to reusable
React components. Actions are dispatched through the BPMN binding layer.

### 8.3 UI runtime responsibilities

-   Page and route registry
-   Component registry
-   Metadata validation
-   Dynamic page rendering
-   Forms, tables, dialogs, navigation, and dashboards
-   UI state management
-   BPMN action dispatch
-   Permission-aware rendering
-   Error and loading states
-   Component and module versioning
-   Hot reload of page definitions and metadata

### 8.4 Custom components

A metadata-driven renderer should not prevent advanced customization.

The platform should support: - A standard component library for common
business interfaces. - Reusable custom React components for specialized
needs. - Versioned UI modules with explicit dependencies. - A controlled
extension mechanism and permission model.

The goal is to avoid writing custom React for routine pages, not to
eliminate React extensibility.

------------------------------------------------------------------------

## 9. Hot Reload and Runtime Versioning

The application must support updating logic and UI without restarting
the entire application.

Hot reload applies to three independently managed areas:

1.  **Presentation runtime:** pages, components, forms, layout, and
    styling.
2.  **Business runtime:** rules, services, validations, and API
    bindings.
3.  **Process runtime:** BPMN definitions, tasks, events, and
    orchestration.

### 9.1 Stable foundation

The runtime kernel should remain stable while versioned application
definitions and modules are activated dynamically.

The foundation may include: - HTTP server and API gateway -
Authentication and authorization - Database connection management - BPMN
execution engine - UI metadata renderer - Service and module
registries - MCP interface - Observability and audit services

### 9.2 Activation behavior

When a new version is activated:

-   New requests use the new compatible endpoint bindings.
-   Existing in-flight requests finish with their original execution
    context.
-   New BPMN instances use the new process definition.
-   Existing BPMN instances remain pinned to their original process
    version unless explicitly migrated.
-   Pending tasks remain associated with the process version that
    created them.
-   UI clients receive updated metadata according to the release policy.

### 9.3 Safe BPMN deployment

A new BPMN version should be: 1. Parsed and validated. 2. Checked for
referenced service and task availability. 3. Checked for compatible API,
data, and security definitions. 4. Tested. 5. Deployed as a new version.
6. Activated for new instances.

Existing process instances should not be silently rewritten. Migration
must be an explicit, validated operation.

### 9.4 Safe business logic reload

Business logic should use versioned modules or isolated execution units.

In a JVM-based implementation, relying exclusively on basic class
redefinition is insufficient for arbitrary structural changes and
dependency updates. A versioned module/classloader or isolated service
execution model is more appropriate.

### 9.5 Safe UI reload

The UI runtime should be able to fetch and activate updated
page/component metadata without a full frontend application restart.

The runtime should preserve compatible user state where possible and
handle incompatible changes gracefully.

### 9.6 Database migrations

Hot reload does not mean uncontrolled schema changes.

Database changes require: - Versioned migrations - Compatibility
checks - Backup and recovery strategy - Expand-and-contract patterns
where appropriate - Defined migration ordering - Rollback or
forward-recovery plans

The platform should avoid activating a new application definition before
its required schema and runtime dependencies are ready.

### 9.7 Release compatibility

Related BPMN, service, API, UI, and data-model versions should be
activated as a compatible release set.

A release should define the exact artifact versions it expects. This
avoids a new process calling an incompatible service or a new UI relying
on an unavailable API.

------------------------------------------------------------------------

## 10. Continuous Requirements Improvement

Applications are expected to evolve regularly.

The system should treat each requirement change as a controlled
engineering change rather than an isolated code-edit request.

### 10.1 Example: inventory reservations

Initial requirement:

> Build an inventory application where warehouse operators can receive
> stock, transfer stock between warehouses, and view inventory balances.

Later change:

> When the sales department creates an order, inventory should be
> reserved. Warehouse operators must not be able to transfer reserved
> stock.

The AI should identify the affected artifacts:

  Area             Potential change
  ---------------- ------------------------------------------------------------
  Requirements     Add stock reservation behavior
  Data model       Add reservation records and reserved quantity
  Business rules   Available stock = on-hand stock − reserved stock
  BPMN             Add reservation process and update transfer process
  API              Add reservation/order operations
  UI               Display reserved and available quantities
  Security         Define sales and warehouse permissions
  Tests            Add reservation, concurrency, and transfer-rejection tests

### 10.2 ChangeSet

The AI should create a proposed ChangeSet.

A ChangeSet records: - Change request and business reason - Requirements
affected - Directly affected artifacts - Indirectly affected artifacts -
Unaffected areas - Potential breaking changes - Data migration needs -
Test plan - Deployment and rollback plan - Approval status

Example:

``` yaml
change_set:
  id: CS-002
  title: Introduce stock reservations
  status: proposed
  changes:
    - requirements
    - data_model
    - business_rules
    - bpmn
    - api
    - ui
    - tests
  requires:
    - impact_analysis
    - schema_validation
    - regression_tests
    - deployment_approval
```

This is an illustrative structure, not a finalized contract.

### 10.3 Change lifecycle

``` text
Requirement change
       |
       v
AI impact analysis
       |
       v
Proposed ChangeSet
       |
       v
User review and approval
       |
       v
Update application definitions
       |
       v
Consistency checks and tests
       |
       v
Release candidate
       |
       v
Deployment approval
       |
       v
Activate new version
       |
       v
Monitor and evaluate
```

### 10.4 Multi-level approval example

A later requirement might say:

> Transfers below 1,000 units require warehouse manager approval.
> Transfers above 1,000 units require department head and finance
> approval.

The AI should evaluate changes to: - BRD and acceptance criteria - BPMN
gateways and approval tasks - Business rules and thresholds - Roles and
permissions - UI task screens and approval actions - API contracts, if
affected - Tests for threshold boundaries and authorization - Existing
pending transfers that may be affected

It should produce a ChangeSet and identify how existing process
instances will be handled. It must not silently alter pending approvals.

------------------------------------------------------------------------

## 11. Versioning Model

Versioning should distinguish between the complete application
definition, individual artifacts, and deployed runtime releases.

### 11.1 Application definition version

Represents a consistent version of the application's overall intended
behavior.

Example: `Inventory App Definition v2.0`.

### 11.2 Artifact versions

Individual artifacts can evolve independently.

Examples: - BPMN process `StockTransfer v3` - UI page
`InventoryList v5` - API contract `Inventory API v2` - Data model
`Inventory Schema v4`

### 11.3 Runtime deployment version

Represents the compatible set of artifact versions activated together.

Example:

``` yaml
release:
  application: inventory
  version: 2.1.0
  artifacts:
    bpmn: 3
    ui: 5
    api: 2
    data_model: 4
    business_rules: 3
```

### 11.4 Rollback

The platform should support: - Reverting to a previous compatible
release. - Restoring previous UI and API bindings. - Reverting or
compensating business logic changes. - Database recovery or forward-fix
strategies. - Auditing who approved and activated a release.

Database rollback requires special care because data transformations may
not be safely reversible.

------------------------------------------------------------------------

## 12. Engineering and Infrastructure Capabilities

The platform should provide a preconfigured application foundation so
users do not need to assemble a full stack for every project.

Initial deployment direction: **single VM**, with the ability to evolve
toward more distributed deployment models when required.

### 12.1 Infrastructure management

-   VM provisioning and configuration
-   CPU, memory, disk, and network management
-   Firewall and port configuration
-   Software installation and configuration
-   Service lifecycle management
-   Reverse proxy and TLS
-   Environment variables and secrets references
-   Snapshots and backups
-   Restore and environment cloning
-   Capacity monitoring and scaling

### 12.2 Application engineering

-   Project and module scaffolding
-   Backend and frontend file management
-   Git branches, commits, merges, and pull requests
-   Build and dependency management
-   Artifact management
-   Automated deployment and rollback
-   Environment management: development, testing, staging, production

### 12.3 Testing

-   Unit tests
-   Integration tests
-   API tests
-   UI and browser-based end-to-end tests
-   Regression tests
-   Performance, load, stress, spike, and soak tests
-   Security and dependency scans
-   Test coverage and quality reports

### 12.4 Identity and security

Potential integrations and capabilities: - Local identity provider or
external identity provider - OAuth2 and OpenID Connect - SAML where
needed - LDAP and enterprise directories - MFA - Users, groups, roles,
and permissions - Secrets management - SSH key management - TLS
certificate management - Network isolation - Audit logging - Approval
gates - Isolated execution for untrusted code

### 12.5 Observability

-   Centralized logs
-   Metrics and traces
-   Error and exception reporting
-   Health checks
-   Database performance monitoring
-   API latency and throughput
-   BPMN process execution metrics
-   Queue depth and worker utilization
-   Alerts and incident diagnostics

### 12.6 Artifact and dependency management

-   Maven and Gradle
-   npm and frontend packages
-   Container images and registries
-   Internal artifact repositories
-   Dependency version pinning
-   License scanning
-   Software composition analysis
-   Vulnerability scanning

------------------------------------------------------------------------

## 13. Performance and Scalability Considerations

BPMN-centered architecture must not impose unnecessary overhead on
high-volume API operations.

The runtime should be designed to measure and optimize: - Throughput -
p50, p90, p95, and p99 latency - CPU and memory consumption - Allocation
and copying overhead - Database connection utilization - Query and batch
sizes - Queue depth and processing delay - Worker concurrency - Process
persistence overhead

### 13.1 Execution profiles

Different operations should use appropriate execution profiles:

  -----------------------------------------------------------------------
  Profile                 Typical use             Runtime behavior
  ----------------------- ----------------------- -----------------------
  Synchronous             Reads, simple updates,  Low-latency execution
                          validations             

  Durable workflow        Approvals, long-running Persisted process state
                          processes               

  Asynchronous            Batch jobs, event       Queued and scheduled
                          processing              execution

  Hybrid                  API operation plus      Synchronous response
                          workflow initiation     with durable
                                                  continuation
  -----------------------------------------------------------------------

These are execution strategies under the same application definition,
not separate sources of business truth.

### 13.2 Measurement-driven optimization

The platform should establish baselines and use historical measurements
to guide optimization.

Potential optimization areas: - Connection pool sizing - Database
batching - Query plans and indexes - Caching - Queue backpressure -
Worker scheduling - Serialization and data copying - Process-state
persistence - API prioritization and resource isolation

Performance decisions should be based on workload measurements and
service-level objectives, not fixed assumptions.

------------------------------------------------------------------------

## 14. Application Lifecycle

A typical application lifecycle:

1.  Create an application.
2.  Describe business requirements.
3.  Generate the initial application definition.
4.  Review BPMN, data, API, UI, and security definitions.
5.  Generate and validate implementation artifacts.
6.  Run automated tests.
7.  Deploy to a development or testing environment.
8.  Review and approve a release.
9.  Activate the release.
10. Monitor application behavior.
11. Submit requirement changes.
12. Generate ChangeSets and repeat the improvement cycle.

The platform should support inspection at every stage. Users should be
able to ask why a process behaves a certain way, which requirement
caused a particular rule, or which pages and APIs will be affected by a
change.

------------------------------------------------------------------------

## 15. Key Architectural Components

The following components form a conceptual initial decomposition.

  -----------------------------------------------------------------------
  Component                           Main responsibility
  ----------------------------------- -----------------------------------
  MCP Gateway                         Exposes tools and resources to AI
                                      agents

  AI Orchestrator                     Coordinates agents and engineering
                                      tasks

  Application Definition Manager      Stores complete application
                                      definitions and versions

  ChangeSet Manager                   Tracks proposed changes, impact,
                                      approval, and status

  Requirement/Traceability Service    Connects requirements to
                                      implementation and tests

  BPMN Runtime                        Executes process definitions and
                                      manages instances

  Process Binding Registry            Maps endpoints and actions to BPMN
                                      operations

  API Runtime                         Handles HTTP routes, contracts, and
                                      request context

  Service/Adapter Registry            Provides reusable execution
                                      adapters

  UI Metadata Registry                Stores pages, layouts, components,
                                      and UI versions

  React UI Renderer                   Renders metadata as a modern React
                                      application

  Data Model Manager                  Manages schemas, migrations, and
                                      data metadata

  Identity and Policy Service         Manages authentication,
                                      authorization, and policy
                                      evaluation

  Test Orchestrator                   Runs tests and collects results

  Release Manager                     Creates, validates, activates, and
                                      rolls back releases

  Observability Service               Collects logs, metrics, traces, and
                                      diagnostics

  Infrastructure Manager              Manages VM and application
                                      infrastructure
  -----------------------------------------------------------------------

These are logical responsibilities. They do not all need to become
separate microservices in the first implementation.

------------------------------------------------------------------------

## 16. Initial Technology Direction

The technology choices below are starting proposals, not final
commitments.

  -----------------------------------------------------------------------
  Area                                Initial direction
  ----------------------------------- -----------------------------------
  Primary interaction                 MCP

  Application behavior                BPMN

  Frontend                            React + TypeScript

  Frontend build tooling              Vite

  UI rendering                        Metadata-driven React renderer

  Backend/control plane               Java-based implementation is a
                                      natural candidate

  Database                            PostgreSQL is a natural candidate
                                      for control-plane metadata

  Deployment                          Single VM initially

  Implementation languages            Polyglot where justified

  Runtime update model                Versioned modules and dynamic
                                      registries

  Communication                       REST plus WebSocket/SSE where
                                      appropriate

  Source control                      Git

  Testing                             Automated multi-layer test
                                      orchestration
  -----------------------------------------------------------------------

The BPMN engine, component library, backend framework, isolation model,
and deployment packaging still require evaluation and a proof of
concept.

------------------------------------------------------------------------

## 17. Important Design Constraints and Risks

### 17.1 BPMN complexity

If every small operation becomes a separate heavyweight workflow, the
system may become difficult to manage and slow.

**Mitigation:** use reusable subprocesses, task types, adapters, and
compiled execution plans. Keep BPMN as the source of truth while
selecting efficient execution profiles.

### 17.2 UI metadata limitations

A metadata-driven UI may not cover every specialized interface.

**Mitigation:** support custom, reusable React components through a
controlled extension and module system.

### 17.3 Hot reload compatibility

Updating BPMN, services, APIs, UI, and data schemas independently can
create incompatible combinations.

**Mitigation:** activate compatible release sets with explicit
dependencies and version pinning.

### 17.4 Existing process instances

Long-running instances may continue for days or months while definitions
evolve.

**Mitigation:** pin instances to process versions and provide explicit,
validated migration tools.

### 17.5 Database evolution

A new application version may require schema changes that cannot be
safely rolled back.

**Mitigation:** use versioned migrations, compatibility checks, backup
strategies, and expand-and-contract patterns.

### 17.6 AI-generated changes

AI may misunderstand requirements or create incomplete definitions.

**Mitigation:** use traceability, impact analysis, validation, automated
tests, review, approval, and audit history.

### 17.7 Security of generated code and tools

AI-generated code and infrastructure operations can introduce security
risks.

**Mitigation:** use least privilege, sandboxing, secrets management,
code scanning, approval gates, and isolated execution.

### 17.8 Single-VM limits

A single VM simplifies the first deployment but introduces capacity and
availability limits.

**Mitigation:** keep logical boundaries clear so workloads can be
separated later without prematurely introducing distributed-system
complexity.

------------------------------------------------------------------------

## 18. Proposed Proof of Concept

The first proof of concept should validate the most distinctive
architectural ideas, not attempt to implement every infrastructure
capability.

### PoC objective

Demonstrate that a user can create and evolve a small business
application through conversational requirements, with BPMN controlling
behavior and React rendering metadata-driven UI.

### Suggested scenario: inventory application

Initial requirements: - Create products. - Register warehouses. -
Receive stock. - Transfer stock between warehouses. - View on-hand and
available inventory.

Then introduce a change: - Add stock reservations. - Prevent transfers
of reserved stock. - Display reserved and available quantities.

### PoC capabilities

1.  MCP interface for creating and inspecting an application.
2.  ADM storing requirements and application artifacts.
3.  BPMN definitions for receiving, transferring, and reserving stock.
4.  REST endpoints bound to BPMN operations.
5.  React frontend rendering pages from UI metadata.
6.  Hot reload of UI metadata and BPMN definitions.
7.  Version pinning for existing process instances.
8.  ChangeSet generation and impact analysis.
9.  Automated tests and release activation.
10. Basic logs, metrics, and audit history.

### PoC acceptance criteria

-   A user can describe the initial application in natural language.
-   The platform generates a traceable application definition.
-   The UI renders from metadata in React.
-   UI actions invoke BPMN-bound operations.
-   REST endpoints invoke or query BPMN operations.
-   A requirement change produces a proposed ChangeSet.
-   The platform identifies affected BPMN, data, API, UI, and test
    artifacts.
-   The change can be validated and activated as a new version.
-   Existing process instances are not silently changed.
-   UI and process updates do not require restarting the entire
    application.
-   Basic performance and correctness measurements are available.

------------------------------------------------------------------------

## 19. Open Decisions

The following decisions remain open and should be resolved through
architecture discussions and prototypes:

1.  Which BPMN engine best supports the required execution, versioning,
    and extension model?
2.  Should the first backend runtime be a modular Java application, or
    should some execution components be isolated services?
3.  Which React component system best fits enterprise forms, tables,
    dashboards, and custom extensions?
4.  What is the canonical schema for UI metadata?
5.  How should BPMN operations represent simple synchronous CRUD and
    query operations?
6.  How should generated business logic be packaged, isolated, and
    hot-reloaded?
7.  What is the contract between ADM and the runtime?
8.  How are compatible release sets validated and activated atomically?
9.  What is the initial identity provider and permission model?
10. Which capabilities belong in the first PoC versus later platform
    releases?

------------------------------------------------------------------------

## 20. Closing Principle

Super Engineer MCP should not be thought of as merely an AI code
generator, a workflow engine, or an infrastructure automation tool.

It is an **AI-native application engineering platform**.

Its core job is to maintain a coherent, versioned definition of an
application, translate user intent into that definition, execute it
through a BPMN-centered runtime, render its experience through a modern
React frontend, and continuously evolve it through controlled
engineering changes.

The user describes what the business needs and how the application
should feel. The platform takes responsibility for turning that intent
into a tested, observable, deployable, and maintainable application.
