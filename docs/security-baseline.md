# Security baseline

31 December 2026. First version, from the code at `7c2f5d6`. S1 and S11 were also tried on a throwaway box and fixed the same day.

This repository is public. Keep server names, addresses, secrets and the state of a particular server out of this file.

## Scope

**Reviewed:** nginx and Caddy settings, sessions and sign-in, admin port filter, service sign-in filter, database
logins, MCP access check, installers, container start, SSH tools design.

**Not reviewed:** deployed service code, React screens and frontends (XSS), box export and import, OAuth flow in
depth, screen runner in depth, dependency versions, the live server's own settings.

## What is protected

| Asset | If lost |
|---|---|
| Business data and requirements (PostgreSQL) | disclosure, damage, loss |
| Ability to change the application (deploy, migration, process, screen) | full control of the box |
| User accounts, sessions, MCP tokens, OAuth signing key | impersonation |
| SSH private key (`/etc/super-engineer/ssh`) | control of the remote server |
| Release builds and `install.sh` on GitHub | root on every box that installs or upgrades |

## Entry points and trust boundaries

| Entry | Reachable from | Guard today |
|---|---|---|
| `/`, `/api/s/`, `/api/auth/`, `/api/menu`, `/api/roles`, `/api/health`, and `GET` on `/api/screens/live/`, `/api/screens/draft/` | internet | the application's sign-in, where the path needs one |
| `/admin/`, `/admin-api/` | internet | install password, then `ADMIN` sign-in |
| `/mcp` | internet | access token or OAuth, checked on each request; browser requests refused |
| `/mcp-oauth/`, `/.well-known/` | internet | OAuth protocol; sign-in rate limited |
| `/git/` | SSH tunnel only | install password |
| 8080 (platform API) | programs on the box | **none**; relies on being loopback only |
| 8083 (public paths) | nginx | a list of allowed methods and paths |
| 8081 (MCP), 8082 (admin API), 8090 (screen runner) | programs on the box | own checks or none |
| 5432 (PostgreSQL) | programs on the box | **none** (`trust`, superuser included) |
| SSH to the box | internet | the server's own SSH settings (not set by the installer) |
| GitHub `main` and releases | anyone with the account | the account's own protection |

The main weakness in design: everything on the box trusts everything else on the box, so one break from outside
reaches all of it.

## Findings

Status: **Open**, **Fixed**, **Accepted** (the user decided to live with it). "Confirmed" says how sure this is.

| ID | Severity | Finding | Confirmed | Status |
|---|---|---|---|---|
| S1 | Critical | Public screen paths let anyone change screens | tried on a box | Fixed |
| S2 | High | No limit on tries of the install password | tried in containers | Fixed for native installs; not on a box yet |
| S3 | High | PostgreSQL trusts all local logins, superuser included | code reading | Fixed for native installs (steps A, B of `database-passwords-design.md`); C open; not on a box yet |
| S4 | High | A full-access AI client can be steered by text it reads | design | Open |
| S5 | High | Releases and installer rest on one GitHub account | code reading | Open |
| S6 | Medium | The SSH key is on the box | design | Open |
| S7 | Medium | A known user name can be locked out by anyone | documented | Open |
| S8 | Medium | No HSTS, CSP or anti-framing headers | tried | Fixed except a script policy; not on a box yet |
| S9 | Unknown | Firewall, OS updates, SSH settings, off-box backups | installer does not set them; server not checked | Open |
| S10 | Medium | No multi-factor sign-in for admins | code reading | Open |
| S11 | Medium | `;` in a path skipped the sign-in rate limit (boxes without built-in OAuth) | tried | Fixed |

### S1. Public screen paths

nginx opened `/api/screens/live/` and `/api/screens/draft/`, with every method, for reading a screen. The platform's
routes `/api/screens/{name}/...` have the same addresses when `name` is `live` or `draft`, and check nobody.

- **Effect:** without signing in, create a screen with one of those names, write its React files, build it on the box,
  preview, test, remove and (with a guessed requirement code) deploy it. A deployed screen is script that runs as
  whoever opens it, an `ADMIN` included.
- **On a box that had the hole:** upgrade, then look for screens or screen versions named `live` or `draft`, and for
  writes to `/api/screens/` in the nginx logs.
- **Fix:** both locations allow `GET` only. `box/nginx-check.sh`, run by `box/check.sh`, tries it on a real nginx.
- **S1b:** the application refuses too, so one nginx mistake cannot do this again: nginx sends public paths to port
  8083, which serves only the routes named in `PublicPort.java`, and no screen may be named `live` or `draft`
  (`PublicPortCheck`).

A first version of this file named a `..;` bypass into the whole platform API. **That was wrong:** tried on a box, the
application does not follow `..;`.

### S11. `;` in a path

