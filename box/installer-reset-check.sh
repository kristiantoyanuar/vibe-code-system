#!/usr/bin/env bash
# Tests the password reset of install.sh with stub programs (nginx, systemctl, rc-service, curl) on PATH and a
# temporary directory instead of /etc/nginx. Runs as a normal user. Needs no Docker, starts nothing, touches no
# /etc and no running box. Only the marked block of install.sh is run (the reset functions), not the installer.
# Not covered: the question asked on a terminal (it reads /dev/tty).
set -uo pipefail
cd "$(dirname "$0")/.."
SCRIPT="$PWD/install.sh"
T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT
FAILS=0
pass() { echo "ok:     $*"; }
fail() { echo "FAILED: $*"; FAILS=$((FAILS + 1)); }
check() { # check "what" command...
  local what="$1"; shift
  if "$@"; then pass "$what"; else fail "$what"; fi
}

mkdir -p "$T/bin" "$T/nginx"
# The installer runs on Linux; the LibreSSL of macOS (/usr/bin) cannot make its hashes (passwd -6).
openssl passwd -6 x >/dev/null 2>&1 || { echo "needs an openssl with passwd -6 first on PATH (brew install openssl)"; exit 1; }
ln -s "$(command -v openssl)" "$T/bin/openssl"
CALLS="$T/calls"

# Stubs. Every call is logged; curl also logs what it was sent on stdin.
cat > "$T/bin/nginx" <<'EOF'
#!/bin/sh
echo "nginx $*" >> "$CALLS"
[ -z "${STUB_NGINX_FAIL:-}" ] || { echo "nginx: [emerg] fake failure" >&2; exit 1; }
EOF
cat > "$T/bin/systemctl" <<'EOF'
#!/bin/sh
echo "systemctl $*" >> "$CALLS"
EOF
cat > "$T/bin/rc-service" <<'EOF'
#!/bin/sh
echo "rc-service $*" >> "$CALLS"
EOF
cat > "$T/bin/curl" <<'EOF'
#!/bin/bash
# A tiny fake of the platform API: users, reset-password, login, password.
url=""; body=""; for a in "$@"; do case "$a" in http*) url="$a" ;; esac; done
case " $* " in *" @- "*|*" --data-binary @- "*) body=$(cat) ;; esac
echo "curl $url :: $body" >> "$CALLS"
[ -z "${STUB_CURL_DOWN:-}" ] || exit 7
case "$url" in
  */api/users) cat "$STUB_USERS" ;;
  */reset-password) echo '{"username":"admin","temporaryPassword":"TempFake123"}' ;;
  */api/auth/login) [ -z "${STUB_LOGIN_FAIL:-}" ] || exit 22; echo '{"token":"faketoken","mustChangePassword":true}' ;;
  */api/auth/password) echo '{"result":"password changed"}' ;;
  *) exit 22 ;;
esac
EOF
chmod +x "$T/bin/"*
cat > "$T/users.json" <<'EOF'
[{"username":"admin","displayName":"admin","roles":["ADMIN"],"active":true},{"username":"carol","displayName":"Carol","roles":["clerk"],"active":true},{"username":"boss","displayName":"boss","roles":["ADMIN","clerk"],"active":true}]
EOF

# The driver: the helpers install.sh defines outside the block, then the block itself, then what is asked for.
{
  echo 'say() { printf "\n==> %s\n" "$*"; }'
  echo 'die() { printf "\nERROR: %s\n" "$*" >&2; exit 1; }'
  echo 'have_tty() { return 1; }'
  echo 'ask() { die "ask called: $1"; }'
  grep -E '^(json|random_password)\(\)' "$SCRIPT"
  echo 'BOX_URL=http://127.0.0.1:8400'
  sed -n '/^# ---- reset functions: begin/,/^# ---- reset functions: end/p' "$SCRIPT"
  echo 'reset_choose; reset_run; reset_finish'
} > "$T/driver.sh"
bash -n "$T/driver.sh" || { echo "driver does not parse"; exit 1; }

