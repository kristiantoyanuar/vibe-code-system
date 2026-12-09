# Installing on a new machine

9 December 2026. Step 3 of the installer: `install.sh` ties together the install password
(`docs/install-password.md`) and the public `/mcp` (`docs/public-mcp.md`).

## Run it

On a machine with Docker (with the Compose plugin), git, curl and openssl, about 2 GB of memory and free ports 80
and 443 if the box is to be public:

```
curl -fsSL https://raw.githubusercontent.com/kristiantoyanuar/vibe-code-system/main/install.sh | sudo bash
```

**Already root, or no `sudo` (Alpine, minimal images)?** Run `... | bash` without `sudo`. **Not Ubuntu/Debian with
systemd (Alpine, Fedora...)?** Use `... | bash -s -- --docker` after installing Docker with the Compose plugin (on
Alpine: `apk add --no-cache bash curl git openssl docker docker-cli-compose docker-cli-buildx`, then
`rc-update add docker default && service docker start`).

**Default: no Docker** (since 9 December 2026). On Ubuntu 22.04, 24.04 or Debian 13, as root, `box/native-install.sh`
installs PostgreSQL 17, Java 21 and nginx from apt, builds the code with Maven and Node 24 (removed again), runs the
platform and the MCP server as systemd services under the user `superengineer`, and installs Caddy for a public
`/mcp`. It uses less memory than the container: the Java apps get `-XX:+UseSerialGC` with `-Xmx512m` and `-Xmx128m`
(change them in `/etc/super-engineer/platform.env` and `mcp.env`). PostgreSQL trusts logins from 127.0.0.1, so use a
machine that holds only the box. **Not yet tested on a real machine.** With **`--docker`** (add
`| bash -s -- --docker`, no `sudo`) the box runs as the container described below; that path is tested.

It asks three things:

1. **Domain or public IP**, where `/mcp` is reached from outside. Enter alone means not public: the box is reached
   only through `ssh -L 8400:127.0.0.1:8400 <machine>`.
2. **Install password** (12 or more characters, or Enter for a random one). User name `install`.
3. **First application user** with the `ADMIN` role, and its password (10 or more characters, or random).

Then it clones the repository to `~/vibe-code-system`, writes `.env` (mode 600; only a hash of the install password
is kept), runs `docker compose up -d --build --wait` (several minutes the first time), creates the user and prints
what to do next. A random password is printed once.

The user is created through the platform API: it gets a temporary password, which the installer signs in with and
replaces with the chosen one. The user does not have to change anything at the first sign-in.

## Without a terminal

Set `SITE_ADDRESS` (`none` for not public), `INSTALL_PASSWORD`, `ADMIN_USER` and `ADMIN_PASSWORD`. Also:
`INSTALL_DIR`, `REPO`, `BRANCH` (default `main`), `BOX_URL` (default `http://127.0.0.1:8400`).

## Running it again

If `~/vibe-code-system/.env` exists, the installer keeps it, updates the code with `git pull --ff-only`, and
rebuilds and restarts the box. The data volume stays. It asks nothing and creates no user. To start from nothing,
remove `.env` and run `docker compose down -v` (this deletes the data).

## Tested and not tested

Tested on a Mac with isolated ports: a full install with an IP address (Caddy fell back to its own certificate), a
full install through the terminal questions with random passwords and no public address, a password with a quote and a
backslash, and a re-run.

Not tested: a real Linux VM, Let's Encrypt for a real domain or IP, the failure messages (no Docker, port 80 taken),
and a machine with less than 2 GB.
