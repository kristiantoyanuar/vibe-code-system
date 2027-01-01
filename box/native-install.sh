#!/usr/bin/env bash
# Installs the box on the machine itself, with no Docker: PostgreSQL 17, the two Java apps and nginx as services, and
# Caddy in front of the box (/mcp, the admin app, the main app) when there is a public address. Run by install.sh as root, on
#   - Ubuntu 22.04/24.04 or Debian 13 (apt, systemd), or
#   - Alpine 3.21 or newer (apk, OpenRC).
# See docs/installer.md. Safe to run again: it rebuilds and restarts.
#
# Input (environment): SRC (this repository), SITE_ADDRESS and TLS_MODE (empty: not public),
# INSTALL_PASSWORD_HASH (empty: keep the current password settings, or none on a first install),
# WITH_BROWSER (yes by default, no to skip the browser installation step).
set -euo pipefail
umask 022

SRC="${SRC:?SRC is the repository directory}"
SITE_ADDRESS="${SITE_ADDRESS:-}"
TLS_MODE="${TLS_MODE:-domain}"
INSTALL_PASSWORD_HASH="${INSTALL_PASSWORD_HASH:-}"
WITH_BROWSER="${WITH_BROWSER:-yes}"
APP=/opt/platform
CODE=/var/lib/code
LOGS=/var/log/super-engineer
export DEBIAN_FRONTEND=noninteractive

say() { printf '\n--> %s\n' "$*"; }
die() { printf '\nERROR: %s\n' "$*" >&2; exit 1; }

[ "$(id -u)" = 0 ] || die "Run as root."
if [ -f /etc/alpine-release ] && command -v apk >/dev/null && command -v rc-service >/dev/null; then
  FAMILY=alpine
elif command -v apt-get >/dev/null && [ -d /run/systemd/system ]; then
  FAMILY=debian
else
  die "This needs Ubuntu or Debian with systemd, or Alpine with OpenRC."
fi

# ---------------------------------------------------------------- helpers that differ by system
svc_enable() { # svc_enable name...
  for s in "$@"; do
    if [ "$FAMILY" = alpine ]; then rc-update add "$s" default >/dev/null 2>&1 || true
    else systemctl enable "$s" >/dev/null 2>&1 || true; fi
  done
}
svc_restart() {
  for s in "$@"; do
    if [ "$FAMILY" = alpine ]; then rc-service "$s" restart >/dev/null 2>&1 || rc-service "$s" start
    else systemctl restart "$s"; fi
  done
}
svc_stop() {
  for s in "$@"; do
    if [ "$FAMILY" = alpine ]; then rc-service "$s" stop >/dev/null 2>&1 || true
    else systemctl stop "$s" 2>/dev/null || true; fi
  done
}
as_pg() { su -s /bin/sh postgres -c "$(printf '%q ' "$@")"; }

# ---------------------------------------------------------------- 1. packages
say "Installing packages (nginx, git, Java 21, PostgreSQL 17)"
if [ "$FAMILY" = debian ]; then
  # A new machine often runs its own automatic update in its first minutes and holds the apt lock. Wait for it, up
  # to 10 minutes, rather than fail; and tell every later apt call to wait too.
  printf 'DPkg::Lock::Timeout "600";\n' > /etc/apt/apt.conf.d/99super-engineer-wait
  waited=0
  while fuser /var/lib/dpkg/lock-frontend /var/lib/dpkg/lock /var/lib/apt/lists/lock >/dev/null 2>&1 \
        || pgrep -x 'apt|apt-get|dpkg|unattended-upgr' >/dev/null; do
    [ "$waited" -eq 0 ] && echo "Another package update is running on this machine; waiting for it to finish..."
    waited=$((waited + 5)); [ "$waited" -le 600 ] || die "The package manager is still busy after 10 minutes."
    sleep 5
  done
  arch=$(dpkg --print-architecture)
  case "$arch" in amd64) node_arch=x64 ;; arm64) node_arch=arm64 ;; *) die "Unsupported CPU: $arch" ;; esac
  apt-get update -qq
  apt-get install -y -qq ca-certificates curl gnupg git nginx openssl openssh-client xz-utils lsb-release postgresql-common >/dev/null
  apt-get install -y -qq openjdk-21-jdk-headless >/dev/null \
    || die "openjdk-21-jdk-headless is not available on this system. Ubuntu 22.04, 24.04 or Debian 13 have it."
  # The JDK, not only the JRE: the box compiles service code while it runs.
  JAVA_HOME=$(dirname "$(dirname "$(readlink -f "$(ls /usr/lib/jvm/java-21-openjdk-*/bin/javac | head -1)")")")
  NGINX_CONF=/etc/nginx/conf.d/super-engineer.conf
  if ! ls /usr/lib/postgresql/17/bin/postgres >/dev/null 2>&1; then
    /usr/share/postgresql-common/pgdg/apt.postgresql.org.sh -y >/dev/null
    apt-get install -y -qq postgresql-17 >/dev/null
  fi
  PG_SERVICE=postgresql
