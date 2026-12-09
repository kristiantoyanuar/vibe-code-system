#!/usr/bin/env bash
# Installs Super Engineer MCP. By default on the machine itself, with no Docker, on Ubuntu or Debian, as root:
#
#   curl -fsSL https://raw.githubusercontent.com/kristiantoyanuar/vibe-code-system/main/install.sh | sudo bash
#
# With Docker instead (any host that runs Docker Compose), add --docker:
#   curl -fsSL https://raw.githubusercontent.com/kristiantoyanuar/vibe-code-system/main/install.sh | bash -s -- --docker
# See docs/installer.md.
#
# It asks for: where the box is reached from outside (a domain or a public IP, or nothing), the install password
# and the first ADMIN user. Everything can also be given as environment variables, to run without a terminal:
#   SITE_ADDRESS INSTALL_PASSWORD ADMIN_USER ADMIN_PASSWORD   (SITE_ADDRESS=none: no public access)
# Other settings: INSTALL_DIR (default ~/vibe-code-system), REPO, BRANCH, BOX_URL (where this script reaches the box).

set -euo pipefail
umask 077

REPO="${REPO:-https://github.com/kristiantoyanuar/vibe-code-system.git}"
BRANCH="${BRANCH:-main}"
DIR="${INSTALL_DIR:-$HOME/vibe-code-system}"
BOX_URL="${BOX_URL:-http://127.0.0.1:8400}"
MODE="${MODE:-native}"
for arg in "$@"; do
  case "$arg" in
    --native) MODE=native ;;
    --docker) MODE=docker ;;
    *) echo "Unknown option: $arg (use --native or --docker)" >&2; exit 1 ;;
  esac
done
NATIVE_MARK=/etc/super-engineer/installed

say() { printf '\n==> %s\n' "$*"; }
die() { printf '\nERROR: %s\n' "$*" >&2; exit 1; }

# The script usually comes in on stdin (curl | bash), so questions are read from the terminal.
have_tty() { [ -t 1 ] && (: </dev/tty) 2>/dev/null; }

ask() { # ask VARIABLE "question" [default]: keeps a value already in the environment
  local var="$1" question="$2" default="${3:-}" answer
  [ -n "${!var:-}" ] && return 0
  have_tty || die "$var is needed, and there is no terminal to ask on. Set $var in the environment."
  read -r -p "$question${default:+ [$default]}: " answer </dev/tty
  printf -v "$var" '%s' "${answer:-$default}"
}

ask_secret() { # ask_secret VARIABLE "question" minimum: Enter alone makes a random one
  local var="$1" question="$2" min="$3" first second
  [ -n "${!var:-}" ] && return 0
  have_tty || die "$var is needed, and there is no terminal to ask on. Set $var in the environment."
  while true; do
    read -r -s -p "$question (at least $min characters, Enter for a random one): " first </dev/tty; echo
    if [ -z "$first" ]; then
      printf -v "$var" '%s' "$(openssl rand -base64 48 | tr -dc 'A-Za-z0-9' | cut -c1-24)"
      GENERATED="$GENERATED $var"
      return 0
    fi
    [ "${#first}" -ge "$min" ] || { echo "Too short."; continue; }
    read -r -s -p "Again: " second </dev/tty; echo
    [ "$first" = "$second" ] && { printf -v "$var" '%s' "$first"; return 0; }
    echo "They differ."
  done
}

json() { sed 's/\\/\\\\/g; s/"/\\"/g'; }

GENERATED=""

# ---------------------------------------------------------------- 1. what this machine has
say "Checking this machine"
for tool in git curl openssl; do
  command -v "$tool" >/dev/null || die "$tool is not installed."
done
if [ "$MODE" = native ]; then
  [ "$(id -u)" = 0 ] || die "Needs root. Run it as root without sudo (curl ... | bash), or with sudo (curl ... | sudo bash)."
  command -v apt-get >/dev/null || die "The no-Docker install needs apt (Ubuntu or Debian). On this system use Docker instead: install Docker with Compose, then run: curl -fsSL https://raw.githubusercontent.com/kristiantoyanuar/vibe-code-system/main/install.sh | bash -s -- --docker"
  [ -d /run/systemd/system ] || die "The no-Docker install needs systemd. Use Docker instead: curl -fsSL https://raw.githubusercontent.com/kristiantoyanuar/vibe-code-system/main/install.sh | bash -s -- --docker"
  memory=$(awk '/MemTotal/ {print $2 * 1024}' /proc/meminfo)
  [ "$memory" -ge 1400000000 ] || echo "Warning: less than 1.5 GB of memory. The build may not fit; add swap or build elsewhere."
