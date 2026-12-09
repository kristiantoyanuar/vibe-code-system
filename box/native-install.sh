#!/usr/bin/env bash
# Installs the box on the machine itself, with no Docker: PostgreSQL 17, the two Java apps and nginx as systemd
# services, and Caddy in front of /mcp when there is a public address. Run by install.sh --native as root, on
# Ubuntu or Debian (docs/installer-native.md). Safe to run again: it rebuilds and restarts.
#
# Input (environment): SRC (this repository), SITE_ADDRESS and TLS_MODE (empty: not public),
# INSTALL_PASSWORD_HASH (empty: keep the current password settings, or none on a first install).
set -euo pipefail
umask 022

SRC="${SRC:?SRC is the repository directory}"
SITE_ADDRESS="${SITE_ADDRESS:-}"
TLS_MODE="${TLS_MODE:-domain}"
INSTALL_PASSWORD_HASH="${INSTALL_PASSWORD_HASH:-}"
APP=/opt/platform
CODE=/var/lib/code
export DEBIAN_FRONTEND=noninteractive

say() { printf '\n--> %s\n' "$*"; }
die() { printf '\nERROR: %s\n' "$*" >&2; exit 1; }

[ "$(id -u)" = 0 ] || die "Run as root (sudo)."
command -v apt-get >/dev/null || die "This needs apt: Ubuntu or Debian."
[ -d /run/systemd/system ] || die "This needs systemd as the init system."
arch=$(dpkg --print-architecture)
case "$arch" in amd64) node_arch=x64 ;; arm64) node_arch=arm64 ;; *) die "Unsupported CPU: $arch" ;; esac

# ---------------------------------------------------------------- 1. packages
# A new machine often runs its own automatic update in its first minutes and holds the apt lock. Wait for it, up to
# 10 minutes, rather than fail; and tell every later apt call to wait too.
printf 'DPkg::Lock::Timeout "600";\n' > /etc/apt/apt.conf.d/99super-engineer-wait
waited=0
while fuser /var/lib/dpkg/lock-frontend /var/lib/dpkg/lock /var/lib/apt/lists/lock >/dev/null 2>&1 \
      || pgrep -x 'apt|apt-get|dpkg|unattended-upgr' >/dev/null; do
  [ "$waited" -eq 0 ] && echo "Another package update is running on this machine; waiting for it to finish..."
  waited=$((waited + 5)); [ "$waited" -le 600 ] || die "The package manager is still busy after 10 minutes."
  sleep 5
done
say "Installing packages (nginx, git, Java 21)"
apt-get update -qq
apt-get install -y -qq ca-certificates curl gnupg git nginx openssl xz-utils lsb-release postgresql-common >/dev/null
apt-get install -y -qq openjdk-21-jdk-headless >/dev/null \
  || die "openjdk-21-jdk-headless is not available on this system. Ubuntu 22.04, 24.04 or Debian 13 have it."
# The JDK, not only the JRE: the box compiles service code while it runs.
JAVA_HOME=$(dirname "$(dirname "$(readlink -f "$(ls /usr/lib/jvm/java-21-openjdk-*/bin/javac | head -1)")")")
[ -x "$JAVA_HOME/bin/javac" ] || die "No Java 21 compiler found."

# ---------------------------------------------------------------- 2. PostgreSQL 17
say "PostgreSQL 17"
if ! ls /usr/lib/postgresql/17/bin/postgres >/dev/null 2>&1; then
  /usr/share/postgresql-common/pgdg/apt.postgresql.org.sh -y >/dev/null
  apt-get install -y -qq postgresql-17 >/dev/null