`/api/auth/login;x` missed nginx's exact location for sign-in, with its rate limit, but the application served it as
sign-in. Built-in OAuth boxes were not affected (Spring Security refuses `;`). **Fix:** nginx answers 400 for a `;`
in any path.

### S2. Install password tries

nginx limited the sign-in pages, not the install password prompt on `/admin/` and `/admin-api/`.

- **Fix:** fail2ban on native installs blocks an address for 15 minutes after 10 wrong tries in 10 minutes
  (`box/fail2ban`); new hashes are SHA-512 crypt. An existing `apr1` hash stays until the password is reset
  (`RESET=install`).
- **Left:** Docker has no limit; many addresses still go faster, so the password must be long.

### S3. Database trust

`pg_hba.conf` lets `platform` (superuser), `app_runtime` and `app_builder` in over 127.0.0.1 with no password.
Service code, or any local program, can log in as superuser and run operating system commands as `postgres`.

- **Fix:** passwords (`scram-sha-256`) kept in files only the app can read; the superuser used only at start and
  import, not reachable from service code. Service code runs in the app's own process, so this narrows the risk but
  does not remove it: deploying a service stays equal to owning the app.

### S4. AI client with full access

A requirement, log line, table row or SSH output can hold text written by someone else. A client with `full` access
that reads it can be led to deploy code, change the database or run `ssh_run`.

- **Have:** `read` level for MCP users, per-user tokens that expire and can be revoked.
- **Fix:** read access for daily work; a person's approval in the client for deploy, migration and SSH; a record of
  each tool call (who, what, when).

### S5. Supply chain

`curl | bash` runs `install.sh` from `main`. A release's checksum is published beside the release, so it catches
damage, not replacement.

- **Fix:** passkey or 2FA on GitHub; branch protection on `main`; signed releases, with the public key checked by
  `install.sh`; dependency scanning for Maven, Cargo and npm.

### S6. SSH key

Whoever takes the box takes the remote server, as the user in `server.env`.

- **Fix:** a user without root there; limit the key to the box's address (`from=` in `authorized_keys`); leave the
  tools off when not needed.

### S7. Lock out

Five wrong passwords lock a user for 15 minutes, whoever sends them. **Fix:** limit by address and user together.

### S8. Headers

- **Fix:** nginx sends `frame-ancestors 'none'`, `object-src 'none'`, `base-uri 'self'`, `nosniff` and a referrer
  policy; Caddy adds HSTS on domain installs.
- **Left:** no `script-src` policy. React screens are imported from `blob:` addresses, so it needs trying in a browser.

### S9. The server

**Check and then set up:** key-only SSH and no root password sign-in; firewall open for 22, 80, 443 only; automatic
security updates; daily encrypted backup kept off the box, with a restore test.

### S10. Admin sign-in

**Fix:** a second factor (TOTP or passkey) for `ADMIN`.

## Already in place

- nginx, the apps and PostgreSQL listen on the machine itself only; Caddy is the one public door.
- nginx accepts only local `Host` names; `/mcp` refuses requests with an `Origin`.
- Session cookie: `HttpOnly`, `SameSite=Strict`, `Secure` over HTTPS; cross-site changes refused.
- Passwords PBKDF2 (600,000 rounds, 10 or more characters); session and MCP tokens stored as SHA-256.
- Sign-in slowed per visitor; user events recorded and not editable by the application.
- The application's database login is not a superuser; migrations run as their own login.
- Service deploy runs the tests first. The Git copy is not public.

## Rules for new work

1. A new public path in nginx is named exactly or has a sign-in check in the application itself. Do not rely on the
   proxy alone.
2. A new port listens on 127.0.0.1 and says who may use it.
3. A new tool that changes anything is closed to `read` users.
4. No secret in the repository, in logs or in an export.
5. A security fix comes with a check that fails without it.

## If a break-in is suspected

1. Close ports 80 and 443. Keep SSH.
2. Copy the logs (nginx, platform, MCP, Caddy) and a database dump off the box before changing anything.
3. Look for: writes to `/api/screens/` and `;` in nginx access logs; unknown users and roles (`sec_user_event`); unknown MCP tokens
   (`adm_mcp_event`); service and screen versions nobody made; SSH jobs; new keys in `authorized_keys`; new cron
   jobs or services.
4. If anything is found, do not clean in place: build a new machine, restore data, and change every password, token,
   OAuth signing key and SSH key, on the remote server too.

## Order of work

One step at a time, with review after each.

| Step | Work | Findings |
|---|---|---|
| 1 | Done: block the paths, add the check, release | S1, S11 |
| 2 | Look for past abuse of S1 on each box | S1 |
| 3 | Done in code: own guard behind nginx, password try limit, headers. Install remains | S2, S8 |
| 4 | Server settings and backups | S9 |
| 5 | Database passwords, MCP approvals and record, signed releases, scanning | S3, S4, S5 |
| 6 | SSH user limits, lock out rule, second factor | S6, S7, S10 |
