#!/usr/bin/env bash
# What box/nginx.conf lets through, tried on a real nginx. The application is a stand-in that answers 200 to
# everything, so any answer other than 200 is nginx refusing.
set -euo pipefail
cd "$(dirname "$0")/.."
name="se-nginx-check-$$"
# The /mcp rules are the ones a box without OAuth really gets.
mcp_auth=$(env -u MCP_BOX_OAUTH_ISSUER -u MCP_OAUTH_ISSUER bash box/mcp-nginx.sh)
trap 'docker rm -f "$name" >/dev/null 2>&1 || true' EXIT
docker run -d --name "$name" -e MCP_AUTH_RULES="$mcp_auth" -v "$PWD/box/nginx.conf:/conf/box.conf:ro" nginx:alpine sh -c '
  echo "auth_basic off;" > /etc/nginx/install-auth.conf
  printf "%s\n" "$MCP_AUTH_RULES" > /etc/nginx/mcp-auth.conf
  # The MCP server as a stand-in: it sees the token only if nginx passes the header on.
  echo "server { listen 127.0.0.1:8081; if (\$http_authorization != \"Bearer token\") { return 401; } return 200; }" > /etc/nginx/conf.d/mcp.conf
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
expect 200 GET /api/appearance
expect 403 POST /api/appearance
expect 404 POST /api/appearance/reset
expect 404 GET /api/appearance/versions
expect 200 GET /api/appearance/images/abc
expect 403 POST /api/appearance/images/abc
expect 404 POST /api/appearance/images
token=$(printf '0%.0s' $(seq 64))
expect 200 PUT "/api/document-images/upload/$token"
expect 403 GET "/api/document-images/upload/$token"
expect 403 POST "/api/document-images/upload/$token"
expect 404 POST /api/document-images
expect 404 GET "/api/document-images/$token"
expect 404 PUT /api/document-images/upload/abc
expect 200 GET /api/auth/me
expect 200 GET /mcp-oauth/jwks
expect 200 GET /mcp-oauth/login
expect 200 GET /.well-known/oauth-authorization-server

headers=$(docker exec "$name" curl -sI http://127.0.0.1/api/health)
for header in "frame-ancestors 'none'" "X-Content-Type-Options: nosniff" "Referrer-Policy: same-origin"; do
  checks=$((checks + 1))
  grep -qiF "$header" <<<"$headers" || { echo "FAILED missing header: $header"; failed=$((failed + 1)); }
done

# A wrong install password, as it comes through Caddy, is logged with the visitor's address in the form that
# box/fail2ban/filter.conf reads.
docker exec "$name" sh -c 'printf "install:%s\n" "$(openssl passwd -6 right 2>/dev/null || mkpasswd -m sha512 right)" \
    > /etc/nginx/install.htpasswd
  printf "auth_basic \"x\";\nauth_basic_user_file /etc/nginx/install.htpasswd;\n" > /etc/nginx/install-auth.conf
  rm /var/log/nginx/error.log && nginx -s reopen && nginx -s reload'
sleep 2
signin() { docker exec "$name" curl -s -o /dev/null -w '%{http_code}' -u "install:$1" -H 'X-Real-IP: 203.0.113.9' http://127.0.0.1/admin-api/x; }
for try in "right 200" "wrong 401"; do
  checks=$((checks + 1))
  got=$(signin "${try% *}")
  [ "$got" = "${try#* }" ] || { echo "FAILED ${try% *} password: expected ${try#* }, got $got"; failed=$((failed + 1)); }
done
checks=$((checks + 1))
docker exec "$name" grep -q 'user "install": password mismatch, client: 203.0.113.9, server:' /var/log/nginx/error.log \
  || { echo "FAILED the wrong try is not logged as the filter expects:"; docker exec "$name" tail -3 /var/log/nginx/error.log; failed=$((failed + 1)); }

# An access token reaches the MCP server, also while the install password is on: nginx must not ask for that here.
for try in "token 200" "other 401"; do
  checks=$((checks + 1))
  got=$(docker exec "$name" curl -s -o /dev/null -w '%{http_code}' -X POST -H "Authorization: Bearer ${try% *}" http://127.0.0.1/mcp)
  [ "$got" = "${try#* }" ] || { echo "FAILED /mcp with ${try% *}: expected ${try#* }, got $got"; failed=$((failed + 1)); }
done

echo "$checks checks, $failed failed"
[ "$failed" = 0 ]
