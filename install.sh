#!/usr/bin/env bash
# Installs Super Engineer MCP on the machine itself. No Docker. As root, on
#   Ubuntu 22.04/24.04 or Debian 13 (apt, systemd), or Alpine 3.21 or newer (apk, OpenRC):
#
#   curl -fsSL https://raw.githubusercontent.com/kristiantoyanuar/vibe-code-system/main/install.sh | bash
#
# (with sudo in front of bash, if you are not root). Missing tools (curl, git, openssl) are installed for you; only
# bash and curl are needed to start: on a bare Alpine, apk add bash curl first.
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
MARK=/etc/super-engineer/installed
for arg in "$@"; do
  case "$arg" in
    --native) ;;   # the only way now; kept so that old command lines still work
    *) echo "Unknown option: $arg" >&2; exit 1 ;;
  esac
done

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
[ "$(id -u)" = 0 ] || die "Needs root. Run as root, or put sudo in front of bash."
if [ -f /etc/alpine-release ]; then
  command -v rc-service >/dev/null || die "Alpine without OpenRC is not supported."
  FAMILY=alpine
elif command -v apt-get >/dev/null; then
  [ -d /run/systemd/system ] || die "Debian and Ubuntu need systemd running (not a plain container)."
  FAMILY=debian
else
  die "Supported: Ubuntu 22.04/24.04, Debian 13 and Alpine 3.21 or newer."
fi

# The tools this script itself needs, before it can fetch and run the rest. Installed here if they are missing.
missing=()
for tool in bash curl git openssl; do
  command -v "$tool" >/dev/null || missing+=("$tool")
done
if [ "${#missing[@]}" -gt 0 ]; then
  say "Installing missing tools: ${missing[*]}"
  if [ "$FAMILY" = alpine ]; then
    apk update -q
    apk add -q ca-certificates "${missing[@]}" || die "Could not install ${missing[*]} with apk."
  else
    # A new machine often runs its own update first and holds the package manager: wait for it.
    waited=0
    while fuser /var/lib/dpkg/lock-frontend /var/lib/dpkg/lock /var/lib/apt/lists/lock >/dev/null 2>&1 \
          || pgrep -x 'apt|apt-get|dpkg|unattended-upgr' >/dev/null; do
      [ "$waited" -eq 0 ] && echo "Another package update is running on this machine; waiting for it to finish..."
      waited=$((waited + 5)); [ "$waited" -le 600 ] || die "The package manager is still busy after 10 minutes."
      sleep 5
    done
    export DEBIAN_FRONTEND=noninteractive
    apt-get update -qq
    apt-get install -y -qq -o DPkg::Lock::Timeout=600 ca-certificates "${missing[@]}" >/dev/null \
      || die "Could not install ${missing[*]} with apt-get."
  fi
  for tool in "${missing[@]}"; do
    command -v "$tool" >/dev/null || die "$tool is still missing after the install."
  done
fi
memory=$(awk '/MemTotal/ {print $2 * 1024}' /proc/meminfo)
[ "$memory" -ge 1400000000 ] || echo "Warning: less than 1.5 GB of memory. The build may not fit; add swap."

# ---------------------------------------------------------------- 2. the questions
say "Settings"
if [ -f "$MARK" ]; then
  echo "An earlier install is here: keeping its settings and data. (To start again, see docs/installer.md.)"
  KEEP=yes
else
  KEEP=no
  echo "Where is the box reached from outside? /mcp, the admin app (/admin/) and the main app (/) are public, over HTTPS;"
  echo "the Git copy (/git/) is not. Give a domain name whose DNS already points here, or this machine's public IP"
  echo "address. Enter alone: not public (reached through ssh -L only)."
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
  if [ "$KEEP" = no ]; then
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

# ---------------------------------------------------------------- 4. install
hash=""
if [ "$KEEP" = no ]; then hash=$(openssl passwd -apr1 "$INSTALL_PASSWORD"); fi
say "Installing (the first build takes several minutes)"
SRC="$DIR" SITE_ADDRESS="${SITE_ADDRESS:-}" TLS_MODE="$TLS_MODE" INSTALL_PASSWORD_HASH="$hash" bash "$DIR/box/native-install.sh"
install -d -m 755 /etc/super-engineer && date -u +%FT%TZ > "$MARK"

