#!/usr/bin/env bash
# What box/nginx.conf lets through, tried on a real nginx. The application is a stand-in that answers 200 to
# everything, so any answer other than 200 is nginx refusing.
set -euo pipefail
cd "$(dirname "$0")/.."
name="se-nginx-check-$$"
trap 'docker rm -f "$name" >/dev/null 2>&1 || true' EXIT
docker run -d --name "$name" -v "$PWD/box/nginx.conf:/conf/box.conf:ro" nginx:alpine sh -c '
  echo "auth_basic off;" > /etc/nginx/install-auth.conf
  echo "auth_basic off;" > /etc/nginx/mcp-auth.conf
  cp /conf/box.conf /etc/nginx/conf.d/default.conf
  echo "server { listen 127.0.0.1:8082; listen 127.0.0.1:8083; return 200; }" > /etc/nginx/conf.d/stub.conf
  # The main port checks nobody: a public location that reaches it shows as 418.
  echo "server { listen 127.0.0.1:8080; return 418; }" >> /etc/nginx/conf.d/stub.conf
  exec nginx -g "daemon off;"' >/dev/null
for _ in $(seq 30); do docker exec "$name" curl -fs -o /dev/null http://127.0.0.1/api/health && break; sleep 1; done

checks=0 failed=0
expect() { # expect status method path
  checks=$((checks + 1))
  got=$(docker exec "$name" curl -s --path-as-is -o /dev/null -w '%{http_code}' -X "$2" "http://127.0.0.1$3")
  [ "$got" = "$1" ] || { echo "FAILED $2 $3: expected $1, got $got"; failed=$((failed + 1)); }
}
for screen in live draft; do
  expect 200 GET "/api/screens/$screen/orders"
  for path in draft files; do expect 403 PUT "/api/screens/$screen/$path"; done
  for path in check deploy remove preview test tests/a/remove; do expect 403 POST "/api/screens/$screen/$path"; done
  expect 403 PUT "/api/screens/$screen/tests/a"
done
expect 404 PUT /api/screens/orders/draft
expect 404 GET /api/users
expect 404 GET /api/modules
expect 200 POST /api/auth/login
expect 400 POST '/api/auth/login;x'
expect 400 GET '/api/auth/..;/users'
expect 400 GET '/api/s/..;/users'
expect 200 GET '/api/s/orders?q=a;b'
expect 200 GET /api/menu
expect 200 GET /api/roles
expect 200 GET /api/auth/me
expect 200 GET /mcp-oauth/jwks
expect 200 GET /mcp-oauth/login
expect 200 GET /.well-known/oauth-authorization-server

echo "$checks checks, $failed failed"
[ "$failed" = 0 ]
