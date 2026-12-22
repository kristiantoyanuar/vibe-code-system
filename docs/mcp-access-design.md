# MCP access, controlled in the admin app

Design, 2026-12-22. Steps 1 and 2 of the build steps are built; the rest is not. Decisions marked **user** were agreed that day.

## Goal

An `ADMIN` decides in the admin app how MCP clients sign in, who may use MCP and what they may do. A change
applies at the next request, with no restart and no file to edit on the server.

## Today

- The installer picks one mode, written to `/etc/super-engineer/mcp-oauth.env` and into nginx: the shared install
  password, box OAuth, or an external issuer (`mcp-oauth.md`).
- Box OAuth lets every active `ADMIN` with a permanent password use every tool.
- Only ChatGPT and Codex can sign in (`OpenAiOAuthClients`), so Claude cannot.

## Decisions (user)

1. The shared install password stops working for `/mcp`. **Access tokens** replace it: one per user and client,
   revocable. The install password still guards the admin app.
2. Admins may have **full** access. Other users may only have **read** access.
3. Built for the Rust server only. The Java server stays as it is until the switch to Rust, then goes.

## Sign-in types

Each is switched on or off. All off means nobody can use MCP.

| Type | How | Available when |
|---|---|---|
| Access token | `Authorization: Bearer semcp_...`, a token created on the admin page | always |
| Box OAuth | the client opens a browser; the user signs in with their box account and approves | the installer set `MCP_BOX_OAUTH_ISSUER` (needs a public HTTPS address) |

An **external issuer** stays as it is, set by environment variables with its own allow list (full access). The
page shows that it is in use and does not manage it. Access tokens do not work beside it in this first version.

OAuth clients are also switched on or off one by one. The list is fixed in code, because each one is a metadata
address the box fetches and trusts:

| Client | Metadata document | Redirect |
|---|---|---|
| ChatGPT | `https://chatgpt.com/oauth/client.json` | chatgpt.com |
| Codex | `https://chatgpt.com/oauth/codex/client.json` | loopback |
| Claude Code | `https://claude.ai/oauth/claude-code-client-metadata` | loopback |
| Claude (web, desktop) | `https://claude.ai/oauth/mcp-oauth-client-metadata` | claude.ai |

Both Claude documents answered with these redirects on 2026-12-22. A real sign-in with them has not been tried.

OAuth tokens will name their client in an `mcp_client` claim (step 3), so switching a client off also stops the
tokens it already has. A token issued before that names none; it passes only while both ChatGPT and Codex are on.

## Who may do what

One level per user: `none`, `read` or `full`.

- An `ADMIN` with no setting has `full`, so nothing changes for today's admins. It can be lowered.
- Anyone else has `none` until set to `read`. `full` cannot be given to them.
- A user who is inactive, locked, on a temporary password or a test user has `none`, whatever is stored.
- A user who loses `ADMIN` drops from `full` to `none`.

`full` is every tool. It includes deploying code and changing the database, so it amounts to being an admin.

`read` is this list, held in the Rust server. A tool not in it is refused and left out of `tools/list`, so a new
tool is closed to readers until someone adds it:

`server_health`, `requirement_list`, `requirement_link_list`, `requirement_get`, `experience_validate`,
`change_list`, `implementation_list`, `module_list`, `release_list`, `role_list`, `user_list`, `menu_list`,
`process_list`, `process_get`, `process_versions`, `db_schema`, `migration_list`, `service_list`, `service_get`,
`service_logs`, `screen_list`, `screen_get`

Left out although some are labelled read only: `migration_check` (runs the SQL given, then rolls back),
`service_check` and `screen_check` (compile and build on the box), `screen_preview` (drives a browser with real
data as any role).

A reader still sees every requirement, all service code and logs, and the user list. There is no finer limit.

## Access tokens

- Created by an `ADMIN` for a user, with a name ("Ana's laptop") and an expiry: 90 days by default, a year at most.
- `semcp_` and 32 random bytes. Shown once. Only its SHA-256 is stored; the value is random, so no slow hash is
  needed.
- The token carries no rights of its own: the user's current level applies.
- Revoked on the page. Deactivating the user stops them too.
- Never written to a log.

## Who decides

The main app decides; the Rust server enforces. For each request:

1. Rust takes the bearer token. A `semcp_` token is passed on as it is. A JWT is first verified as now
   (signature, issuer, audience, expiry, scope, not an AI agent's).
2. Rust asks `POST http://127.0.0.1:8080/api/internal/mcp-access` with the token or the verified subject.
3. The answer is `read` or `full` with the user name, or 401 (bad, expired or revoked token) or 403 (this user or
   sign-in type is not allowed). Anything else is 503.

Nothing is cached, so revoking takes effect at once.

As today with box OAuth, **no MCP request passes while the main app is down**, `server_health` included. Use ssh
then.

nginx no longer chooses: `/mcp` always has `auth_basic off` and passes `Authorization` on. The Rust server refuses
every request without a valid sign-in. There is no open mode any more, also on a developer's machine.

## Data

New platform migration (`V24` today):

- `adm_mcp_setting`: one row. Token sign-in on, OAuth on, the OAuth clients switched on.
- `adm_mcp_user`: username, level.
- `adm_mcp_token`: id, username, name, hash, created, expires, revoked, last used.
- `adm_mcp_event`: who changed what and when. Only added, never edited, like `sec_user_event`.

Last use is written at most once a minute. Box export carries the whole database, so **import deletes all access
tokens**, as it does sessions, and so does a rollback of an import.

Starting values: tokens on, OAuth on where an issuer is configured, ChatGPT and Codex on, both Claude clients off.

## API and page

`/api/mcp-access` (settings, users, tokens, events) answers only on the admin port (8082), to a signed-in `ADMIN`,
and answers 404 on 8080. So the MCP tools, which call 8080, cannot change their own access. Service code with
full rights still can; that is what `full` means.

Admin app, **Settings › MCP access**: the server address to copy; the sign-in types and clients; users with their
level and last use; tokens with create and revoke; the record of changes.

## Upgrading

A box in shared password mode: its MCP clients stop working at the upgrade until each is given a token. The
installer says so, and drops the `MCP_AUTH=basic` choice. A box with OAuth carries on; admins keep `full`.

## Build steps

Review after each.

1. Migration, the decision endpoint and the admin API, with `*Check.java` tests.
2. The Rust server: ask the endpoint, both token kinds, the read list. Extend the comparison script.
3. OAuth: Claude clients, the on/off switches, sign-in for readers.
4. The admin page.
5. Build, install, nginx, and the switch from Java to Rust (step 5 and 6 of the rewrite).

## Not in this version

Levels per tool or module, rate limits per user, a log of every tool call, managing an external issuer on the
page, refresh tokens.
