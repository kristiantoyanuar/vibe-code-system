# Users, sign-in and roles

27 November 2026.

## What is protected

Three kinds of address (user decisions 2026-11-27 and 2026-12-10):

| What | Protection |
| --- | --- |
| The application's services, `/api/s/...` | A signed-in user; the service checks the roles. |
| The admin app's API, `/admin-api/...` | A signed-in user with the role **`ADMIN`** (see "The admin API" below). |
| `/mcp` | An access token or OAuth, everywhere (`mcp-access-design.md`). |
| `/git/` | Nothing of its own on a developer's machine; the install password on an installed box. |

Since 10 December 2026 this is also what a visitor from the internet reaches (Caddy passes the main app and the
admin app on the public address): see "Public reach" below.

Through nginx a browser reaches only `/api/s/`, `/api/auth/`, `/api/menu`, `/api/roles`, `/api/health`, `GET` on
`/api/screens/live/`, `/api/screens/draft/`, `/api/appearance` and its images, `PUT` on a one-time picture upload
address (`/api/document-images/upload/<token>`) and `/admin-api/`; every other `/api/...` answers `404`. The platform API (user management, migrations, deploys) is
reached by the programs on the box on `127.0.0.1:8080`, which only they can reach: the MCP server, and `install.sh`
for the first user. They send no sign-in to it. Without more, anyone who can run a program on the box can create a user
or reset a password, and so can an MCP client with `full` access. **Sign-in separates the application's users from each
other and keeps the admin app to its ADMINs. MCP has its own sign-in: an access token or OAuth, checked on every request
(`mcp-access-design.md`).**

Since 9 December 2026 a box installed with `install.sh` has an **install password** (user `install`, checked by
nginx) on the admin app, `/admin-api/` and `/git/`; see `install-password.md`. It is one shared password, not a user.
It does not guard `/mcp`. Without it (plain `docker compose up`) the other three are open to whoever reaches them.

Service code can read and change the user tables, like any other platform table (see `services.md`, Security).

## Users and roles

- A role is the code of an agreed role requirement, such as `GL_APPROVER`, or the built-in `ADMIN`. `ADMIN` gives
  nothing by itself: it counts only where a service asks for it. A user may hold several roles.
- Dropping a role requirement takes the role away. Rewording it does not.
- Users are never deleted, only deactivated.
- A change of roles applies to the next request. Deactivating or resetting a password signs the user out.
- The `can` and `cannot` links are not enforced by the platform. Each service checks the roles it needs.

## Managing users

MCP tools `role_list`, `user_list`, `user_save` and `user_password_reset`. No tool takes a password: a new user
and a reset get a temporary one, shown once, which must be changed before any service answers. The admin app's
**Users** tab only reads. A box needs one active user with `ADMIN` before its admin app can be used: `install.sh`
makes the first one; on a machine without it use `user_save`.