# ---------------------------------------------------------------- 5. the first user
if [ "$KEEP" = no ]; then
  say "Creating the user $ADMIN_USER"
  # User management is not reachable through nginx (only /admin-api/, which needs an ADMIN that does not exist yet).
  # This script runs on the box, so it calls the main app directly: port 8080 is on the loopback address only.
  made=$(curl -fsS -H 'Content-Type: application/json' "http://127.0.0.1:8080/api/users" \
    -d "{\"username\":\"$ADMIN_USER\",\"displayName\":\"$ADMIN_USER\",\"roles\":[\"ADMIN\"]}") \
    || die "Could not create the user. The box is running: look at its log (journalctl -u super-engineer-platform, or /var/log/super-engineer/platform.log)."
  temporary=$(printf '%s' "$made" | sed -n 's/.*"temporaryPassword":"\([^"]*\)".*/\1/p')
  [ -n "$temporary" ] || die "The user already exists, so no password was set. Answer was: $made"
  token=$(curl -fsS -H 'Content-Type: application/json' "$BOX_URL/api/auth/login" \
    -d "{\"username\":\"$ADMIN_USER\",\"password\":\"$temporary\"}" | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')
  [ -n "$token" ] || die "Could not sign in as the new user."
  curl -fsS -H 'Content-Type: application/json' -H "Authorization: Bearer $token" "$BOX_URL/api/auth/password" \
    -d "{\"currentPassword\":\"$temporary\",\"newPassword\":\"$(printf '%s' "$ADMIN_PASSWORD" | json)\"}" >/dev/null \
    || die "Could not set the password."
fi

# ---------------------------------------------------------------- 6. what to do next
say "Done"
echo "On this machine:  $BOX_URL  (main app), $BOX_URL/admin/ (admin app; user 'install' and the install password)"
echo "From your computer: ssh -L 8400:127.0.0.1:8400 <this machine>, then open http://127.0.0.1:8400"
if [ -f /etc/alpine-release ]; then
  echo "Logs: tail -f /var/log/super-engineer/*.log     Restart: rc-service super-engineer-platform restart"
else
  echo "Logs: journalctl -u super-engineer-platform -u super-engineer-mcp -u nginx     Restart: systemctl restart super-engineer-platform"
fi
if [ -n "${SITE_ADDRESS:-}" ] && ! (exec 3<>/dev/tcp/127.0.0.1/443) 2>/dev/null; then
  echo
  echo "WARNING: nothing listens on port 443 here, so the public https://$SITE_ADDRESS/mcp does NOT work yet."
  echo "See the Caddy lines above. The rest of the box works through the ssh tunnel."
elif [ -n "${SITE_ADDRESS:-}" ]; then
  echo
  echo "Public (HTTPS):"
  echo "  https://$SITE_ADDRESS/mcp     MCP (install password)"
  echo "  https://$SITE_ADDRESS/admin/  admin app (install password, then the ADMIN user's sign-in)"
  echo "  https://$SITE_ADDRESS/        main app (its own sign-in only: no install password)"
  echo "Not public: /git/ (a clone needs the ssh tunnel). The tunnel still works for everything: ssh -L 8400:127.0.0.1:8400 <this machine>."
  echo
  echo "MCP, public:  https://$SITE_ADDRESS/mcp"
  echo "Claude Code:  claude mcp add --transport http box https://$SITE_ADDRESS/mcp \\"
  echo "                --header \"Authorization: Basic \$(printf 'install:<install password>' | base64 | tr -d '\\n')\""
  if [ "$TLS_MODE" = ip ]; then
    echo
    echo "An IP address gets a short-lived Let's Encrypt certificate if ports 80 and 443 are open to the internet."
    echo "If the Caddy log shows it failed, the box uses its own certificate authority, and a client must trust it:"
    echo "  cat /var/lib/caddy/.local/share/caddy/pki/authorities/local/root.crt > box-root.crt"
    echo "then start the client with NODE_EXTRA_CA_CERTS=box-root.crt. See docs/public-mcp.md."
  fi
fi
if [ "$KEEP" = no ]; then
  echo
  if [[ "$GENERATED" == *INSTALL_PASSWORD* ]]; then echo "Install password (user 'install'): $INSTALL_PASSWORD"; fi
  if [[ "$GENERATED" == *ADMIN_PASSWORD* ]]; then echo "Password of $ADMIN_USER: $ADMIN_PASSWORD"; fi
  if [ -n "$GENERATED" ]; then
    echo "Generated passwords are shown once and are not stored in plain text. Keep them somewhere safe."
  fi
fi