else
  apk update -q
  apk add -q bash curl git openssl openssh-client-default nginx libcap-utils
  apk add -q nginx-openrc >/dev/null 2>&1 || true
  apk add -q postgresql17 postgresql17-client \
    || die "PostgreSQL 17 is not available. It needs Alpine 3.21 or newer (cat /etc/alpine-release)."
  apk add -q postgresql17-openrc >/dev/null 2>&1 || true
  apk add -q openjdk21-jdk >/dev/null 2>&1 || apk add -q openjdk21 \
    || die "OpenJDK 21 is not available on this Alpine release."
  JAVA_HOME=/usr/lib/jvm/java-21-openjdk
  NGINX_CONF=/etc/nginx/http.d/super-engineer.conf
  PG_SERVICE=$(ls /etc/init.d | grep -E '^postgresql' | head -1 || true)
  [ -n "$PG_SERVICE" ] || die "No PostgreSQL OpenRC service found in /etc/init.d."
fi
[ -x "$JAVA_HOME/bin/javac" ] || die "No Java 21 compiler found at $JAVA_HOME."

# ---------------------------------------------------------------- 2. PostgreSQL 17
say "PostgreSQL 17"
# Small settings, for a small machine; it listens on this machine only.
PG_SETTINGS='listen_addresses = '"'"'127.0.0.1'"'"'
shared_buffers = 64MB
max_connections = 60
work_mem = 4MB
maintenance_work_mem = 32MB'
# Every login needs a password (docs/database-passwords-design.md), except the system user "postgres" through the
# local socket, which is how this script and the backup before an upgrade work. The block covers every login, so that
# no rule of the system's own below it applies (Alpine's trust local ones, replication included).
# This block is rewritten on every run (also on a box installed before it had these lines), between its two marker
# lines. It is written further down, once the services that logged in without a password are stopped.
HBA_BEGIN='# >>> super-engineer (rewritten on every run of the installer, do not edit)'
HBA_END='# <<< super-engineer'
PG_HBA="$HBA_BEGIN
local all postgres peer
local all all scram-sha-256
host all all 127.0.0.1/32 scram-sha-256
host all all ::1/128 scram-sha-256
local replication postgres peer
local replication all scram-sha-256
host replication all 127.0.0.1/32 scram-sha-256
host replication all ::1/128 scram-sha-256
$HBA_END"

# Puts PG_HBA at the top of the file $1 and removes what an earlier run wrote: the marked block, and the three
# unmarked lines the first version wrote. Nothing else is touched. The file keeps its owner and mode (it is
# overwritten, not replaced). A begin marker with no end marker is an error, not a reason to delete the rest.
write_hba() {
  _f=$1
  _rest=$(mktemp) || return 1
  _new=$(mktemp) || { rm -f "$_rest"; return 1; }
  if ! awk -v begin="$HBA_BEGIN" -v end="$HBA_END" '
    { line[NR] = $0 }
    END {
      for (i = 1; i <= NR; i++) {
        if (line[i] == begin) {
          for (j = i + 1; j <= NR && line[j] != end; j++) ;
          if (j > NR) { print "the begin marker has no end marker" > "/dev/stderr"; exit 3 }
          i = j
          continue
        }
        if (line[i] == "# super-engineer" && line[i+1] == "host platform platform 127.0.0.1/32 trust" \
            && line[i+2] == "host platform app_runtime 127.0.0.1/32 trust") { i += 2; continue }
        print line[i]
      }
    }' "$_f" > "$_rest"; then
    rm -f "$_rest" "$_new"
    return 1
  fi
  { printf '%s\n' "$PG_HBA"; cat "$_rest"; } > "$_new"
  cat "$_new" > "$_f"
  rm -f "$_rest" "$_new"
}

if [ "$FAMILY" = debian ]; then
  PGDIR=/etc/postgresql/17/main
  [ -d "$PGDIR" ] || die "PostgreSQL 17 has no cluster 'main' ($PGDIR)."
  printf '%s\n' "$PG_SETTINGS" > "$PGDIR/conf.d/super-engineer.conf"
  PG_HBA_FILE="$PGDIR/pg_hba.conf"
else
  data_dir=/var/lib/postgresql/17/data
  if [ -f "/etc/conf.d/$PG_SERVICE" ]; then
    data_dir=$(. "/etc/conf.d/$PG_SERVICE"; echo "${data_dir:-/var/lib/postgresql/17/data}")
  fi
  if [ ! -f "$data_dir/PG_VERSION" ]; then
    rc-service "$PG_SERVICE" setup >/dev/null 2>&1 || die "Could not create the PostgreSQL cluster (rc-service $PG_SERVICE setup)."
  fi
  PGDIR=$data_dir
  # The last setting wins, so ours go at the end.
  grep -q '^# super-engineer' "$PGDIR/postgresql.conf" || printf '\n# super-engineer\n%s\n' "$PG_SETTINGS" >> "$PGDIR/postgresql.conf"
  PG_HBA_FILE="$PGDIR/pg_hba.conf"