else
  command -v docker >/dev/null || die "Docker is not installed. See https://docs.docker.com/engine/install/ "
  docker compose version >/dev/null 2>&1 || die "The Docker Compose plugin is missing (docker compose version fails)."
  docker info >/dev/null 2>&1 || die "Docker does not answer. Is it running, and may this user use it (docker group, or run with sudo)?"
  memory=$(docker info --format '{{.MemTotal}}' 2>/dev/null || echo 0)
  [ "$memory" -ge 1900000000 ] || echo "Warning: Docker sees less than 2 GB of memory. The build and the box may not fit."
fi

# ---------------------------------------------------------------- 2. the questions
say "Settings"
if { [ "$MODE" = docker ] && [ -f "$DIR/.env" ]; } || { [ "$MODE" = native ] && [ -f "$NATIVE_MARK" ]; }; then
  echo "An earlier install is here: keeping its settings. (To start again, see docs/installer.md.)"
  KEEP_ENV=yes
else
  KEEP_ENV=no
  echo "Where is the box reached from outside? Only /mcp is public, over HTTPS. Give a domain name whose DNS already"
  echo "points here, or this machine's public IP address. Enter alone: not public (reached through ssh -L only)."
  ask SITE_ADDRESS "Domain or public IP"
  case "${SITE_ADDRESS:-none}" in
    none) SITE_ADDRESS="" ;;
  esac
  ask_secret INSTALL_PASSWORD "Install password (guards /mcp, the admin app and the platform API)" 12
  ask ADMIN_USER "First application user, with the ADMIN role" "admin"
  [[ "$ADMIN_USER" =~ ^[a-z][a-z0-9._-]{1,49}$ ]] || die "The user name is 2 to 50 lower case letters, digits, dots, hyphens, underscores, starting with a letter."
  ask_secret ADMIN_PASSWORD "Password for $ADMIN_USER" 10
  [ "${#ADMIN_PASSWORD}" -le 200 ] || die "The password is at most 200 characters."
  for secret in INSTALL_PASSWORD ADMIN_PASSWORD; do
    [[ "${!secret}" != *[[:cntrl:]]* ]] || die "$secret has a control character."
  done
fi

TLS_MODE=domain
if [ -n "${SITE_ADDRESS:-}" ]; then
  [[ "$SITE_ADDRESS" =~ ^[0-9]{1,3}(\.[0-9]{1,3}){3}$ ]] && TLS_MODE=ip
  [[ "$SITE_ADDRESS" =~ ^[A-Za-z0-9.-]+$ ]] || die "'$SITE_ADDRESS' is neither a domain name nor an IPv4 address."
  if [ "$KEEP_ENV" = no ]; then
    for port in 80 443; do
      if (exec 3<>"/dev/tcp/127.0.0.1/$port") 2>/dev/null; then
        die "Port $port is already in use here. The public HTTPS front needs ports 80 and 443."
      fi
    done
  fi
fi

# ---------------------------------------------------------------- 3. the code
say "Getting the code ($BRANCH)"
if [ -d "$DIR/.git" ]; then
  git -C "$DIR" fetch -q origin "$BRANCH"
  git -C "$DIR" checkout -q "$BRANCH"
  git -C "$DIR" pull -q --ff-only origin "$BRANCH" || die "$DIR has changes of its own that block an update. Look at: git -C $DIR status"
else
  git clone -q --branch "$BRANCH" "$REPO" "$DIR"
fi
cd "$DIR"

# ---------------------------------------------------------------- 4. .env
if [ "$KEEP_ENV" = no ]; then
  hash=$(openssl passwd -apr1 "$INSTALL_PASSWORD")
fi
if [ "$MODE" = docker ] && [ "$KEEP_ENV" = no ]; then
  say "Writing .env"
  {
    echo "# Written by install.sh. Holds a password hash, so it is private to its owner."
    echo "INSTALL_PASSWORD_HASH='$hash'"
    if [ -n "$SITE_ADDRESS" ]; then
      echo "SITE_ADDRESS=$SITE_ADDRESS"
      echo "TLS_MODE=$TLS_MODE"
      echo "COMPOSE_PROFILES=public"
    fi
  } > .env
  chmod 600 .env
