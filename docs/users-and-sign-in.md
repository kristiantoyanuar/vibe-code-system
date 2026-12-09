# Users, sign-in and roles

27 November 2026.

## What is protected

Only the application's services, `/api/s/...` (user decision). The admin app, the platform API (including user
management) and `/mcp` need no sign-in of their own. Without more, anyone who can reach port 8400 can create a
user or reset a password. **Sign-in separates the application's users from each other; it does not protect the box
from whoever can reach it.**

Since 9 December 2026 a box installed with `install.sh` has an **install password** (user `install`, checked by
nginx) on the admin app, the platform API (including user management), `/mcp` and `/git/`; see
`install-password.md`. It is one shared password, not a user: the platform API and MCP still have no sign-in of
their own and do not know who calls. Without it (plain `docker compose up`) nothing changes.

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
**Users** tab only reads.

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
- Five wrong passwords lock the user for 5 minutes.
- Passwords are stored as PBKDF2 hashes, tokens as SHA-256 hashes.
- The cookie is `HttpOnly` and `SameSite=Strict`. A change made with it is refused if the browser says it comes
  from another address. It is not `Secure`: the box has no TLS.

## In the main app

`frontend/` (at `/`) has the sign-in page. It uses the cookie and never keeps the token. A user with a temporary
password can only replace it or sign out. It asks `/api/auth/me` again when the page or the window changes, so an
ended session or changed roles show. It shows role titles from `/api/roles`, which needs no sign-in today.

## In service code

```java
JournalApi(Users users) { ... }          // dev.superengineer.api.Users

Users.Caller who = users.current();      // username(), displayName(), roles()
```

It works in requests and in process actions that a request runs, not in background threads.

## Where it lives

Tables `sec_user`, `sec_user_role`, `sec_session` (`V12`). `AuthController`, `UserController`, `Sessions`,
`Passwords`, `ServiceSignIn`. Test: `AuthCheck` in `box/check.sh`.

## Menu

What a user sees in the side menu follows the same roles; see `menus.md`.

## Not built

A record of who changed users and roles (they are not in the change record), a record of who changed
requirements, sign-in of their own for the platform API and MCP (today one shared install password at nginx;
no OAuth, so a claude.ai web connector cannot use it), and enforcing the `can` links.