fi
svc_enable "$PG_SERVICE"
svc_restart "$PG_SERVICE"
for _ in $(seq 30); do pg_isready -q -h 127.0.0.1 -p 5432 && break; sleep 1; done
pg_isready -q -h 127.0.0.1 -p 5432 || die "PostgreSQL does not answer."
as_pg psql -tAc "select 1 from pg_roles where rolname='platform'" | grep -q 1 || as_pg createuser platform
as_pg psql -tAc "select 1 from pg_database where datname='platform'" | grep -q 1 || as_pg createdb -O platform platform

# ---------------------------------------------------------------- the MCP server's compiler
# The MCP server is in Rust. The systems' own Rust packages are too old on some of them, so one pinned version is
# downloaded for the build and removed after it. Same version as box/Dockerfile.
RUST_VERSION=1.92.0

# Builds mcp-server-rs under $1 (on disk, not /tmp, which can be in memory) and leaves the program at $1/mcp-server.
build_mcp_server() {
  _dir=$1
  if [ "$FAMILY" = alpine ]; then apk add -q gcc musl-dev; _libc=musl
  else apt-get install -y -qq gcc libc6-dev >/dev/null; _libc=gnu; fi
  _url="https://static.rust-lang.org/rustup/dist/$(uname -m)-unknown-linux-$_libc/rustup-init"
  curl -fsSL "$_url" -o "$_dir/rustup-init"
  _sum=$(curl -fsSL "$_url.sha256" | awk '{print $1}')
  echo "$_sum  $_dir/rustup-init" | sha256sum -c - >/dev/null 2>&1 || die "The Rust download does not match its checksum."
  chmod 700 "$_dir/rustup-init"
  RUSTUP_HOME="$_dir/rustup" CARGO_HOME="$_dir/cargo" "$_dir/rustup-init" -y -q --no-modify-path \
    --profile minimal --default-toolchain "$RUST_VERSION" >/dev/null
  RUSTUP_HOME="$_dir/rustup" CARGO_HOME="$_dir/cargo" CARGO_TARGET_DIR="$_dir/target" \
    "$_dir/cargo/bin/cargo" build --quiet --release --locked --manifest-path "$SRC/mcp-server-rs/Cargo.toml"
  cp "$_dir/target/release/mcp-server" "$_dir/mcp-server"
}

# ---------------------------------------------------------------- 3. build
work=$(mktemp -d)
rust_work=$(mktemp -d -p /var/tmp)
trap 'rm -rf "$work" "$rust_work"' EXIT
# A build made elsewhere (box/build-release.sh), if there is one for this code.
. "$SRC/box/prebuilt.sh"
if prebuilt_fetch "$SRC" "$rust_work"; then
  PRE="$rust_work/unpacked"
  say "Using the prebuilt box (commit $(cut -c1-12 "$PRE/COMMIT")); installing the React screen compiler."
else
  PRE=""
  say "Building the box and installing the React screen compiler. This takes several minutes."
fi
if [ "$FAMILY" = debian ]; then
  [ -n "$PRE" ] || apt-get install -y -qq maven >/dev/null
  sums="https://nodejs.org/dist/latest-v24.x/SHASUMS256.txt"
  node_file=$(curl -fsSL "$sums" | grep "linux-$node_arch.tar.xz" | awk '{print $2}')
  [ -n "$node_file" ] || die "Could not find Node 24 for $node_arch."
  curl -fsSL "https://nodejs.org/dist/latest-v24.x/$node_file" -o "$work/node.tar.xz"
  expected=$(curl -fsSL "$sums" | grep " $node_file\$" | awk '{print $1}')
  echo "$expected  $work/node.tar.xz" | sha256sum -c --status || die "The Node download does not match its checksum."
  mkdir "$work/node" && tar -xJf "$work/node.tar.xz" -C "$work/node" --strip-components=1
  export PATH="$work/node/bin:$PATH"
else
  # Alpine's own Node (the current release it ships), because Node's official builds are not for musl.
  apk add -q nodejs npm
  [ -n "$PRE" ] || apk add -q maven
fi
export IBM_TELEMETRY_DISABLED=true NODE_OPTIONS=--max-old-space-size=768 JAVA_HOME
echo "Java: $("$JAVA_HOME/bin/java" -version 2>&1 | head -1)   Node: $(node -v)"

cd "$SRC"
if [ -n "$PRE" ]; then
  app_build="$PRE/app" mcp_build="$PRE/mcp-server" web_build="$PRE/frontend" admin_build="$PRE/admin-frontend"
else
  mvn -B -q -f backend/pom.xml package -DskipTests
  build_mcp_server "$rust_work"
  rm -rf "$work/app" && "$JAVA_HOME/bin/java" -Djarmode=tools -jar backend/target/platform.jar extract --destination "$work/app"
  for web in frontend admin-frontend; do
    (cd "$web" && npm ci --no-audit --no-fund >/dev/null && npm run build >/dev/null)
  done
  app_build="$work/app" mcp_build="$rust_work/mcp-server" web_build=frontend/dist admin_build=admin-frontend/dist
fi
(cd screen-builder && npm ci --ignore-scripts --no-audit --no-fund >/dev/null)

