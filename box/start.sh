#!/usr/bin/env bash
# Runs PostgreSQL, the Java app, the MCP server and nginx. If any one of them exits, the container stops.
set -euo pipefail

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

gosu nobody java -Xmx128m -jar /opt/platform/mcp-server.jar &
mcp_pid=$!

nginx -g 'daemon off;' &
nginx_pid=$!

wait -n || true
shutdown
exit 1
