# Reaching the box from outside: /mcp, the admin app and the main app

9 December 2026; widened 10 December 2026 (user decision: the admin app and the main app are public too, on the same
address as `/mcp`, on every install, with no setting to turn it off). Step 2 of the installer. `install.sh` (step 3)
fills in `.env` and starts this.

## What is public

Caddy (configured by `caddy/Caddyfile`, installed by `box/native-install.sh` as a system service) listens on ports
80 and 443 and passes to the box:

| Address | Guarded by |
| --- | --- |
| `/mcp` | An access token from the admin app, or [OAuth when configured](mcp-oauth.md); not the install password. A request with an `Origin` header is refused. |
| `/admin/`, `/admin-api/` | **Two gates:** the install password (nginx), then the sign-in of an application user with the role `ADMIN`. |
| `/` (the main app's pages) and `/api/...` | **The application's own sign-in only.** nginx has `auth_basic off` there on purpose: there is no install password on the main app. Services under `/api/s/` need a signed-in user; `/api/screens/live/` and `/api/screens/draft/` allow `GET` only; a path with `;` is refused; `/api/auth/`, `/api/menu`, `/api/roles`, `/api/screens/live/` (a screen's page, needs a signed-in user) and `/api/health` are open. |

Not public: **`/git/`** (the Git copy). Caddy answers it with 404, and nginx refuses anything that came through Caddy
(so `/x/../git/app.git/`, which Caddy does not match, is also 404). Clone it through the tunnel. The rest of the
platform API (user management, migrations, deploys) is not reachable through nginx at all, as before: any other
`/api/...` answers 404.

The tunnel works exactly as before: `ssh -L 8400:127.0.0.1:8400 vm`, then `http://127.0.0.1:8400`. nginx listens on
the loopback address only, so the tunnel and Caddy are the only ways in.

What Caddy adds to a request it passes on (and replaces if the visitor sent them): `Host: 127.0.0.1` (nginx refuses
other names), `X-Forwarded-Proto: https` (the session cookie then gets `Secure`) and `X-Real-IP` (the visitor's
address, for the sign-in rate limit). `/mcp` is passed on by its own block as before, without these headers.

## Settings in `.env`

| Name | Meaning |
| --- | --- |
| `SITE_ADDRESS` | The domain name, or the VM's public IP address. |
| `TLS_MODE` | `domain` or `ip`. |

Without `--profile public` (one's own machine) Caddy does not start and nothing here applies. In the Docker `public`
profile the address Caddy sees as the visitor may be Docker's own, so all visitors could share one sign-in limit there;
the native install (no Docker) sees the real address.

## Certificates

- **Domain:** Let's Encrypt, renewed by Caddy. The A record must point at the VM before the first start, and ports
  80 and 443 must be open to the internet. A browser then shows no warning.
- **IP address:** Caddy first asks Let's Encrypt for a short-lived IP certificate (`profile shortlived`, valid
  about 6 days, renewed by Caddy; needs the same open ports). If that fails, it falls back to a certificate from its
  own authority. **A browser then warns on every visit** (`/admin/` and `/` included) until the user trusts that
  authority, and an MCP client must trust it too:
  ```
  cat /var/lib/caddy/.local/share/caddy/pki/authorities/local/root.crt > box-root.crt
  NODE_EXTRA_CA_CERTS=box-root.crt claude mcp add --transport http box https://IP/mcp \
    --header "Authorization: Bearer <token>"
  ```
  **A domain name avoids this**, and is the better choice now that people use the main app in a browser. The
  fallback was tested here (with `127.0.0.1`). Issuing from Let's Encrypt for a real public IP was **not**: it
  needs a machine on the internet, so check the first install on the VM (`journalctl -u caddy`, on Alpine `/var/log/super-engineer/caddy.log`).
- A client sends no server name to an IP address, and the connection's own address on the machine is not the public
  one. So the Caddyfile sets `default_sni`; without it every connection fails with a TLS internal error.
- To change from IP to a domain later, run the installer again with the new address: `SITE_ADDRESS=mcp.example.com bash install.sh`. It renders a
  new `/etc/caddy/Caddyfile` and restarts Caddy. (The settings are kept in `/etc/super-engineer/caddy.env`.)
  The certificate is tied to the name, so the clients' URL changes.

## Limits and risks

- Anyone who has a token or OAuth sign-in with `full` access has full control: the MCP tools can deploy code and change
  the database.
- **The main app is on the internet with no install password in front of it.** Its only protection is the
  application's own sign-in (and the services' own role checks). Anyone can reach the sign-in page and the open
  paths, and can try passwords. Mitigations: nginx lets one visitor try to sign in once every 12 seconds (429 for a
  quicker one), 5 wrong passwords lock that user for 15 minutes, passwords are PBKDF2 hashes of 10 or more characters.
  Not mitigated: an attacker can lock any known user name out (see `users-and-sign-in.md`); the limit is per visitor
  address, so many addresses go faster; a bug in a service reachable at `/api/s/` is reachable by everyone who can
  sign in (and by anyone, where a service skips its check).
- The **admin app** has two gates, but its static files (`/admin/`) and the install password prompt are exposed to
  the internet too; the install password is one shared secret with no limit on tries at nginx (only Caddy and the
  network stand in front). Export and import (`box-migration.md`) sit behind both gates.
- A client that is given `http://` sends its password in clear before Caddy's redirect to HTTPS. Always use `https://`.
- For clients that require OAuth, configure the box using the [MCP OAuth setup](mcp-oauth.md). Claude Code and clients
  that accept a fixed header can use an access token instead (`mcp-access-design.md`).
- The visitor's address comes from `X-Real-IP`, which Caddy sets. Anyone who can reach nginx without Caddy (the
  tunnel, a program on the box) could set it to anything; those are already inside.
- Ports 80 and 443 on the VM must be free.