# ---------------------------------------------------------------- 4. files
say "Putting the files in place"
# A user for each program (docs/database-passwords-design.md, step A): a process can read the environment and the
# files of another one of the same user, and only the main app is to hold what it is given.
system_user() { # system_user name home
  if [ "$FAMILY" = alpine ]; then
    getent group "$1" >/dev/null || addgroup -S "$1"
    id "$1" >/dev/null 2>&1 || adduser -S -D -H -h "$2" -s /sbin/nologin -G "$1" "$1"
  else
    id "$1" >/dev/null 2>&1 || useradd --system --user-group --home-dir "$2" --shell /usr/sbin/nologin "$1"
  fi
}
system_user superengineer "$CODE"
system_user se-mcp /nonexistent
system_user se-browser /var/lib/se-browser
install -d -o superengineer -g superengineer -m 755 "$CODE" "$LOGS"
# Chromium writes here; nobody else needs to.
install -d -o se-browser -g se-browser -m 700 /var/lib/se-browser
# OpenRC's logs, one owner each (systemd keeps its own).
if [ "$FAMILY" = alpine ]; then
  for log in mcp:se-mcp browser:se-browser; do
    touch "$LOGS/${log%:*}.log" && chown "${log#*:}:${log#*:}" "$LOGS/${log%:*}.log"
  done
fi
# The settings of the SSH tools (docs/ssh-tools-design.md). Empty, and the tools are off.
install -d -m 755 /etc/super-engineer
install -d -o root -g superengineer -m 750 /etc/super-engineer/ssh
svc_stop super-engineer-mcp super-engineer-platform

# The database passwords and SETTINGS_KEY, which encrypts the passwords of outside systems kept in the database
# (Secrets.java): made once, kept, readable by root only. The service manager hands them to the main app.
DB_ENV=/etc/super-engineer/db.env
( umask 077; touch "$DB_ENV" )
chown root:root "$DB_ENV" && chmod 600 "$DB_ENV"
for name in DB_PLATFORM_PASSWORD DB_RUNTIME_PASSWORD DB_BUILDER_PASSWORD SETTINGS_KEY; do
  grep -q "^$name=." "$DB_ENV" || printf '%s=%s\n' "$name" "$(openssl rand -hex 24)" >> "$DB_ENV"
done
# shellcheck disable=SC1090
. "$DB_ENV"
# The logins and what they may do; "platform" stops being a superuser here (also on a box installed before).
as_pg psql -q -v ON_ERROR_STOP=1 >/dev/null < "$SRC/box/db-roles.sql" || die "Could not set up the database logins."
# On stdin, not on a command line. The other two logins get theirs from the app when it starts.
printf "alter role platform password '%s';\n" "$DB_PLATFORM_PASSWORD" | as_pg psql -q -v ON_ERROR_STOP=1 >/dev/null \
  || die "Could not set the database password."
write_hba "$PG_HBA_FILE" || die "Could not write the super-engineer block in $PG_HBA_FILE (see above)."
svc_restart "$PG_SERVICE"
for _ in $(seq 30); do pg_isready -q -h 127.0.0.1 -p 5432 && break; sleep 1; done
pg_isready -q -h 127.0.0.1 -p 5432 || die "PostgreSQL does not answer."
rm -rf "$APP/app" "$APP/screen-builder" "$APP/node" /srv/frontend /srv/admin
install -d -m 755 "$APP" /srv
cp -r "$app_build" "$APP/app"
install -m 755 "$mcp_build" "$APP/mcp-server"
# The Java MCP server of an earlier install.
rm -f "$APP/mcp-server.jar"
cp -r "$web_build" /srv/frontend
cp -r "$admin_build" /srv/admin
cp -r screen-builder "$APP/screen-builder"
if [ "$FAMILY" = debian ]; then
  cp -r "$work/node" "$APP/node"
fi
chmod -R a+rX "$APP" /srv/frontend /srv/admin

# Only the screen compiler needs Node at runtime. Maven and the frontend build caches can go.
if [ "$FAMILY" = debian ]; then
  apt-get purge -y -qq maven >/dev/null 2>&1 || true
  apt-get autoremove -y -qq >/dev/null 2>&1 || true
else
  apk del -q maven >/dev/null 2>&1 || true
fi
rm -rf /root/.m2 /root/.npm "$SRC"/frontend/node_modules "$SRC"/admin-frontend/node_modules "$SRC"/screen-builder/node_modules

# ---------------------------------------------------------------- 5. nginx
say "nginx"
# The container's nginx listened on 80 inside it; here it listens on this machine only.
sed 's/listen 80;/listen 127.0.0.1:8400;/' "$SRC/box/nginx.conf" > "$NGINX_CONF"
rm -f /etc/nginx/sites-enabled/default /etc/nginx/http.d/default.conf
ngx_user=$(awk '/^user[ \t]/ {gsub(";", "", $2); print $2; exit}' /etc/nginx/nginx.conf)
ngx_user=${ngx_user:-www-data}
if [ -n "$INSTALL_PASSWORD_HASH" ]; then
  printf 'install:%s\n' "$INSTALL_PASSWORD_HASH" > /etc/nginx/install.htpasswd
  chmod 640 /etc/nginx/install.htpasswd && chgrp "$ngx_user" /etc/nginx/install.htpasswd
  printf 'auth_basic "Super Engineer";\nauth_basic_user_file /etc/nginx/install.htpasswd;\n' > /etc/nginx/install-auth.conf