fi

# ---------------------------------------------------------------- 5. build and start
if [ "$MODE" = native ]; then
  say "Installing without Docker (the first build takes several minutes)"
  SRC="$DIR" SITE_ADDRESS="${SITE_ADDRESS:-}" TLS_MODE="$TLS_MODE" INSTALL_PASSWORD_HASH="${hash:-}" bash "$DIR/box/native-install.sh"
  install -d -m 755 /etc/super-engineer && date -u +%FT%TZ > "$NATIVE_MARK"
else
  say "Building and starting (the first build takes several minutes)"
  docker compose up -d --build --wait
fi

# ---------------------------------------------------------------- 6. the first user
if [ "$KEEP_ENV" = no ]; then
  say "Creating the user $ADMIN_USER"
  auth=(-u "install:$INSTALL_PASSWORD")
  made=$(curl -fsS "${auth[@]}" -H 'Content-Type: application/json' "$BOX_URL/api/users" \
    -d "{\"username\":\"$ADMIN_USER\",\"displayName\":\"$ADMIN_USER\",\"roles\":[\"ADMIN\"]}") \
    || die "Could not create the user. The box is running: look at its log (docker compose logs box, or journalctl -u super-engineer-platform)."
  temporary=$(printf '%s' "$made" | sed -n 's/.*"temporaryPassword":"\([^"]*\)".*/\1/p')
  [ -n "$temporary" ] || die "The user already exists, so no password was set. Answer was: $made"
  token=$(curl -fsS -H 'Content-Type: application/json' "$BOX_URL/api/auth/login" \
    -d "{\"username\":\"$ADMIN_USER\",\"password\":\"$temporary\"}" | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')
  [ -n "$token" ] || die "Could not sign in as the new user."
  curl -fsS -H 'Content-Type: application/json' -H "Authorization: Bearer $token" "$BOX_URL/api/auth/password" \
    -d "{\"currentPassword\":\"$temporary\",\"newPassword\":\"$(printf '%s' "$ADMIN_PASSWORD" | json)\"}" >/dev/null \
    || die "Could not set the password."
fi

# ---------------------------------------------------------------- 7. what to do next
say "Done"
echo "On this machine:  $BOX_URL  (main app), $BOX_URL/admin/ (admin app; user 'install' and the install password)"
echo "From your computer: ssh -L 8400:127.0.0.1:8400 <this machine>, then open http://127.0.0.1:8400"
[ "$MODE" = native ] && echo "Logs: journalctl -u super-engineer-platform -u super-engineer-mcp -u nginx   (restart: systemctl restart super-engineer-platform)"
if [ -n "${SITE_ADDRESS:-}" ]; then
  echo
  echo "MCP, public:  https://$SITE_ADDRESS/mcp"
  echo "Claude Code:  claude mcp add --transport http box https://$SITE_ADDRESS/mcp \\"
  echo "                --header \"Authorization: Basic \$(printf 'install:<install password>' | base64)\""
  if [ "$TLS_MODE" = ip ]; then
    echo
    echo "An IP address gets a short-lived Let's Encrypt certificate if ports 80 and 443 are open to the internet."
    echo "If 'docker compose logs caddy' shows it failed, the box uses its own certificate authority, and a client must"
    if [ "$MODE" = native ]; then
      echo "trust it: cat /var/lib/caddy/.local/share/caddy/pki/authorities/local/root.crt > box-root.crt"
    else
      echo "trust it: docker compose exec caddy cat /data/caddy/pki/authorities/local/root.crt > box-root.crt"
    fi
    echo "then start the client with NODE_EXTRA_CA_CERTS=box-root.crt. See docs/public-mcp.md."
  fi
fi
if [ "$KEEP_ENV" = no ]; then
  echo
  [[ "$GENERATED" == *INSTALL_PASSWORD* ]] && echo "Install password (user 'install'): $INSTALL_PASSWORD"
  [[ "$GENERATED" == *ADMIN_PASSWORD* ]] && echo "Password of $ADMIN_USER: $ADMIN_PASSWORD"
  if [ -n "$GENERATED" ]; then
    echo "Generated passwords are shown once and are not stored in plain text. Keep them somewhere safe."
  fi
fi