fresh_box() { # a box as native-install.sh leaves it, with a known old hash
  rm -rf "$T/nginx"; mkdir -p "$T/nginx"
  printf 'user %s;\n' "$(id -gn)" > "$T/nginx/nginx.conf"
  printf 'install:%s\n' "$(printf '%s' 'oldpassword' | openssl passwd -6 -stdin)" > "$T/nginx/install.htpasswd"
  chmod 640 "$T/nginx/install.htpasswd"
  printf 'auth_basic "Super Engineer";\nauth_basic_user_file %s/install.htpasswd;\n' "$T/nginx" > "$T/nginx/install-auth.conf"
  : > "$CALLS"
}
run() { # run VAR=value ...: runs the driver, output in $T/out and $T/err, status in $T/status
  env -i PATH="$T/bin:/usr/bin:/bin:/usr/sbin:/sbin" HOME="$T" CALLS="$CALLS" STUB_USERS="$T/users.json" \
    NGINX_DIR="$T/nginx" FAMILY=debian KEEP=yes "$@" bash "$T/driver.sh" > "$T/out" 2> "$T/err"
  echo $? > "$T/status"
  if [ -n "${DEBUG:-}" ]; then echo "--- $*"; cat "$T/out" "$T/err" "$CALLS"; fi
}
status() { cat "$T/status"; }
hashfile() { cksum < "$T/nginx/install.htpasswd"; }
new_pw() { sed -n "s/^$1[^:]*: \([A-Za-z0-9]*\)\$/\1/p" "$T/out"; }

echo "== nothing asked: no RESET, no terminal"
fresh_box; before=$(hashfile; cat "$T/nginx/install-auth.conf")
run
check "exit 0" test "$(status)" = 0
check "prints nothing" test ! -s "$T/out" -a ! -s "$T/err"
check "no program called" test ! -s "$CALLS"
check "files unchanged" test "$before" = "$(hashfile; cat "$T/nginx/install-auth.conf")"
run RESET=none
check "RESET=none: nothing, no output" test "$(status)" = 0 -a ! -s "$T/out" -a ! -s "$CALLS"
run KEEP=no RESET=install
check "first install: RESET ignored with one line" test "$(status)" = 0 -a "$(wc -l < "$T/out" | tr -d ' ')" = 1 -a ! -s "$CALLS"
run RESET=nonsense
check "unknown RESET word stops" test "$(status)" != 0
grep -q "RESET is 'nonsense'" "$T/err" && pass "  with a message" || fail "  with a message"

echo "== RESET=install"
fresh_box; mode_before=$(ls -l "$T/nginx/install.htpasswd" | cut -d' ' -f1)
run RESET=install
check "exit 0" test "$(status)" = 0
pw=$(new_pw "New install password")
check "a password is printed" test -n "$pw"
salt=$(sed -n 's/^install:\$6\$\([^$]*\)\$.*/\1/p' "$T/nginx/install.htpasswd")
want=$(openssl passwd -6 -salt "$salt" "$pw")
check "htpasswd is install:<hash of the printed password>" test "$(cat "$T/nginx/install.htpasswd")" = "install:$want"
check "old password no longer matches" test "$(cat "$T/nginx/install.htpasswd")" != "install:$(openssl passwd -6 -salt "$salt" oldpassword)"
check "mode kept" test "$(ls -l "$T/nginx/install.htpasswd" | cut -d' ' -f1)" = "$mode_before"
check "nginx -t then reload (systemctl)" test "$(cat "$CALLS")" = "$(printf 'nginx -t\nsystemctl reload nginx')"
check "the password is not on any command line or in the stub log" test "$(grep -c "$pw" "$CALLS")" = 0
b64=$(printf 'install:%s' "$pw" | base64 | tr -d '\n')
check "claude mcp add line has the base64 of install:<password>" grep -q "Authorization: Basic $b64" "$T/out"
check "warns that clients stop working" grep -q "MCP clients get 401" "$T/out"
check "shown-once warning" grep -q "shown once" "$T/out"
check "no backup files left" test "$(ls "$T/nginx" | wc -l | tr -d ' ')" = 3
check "the plain password is on exactly one output line (once; the other line has it only as base64)" test "$(grep -c "$pw" "$T/out")" = 1

echo "== RESET=install on Alpine (OpenRC)"
fresh_box; run RESET=install FAMILY=alpine
check "rc-service reload" test "$(cat "$CALLS")" = "$(printf 'nginx -t\nrc-service nginx reload')"

echo "== RESET=install, box without an install password yet"
fresh_box; rm "$T/nginx/install.htpasswd"; echo 'auth_basic off;' > "$T/nginx/install-auth.conf"
run RESET=install
pw=$(new_pw "New install password"); salt=$(sed -n 's/^install:\$6\$\([^$]*\)\$.*/\1/p' "$T/nginx/install.htpasswd")
check "both files written" test "$(cat "$T/nginx/install.htpasswd")" = "install:$(openssl passwd -6 -salt "$salt" "$pw")" \
  -a "$(grep -c auth_basic_user_file "$T/nginx/install-auth.conf")" = 1 -a "$(grep -c 'auth_basic off' "$T/nginx/install-auth.conf")" = 0
check "mode 640" test "$(ls -l "$T/nginx/install.htpasswd" | cut -c1-10)" = "-rw-r-----"