elif [ ! -f /etc/nginx/install-auth.conf ]; then
  echo 'auth_basic off;' > /etc/nginx/install-auth.conf
fi
# Both the proxy and the MCP service read this file so they switch modes together.
(
  unset MCP_BOX_OAUTH_ISSUER MCP_BOX_OAUTH_KEY_FILE
  unset MCP_OAUTH_ISSUER MCP_OAUTH_RESOURCE MCP_OAUTH_JWKS_URI MCP_OAUTH_OPERATORS
  set -a
  if [ -f /etc/super-engineer/mcp-oauth.env ]; then . /etc/super-engineer/mcp-oauth.env; fi
  if [ -n "${MCP_BOX_OAUTH_ISSUER:-}" ]; then
    bash "$SRC/box/mcp-oauth-key.sh" "$MCP_BOX_OAUTH_KEY_FILE" superengineer
  fi
  bash "$SRC/box/mcp-nginx.sh"
) > /etc/nginx/mcp-auth.conf
nginx -t 2>&1 | tail -1
svc_enable nginx
svc_restart nginx

# ---------------------------------------------------------------- 5b. block repeated wrong install passwords
# A failure here does not stop the install: the password still guards the admin app.
say "fail2ban (blocks an address after repeated wrong install passwords)"
install_fail2ban() {
  if [ "$FAMILY" = alpine ]; then apk add -q fail2ban iptables
  else apt-get install -y -qq fail2ban nftables >/dev/null; fi || return 1
  install -m 644 "$SRC/box/fail2ban/filter.conf" /etc/fail2ban/filter.d/super-engineer-password.conf || return 1
  install -m 644 "$SRC/box/fail2ban/jail.conf" /etc/fail2ban/jail.d/super-engineer.conf || return 1
  # The jail needs the file to be there.
  install -d /var/log/nginx && touch /var/log/nginx/error.log || return 1
  # Alpine's service will not start without a system logger, which a small image may not have. Alpine also switches on
  # an SSH jail of its own, and one jail without its log file stops all of them.
  if [ "$FAMILY" = alpine ]; then
    apk add -q busybox-openrc >/dev/null 2>&1 || true
    touch /var/log/messages
    rc-update add syslog boot >/dev/null 2>&1 || true
    rc-service syslog start >/dev/null 2>&1 || true
  fi
  svc_enable fail2ban
  svc_restart fail2ban || return 1
  for _ in $(seq 10); do
    fail2ban-client status se-password >/dev/null 2>&1 && return 0
    sleep 1
  done
  return 1
}
install_fail2ban || echo "WARNING: fail2ban is not running. Wrong install passwords are not limited: fail2ban-client -d" >&2

# ---------------------------------------------------------------- 6. the two apps
say "Services"
install -d -m 755 /etc/super-engineer
if [ "$FAMILY" = debian ]; then
  cat > /etc/systemd/system/super-engineer-platform.service <<E
[Unit]
Description=Super Engineer platform (Java)
After=postgresql.service network.target
Requires=postgresql.service

[Service]
User=superengineer
WorkingDirectory=$CODE
Environment="JAVA_OPTS=-XX:+UseSerialGC -Xmx512m"
Environment="PATH=$APP/node/bin:/usr/local/bin:/usr/bin:/bin"
EnvironmentFile=-/etc/super-engineer/platform.env
EnvironmentFile=/etc/super-engineer/db.env
EnvironmentFile=-/etc/super-engineer/mcp-oauth.env
ExecStart=$JAVA_HOME/bin/java \$JAVA_OPTS -jar $APP/app/platform.jar
Restart=on-failure
RestartSec=5
TimeoutStopSec=30
NoNewPrivileges=true
PrivateTmp=true
ProtectHome=true

[Install]
WantedBy=multi-user.target
E
  cat > /etc/systemd/system/super-engineer-mcp.service <<E
[Unit]
Description=Super Engineer MCP server (Rust)
After=super-engineer-platform.service
Wants=super-engineer-platform.service

[Service]
User=se-mcp
WorkingDirectory=$CODE
Environment="FRONTEND_URL=http://127.0.0.1:8400/"
EnvironmentFile=-/etc/super-engineer/mcp.env
EnvironmentFile=-/etc/super-engineer/mcp-oauth.env
ExecStart=$APP/mcp-server
Restart=on-failure
RestartSec=5
NoNewPrivileges=true
PrivateTmp=true
ProtectHome=true

[Install]
WantedBy=multi-user.target
E
  systemctl daemon-reload
else
  # OpenRC. Settings that an administrator may change are in /etc/conf.d/<service>, kept if they already exist.
  [ -f /etc/conf.d/super-engineer-platform ] || echo 'JAVA_OPTS="-XX:+UseSerialGC -Xmx512m"' > /etc/conf.d/super-engineer-platform
  cat > /etc/init.d/super-engineer-platform <<E
