# The install password

9 December 2026. Step 1 of the installer (`install.sh`, Caddy and the first `ADMIN` user come in later steps).

## What it is

One password, kept by nginx in the box, user name `install`. It guards everything that gives control of the box:
`/admin/`, `/mcp`, the platform API (`/api/...`, including user management, migrations and deploys) and `/git/`.

It stays open, because the main app and the container's health check need it: `/` (the main app's files),
`/api/s/...` (services, with the application's own sign-in), `/api/auth/...`, `/api/menu`, `/api/roles` and
`/api/health`. This reverses the earlier decisions "no MCP token" and "sign-in protects only `/api/s/...`" for a box
that has the password set.

## How it is set

`install.sh` writes it to `/etc/nginx/install.htpasswd` (user `install`) and includes it through
`/etc/nginx/install-auth.conf`. (For development, `INSTALL_PASSWORD_HASH` in `.env`, passed by `compose.yaml` to the
box, does the same.) It is an nginx-readable hash, never the
password itself:

```
openssl passwd -apr1 'the password'
```

In `.env` write it in single quotes, because it contains `$`: `INSTALL_PASSWORD_HASH='$apr1$...'`.
`box/start.sh` turns it into `/etc/nginx/install.htpasswd` and `/etc/nginx/install-auth.conf` when the box starts.

**Empty or not set means no password**, as on a developer's own machine. Changing it needs a restart of the box.

## Using it

```
curl -u install:PASSWORD http://127.0.0.1:8400/api/health
claude mcp add --transport http box http://127.0.0.1:8400/mcp --header "Authorization: Basic $(printf 'install:PASSWORD' | base64)"
```

A browser asks once for `/admin/`.

nginx removes the `Authorization` header before it passes a request on, so the app and the MCP server never see
the password.

## Limits

- Basic authentication over plain HTTP can be read on the wire. Keep the port on `127.0.0.1` or put TLS in front
  (planned: Caddy, step 2).
- The password gives full control: the MCP tools can deploy code and change the database.
- `/api/menu` and `/api/roles` stay open: they list menu entries and role titles only.