fi
PGCONF=/etc/postgresql/17/main
[ -d "$PGCONF" ] || die "PostgreSQL 17 has no cluster 'main' ($PGCONF)."
# Small, for a small machine. Listens on this machine only.
cat > "$PGCONF/conf.d/super-engineer.conf" <<'E'
listen_addresses = '127.0.0.1'
shared_buffers = 64MB
max_connections = 60
work_mem = 4MB
maintenance_work_mem = 32MB
E
# The apps log in over 127.0.0.1 without a password, as in the container. Anyone who can log in to this machine can
# therefore use the database: this is for a machine that holds only the box.
if ! grep -q '^# super-engineer' "$PGCONF/pg_hba.conf"; then
  { printf '# super-engineer\nhost platform platform 127.0.0.1/32 trust\nhost platform app_runtime 127.0.0.1/32 trust\n'
    cat "$PGCONF/pg_hba.conf"; } > /tmp/pg_hba.new
  cat /tmp/pg_hba.new > "$PGCONF/pg_hba.conf"; rm /tmp/pg_hba.new
fi
systemctl enable postgresql >/dev/null 2>&1 || true
systemctl restart postgresql
for _ in $(seq 30); do pg_isready -q -h 127.0.0.1 -p 5432 && break; sleep 1; done
pg_isready -q -h 127.0.0.1 -p 5432 || die "PostgreSQL does not answer."
as_pg() { runuser -u postgres -- "$@"; }
as_pg psql -tAc "select 1 from pg_roles where rolname='platform'" | grep -q 1 || as_pg createuser --superuser platform
as_pg psql -tAc "select 1 from pg_database where datname='platform'" | grep -q 1 || as_pg createdb -O platform platform

# ---------------------------------------------------------------- 3. build
say "Building (Maven, Node 24; removed again afterwards). This takes several minutes."
apt-get install -y -qq maven >/dev/null
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
sums="https://nodejs.org/dist/latest-v24.x/SHASUMS256.txt"
node_file=$(curl -fsSL "$sums" | grep "linux-$node_arch.tar.xz" | awk '{print $2}')
[ -n "$node_file" ] || die "Could not find Node 24 for $node_arch."
curl -fsSL "https://nodejs.org/dist/latest-v24.x/$node_file" -o "$work/node.tar.xz"
expected=$(curl -fsSL "$sums" | grep " $node_file\$" | awk '{print $1}')
echo "$expected  $work/node.tar.xz" | sha256sum -c --status || die "The Node download does not match its checksum."
mkdir "$work/node" && tar -xJf "$work/node.tar.xz" -C "$work/node" --strip-components=1
export PATH="$work/node/bin:$PATH" IBM_TELEMETRY_DISABLED=true NODE_OPTIONS=--max-old-space-size=768 JAVA_HOME

cd "$SRC"
JAVA_HOME="$JAVA_HOME" mvn -B -q -f backend/pom.xml package -DskipTests
JAVA_HOME="$JAVA_HOME" mvn -B -q -f mcp-server/pom.xml package -DskipTests
rm -rf "$work/app" && "$JAVA_HOME/bin/java" -Djarmode=tools -jar backend/target/platform.jar extract --destination "$work/app"
for web in frontend admin-frontend; do
  (cd "$web" && npm ci --no-audit --no-fund >/dev/null && npm run build >/dev/null)
done

# ---------------------------------------------------------------- 4. files
say "Putting the files in place"
id superengineer >/dev/null 2>&1 || useradd --system --home-dir "$CODE" --shell /usr/sbin/nologin superengineer
install -d -o superengineer -g superengineer -m 755 "$CODE"
systemctl stop super-engineer-mcp super-engineer-platform 2>/dev/null || true
rm -rf "$APP/app" /srv/frontend /srv/admin
install -d -m 755 "$APP" /srv
cp -r "$work/app" "$APP/app"
cp mcp-server/target/mcp-server.jar "$APP/mcp-server.jar"
cp -r frontend/dist /srv/frontend
cp -r admin-frontend/dist /srv/admin
chmod -R a+rX "$APP" /srv/frontend /srv/admin

# Build tools are not needed to run the box; they take disk, and Maven's cache is large.
apt-get purge -y -qq maven >/dev/null 2>&1 || true
apt-get autoremove -y -qq >/dev/null 2>&1 || true
rm -rf /root/.m2 "$SRC"/frontend/node_modules "$SRC"/admin-frontend/node_modules