#!/sbin/openrc-run
description="Super Engineer platform (Java)"
command="$JAVA_HOME/bin/java"
command_user="superengineer:superengineer"
directory="$CODE"
supervisor="supervise-daemon"
respawn_delay=5
output_log="$LOGS/platform.log"
error_log="$LOGS/platform.log"
depend() { need net $PG_SERVICE; }
start_pre() {
  set -a
  . /etc/super-engineer/db.env
  if [ -f /etc/super-engineer/mcp-oauth.env ]; then . /etc/super-engineer/mcp-oauth.env; fi
  set +a
  command_args="\${JAVA_OPTS} -jar $APP/app/platform.jar"
}
E
  cat > /etc/init.d/super-engineer-mcp <<E
#!/sbin/openrc-run
description="Super Engineer MCP server (Rust)"
export FRONTEND_URL="http://127.0.0.1:8400/"
command="$APP/mcp-server"
command_user="se-mcp:se-mcp"
directory="$CODE"
supervisor="supervise-daemon"
respawn_delay=5
output_log="$LOGS/mcp.log"
error_log="$LOGS/mcp.log"
depend() { need net; use super-engineer-platform; }
start_pre() {
  set -a
  if [ -f /etc/super-engineer/mcp-oauth.env ]; then . /etc/super-engineer/mcp-oauth.env; fi
  set +a
}
E
  chmod 755 /etc/init.d/super-engineer-platform /etc/init.d/super-engineer-mcp
fi
svc_enable super-engineer-platform super-engineer-mcp
svc_restart super-engineer-platform super-engineer-mcp

# ---------------------------------------------------------------- 6b. the browser add-on, unless skipped
# The runner is one more service on 127.0.0.1:8090. A skipped run keeps any previously installed runner.
if [ "$WITH_BROWSER" = yes ]; then
  say "Installing the browser add-on (Chromium, Node, the screen runner)"
  . /etc/os-release
  if [ "$FAMILY" = alpine ]; then
    apk add -q chromium font-liberation
    BROWSER_BIN=/usr/bin/chromium
    NODE_BIN=$(command -v node)
  elif [ "${ID:-}" = ubuntu ]; then
    # The Ubuntu package "chromium" is a snap stub, which does not run as a service: use the browser Playwright
    # downloads, with its libraries, into a folder the runner's user can read.
    apt-get install -y -qq fonts-liberation >/dev/null
    BROWSER_BIN=""
  else
    apt-get install -y -qq chromium fonts-liberation >/dev/null
    BROWSER_BIN=/usr/bin/chromium
  fi
  # The downloaded build copy of Node is removed on exit. The runner needs the installed copy.
  if [ "$FAMILY" = debian ]; then NODE_BIN="$APP/node/bin/node"; fi
  svc_stop super-engineer-browser
  rm -rf "$APP/screen-runner" && install -d -m 755 "$APP/screen-runner"
  cp "$SRC/screen-runner/package.json" "$SRC/screen-runner/package-lock.json" "$SRC/screen-runner/.npmrc" \
     "$SRC/screen-runner/runner.mjs" "$APP/screen-runner/"
  ( cd "$APP/screen-runner" && npm ci --omit=dev --no-audit --no-fund >/dev/null )
  if [ -z "$BROWSER_BIN" ]; then
    BROWSER_BIN=$(cd "$APP/screen-runner" && export PLAYWRIGHT_BROWSERS_PATH="$APP/screen-runner/browsers" && \
        "$NODE_BIN" node_modules/playwright-core/cli.js install --with-deps chromium >/dev/null && \
        "$NODE_BIN" --input-type=module -e 'import { chromium } from "playwright-core"; console.log(chromium.executablePath());')
    [ -x "$BROWSER_BIN" ] || die "Playwright did not install Chromium at $BROWSER_BIN."
  fi
  chmod -R a+rX "$APP/screen-runner"
  install -d -m 755 /etc/super-engineer
  touch /etc/super-engineer/platform.env
  grep -q '^BROWSER_URL=' /etc/super-engineer/platform.env \
    || echo 'BROWSER_URL=http://127.0.0.1:8090' >> /etc/super-engineer/platform.env
  if [ "$FAMILY" = debian ]; then
    cat > /etc/systemd/system/super-engineer-browser.service <<E
[Unit]
Description=Super Engineer browser add-on (screen runner)
After=super-engineer-platform.service nginx.service

[Service]
User=se-browser
WorkingDirectory=$APP/screen-runner
Environment=RUNNER_SITE=http://127.0.0.1:8400
Environment=CHROMIUM_PATH=$BROWSER_BIN
Environment=PLAYWRIGHT_BROWSERS_PATH=$APP/screen-runner/browsers
Environment=HOME=/var/lib/se-browser
ExecStart=$NODE_BIN $APP/screen-runner/runner.mjs
Restart=on-failure
RestartSec=5
NoNewPrivileges=true
PrivateTmp=true
ProtectHome=true

