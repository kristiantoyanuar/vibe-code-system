# Installing on a new machine

9 December 2026. `install.sh` ties together the install password (`docs/install-password.md`) and the public `/mcp`
(`docs/public-mcp.md`; since 10 December 2026 the admin app and the main app are public with `/mcp`, `/git/` is not).
**There is no Docker in the install**: the box runs on the machine itself. (`compose.yaml`
and `box/Dockerfile` stay for development on one's own computer; the installer never uses them.)

## Run it

As root, on **Ubuntu 22.04/24.04, Debian 13 or Alpine 3.21 or newer**, with `bash` and `curl`
(Alpine: `apk add bash curl`; the installer adds git, openssl and the rest if they are missing), about 2 GB of memory for the first build, and ports 80 and 443 free if
the public address is wanted:

```
curl -fsSL https://raw.githubusercontent.com/kristiantoyanuar/vibe-code-system/main/install.sh | bash
```

Put `sudo` in front of `bash` if you are not root. On a remote machine run it inside `tmux`.
The installer includes Chromium for screen previews and browser tests. To skip browser setup for this run:

```sh
curl -fsSL https://raw.githubusercontent.com/kristiantoyanuar/vibe-code-system/main/install.sh | bash -s -- --without-browser
```

The existing `--with-browser` flag is still accepted. Skipping setup leaves any previously installed browser runner in place.

It asks three things:

1. **Domain or public IP**, where the box is reached from outside: `https://<address>/mcp`, `/admin/` (the admin app)
   and `/` (the main app); `/git/` is not public. There is no setting to publish only some of them. Prefer a domain:
   on a bare IP a browser may warn (`docs/public-mcp.md`, Certificates). Enter alone means not public: the box is
   reached only through `ssh -L 8400:127.0.0.1:8400 <machine>`, which works the same on a public box.
2. **Install password** (12 or more characters, or Enter for a random one). User name `install`.
3. **First application user** with the `ADMIN` role, and its password (10 or more characters, or random).

Then it clones the repository to `~/vibe-code-system`, runs `box/native-install.sh`, creates the user and prints what to
do next. A random password is printed once and is not stored in plain text.

## What `box/native-install.sh` does

| | Ubuntu / Debian | Alpine |
| --- | --- | --- |
| Packages | apt: nginx, git, `openjdk-21-jdk-headless`, PostgreSQL 17 from the PGDG repository | apk: nginx, `openjdk21-jdk`, `postgresql17`, libcap-utils |
| Build | Maven (apt) and Node 24 (downloaded, checksum checked) | Maven and Node from apk |
| Services | systemd units `super-engineer-platform` (user `superengineer`), `super-engineer-mcp` (`se-mcp`) and, with the browser add-on, `super-engineer-browser` (`se-browser`) | OpenRC scripts of the same names and users, under `supervise-daemon` |
| Logs | `journalctl -u <service>` | `/var/log/super-engineer/*.log` (not rotated) |
| Public address | Caddy from its apt repository | Caddy from apk, started by its own OpenRC script `super-engineer-caddy` |

Both: the build tools are removed after the build; nginx listens on `127.0.0.1:8400` only; the main app (Java) runs with
`-XX:+UseSerialGC -Xmx512m`, changed in `/etc/super-engineer/platform.env` (Alpine:
`/etc/conf.d/super-engineer-platform`). The MCP server (Rust) is compiled with a pinned Rust version, downloaded from
`static.rust-lang.org` for the build and removed after it. PostgreSQL has small settings (64 MB shared
buffers) and every login needs a password (`database-passwords-design.md`). The installer makes three on first use,
keeps them in `/etc/super-engineer/db.env` (root, mode 600) and has the service manager hand them to the main app only.
The `pg_hba.conf` lines are a block between two marker comments at the top of the file, **rewritten on every run** (so
a box installed earlier changes over at its upgrade): `scram-sha-256` for every login, replication included, except the
system user `postgres` on the local socket (`su postgres -c psql`, `pg_dumpall` before an upgrade). A database login
made by hand keeps working if it has a password. The old unmarked three-line form is removed when found; nothing else
in the file is touched, and a begin marker without its end marker stops the installer rather than deleting the rest.
`platform` is not a superuser (`box/db-roles.sql`).
**To change a password:** edit `db.env` and run the installer again (letters and digits only).
On Ubuntu/Debian a new machine's own
automatic update may hold the package manager; the installer waits up to 10 minutes for it.

Caddy is given a finished `/etc/caddy/Caddyfile` (the template `caddy/Caddyfile` with the address filled in, validated
with `caddy validate` before it starts), so nothing depends on how a service manager passes environment variables. On
Alpine it runs as the user `caddy` if the permission to bind ports 80 and 443 (`setcap`) took effect, and as root if not.
At the end the installer checks that port 443 answers (`/mcp` gives 401 without credentials) and, if not, prints
Caddy's log and a warning instead of "Done"; the box itself still works through the ssh tunnel. When it answers, the
installer also prints the status of `/admin/` (expected 401: nginx's password prompt through Caddy), `/` (200) and
`/git/app.git/` (404, from Caddy). That is for the eye only; it does not fail the install. The final message lists what is
public and says that `/git/` is not and that the tunnel still works.

The first user is created through the platform API on **`http://127.0.0.1:8080`**, not through nginx (user management
is not reachable there since 10 December 2026; the installer runs on the box, so it needs no install password for
this): it gets a temporary password, which the installer signs in with (`$BOX_URL/api/auth/login`, an open path) and
replaces with the chosen one. This ADMIN is the user who signs in to the admin app (`/admin/`): the install password
first, then this user. nginx has one more location, `/admin-api/` (to port 8082, inside the same Java process, so no
new service or port is opened); a box installed before that date gets it when the installer is run again.

## Without a terminal

Set `SITE_ADDRESS` (`none` for not public), `INSTALL_PASSWORD`, `ADMIN_USER` and `ADMIN_PASSWORD` first. Also:
`INSTALL_DIR`, `REPO`, `BRANCH` (default `main`), `BOX_URL` (default `http://127.0.0.1:8400`). `RESET` is for a
machine that already has an install (see below). Set `MCP_AUTH=oauth` to enable the box's OAuth provider or
`MCP_AUTH=basic` to use the install password for MCP. An unattended install defaults to keeping the current mode,
or Basic Auth on a new box. An interactive public install defaults to OAuth and derives its settings from the
site address. See [MCP OAuth](mcp-oauth.md).

## Building on your own computer

A small server takes very long to compile the MCP server. `box/build-release.sh` builds the box on a Mac (x86_64
Linux only) and `--publish` makes the GitHub release `build-<commit>` with the archive and its checksum. Commit and
push first: only committed code goes in.

The installer downloads the release of the commit it has checked out and skips Maven, Rust and the web builds. With
no release, on another CPU, or with local changes in the checkout, it builds on the machine as before. `PREBUILT=no`
always builds there; `PREBUILT=<archive>` uses a copied file (with its `.sha256` beside it). Node and Java are still
installed on the machine: the screen compiler needs them. The checksum catches a broken download; it does not prove
who made the archive.

## Running it again

If `/etc/super-engineer/installed` exists, the installer keeps the settings and the data, updates the code with
`git pull --ff-only`, rebuilds and restarts the services, and asks whether to change MCP authentication or reset a password.
Both prompts default to keeping the current settings. To start from nothing, stop the services,
remove `/etc/super-engineer/installed`, drop the database (`dropdb platform` as the postgres user) and run it again.

**Forgotten passwords** (10 December 2026). A plain re-run keeps both the install password and the users' passwords
and shows nothing. To set new ones, say so: on a terminal it asks "Reset a password? [none/install/admin/both]"
(Enter means none); without one, set `RESET=install`, `RESET=admin` or `RESET=install,admin` (also `both`):

```
RESET=install,admin ADMIN_USER=admin bash install.sh
```

- `install`: a random install password goes into `/etc/nginx/install.htpasswd` (a box with no install password yet gets
  both nginx files, as the first install does); `nginx -t` must pass, then nginx is reloaded. If it fails the old file
  is put back and the installer stops.
- `admin`: `ADMIN_USER` (asked, default `admin`) must exist and have `ADMIN`, or the installer stops and lists who
  does. Then the main app on `127.0.0.1:8080` resets it and the installer sets a random password, as in the first install.
  The box must be running (it is, after the update step). If a step fails after the reset, the temporary password is printed.
- The new password(s) are shown once at the end, with the new `claude mcp add` line for the install password (existing
  MCP clients get 401 until updated). They are never written to disk in plain text and not put on a command line, apart
  from the sign-in token that `curl` sends as a header. On a first install `RESET` is ignored.
- The update itself still runs first (pull, rebuild, restart).

## Tested and not tested

**Alpine Linux: run end to end on a real machine (2026-12-09).** PostgreSQL 17, the build (Java 21, Node, Maven),
nginx, both Java services under OpenRC, Caddy on a bare public IP, the first ADMIN user and an MCP client over
`https://<ip>/mcp` all worked, and `server_health` reports healthy. The first runs found and fixed: Caddy not starting
under OpenRC (it now starts through a small script with its own log) and the health check looking at port 80, which
Caddy holds on a native box (`FRONTEND_URL`).

**Ubuntu 22.04/24.04 and Debian 13: written, not run on a real machine.** No apt or systemd step has run live.
One finding is fixed in the code but untested there: `Migrations` logs in as `app_builder` over 127.0.0.1 with no
password, and the old `pg_hba.conf` had no line for it. Alpine's default rules let it in; Debian's and Ubuntu's ask for
a password, so the migration tools would have failed there. The new block above has the line. Most
likely trouble: the PGDG repository script, the Node tarball, the Caddy package and the service sandbox settings.

## Browser runner

For `screen_preview` and `screen_test`, the native installer sets up Chromium and a small runner
(`screen-runner/`, Node with `playwright-core`) that opens the box's own address as a test user.
`/api/health` reports `"browser": "UP"` when the runner is available.

| Where | How | Result |
| --- | --- | --- |
| Docker | `docker compose stop box`, then `docker compose --profile browser up -d --build --wait box-browser` | **Run** (arm64): image 1.58 GB against 895 MB, one picture about 1 s |
| Debian 13 | Native default. Uses apt Chromium and a systemd unit. | Packages and runner tried in a **throwaway `debian:13` container** only; the script **has not been run** |
| Ubuntu 22.04/24.04 | Native default. Uses Playwright's Chromium download and a systemd unit. | **Not run**, not even in a container |
| Alpine 3.21 | Native default. Uses apk Chromium and an OpenRC script. | Packages and runner worked in a **throwaway `alpine:3.21` container** (first try failed once, cause not found); the script **has not been run**; a container is not a real machine |

The runner listens on 127.0.0.1:8090 only, opens only `http://127.0.0.1:8400` (80 inside Docker), sends nothing but GETs,
and runs one job of at most 60 seconds at a time. The platform finds it through `BROWSER_URL`.