echo "== failing nginx -t restores the old files"
fresh_box; before=$(hashfile; cat "$T/nginx/install-auth.conf")
run RESET=install STUB_NGINX_FAIL=1
check "exit non-zero" test "$(status)" != 0
check "old htpasswd and conf are back" test "$before" = "$(hashfile; cat "$T/nginx/install-auth.conf")"
check "no reload" test "$(cat "$CALLS")" = "nginx -t"
check "clear message" grep -q "nginx -t failed" "$T/err"
check "no password printed" test "$(grep -c "New install password" "$T/out" "$T/err" | tr -d '\n')" = "$T/out:0$T/err:0"
fresh_box; rm "$T/nginx/install.htpasswd"; echo 'auth_basic off;' > "$T/nginx/install-auth.conf"
run RESET=install STUB_NGINX_FAIL=1
check "no-password box: files back to before (no htpasswd, auth_basic off)" test ! -e "$T/nginx/install.htpasswd" -a "$(cat "$T/nginx/install-auth.conf")" = 'auth_basic off;'

echo "== RESET=admin"
fresh_box; before=$(hashfile)
run RESET=admin
check "exit 0" test "$(status)" = 0
pw=$(new_pw "New password of admin")
check "a password is printed" test -n "$pw"
check "install files untouched, nginx not called" test "$before" = "$(hashfile)" -a "$(grep -c '^nginx\|^systemctl' "$CALLS")" = 0
want=$(printf 'curl http://127.0.0.1:8080/api/users :: \ncurl http://127.0.0.1:8080/api/users/admin/reset-password :: {}\ncurl http://127.0.0.1:8400/api/auth/login :: {"username":"admin","password":"TempFake123"}\ncurl http://127.0.0.1:8400/api/auth/password :: {"currentPassword":"TempFake123","newPassword":"%s"}' "$pw")
check "the API calls in order, with the generated password" test "$(cat "$CALLS")" = "$want"
check "printed once" test "$(grep -c "$pw" "$T/out")" = 1
check "shown-once warning" grep -q "shown once" "$T/out"
check "no install password block" test "$(grep -c 'install password' "$T/out")" = 0

echo "== RESET=admin with another user, ADMIN_USER=boss"
fresh_box; run RESET=admin ADMIN_USER=boss
check "resets boss" grep -q "api/users/boss/reset-password" "$CALLS"

echo "== a user that is missing, or without ADMIN"
for u in nobody carol; do
  fresh_box; before=$(hashfile); run RESET=install,admin ADMIN_USER=$u
  check "$u: exit non-zero" test "$(status)" != 0
  check "$u: lists the ADMIN users" grep -q "Users that have it: admin boss" "$T/err"
  check "$u: nothing changed (no reset call, install files untouched, no nginx call)" test "$(grep -c 'reset-password' "$CALLS")" = 0 -a "$before" = "$(hashfile)" -a "$(grep -c '^nginx' "$CALLS")" = 0
done

echo "== the box is not running"
fresh_box; run RESET=admin STUB_CURL_DOWN=1
check "exit non-zero" test "$(status)" != 0
check "says it must be running, how to check and start it" grep -q "must be running. Check:" "$T/err"

echo "== sign-in with the temporary password fails: the temporary password is shown"
fresh_box; run RESET=admin STUB_LOGIN_FAIL=1
check "exit non-zero" test "$(status)" != 0
check "message names the temporary password" grep -q "TEMPORARY password TempFake123" "$T/err"

echo "== RESET=install,admin (and both)"
for spec in install,admin both Install,Admin; do
  fresh_box; run RESET=$spec
  ipw=$(new_pw "New install password"); apw=$(new_pw "New password of admin")
  salt=$(sed -n 's/^install:\$6\$\([^$]*\)\$.*/\1/p' "$T/nginx/install.htpasswd")
  check "$spec: both done and printed" test "$(status)" = 0 -a -n "$ipw" -a -n "$apw" \
    -a "$(cat "$T/nginx/install.htpasswd")" = "install:$(openssl passwd -6 -salt "$salt" "$ipw")" \
    -a "$(grep -c 'reset-password' "$CALLS")" = 1
done
echo "== admin step fails after the install password was changed: the install password is still shown"
fresh_box; run RESET=install,admin STUB_LOGIN_FAIL=1
check "the new install password is in the error output" test -n "$(sed -n 's/^New install password.*: \([A-Za-z0-9]*\)$/\1/p' "$T/err")"
check "and the temporary admin password" grep -q TempFake123 "$T/err"

echo
if [ "$FAILS" = 0 ]; then echo "all checks passed"; else echo "$FAILS failed"; exit 1; fi