[Install]
WantedBy=multi-user.target
E
    systemctl daemon-reload
  else
    cat > /etc/init.d/super-engineer-browser <<E
#!/sbin/openrc-run
description="Super Engineer browser add-on (screen runner)"
export RUNNER_SITE="http://127.0.0.1:8400"
export CHROMIUM_PATH="$BROWSER_BIN"
export HOME=/var/lib/se-browser
command="$NODE_BIN"
command_args="$APP/screen-runner/runner.mjs"
command_user="se-browser:se-browser"
directory="$APP/screen-runner"
supervisor="supervise-daemon"
respawn_delay=5
output_log="$LOGS/browser.log"
error_log="$LOGS/browser.log"
depend() { need net; use super-engineer-platform; }
E
    chmod 755 /etc/init.d/super-engineer-browser
    # OpenRC's platform service does not read platform.env: give it the address through its conf.d file.
    grep -q '^export BROWSER_URL' /etc/conf.d/super-engineer-platform \
      || echo 'export BROWSER_URL="http://127.0.0.1:8090"' >> /etc/conf.d/super-engineer-platform
  fi
  svc_enable super-engineer-browser
  svc_restart super-engineer-platform super-engineer-browser
else
  # The runner of an earlier install is kept; it must not stay the main app's user.
  old=/etc/systemd/system/super-engineer-browser.service
  [ "$FAMILY" = alpine ] && old=/etc/init.d/super-engineer-browser
  if [ -f "$old" ]; then
    sed -i -e 's/^User=superengineer$/User=se-browser/' -e 's/"superengineer:superengineer"/"se-browser:se-browser"/' \
      -e 's#HOME=/tmp$#HOME=/var/lib/se-browser#' "$old"
    [ "$FAMILY" = debian ] && systemctl daemon-reload
    svc_restart super-engineer-browser
  fi
fi

# ---------------------------------------------------------------- 7. Caddy, only when there is a public address
# Settings are kept in /etc/super-engineer/caddy.env so that a later run, with no address given, keeps them.
CADDY_ENV=/etc/super-engineer/caddy.env
if [ -z "$SITE_ADDRESS" ] && [ -f "$CADDY_ENV" ]; then
  # shellcheck disable=SC1090
  . "$CADDY_ENV"
