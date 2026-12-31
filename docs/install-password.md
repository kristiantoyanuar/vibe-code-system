# The install password

9 December 2026. Step 1 of the installer (`install.sh`, Caddy and the first `ADMIN` user come in later steps).

## What it is

One password, kept by nginx in the box, user name `install`. It guards everything that gives control of the box:
`/admin/`, `/admin-api/` (the admin app's API, which also needs a signed-in `ADMIN`: two gates, the box and then the
user), `/mcp` and `/git/`. The rest of the platform API (user management, migrations, deploys) is no longer reached
through nginx at all: `/api/...` other than the open paths below answers `404` (since 10 December 2026; before, it was
behind this password). The programs on the box call it on `127.0.0.1:8080`.

It stays open, because the main app and the container's health check need it: `/` (the main app's files),
`/api/s/...` (services, with the application's own sign-in), `/api/auth/...`, `/api/menu`, `/api/roles` and
`/api/health`. This reverses the earlier decisions "no MCP token" and "sign-in protects only `/api/s/...`" for a box
that has the password set.

**Since 10 December 2026 these open paths are also on the internet** (Caddy passes `/` and `/api/` to the box, see
`public-mcp.md`). So: the **main app is public with its own sign-in only**, with no install password in front of it
(by decision, and nginx says `auth_basic off` there; do not add the password to those locations, the main app's users
would have to know it). The **admin app has two gates**: this password first, then the sign-in of an `ADMIN` user.
`/mcp` has this password only. `/git/` is not public.

## How it is set

`install.sh` writes it to `/etc/nginx/install.htpasswd` (user `install`) and includes it through
`/etc/nginx/install-auth.conf`. (For development, `INSTALL_PASSWORD_HASH` in `.env`, passed by `compose.yaml` to the
box, does the same.) It is an nginx-readable hash, never the
password itself:

```
openssl passwd -6 'the password'
```

In `.env` write it in single quotes, because it contains `$`: `INSTALL_PASSWORD_HASH='$6$...'`.
`box/start.sh` turns it into `/etc/nginx/install.htpasswd` and `/etc/nginx/install-auth.conf` when the box starts.

**Empty or not set means no password**, as on a developer's own machine. Changing it needs a restart of the box.

## Changing it, or when it is forgotten

It cannot be read back (the file holds a hash). Run the installer again with `RESET=install` (or answer `install` to
"Reset a password?" on a terminal): it makes a random password, writes `/etc/nginx/install.htpasswd`, runs `nginx -t`
and reloads nginx (if the test fails the old file is put back and nothing changes), and shows the new password once.
The old one stops working at once, so every MCP client must be given the new `Authorization: Basic` header (the
installer prints the `claude mcp add` line). The Java apps and Caddy are not touched.

By hand, as root, on the box:

```
openssl passwd -6 'the new password'          # copy the $6$... hash
printf 'install:%s\n' '<the hash>' > /etc/nginx/install.htpasswd
nginx -t && systemctl reload nginx               # Alpine: rc-service nginx reload
```

## Using it

```
curl -u install:PASSWORD http://127.0.0.1:8400/admin/
claude mcp add --transport http box http://127.0.0.1:8400/mcp --header "Authorization: Basic $(printf 'install:PASSWORD' | base64)"
```

A browser asks once for `/admin/`.

nginx removes the `Authorization` header before it passes a request on to `/mcp` and `/admin-api/`, so the app and
the MCP server never see the password. (On `/admin-api/` the admin app signs in with the cookie, so nothing is lost;
see `users-and-sign-in.md`.) Not yet seen in a real browser: that it sends the password to `/admin-api/` by itself
after it has asked for it once for `/admin/` (the old `/api/` calls of the admin app relied on the same thing). If a
browser asks again, that is the first thing to look at.

## Limits

- Basic authentication over plain HTTP can be read on the wire. Keep the port on `127.0.0.1` or put TLS in front
  (Caddy, `public-mcp.md`). Over the public address only `https://` is safe.
- Now that `/admin/` and `/mcp` are on the internet, this password is what stands between the internet and the admin
  app's page and the MCP tools. On a native install fail2ban blocks an address for 15
  minutes after 10 wrong tries in 10 minutes (`box/fail2ban`; `fail2ban-client status se-password`,
  `fail2ban-client unban ADDRESS`); Docker has no such limit. It sees the address Caddy sees, so behind another proxy
  (Cloudflare with its orange cloud) it would block the proxy. Use a long one (the installer asks for 12 or more
  characters).
- The password gives full control: the MCP tools can deploy code and change the database.
- `/api/menu` and `/api/roles` stay open: they list menu entries and role titles only.
