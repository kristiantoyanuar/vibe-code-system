# Reaching the box from outside: only /mcp

9 December 2026. Step 2 of the installer. `install.sh` (step 3) fills in `.env` and starts this.

## What is public

A Caddy container (`caddy/`, service `caddy` in `compose.yaml`, started only with `--profile public`) listens on ports
80 and 443 and passes **exactly `/mcp`** to the box. Every other path answers 404: the admin app, the platform API,
the main app and the Git copy. Those stay on `127.0.0.1:8400` of the VM, reached by `ssh -L 8400:127.0.0.1:8400 vm`.

The box still asks for the install password on `/mcp` (`docs/install-password.md`). Caddy adds HTTPS, so the
password is not readable on the way.

## Settings in `.env`

| Name | Meaning |
| --- | --- |
| `SITE_ADDRESS` | The domain name, or the VM's public IP address. |
| `TLS_MODE` | `domain` or `ip`. |

Without `--profile public` (one's own machine) Caddy does not start and nothing here applies.

## Certificates

- **Domain:** Let's Encrypt, renewed by Caddy. The A record must point at the VM before the first start, and ports
  80 and 443 must be open to the internet.
- **IP address:** Caddy first asks Let's Encrypt for a short-lived IP certificate (`profile shortlived`, valid
  about 6 days, renewed by Caddy; needs the same open ports). If that fails, it falls back to a certificate from its
  own authority. A client must then trust that authority:
  ```
  docker compose exec caddy cat /data/caddy/pki/authorities/local/root.crt > box-root.crt
  NODE_EXTRA_CA_CERTS=box-root.crt claude mcp add --transport http box https://IP/mcp \
    --header "Authorization: Basic $(printf 'install:PASSWORD' | base64)"
  ```
  The fallback was tested here (with `127.0.0.1`). Issuing from Let's Encrypt for a real public IP was **not**: it
  needs a machine on the internet, so check the first install on the VM (`docker compose logs caddy`).
- A client sends no server name to an IP address, and inside Docker the connection's own address is not the public
  one. So the Caddyfile sets `default_sni`; without it every connection fails with a TLS internal error.
- To change from IP to a domain later, change both values in `.env` and run `docker compose --profile public up -d`.
  The certificate is tied to the name, so the clients' URL changes.

## Limits

- Anyone who has the install password has full control: the MCP tools can deploy code and change the database.
- A client that is given `http://` sends its password in clear before Caddy's redirect to HTTPS. Always use `https://`.
- The claude.ai web "custom connector" only takes OAuth, not a fixed header. Claude Code and clients that accept a
  header work.
- Ports 80 and 443 on the VM must be free.