fi
if [ -n "$SITE_ADDRESS" ]; then
  say "Caddy (HTTPS for /mcp, the admin app and the main app)"
  printf 'SITE_ADDRESS=%s\nTLS_MODE=%s\n' "$SITE_ADDRESS" "$TLS_MODE" > "$CADDY_ENV"
  if [ "$FAMILY" = debian ]; then
    if ! command -v caddy >/dev/null; then
      curl -fsSL https://dl.cloudsmith.io/public/caddy/stable/gpg.key | gpg --dearmor --yes -o /usr/share/keyrings/caddy-stable-archive-keyring.gpg
      curl -fsSL https://dl.cloudsmith.io/public/caddy/stable/debian.deb.txt > /etc/apt/sources.list.d/caddy-stable.list
      apt-get update -qq && apt-get install -y -qq caddy >/dev/null
    fi
  else
    command -v caddy >/dev/null || apk add -q caddy || die "The caddy package is not available on this Alpine release."
  fi
  caddy_bin=$(command -v caddy)

  # A finished Caddyfile, with no environment variables and no import, so that nothing depends on how a service
  # manager passes settings. (caddy/Caddyfile with its variables is the template; the same file serves the Docker-based
  # development set-up.)
  install -d /etc/caddy
  rm -f /etc/caddy/tls-*.caddy
  awk -v tlsfile="$SRC/caddy/tls-$TLS_MODE.caddy" '
    /import tls-/ { while ((getline line < tlsfile) > 0) if (line !~ /^#/) print "\t" line; next }
    { print }' "$SRC/caddy/Caddyfile" \
    | sed -e 's|{\$SITE_ADDRESS}|'"$SITE_ADDRESS"'|g' -e 's|{\$UPSTREAM:box:80}|127.0.0.1:8400|g' > /etc/caddy/Caddyfile
  if grep -q '{\$' /etc/caddy/Caddyfile; then
    die "The Caddyfile still has an unfilled variable: $(grep -n '{\$' /etc/caddy/Caddyfile | head -2)"
  fi
  "$caddy_bin" validate --config /etc/caddy/Caddyfile >/tmp/caddy-validate.log 2>&1 \
    || { cat /tmp/caddy-validate.log; die "The generated /etc/caddy/Caddyfile is not valid."; }

  if [ "$FAMILY" = debian ]; then
    rm -f /etc/systemd/system/caddy.service.d/super-engineer.conf
    systemctl daemon-reload
    svc_enable caddy
    svc_restart caddy
  else
    getent group caddy >/dev/null || addgroup -S caddy
    id caddy >/dev/null 2>&1 || adduser -S -D -H -h /var/lib/caddy -s /sbin/nologin -G caddy caddy
    install -d -o caddy -g caddy -m 755 /var/lib/caddy
    # Ports 80 and 443 need either this permission or root. Run as the unprivileged user only if the permission
    # really took; otherwise run as root, which works everywhere.
    setcap cap_net_bind_service=+ep "$caddy_bin" 2>/dev/null || true
    if getcap "$caddy_bin" 2>/dev/null | grep -q cap_net_bind_service; then
      caddy_user="caddy:caddy"
    else
      caddy_user="root:root"; echo "Note: Caddy will run as root (setcap did not take effect)."
    fi
    # The package's own service is not used.
    rc-service caddy stop >/dev/null 2>&1 || true
    rc-update del caddy default >/dev/null 2>&1 || true
    # A small start script of its own, so that the log and the environment do not depend on OpenRC's handling of
    # them (a log file that the unprivileged user cannot create made the service fail without a trace).
    caddy_run=/usr/local/bin/super-engineer-caddy-run
    cat > "$caddy_run" <<RUNEOF
#!/bin/sh
export HOME=/var/lib/caddy
exec $caddy_bin run --config /etc/caddy/Caddyfile >>$LOGS/caddy.log 2>&1
RUNEOF
    chmod 755 "$caddy_run"
    touch "$LOGS/caddy.log"
    chown "${caddy_user%%:*}:${caddy_user##*:}" "$LOGS/caddy.log"
    cat > /etc/init.d/super-engineer-caddy <<INITEOF
#!/sbin/openrc-run
description="Caddy: HTTPS in front of the box"
command="$caddy_run"
command_user="$caddy_user"
supervisor="supervise-daemon"
respawn_delay=5
depend() { use net; }
INITEOF
    chmod 755 /etc/init.d/super-engineer-caddy
    rm -f /etc/conf.d/super-engineer-caddy
    svc_enable super-engineer-caddy
    # What OpenRC says is kept, and shown if the front does not come up.
    { rc-service super-engineer-caddy restart || rc-service super-engineer-caddy start; } >/tmp/caddy-start.log 2>&1 || true
    for _ in $(seq 10); do
      (exec 3<>/dev/tcp/127.0.0.1/443) 2>/dev/null && break
      sleep 1
    done
  fi
fi

# ---------------------------------------------------------------- 8. wait until the box answers
say "Waiting for the box to start"
UP=no
for _ in $(seq 90); do
  if curl -fs http://127.0.0.1:8400/api/health 2>/dev/null | grep -q '"engine":"UP"'; then UP=yes; break; fi
  sleep 3
done
if [ "$UP" != yes ]; then
  if [ "$FAMILY" = debian ]; then journalctl -u super-engineer-platform -n 30 --no-pager || true
  else tail -n 30 "$LOGS/platform.log" 2>/dev/null || true; fi
  die "The box did not come up within 4.5 minutes. Look at the platform log (journalctl -u super-engineer-platform, or $LOGS/platform.log)."
fi
echo "The box is up."

# ---------------------------------------------------------------- 9. check the public front really answers
if [ -n "$SITE_ADDRESS" ]; then
  say "Checking the public HTTPS front"
  code=000
  for _ in $(seq 20); do
    # -k: only to see that something answers on this machine; 401 is expected without credentials.
    code=$(curl -sk --max-time 8 -o /dev/null -w '%{http_code}' --resolve "$SITE_ADDRESS:443:127.0.0.1" "https://$SITE_ADDRESS/mcp" || true)
    [ "$code" = 401 ] && break
    sleep 3
  done
  if [ "$code" = 401 ]; then
    echo "Public /mcp answers on port 443 (401 without credentials)."
    # Only to be seen, not a condition: the admin app must ask for the install password through Caddy too (401), the
    # main app must answer (200) and /git/ must not (404 from Caddy).
    for path in /admin/ / /git/app.git/; do
      echo "  https://$SITE_ADDRESS$path -> $(curl -sk --max-time 8 -o /dev/null -w '%{http_code}' --resolve "$SITE_ADDRESS:443:127.0.0.1" "https://$SITE_ADDRESS$path" || true)"
    done
    echo "  (expected: 401 for /admin/ with an install password set, 200 for /, 404 for /git/app.git/)"
  else
    echo >&2
    echo "WARNING: the box works, but the public HTTPS front does not answer on port 443 (got: $code)." >&2
    echo "Caddy's log:" >&2
    if [ "$FAMILY" = debian ]; then
      journalctl -u caddy -n 25 --no-pager >&2 || true
    else
      echo "--- rc-service output:" >&2; cat /tmp/caddy-start.log >&2 2>/dev/null || true
      echo "--- status:" >&2; rc-service super-engineer-caddy status >&2 || true
      echo "--- $LOGS/caddy.log:" >&2; tail -n 25 "$LOGS/caddy.log" >&2 2>/dev/null || echo "(no log file)" >&2
      echo "--- the start script and the init script:" >&2
      cat /usr/local/bin/super-engineer-caddy-run /etc/init.d/super-engineer-caddy >&2 2>/dev/null || true
      echo "--- listening ports:" >&2; netstat -ltn >&2 2>/dev/null || true
    fi
    echo "The rest of the install carries on. Fix Caddy and run the installer again, or ask for help with the lines above." >&2
  fi
fi
