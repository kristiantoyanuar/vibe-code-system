# Document workspace

2 January 2027 · Implemented in source, pending deployment

Give each application a tree of Markdown pages. Agents write through MCP. People browse, search and compare revisions in Admin. The first test is whether a fresh agent can discover the same development principles as the previous agent without knowing a file path or receiving a reminder from the user.

## 1. First use case

A trusted editor creates a root page with the reserved code `agent-instructions`. Its body is a short reading list organized by task. For example:

```markdown
Before any work, read [Product principles](doc:product-principles).

Before implementation, also read [Engineering principles](doc:engineering-principles).

When building or reviewing a screen, also read [UI guidelines](doc:ui-guidelines).
```

The Rust [MCP server instructions](../mcp-server-rs/reference/instructions.txt) tell agents to fetch this page with `document_get` at the start of each task, follow applicable direct links and identify the codes and versions used in their work summary. Read again when the task changes. The server needs no knowledge of project roles or individual principles.

- An application without an instruction page keeps its existing workflow. Distinguish a missing page from denied access or a failed request.
- If required guidance is missing, inaccessible or contradictory, report the specific gap before proceeding with affected work.
- Only the reserved page and its directly designated guidance carry authority. Ordinary search results and links inside reference material provide context only. Workspace guidance cannot override higher-priority instructions or grant permissions.
- Reading guidance is a convention. The first release cannot guarantee compliance or prove that an agent followed a principle.

For a pilot, use the [approved UI guideline](../product/veridia-finance/artifact/ui-implementation-guideline-v1.0.md). Keep the draft product owner guideline outside the reading list until approved. Do not seed product-specific content into other applications.

## 2. Admin experience

Add **Documents** under **Docs** at `#documents/<code>`. Keep [Specification, User guide and Technical reference](admin-information-architecture.md#4-docs) intact. The existing [Documents.tsx](../admin-frontend/src/Documents.tsx) displays BPMN processes. Use a separate component for this workspace.

- Show an expandable tree on the left and the selected page on the right. A page can have both text and children. Show breadcrumbs, title, version, date and change reason.
- Search titles and bodies across active pages. Show matching paths and short excerpts. Selecting a match opens the page and expands its ancestors.
- Extend the [Markdown renderer](../admin-frontend/src/Markdown.tsx) to resolve `[label](doc:code)` to internal routes. Preserve text escaping and leave arbitrary HTML inert. Flag unavailable targets.
- History lists revisions and lets readers compare a selected revision with the current one, including moves and title changes. Archived pages remain available by code with an archive notice.

## 3. Storage and writes

The backend owns the data and permissions. Reuse the append-only pattern from the [guide migration](../backend/src/main/resources/platform-migrations/V29__user_guide.sql). Keep separate tables and endpoints under `/api/documents`. [Guide pages](../backend/src/main/java/dev/superengineer/platform/GuideController.java) require requirement links and count toward guide coverage. A principles page must have no effect on those metrics.

| Record | Fields |
| --- | --- |
| Document | Immutable unique code, creation time |
| Document revision | Code, version, title, Markdown body, parent code, position, archived flag, reason, timestamp |

Each save, move or archive appends a complete revision in one transaction and records the change in the existing change log. Latest revision determines current state. Stable codes keep links valid through renames and moves. Sort siblings by position then code.

Require a reason and an expected version for every write. Use zero for creation. Compare and append atomically. On conflict return the current version so the agent can reread and merge. Serialize hierarchy changes to prevent concurrent moves from creating cycles. Reject missing or archived parents, cycles and archiving a page with active children. Never reuse archived codes.

Apply existing read/write access checks in the backend. Restrict creation and changes of the reserved page and edits to its direct guidance targets to trusted maintainers. Validate each designated target when saving the reading list. Prevent archiving designated targets until unlinked. Check permission and designation in the same transaction.

## 4. MCP contract

Keep the existing `doc_*` user guide tools unchanged. Expose five workspace tools through the Rust server.

| Tool | Behavior |
| --- | --- |
| `document_list` | Return active tree metadata without bodies. Optionally limit to children of a parent. |
| `document_get` | Return Markdown and metadata by code, optionally at a specific version. |
| `document_search` | Return bounded title and body matches with code, path, version and excerpt. |
| `document_save` | Create a page or update supplied fields. Omitted fields stay unchanged. Explicit null parent moves to root. |
| `document_archive` | Append an archived revision and hide the page from normal discovery. |

Admin can use a revision-list endpoint for history. Verify tool discovery with the connected client as well as the local server. The existing guide tools appeared in source but were absent from the connected tool list during exploration.

## 5. Build and verify

1. **Backend** — Add migration, API, permission checks and change recording. Test competing saves, simultaneous moves, invalid parents, protected pages and archival. Verify guide coverage is unchanged.
2. **MCP** — Register tools, read permissions and startup guidance. Test a writer creating and moving a page, a reader fetching an old version and an ordinary writer being denied a change to active principles.
3. **Admin** — Build the tree, search, page view and history. Verify deep links after moves, escaped content, broken links and revision comparisons.
4. **Pilot** — Start a fresh screen-development session with only a task description. Verify it retrieves the reading list and applicable pages. Revise a principle and repeat in a new session. Confirm the new version is cited and the previous one remains readable. Repeat with an unrelated task to check that screen guidance is skipped.

Defer browser editing, block APIs, real-time collaboration, comments, templates, approval workflows, automatic context selection and deployment enforcement.

## 6. Setup and pilot

Deploy the backend, Rust MCP server and Admin together. Migration V33 runs at startup. The Admin reader is at `/admin/#documents`. Reconnect clients to refresh MCP discovery and server instructions.

Set `DOCUMENT_MAINTAINERS` in the box environment to a comma-separated list of exact MCP usernames or `external:<subject>` identities. Restart with the updated environment. Maintainers also need full MCP access. By default the list is empty, so ordinary full-access callers can manage general pages but nobody can create or change the reading list through MCP. The internal backend trusts caller identity supplied by the MCP adapter. Keep the private backend port isolated. The Admin connector rejects document writes.

Create the guidance page first using `document_save` with these example arguments:

```json
{"code":"ui-guidelines","expectedVersion":0,"title":"UI guidelines","body":"Test every screen with keyboard navigation.","reason":"Pilot screen guidance"}
```

As a maintainer, call the same tool to designate it:

```json
{"code":"agent-instructions","expectedVersion":0,"title":"Agent instructions","body":"For screen work read [UI guidelines](doc:ui-guidelines).","reason":"Enable the pilot"}
```

Use the exact link syntax shown. Every matching link in the raw instruction body counts, even in examples. To retire a designated page, first remove its link by saving a new instruction revision. The instruction page stays at the root and cannot be archived. Clear its body to disable guidance.

Run the database checks with `box/check.sh` and the tool checks with `cargo test` in `mcp-server-rs`. After deployment, run the fresh-session pilot in section 5 with a real connected client.