**A forgotten ADMIN password** (10 December 2026): run the installer again with `RESET=admin` (it asks "Reset a
password?" on a terminal; `ADMIN_USER` names the user, default `admin`). It resets the user through
`POST http://127.0.0.1:8080/api/users/<name>/reset-password` (loopback, no sign-in), signs in with the temporary
password and sets a generated one, which is shown once and is a real password (no forced change). By hand, the same
two calls plus `/api/auth/login` and `/api/auth/password` as in `install.sh`. The user must have `ADMIN`.

## Signing in

| Address | Takes | Answers |
| --- | --- | --- |
| `POST /api/auth/login` | username, password | `token`, `mustChangePassword`; also sets the cookie `session` |
| `GET /api/auth/me` | | The user and roles |
| `POST /api/auth/password` | currentPassword, newPassword (10 to 200 characters) | Signs out other sessions |
| `POST /api/auth/logout` | `{}` | |

All posts are JSON. Send the token as `Authorization: Bearer <token>`; a browser sends the cookie by itself.

```
curl -s http://127.0.0.1:8400/api/auth/login -H 'Content-Type: application/json' \
  -d '{"username":"ana","password":"..."}'
curl -s http://127.0.0.1:8400/api/s/journal/journals -H "Authorization: Bearer $TOKEN"
```

Without a user a service answers `401`; with a temporary password `403`.

- A session lasts 12 hours.
- Five wrong passwords lock the user for **15 minutes** (5 minutes before 10 December 2026, when the box became
  reachable from the internet). A reset of the password unlocks.
- Passwords are stored as PBKDF2 hashes, tokens as SHA-256 hashes.
- The cookie is `HttpOnly` and `SameSite=Strict`. A change made with it is refused if the browser says it comes
  from another address. It is `Secure` **only when the request carries `X-Forwarded-Proto: https`** (Caddy sets it
  for every public request and nginx passes it on, on `/api/auth/` and `/admin-api/`; login and logout, both
  cookies). Through the ssh tunnel (plain http, no header) it is not Secure, so every browser, Safari included, keeps
  it. A client that sends that header itself through the tunnel only changes the flag of its own cookie.
- nginx lets one visitor call `POST /api/auth/login` once every 12 seconds (5 a minute, spaced evenly, no burst); a
  quicker try gets `429` before it reaches the application. The visitor is the address in `X-Real-IP` (set by Caddy),
  or the connecting address when there is none (the tunnel).

## Public reach (10 December 2026)

The main app and its sign-in are on the internet (`public-mcp.md`), with no install password in front. The admin app
is there with two gates. What that means, honestly:

- **A known user name can be locked out by anyone.** Five wrong passwords lock that user for 15 minutes, whoever
  sends them. The 12 second spacing at nginx limits one address to about 5 tries a minute, so one address can keep
  one user locked (a try every 12 seconds is enough to renew it), and several addresses can do it to many users. For
  the admin app the install password does **not** help here: the sign-in itself is `POST /api/auth/login`, an open
  path with no install password (the admin app's page calls it too), so an `ADMIN` user can be locked out like any
  other. The way back is a reset of the password
  (`user_password_reset`, MCP) or waiting; nothing is lost. User names are not secret (the sign-in page answers
  the same for an unknown user and a wrong password, but names such as `admin` are easy to guess).
- **Password guessing** is limited to about 5 tries a minute per address, and 5 wrong tries per user, so a guess
  costs an attacker a lot; a weak password is still the weak point. Passwords are 10 characters or more.
- The limit counts addresses as Caddy sees them. Behind a CDN or in the Docker `public` profile it may see one
  address for everybody.
- A stolen session token (12 hours) works from anywhere; `Secure` and `HttpOnly` only keep the browser from leaking
  it.
- Login sets the cookie twice, with the same token: for the path `/api` (the main app) and for `/admin-api` (the
  admin app). A cookie is only sent under its own path, and `/admin-api` is not under `/api`.

## In the main app

`frontend/` (at `/`) has the sign-in page. It uses the cookie and never keeps the token. A user with a temporary
password can only replace it or sign out. It asks `/api/auth/me` again when the page or the window changes, so an
ended session or changed roles show. A refused sign-in says to check the details; if the sign-in is accepted but the
session cannot be confirmed, the page says to refresh before trying again. It shows role titles from `/api/roles`, which needs no sign-in today.

## The admin API and its sign-in

The admin app (`admin-frontend/`, at `/admin/`) reads its data from `/admin-api/...`. nginx sends that to the main
app's **second port, 8082** (loopback only, set by `admin.port`), with `/admin-api/` turned into `/api/`: the same
controllers as on 8080. A servlet filter (`AdminSignIn`) looks at the port a request arrived on and, on 8082 only,
lets it through only for a signed-in user with `ADMIN`:

| Answer | When |
| --- | --- |
| `401` | No session |
| `403` | The cookie came from another site (`Sec-Fetch-Site`, for changes), or the password is temporary, or the user has no `ADMIN` |

On 8082 these stay open to every signed-in or signed-out caller, so that the sign-in page works: `/api/auth/login`,
`/api/auth/me`, `/api/auth/logout`, `/api/auth/password`, `/api/health` and `/api/import/status` (which tells
anybody only the state and step of an import; an `ADMIN` gets more). (A browser reaches the first four
through the main app's `/api/auth/`, not through `/admin-api/`.) Port 8080 is not checked by this filter. The role is
read on every request, so taking `ADMIN` away shuts the admin app at once.

The admin app has a sign-in page like the main app's: the cookie, never the token in the page; a user without
`ADMIN` is told so and signed out; a user with a temporary password can only replace it; the header shows the name
and a sign-out button; the page asks `/api/auth/me` again when the window gains focus, and when `/admin-api` answers
`401` or `403`. **The cookie is shared with the main app** (same address): signing in to one signs in to the other,
and signing out ends both.

With a script: send the install password as Basic (if the box has one) and the session as the cookie, not as a bearer
token, because nginx clears `Authorization` on `/admin-api/`. On the box, port 8082 itself takes the bearer token.

### The Box tab (export)

The admin app's **Box** tab shows what an export would hold (`GET /admin-api/export/summary`: counts of requirements,
links, modules, users, active users with `ADMIN`, process and service versions, applied migrations and the rows of
each table in schema `app`; the deployed services and saved processes; PostgreSQL major version; newest platform
migration) and has **Download export** (`GET /admin-api/export`), with a warning above it: the file holds every
user's password hash and all service code. The download is a zip with `database.dump` (`pg_dump -Fc`, the sessions'
rows left out) and `manifest.json`; it is made as the platform database user. Both paths exist **only on port 8082**:
on 8080, where nothing is signed in, they answer `404`. One export at a time (`409` for a second). The program is
`pg_dump` from the PATH, or the property `export.pg-dump`; `export.timeout-minutes` (default 30) stops it. The dump
is written to a private temporary directory that is removed afterwards. See `box-migration.md`.

### The Box tab (import)

The same tab has an **Import** section (built 2026-12-10, awaiting review; not yet tried on a live box or in a
browser). It is two steps, so that the user sees what will be replaced before it is:

1. **Upload and check.** Choose an export `.zip`; it is sent with a progress bar (`PUT /admin-api/import`, the file
   as the body). The box checks it, restores it into a database beside the live one and shows a table *this box now /
   the file* (requirements, links, modules, users, active admins, process and service versions, migrations, tables
   in `app` and their rows, deployed services, saved processes). **Nothing live has changed yet.** *Cancel* drops the
   copy.
2. **Replace this box.** A red warning, a field where the exact text `replace this box` must be typed, and the
   button, which stays disabled until it is. While it runs every request on both ports answers `503` "box is being
   replaced" (except `/api/health` and `/api/import/status`) and the page shows the step.

**Everybody is signed out afterwards, also the person who imported.** Sessions are not in the file, and the users
are the file's. The page shows "Done: you are signed out. Sign in with a user from the imported box" on the sign-in
page. The file is refused if it holds no active user with `ADMIN`. The database that was replaced is kept (one only)
and listed under *Previous database* with **Go back** (the same swap the other way; also signs everybody out) and
**Delete**, both needing the typed phrase. All of it is on port 8082 only (`404` on 8080), and each step needs
`ADMIN`; the phrase travels in the header `X-Confirm`.

## In service code

```java
JournalApi(Users users) { ... }          // dev.superengineer.api.Users

Users.Caller who = users.current();      // username(), displayName(), roles()
```

It works in requests and in process actions that a request runs, not in background threads.

### Managing users from service code (13 December 2026, branch `user-service-api`)

The same `Users` also writes and reads (full contract in `api/Users.java`):

| | |
| --- | --- |
| Write | `createUser(username, displayName, tempPassword)`, `deactivate`, `reactivate`, `lock`, `unlock`, `resetPassword(user, tempPassword)`, `changeOwnPassword(current, new)`, `endSessions(user)`, `signOut()` |
| Read | `listUsers()`, `getUser(user)` (state, created, last sign-in, wrong tries), `events(EventQuery)` |

- A write needs the signed-in caller and is recorded in `sec_user_event` (`V17`) with the caller as actor and
  `service:<name>` as source. Any service may call it; **the service checks its own caller's roles first**, as for any
  other action. The platform does not know which roles approve, pay or administer.
- A temporary password (null: the platform makes one) is 10 to 200 characters, is returned to the caller, and must be
  changed at the first sign-in (`createUser`, `resetPassword`). A reset ends every session and unlocks.
  `changeOwnPassword` checks the current password and ends the caller's other sessions.
- `lock` holds until `unlock`; the five-wrong-tries lock ends by itself after 15 minutes. Both sign-in refusals
  (wrong credentials, deactivated, locked) stay in `/api/auth/login`.
- Never returned: hashes, tokens, passwords (only the temporary one, once). Events never hold them.
- Refusals are `Users.Rejected` with a `Reason` (`UNKNOWN_USER`, `DUPLICATE`, `INVALID`, `WRONG_PASSWORD`,
  `NO_SESSION`); nothing is changed. Without a caller: `IllegalStateException`. `service_test` works: `t.as("name")`
  sets the caller, and the changes are rolled back.
- No roles are set through it (still `user_save`); the application keeps its own grants.

**Events** (`sec_user_event`, only added): created, updated, deactivated, reactivated, roles-changed, locked,
unlocked, password-reset, password-changed, sessions-ended, sign-in, sign-in-failed, sign-out. Wrong passwords are
recorded only for names that exist. **A reset or change by the admin tools (MCP) is recorded with source
`admin-tool` and actor `platform-admin`**: a service that holds a rule such as a second person's approval of a reset
(RULE-54) cannot be bypassed silently, but cannot stop it either; it reads the feed and flags them. Service code can
still write the table with SQL, like any table (it shares the platform's database role); the API is the intended
writer.

## Where it lives

Tables `sec_user`, `sec_user_role`, `sec_session` (`V12`). `AuthController`, `UserController`, `Sessions`,
`Passwords`, `ServiceSignIn`, `AdminSignIn`; `UserAdmin` (what the admin tools and sign-in do, and the record of events)
and `UserApi` (what service code gets), table `sec_user_event` (`V17`). Tests: `AuthCheck`, `UserApiCheck` and
`AdminSignInCheck` in `box/check.sh`; `TestSessions` and `TestSessionCheck` for test users.

## Test users (13 December 2026, branch `screens-browser`)

For screen previews (`docs/screens-design.md`): one user per role, `test.<role>` (for example `test.clerk`,
`test.admin`), made by the platform on the first preview, never by a person (`V19`, `sec_user.test_user`).

| Rule | How |
| --- | --- |
| No password | The hash is `!`; a constraint keeps it so, and no password matches it. `/api/auth/login` refuses these users and does not count the try |
| Session | Minted by the main app for the runner only: 10 minutes, ended when the job ends, expired ones deleted at the next job and at start-up. Loopback platform API only (not in nginx, refused on the admin port) and only when the browser add-on is installed |
| Record | `sec_user_event`: `created`, `sign-in`, `sign-out`, with the detail "screen test" |
| Seen | Not listed (`/api/users`, the admin Users view, the service API `Users`), not counted (`BoxManifest`), not found by services. They cannot be changed or reset, and the name prefix `test.` cannot be used for a real user |
| Draft | `GET /api/screens/draft/{name}` answers a test session only; an ADMIN's own session gets 403 |

## Menu

What a user sees in the side menu follows the same roles; see `menus.md`.

## Not built

A record of who changed users and roles (they are not in the change record), a record of who changed
requirements, sign-in of their own for MCP (today one shared install password at nginx;
no OAuth, so a claude.ai web connector cannot use it), and enforcing the `can` links. The platform API on port
8080 has no sign-in: it relies on being reachable from the box only.
