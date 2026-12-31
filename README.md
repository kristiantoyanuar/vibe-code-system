# Super Engineer MCP

Describe a business application in plain language to an AI, and it builds it for you inside a box you own.
You install the box directly on your own machine, with no Docker. After that, your AI client (Claude Code, or any MCP client)
writes the requirements, the database tables, the processes, the Java services and the menu, and you review and
agree each step.

What you get after the install:

- **The box**: PostgreSQL, a Java platform app, an MCP server, nginx and a React app, on one machine.
- **An MCP endpoint** (`/mcp`): the interface your AI client works through.
- **The main app** (`/`): the application's own web app, with sign-in and a role-based side menu.
- **The admin app** (`/admin/`): requirements, releases, what is built and tested, the documentation and the Git
  copy of what was built. It only reads, except for MCP access and the box export and import.

## 1. What you need

| | |
| --- | --- |
| A machine | A Linux VM or server running **Ubuntu 22.04/24.04, Debian 13, or Alpine 3.21 or newer**, with at least 2 GB of memory for the first build (about 1 GB is enough once it runs) and a few GB of disk. |
| Software | `bash` and `curl` to start, and `root` access. The installer installs everything else it needs: git, openssl, Java, PostgreSQL, nginx, and Caddy for a public address. No Docker. |
| To reach it from outside | A domain name pointing at the machine, or its public IP address, with ports 80 and 443 open. This is optional. Without it the box is reached through an SSH tunnel. |
| An MCP client | [Claude Code](https://claude.com/claude-code) works. A client has to send a custom `Authorization` header (see step 3). |

## 2. Install

On the empty machine, as root:

```sh
curl -fsSL https://raw.githubusercontent.com/kristiantoyanuar/vibe-code-system/main/install.sh | bash
```

- **Not root?** Put `sudo` in front of `bash`. **Already root, or no `sudo` installed** (Alpine, minimal images)?
  Leave it out, as above.
- **Bare Alpine:** run `apk add --no-cache bash curl` first. The installer adds the rest.
- Chromium is installed by default for screen previews and browser tests. Pass `--without-browser` to skip
  browser setup for that run.
- Run it inside `tmux` on a remote machine, so a dropped connection does not stop the install
  (`apt-get install -y tmux` or `apk add tmux`).

It installs on the machine itself: PostgreSQL 17, Java 21, nginx, and the Java main app and the Rust MCP server as services (systemd, or OpenRC
on Alpine), and Caddy for a public `/mcp`. It builds the code there and removes the build tools afterwards. There is
no Docker. It has been run end to end on a real **Alpine Linux** machine (December 2026). Ubuntu and Debian
are written for but **not yet run on a real machine**: if a step fails there, copy its last lines when you
ask for help.

It asks three things:

1. **Domain or public IP**: where `/mcp` is reached from outside. Press Enter for "not public".
2. **Install password**: at least 12 characters, or Enter for a random one. The user name is `install`.
3. **First application user**: a user with the `ADMIN` role, and its password (at least 10 characters, or random).

Then it clones the code to `~/vibe-code-system`, builds it and starts the box. **The first build takes several
minutes.** At the end it prints the URLs and what to do next. Random passwords are printed once and not stored in
plain text, so copy them then.

To run it with no terminal, set `SITE_ADDRESS` (`none` for not public), `INSTALL_PASSWORD`, `ADMIN_USER` and
`ADMIN_PASSWORD` first. More in [`docs/installer.md`](docs/installer.md).

Running the installer again updates the code and restarts the box, and keeps your data and settings.

**Check it works** (on the machine):

```sh
curl http://127.0.0.1:8400/api/health      # "engine":"UP"
systemctl status super-engineer-platform super-engineer-mcp nginx     # Alpine: rc-service super-engineer-platform status
```

## 3. Connect your MCP client

The MCP address is `https://<domain or IP>/mcp`. Every request needs the install password, sent as HTTP Basic
authentication for the user `install`:

```sh
claude mcp add --transport http box https://<domain or IP>/mcp \
  --header "Authorization: Basic $(printf 'install:<install password>' | base64 | tr -d '\n')"
```

- **Not public**: open a tunnel from your own computer, `ssh -L 8400:127.0.0.1:8400 <user>@<machine>`, and use
  `http://127.0.0.1:8400/mcp` with the same header.
- **A bare IP address** gets a short-lived Let's Encrypt certificate if ports 80 and 443 are open to the internet.
  If that fails, the box uses its own certificate authority and the client must trust it:
  ```sh
  cat /var/lib/caddy/.local/share/caddy/pki/authorities/local/root.crt > box-root.crt   # on the machine; copy it to your computer
  NODE_EXTRA_CA_CERTS=box-root.crt claude
  ```
- The claude.ai web "custom connector" takes OAuth only, so it cannot use this endpoint. Use Claude Code or another
  client that accepts a header.

Details and limits: [`docs/public-mcp.md`](docs/public-mcp.md).

## 4. Open the apps

These are never public. Reach them through the tunnel (`ssh -L 8400:127.0.0.1:8400 <user>@<machine>`):

- **Main app**: <http://127.0.0.1:8400>. Sign in as your `ADMIN` user. The side menu is empty until menu entries
  exist (step 5).
- **Admin app**: <http://127.0.0.1:8400/admin/>. The browser asks for a user and password once: `install` and the
  install password.
- **Git copy of what is built**: `git clone http://install:<install password>@127.0.0.1:8400/git/app.git`. It is
  read only.

## 5. First steps with the AI

You talk to your client in plain language; it calls the tools. A new box is empty, so start with the plan rather than
with code. Each example below says what the AI will use, so you can see that it is doing the right thing.

**1. Check the connection.**

> Call `server_health` and list the modules.

It should answer that the engine, database and frontend are up, and that there are no modules yet.

**2. Describe what you want, as requirements.**

> I run a small distribution business. Write the requirements for a sales order module: customers, sales orders with
> lines, and an approval before an order is confirmed. Keep everything as drafts and show me before you save.

It uses `module_save` and `requirement_save`. New or reworded requirements are always **drafts**. Read them, correct
them, and then tell it which ones are agreed. It must not mark them agreed by itself.

**3. Roles and users.**

> Add roles for SALES_CLERK and SALES_MANAGER, and a user `ana` who is a clerk.

Roles are requirements of type role. Once they are agreed, it uses `user_save`. The answer carries a **temporary
password, shown once**; Ana must replace it at her first sign-in to the main app.

**4. Build it, one step at a time.**

> Create the tables for the agreed customer and order requirements. Show me the SQL and what it would change before
> you apply it.

It uses `migration_check` and then `migration_apply`. Every publishing step must name the requirement codes it
implements. Application tables are changed only this way. Then:

> Write the service for sales orders, check that it compiles, and show me the code before you deploy it.

It uses `service_create`, `service_file_save`, `service_check` and `service_deploy`. **Service code has all
rights in the box, so read it before you say yes.** Finally:

> Add a menu entry for sales orders for the roles that may use them.

It uses `menu_save`. Ana now sees it in the main app. Her roles decide what she can see.

**5. Ask what was done and why.**

> What changed today, and which requirements are built, in progress or not started?

It uses `change_list` and `implementation_list`. Every change keeps its reason. When something looks finished, the
AI proposes marking it complete and asks you first.

Work in small steps and look at each one before the next. Nothing is deleted, only marked dropped, and the history is
kept.

## 6. Keeping it running

On the machine (Ubuntu/Debian, systemd):

```sh
journalctl -f -u super-engineer-platform -u super-engineer-mcp   # what the box says; add -u nginx, -u caddy
sudo systemctl stop super-engineer-platform super-engineer-mcp   # stop, keeping data
sudo systemctl start super-engineer-platform super-engineer-mcp  # start again
```

On Alpine (OpenRC): `tail -f /var/log/super-engineer/*.log`, `rc-service super-engineer-platform stop`,
`rc-service super-engineer-platform start`; the same for `super-engineer-mcp`.

An app that exits is restarted after 5 seconds. The main app's memory is capped with `-Xmx` (512 MB); the MCP server
needs only a few MB and has no setting. To change the cap, set `JAVA_OPTS="-XX:+UseSerialGC -Xmx768m"` in
`/etc/super-engineer/platform.env` on Ubuntu/Debian, or in `/etc/conf.d/super-engineer-platform` on Alpine, and
restart. The data is in
PostgreSQL 17 on the machine, the Git copy in `/var/lib/code`. Alpine's logs are not rotated: trim
`/var/log/super-engineer/` now and then.

**Update**: back up first, then run the installer again.

```sh
curl -fsSL https://raw.githubusercontent.com/kristiantoyanuar/vibe-code-system/main/install.sh | bash
```

**Back up and restore.** Your requirements, tables' data and services live in the PostgreSQL database.

```sh
mkdir -p backups
pg_dump -h 127.0.0.1 -U platform -d platform --clean --if-exists > backups/platform.sql
psql -q -v ON_ERROR_STOP=1 -h 127.0.0.1 -U platform -d platform < backups/platform.sql
```
The first command backs up; the second **overwrites the database** with the backup. A backup taken before a later
update does not load over the newer tables: first run `drop schema public cascade; create schema public;`, load it,
then restart the box. Keep `.env` and your passwords safe too: `.env` holds only the install password's hash, so the
password itself cannot be recovered from it.

## 7. Security

| What | Who can reach it | Guarded by |
| --- | --- | --- |
| `/mcp` | The internet, if you gave a domain or IP | HTTPS (Caddy) and the install password |
| Admin app, platform API (including user management and deploys), Git copy | This machine only (SSH tunnel) | The install password |
| Main app's services (`/api/s/...`) | This machine only (SSH tunnel) | The application's own sign-in, with roles |
| Database | This machine only (127.0.0.1) | Trust login from the machine itself: use a machine that holds only the box |

- **The install password gives full control of the box.** The MCP tools can change the database and deploy code.
  Use a long one, and share it with nobody who should not have that.
- The install password is one shared password, not a user. The platform and MCP do not record who made a change.
- Never give a client an `http://` address for a public box: the password would travel in the clear before the
  redirect to HTTPS.
- Details: [`docs/install-password.md`](docs/install-password.md), [`docs/users-and-sign-in.md`](docs/users-and-sign-in.md).

## 8. Troubleshooting

| Symptom | Likely cause | What to do |
| --- | --- | --- |
| Installer says a port is in use | Something already listens on 80 or 443 | Stop it, or install with no public address and use the tunnel |
| Installer says it needs root | Not run as root | Run as root, or put `sudo` in front of `bash` |
| Installer says the system is not supported | Not Ubuntu, Debian 13 or Alpine 3.21+ | Use one of those (Debian 12 and older Alpine lack Java 21 or PostgreSQL 17) |
| Build fails or the box keeps restarting | Less than 2 GB of memory during the build | Give the machine more memory or swap; `journalctl -u super-engineer-platform -n 50` |
| `401` from `/mcp` | Missing or wrong install password | Check the header is `Basic` and the user is `install` |
| TLS error from the client | A bare IP got no public certificate | `journalctl -u caddy` (Alpine: `/var/log/super-engineer/caddy.log`); check ports 80 and 443 are open, or trust the box's authority (step 3) |
| `404` from the public address | Only `/mcp` is public | Use the tunnel for everything else |
| `403` | The request had an `Origin` header, or a host name that is not local | MCP clients send neither; a browser page cannot call `/mcp` |
| I forgot a password | Both are stored as hashes and cannot be read back | On the box run the installer again with `RESET=install` (install password), `RESET=admin` (the ADMIN user's) or `RESET=install,admin`; the new password is shown once (`docs/installer.md`) |

## 9. Reference

### MCP tools

| Area | Tools | What they do |
| --- | --- | --- |
| Health | `server_health` | Main app, database and frontend status, loaded processes and services |
| Modules | `module_list`, `module_save` | Group requirements, two levels at most |
| Requirements | `requirement_list`, `requirement_get`, `requirement_save`, `requirement_link_list` | Search, read and change requirements and their links, with a reason |
| Releases | `release_list`, `release_save` | Releases and their order |
| History | `change_list` | What changed, when and why |
| Users | `role_list`, `user_list`, `user_save`, `user_password_reset` | The application's users and roles |
| Menu | `menu_list`, `menu_save`, `menu_remove` | The main app's side menu ([`docs/menus.md`](docs/menus.md)) |
| Processes | `process_list`, `process_get`, `process_save`, `process_versions` | BPMN documents ([`docs/process-runtime-design.md`](docs/process-runtime-design.md)) |
| Database | `db_schema`, `migration_list`, `migration_check`, `migration_apply` | The application's real tables and the SQL migrations that change them ([`docs/db-migration-design.md`](docs/db-migration-design.md)) |
| Services | `service_list`, `service_get`, `service_create`, `service_file_save`, `service_check`, `service_deploy`, `service_remove` | The application's Java code, swapped without a restart ([`docs/services.md`](docs/services.md)) |
| Progress | `implementation_list`, `implementation_link`, `implementation_complete` | Which requirements are built by what ([`docs/implementations.md`](docs/implementations.md)) |
| Test results | `test_case_list`, `test_case_get`, `test_run_list`, `test_run_get`, `test_status` | The stored tests of what is deployed, and what their runs showed ([`docs/quality-management-plan.md`](docs/quality-management-plan.md)) |
| Test suites | `test_suite_list`, `test_suite_get`, `test_suite_save`, `test_suite_publish`, `test_run_start` | Regression suites, and runs by suite, requirement or release |
| User guide | `doc_list`, `doc_get`, `doc_save`, `doc_remove` | How to do each task, shown in the admin app |

### How requirements behave

- New or reworded content is a draft and is agreed in a separate step. Every change adds a version. Nothing is
  deleted, only marked dropped. Rewording or dropping something once agreed flags what is linked to it.
- `depends_on` means one requirement cannot work without another. Self-dependencies and cycles are refused.
- Business, functional and non-functional requirements can have a priority (`must`, `should`, `could`, `wont`) and a
  release. Changing either makes no new version.
- Every change to requirements, links, modules and review flags is recorded with old value, new value, reason and
  time. Database triggers write the record and refuse to edit or delete it.
- Publishing (`migration_apply`, `process_save`, `service_deploy`) must name requirement codes.

### Limits

- The main web app has no business screens yet: a menu entry opens a placeholder.
- BPMN saved with `process_save` is checked and loaded at once, but nothing can start a run yet.
- The box holds one application.

More: the architecture draft [`docs/super_engineer_mcp_product_architecture_draft.md`](docs/super_engineer_mcp_product_architecture_draft.md)
and the plan [`PLAN.md`](PLAN.md).

## For contributors

The code is in `backend/` (platform app), `mcp-server-rs/` (MCP server, Rust; `mcp-server/` is the earlier
Java one, kept to compare against), `frontend/` (main
app) and `admin-frontend/` (admin app); both frontends use IBM Carbon. `box/` holds the Dockerfile, nginx and start
script, and `caddy/` the public HTTPS front.

```sh
docker compose up -d --build --wait    # on your own machine, no password, http://127.0.0.1:8400
box/check.sh                           # the backend checks (needs Docker) (plain programs, no test library)
```

Platform tables change with Flyway: add a numbered file in `backend/src/main/resources/platform-migrations/` and
never edit one that was applied. Carbon's packages report usage to IBM from an install script, so
`frontend/.npmrc` turns install scripts off; keep it that way. Never use `docker build --no-cache` here. Read
[`CLAUDE.md`](CLAUDE.md) before changing anything.
