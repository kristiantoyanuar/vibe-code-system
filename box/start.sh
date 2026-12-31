#!/usr/bin/env bash
# Runs PostgreSQL, the Java app, the MCP server (Rust) and nginx. If any one of them exits, the container stops.
set -euo pipefail

# The install password: INSTALL_PASSWORD_HASH is an nginx-readable hash ($6$..., or the older $apr1$...). Empty means no password, as on a
# developer's own machine. nginx reads this file at start, so it is written first.
if [ -n "${INSTALL_PASSWORD_HASH:-}" ]; then
  printf 'install:%s\n' "$INSTALL_PASSWORD_HASH" > /etc/nginx/install.htpasswd
  chmod 640 /etc/nginx/install.htpasswd && chgrp www-data /etc/nginx/install.htpasswd
  printf 'auth_basic "Super Engineer";\nauth_basic_user_file /etc/nginx/install.htpasswd;\n' > /etc/nginx/install-auth.conf
else
  echo 'auth_basic off;' > /etc/nginx/install-auth.conf
fi
if [ -n "${MCP_BOX_OAUTH_ISSUER:-}" ]; then
  export MCP_BOX_OAUTH_KEY_FILE=/var/lib/mcp-oauth/signing-key.pem
  bash /usr/local/bin/mcp-oauth-key.sh "$MCP_BOX_OAUTH_KEY_FILE" nobody
fi
bash /usr/local/bin/mcp-nginx.sh > /etc/nginx/mcp-auth.conf

docker-entrypoint.sh postgres -c listen_addresses=127.0.0.1 &
postgres_pid=$!

shutdown() {
  kill -TERM "${java_pid:-}" "${mcp_pid:-}" "${nginx_pid:-}" 2>/dev/null || true
  [ -n "${java_pid:-}" ] && wait "$java_pid" 2>/dev/null || true
  [ -n "${mcp_pid:-}" ] && wait "$mcp_pid" 2>/dev/null || true
  kill -INT "$postgres_pid" 2>/dev/null || true
  wait "$postgres_pid" 2>/dev/null || true
}
trap 'shutdown; exit 0' TERM INT

# TCP only answers once first-time initialisation is over.
until pg_isready -q -h 127.0.0.1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"; do
  kill -0 "$postgres_pid"
  sleep 1
done

gosu nobody java -XX:MaxRAMPercentage=40 -jar /opt/platform/app/platform.jar &
java_pid=$!

gosu nobody /opt/platform/mcp-server &
mcp_pid=$!

nginx -g 'daemon off;' &
nginx_pid=$!

wait -n || true
shutdown
exit 1