# ---------------------------------------------------------------- 5. nginx
say "nginx"
# The container's nginx listens on 80 inside it; here it listens on this machine only.
sed 's/listen 80;/listen 127.0.0.1:8400;/' "$SRC/box/nginx.conf" > /etc/nginx/conf.d/super-engineer.conf
rm -f /etc/nginx/sites-enabled/default
if [ -n "$INSTALL_PASSWORD_HASH" ]; then
  printf 'install:%s\n' "$INSTALL_PASSWORD_HASH" > /etc/nginx/install.htpasswd
  chmod 640 /etc/nginx/install.htpasswd && chgrp www-data /etc/nginx/install.htpasswd
  printf 'auth_basic "Super Engineer";\nauth_basic_user_file /etc/nginx/install.htpasswd;\n' > /etc/nginx/install-auth.conf
elif [ ! -f /etc/nginx/install-auth.conf ]; then
  echo 'auth_basic off;' > /etc/nginx/install-auth.conf
fi
nginx -t 2>&1 | tail -1
systemctl enable nginx >/dev/null 2>&1
systemctl restart nginx

# ---------------------------------------------------------------- 6. the two Java apps
say "Services"
cat > /etc/systemd/system/super-engineer-platform.service <<E
[Unit]
Description=Super Engineer platform (Java)
After=postgresql.service network.target
Requires=postgresql.service

[Service]
User=superengineer
WorkingDirectory=$CODE
Environment="JAVA_OPTS=-XX:+UseSerialGC -Xmx512m"
EnvironmentFile=-/etc/super-engineer/platform.env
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
Description=Super Engineer MCP server (Java)
After=super-engineer-platform.service
Wants=super-engineer-platform.service

[Service]
User=superengineer
WorkingDirectory=$CODE
Environment="JAVA_OPTS=-XX:+UseSerialGC -Xmx128m"
EnvironmentFile=-/etc/super-engineer/mcp.env
ExecStart=$JAVA_HOME/bin/java \$JAVA_OPTS -jar $APP/mcp-server.jar
Restart=on-failure
RestartSec=5
NoNewPrivileges=true
PrivateTmp=true
ProtectHome=true

[Install]
WantedBy=multi-user.target
E
install -d -m 755 /etc/super-engineer
systemctl daemon-reload
systemctl enable super-engineer-platform super-engineer-mcp >/dev/null 2>&1
systemctl restart super-engineer-platform super-engineer-mcp

# ---------------------------------------------------------------- 7. Caddy, only for a public /mcp
if [ -n "$SITE_ADDRESS" ] || [ -f /etc/systemd/system/caddy.service.d/super-engineer.conf ]; then
  say "Caddy (HTTPS for /mcp)"
  if ! command -v caddy >/dev/null; then
    curl -fsSL https://dl.cloudsmith.io/public/caddy/stable/gpg.key | gpg --dearmor --yes -o /usr/share/keyrings/caddy-stable-archive-keyring.gpg
    curl -fsSL https://dl.cloudsmith.io/public/caddy/stable/debian.deb.txt > /etc/apt/sources.list.d/caddy-stable.list
    apt-get update -qq && apt-get install -y -qq caddy >/dev/null
  fi
  cp "$SRC"/caddy/* /etc/caddy/
  if [ -n "$SITE_ADDRESS" ]; then
    install -d /etc/systemd/system/caddy.service.d
    cat > /etc/systemd/system/caddy.service.d/super-engineer.conf <<E
[Service]
Environment=SITE_ADDRESS=$SITE_ADDRESS
Environment=TLS_MODE=$TLS_MODE
Environment=UPSTREAM=127.0.0.1:8400
E
  fi
  systemctl daemon-reload
  systemctl enable caddy >/dev/null 2>&1
  systemctl restart caddy
fi

# ---------------------------------------------------------------- 8. wait until it answers
say "Waiting for the box to start"
for _ in $(seq 90); do
  curl -fs http://127.0.0.1:8400/api/health 2>/dev/null | grep -q '"engine":"UP"' && { echo "The box is up."; exit 0; }
  sleep 3
done
journalctl -u super-engineer-platform -n 30 --no-pager || true
die "The box did not come up within 4 minutes. See: journalctl -u super-engineer-platform"
