#!/usr/bin/env bash
# Installs Super Engineer MCP on the machine itself. No Docker. As root, on
#   Ubuntu 22.04/24.04 or Debian 13 (apt, systemd), or Alpine 3.21 or newer (apk, OpenRC):
#
#   curl -fsSL https://raw.githubusercontent.com/kristiantoyanuar/vibe-code-system/main/install.sh | bash
#
# (with sudo in front of bash, if you are not root). Missing tools (curl, git, openssl) are installed for you; only
# bash and curl are needed to start: on a bare Alpine, apk add bash curl first.
# Chromium is installed by default for previews and browser tests. Pass --without-browser to skip it for this run.
# See docs/installer.md.
#
# It asks for the public address, MCP auth mode, install password and first ADMIN user.
# For unattended installs set SITE_ADDRESS (or none), INSTALL_PASSWORD, ADMIN_USER and ADMIN_PASSWORD.
# MCP_AUTH=oauth|basic|keep selects the MCP auth mode. Unattended runs retain the existing mode.
# On a machine that already has an install, RESET=install, RESET=admin or RESET=install,admin (also: both) sets a new
# generated install password and/or a new password for ADMIN_USER (default admin), shown once at the end. Without
# RESET, and without a terminal to ask on, nothing is reset. A first install ignores RESET.
# Other settings: INSTALL_DIR (default ~/vibe-code-system), REPO, BRANCH, BOX_URL (where this script reaches the box).
set -euo pipefail
umask 077

REPO="${REPO:-https://github.com/kristiantoyanuar/vibe-code-system.git}"
BRANCH="${BRANCH:-main}"
DIR="${INSTALL_DIR:-$HOME/vibe-code-system}"
BOX_URL="${BOX_URL:-http://127.0.0.1:8400}"
MARK=/etc/super-engineer/installed
MCP_AUTH_FILE=/etc/super-engineer/mcp-oauth.env
WITH_BROWSER=yes
for arg in "$@"; do
  case "$arg" in
    --native) ;;   # the only way now; kept so that old command lines still work
    --with-browser) WITH_BROWSER=yes ;;   # retained for existing command lines
    --without-browser) WITH_BROWSER=no ;;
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

random_password() { openssl rand -base64 48 | tr -dc 'A-Za-z0-9' | cut -c1-24; }

ask_secret() { # ask_secret VARIABLE "question" minimum: Enter alone makes a random one
  local var="$1" question="$2" min="$3" first second
  [ -n "${!var:-}" ] && return 0
  have_tty || die "$var is needed, and there is no terminal to ask on. Set $var in the environment."
  while true; do
    read -r -s -p "$question (at least $min characters, Enter for a random one): " first </dev/tty; echo
    if [ -z "$first" ]; then
      printf -v "$var" '%s' "$(random_password)"
      GENERATED="$GENERATED $var"
      return 0
    fi
    [ "${#first}" -ge "$min" ] || { echo "Too short."; continue; }
    read -r -s -p "Again: " second </dev/tty; echo
    [ "$first" = "$second" ] && { printf -v "$var" '%s' "$first"; return 0; }
    echo "They differ."
  done
}

choose_mcp_auth() {
  local default=basic choices=oauth/basic
  if [ "$KEEP" = yes ]; then choices=keep/oauth/basic; default=keep
  elif [ -n "$SITE_ADDRESS" ]; then default=oauth
  fi
  if [ -z "${MCP_AUTH:-}" ]; then
    if have_tty; then
      ask MCP_AUTH "How should MCP clients sign in? [$choices]" "$default"
    else
      MCP_AUTH=keep
    fi
  fi
  case "$MCP_AUTH" in
    oauth)
      [ -n "$SITE_ADDRESS" ] || die "MCP OAuth needs a public HTTPS address. Set SITE_ADDRESS or choose basic."
      echo "MCP endpoint: https://$SITE_ADDRESS/mcp"
      echo "OAuth issuer: https://$SITE_ADDRESS (sign in using a box ADMIN account)"
      ;;
    basic|keep) ;;
    *) die "MCP_AUTH must be oauth, basic or keep." ;;
  esac
}

save_mcp_auth() {
  [ "$MCP_AUTH" != keep ] || return 0
  install -d -m 755 /etc/super-engineer
  local temporary
  temporary=$(mktemp /etc/super-engineer/.mcp-oauth.XXXXXX)
  if [ "$MCP_AUTH" = oauth ]; then
    printf 'MCP_BOX_OAUTH_ISSUER=https://%s\nMCP_BOX_OAUTH_KEY_FILE=/var/lib/super-engineer/mcp-oauth-signing.pem\n' \
      "$SITE_ADDRESS" > "$temporary"
  fi
  mv "$temporary" "$MCP_AUTH_FILE"
}

json() { sed 's/\\/\\\\/g; s/"/\\"/g'; }

GENERATED=""

# ---- reset functions: begin (box/installer-reset-check.sh runs these with stub programs)
NGINX_DIR="${NGINX_DIR:-/etc/nginx}"
API_URL="http://127.0.0.1:8080"   # the main app, on the loopback address only
RESET_INSTALL=no
RESET_ADMIN=no
NEW_INSTALL_PASSWORD=""
NEW_ADMIN_PASSWORD=""
SET_PW_ERROR=""

# Signs in with a temporary password and replaces it (the way the first install does).
# The passwords go to curl on stdin, not on its command line. The session token is on it, as before.
set_user_password() { # set_user_password user temporary new: on failure sets SET_PW_ERROR and returns 1
  local user="$1" temporary="$2" new="$3" token
  token=$(printf '{"username":"%s","password":"%s"}' "$user" "$temporary" \
    | curl -fsS -H 'Content-Type: application/json' --data-binary @- "$BOX_URL/api/auth/login" \
    | sed -n 's/.*"token":"\([^"]*\)".*/\1/p') || token=""
  if [ -z "$token" ]; then SET_PW_ERROR="Could not sign in as the new user."; return 1; fi
  printf '{"currentPassword":"%s","newPassword":"%s"}' "$temporary" "$(printf '%s' "$new" | json)" \
    | curl -fsS -H 'Content-Type: application/json' -H "Authorization: Bearer $token" --data-binary @- \
        "$BOX_URL/api/auth/password" >/dev/null \
    || { SET_PW_ERROR="Could not set the password."; return 1; }
}

show_reset_passwords() {
  if [ -n "$NEW_INSTALL_PASSWORD" ]; then
    echo "New install password (user 'install'): $NEW_INSTALL_PASSWORD"
    if grep -qs 'X-Mcp-OAuth on;' "$NGINX_DIR/mcp-auth.conf"; then
      echo "Use the new install password for the admin app."
    else
      echo "The old one no longer works: MCP clients get 401 until they are updated. Claude Code:"
      echo "  claude mcp add --transport http box $BOX_URL/mcp \\"
      echo "    --header \"Authorization: Basic $(printf 'install:%s' "$NEW_INSTALL_PASSWORD" | base64 | tr -d '\n')\""
      echo "  (a public box: use https://<its address>/mcp instead of $BOX_URL/mcp)"
    fi
  fi
  if [ -n "$NEW_ADMIN_PASSWORD" ]; then echo "New password of $ADMIN_USER: $NEW_ADMIN_PASSWORD"; fi
  if [ -n "$NEW_INSTALL_PASSWORD$NEW_ADMIN_PASSWORD" ]; then
    echo "New passwords are shown once and are not stored in plain text. Keep them somewhere safe."
  fi
}

# Stops with a message; first shows a password that was already changed, so that nobody is locked out.
reset_die() { { printf '\nERROR: %s\n' "$*"; show_reset_passwords; } >&2; exit 1; }

reset_parse() { # reset_parse "install,admin": sets RESET_INSTALL and RESET_ADMIN; fails on a word it does not know
  local word list
  local -a words
  RESET_INSTALL=no; RESET_ADMIN=no
  list=$(printf '%s' "$1" | tr 'A-Z' 'a-z' | tr -d ' \t')
  IFS=, read -r -a words <<<"$list"
  for word in ${words[@]+"${words[@]}"}; do
    case "$word" in
      none|"") ;;
      install) RESET_INSTALL=yes ;;
      admin) RESET_ADMIN=yes ;;
      both) RESET_INSTALL=yes; RESET_ADMIN=yes ;;
      *) RESET_INSTALL=no; RESET_ADMIN=no; return 1 ;;
    esac
  done
}

reset_choose() { # on an earlier install: from RESET, else asks if there is a terminal, else nothing
  local answer="${RESET:-}"
  if [ "$KEEP" = no ]; then
    [ -z "$answer" ] || echo "RESET is ignored: a first install sets both passwords anyway."
    return 0
  fi
  if [ -z "$answer" ] && have_tty; then
    while true; do
      read -r -p "Reset a password? [none/install/admin/both] [none]: " answer </dev/tty
      if reset_parse "${answer:-none}"; then break; fi
      echo "Answer none, install, admin or both."
    done
  fi
  reset_parse "${answer:-none}" || die "RESET is '$answer': use none, install, admin, install,admin or both."
  if [ "$RESET_ADMIN" = yes ]; then
    if [ -z "${ADMIN_USER:-}" ]; then
      if have_tty; then ask ADMIN_USER "User whose password is reset" "admin"; else ADMIN_USER=admin; fi
    fi
    [[ "$ADMIN_USER" =~ ^[a-z][a-z0-9._-]{1,49}$ ]] || die "The user name is 2 to 50 lower case letters, digits, dots, hyphens, underscores, starting with a letter."
  fi
  return 0
}

# Reads the users from the running box; stops (before anything is changed) unless ADMIN_USER exists and has ADMIN.
reset_admin_check() {
  local list line name admins="" found=no
  list=$(curl -fsS "$API_URL/api/users") \
    || die "The box does not answer on $API_URL, so the password of $ADMIN_USER cannot be reset. It must be running. Check: systemctl status super-engineer-platform (Alpine: rc-service super-engineer-platform status), log: journalctl -u super-engineer-platform (Alpine: /var/log/super-engineer/platform.log). Start: systemctl start super-engineer-platform (Alpine: rc-service super-engineer-platform start)."
  while IFS= read -r line || [ -n "$line" ]; do   # the last line may have no newline
    case "$line" in *'"roles":['*'"ADMIN"'*) ;; *) continue ;; esac
    name=$(printf '%s' "$line" | sed -n 's/.*"username":"\([^"]*\)".*/\1/p')
    admins="$admins $name"
    [ "$name" != "$ADMIN_USER" ] || found=yes
  done < <(printf '%s' "$list" | sed 's/},{/}\
{/g')
  [ "$found" = yes ] || die "There is no user '$ADMIN_USER' with the role ADMIN. Users that have it:${admins:- (none)}. Nothing was changed. Name one with ADMIN_USER."
}

reset_admin_password() {
  local reply temporary new
  reply=$(printf '{}' | curl -fsS -H 'Content-Type: application/json' --data-binary @- \
    "$API_URL/api/users/$ADMIN_USER/reset-password") \
    || reset_die "Could not reset the password of $ADMIN_USER. It was not changed."
  temporary=$(printf '%s' "$reply" | sed -n 's/.*"temporaryPassword":"\([^"]*\)".*/\1/p')
  [ -n "$temporary" ] || reset_die "The reset gave no password. Answer was: $reply"
  new=$(random_password)
  if ! set_user_password "$ADMIN_USER" "$temporary" "$new"; then
    reset_die "$SET_PW_ERROR $ADMIN_USER now has the TEMPORARY password $temporary (it must be changed at the first sign-in; run the installer again with RESET=admin, or use the admin app, to set another)."
  fi
  NEW_ADMIN_PASSWORD="$new"
}

reset_install_password() {
  local file="$NGINX_DIR/install.htpasswd" conf="$NGINX_DIR/install-auth.conf" had_file=no had_conf=no
  local prev_file prev_conf hash pw ngx_user out
  pw=$(random_password)
  hash=$(printf '%s' "$pw" | openssl passwd -apr1 -stdin) && [ -n "$hash" ] || die "openssl could not make the password hash."
  # Copies of the two files, mode 600, removed before this function ends.
  prev_file=$(mktemp) && prev_conf=$(mktemp) || die "Could not make a temporary file."
  if [ -f "$file" ]; then cp "$file" "$prev_file"; had_file=yes; fi
  if [ -f "$conf" ]; then cp "$conf" "$prev_conf"; had_conf=yes; fi
  restore() {
    if [ "$had_file" = yes ]; then cat "$prev_file" > "$file"; else rm -f "$file"; fi
    if [ "$had_conf" = yes ]; then cat "$prev_conf" > "$conf"; else rm -f "$conf"; fi
    rm -f "$prev_file" "$prev_conf"
  }
  write_files() {
    # An existing file is written in place, so its owner, group and mode stay. A new one is made as native-install.sh does.
    printf 'install:%s\n' "$hash" > "$file" || return 1
    if [ "$had_file" = no ]; then
      ngx_user=$(awk '/^user[ \t]/ {gsub(";", "", $2); print $2; exit}' "$NGINX_DIR/nginx.conf" 2>/dev/null)
      chmod 640 "$file" && chgrp "${ngx_user:-www-data}" "$file" || return 1
    fi
    if [ "$had_conf" = no ] || grep -q 'auth_basic off' "$conf"; then
      printf 'auth_basic "Super Engineer";\nauth_basic_user_file %s;\n' "$file" > "$conf" || return 1
    fi
  }
  if ! write_files; then restore; die "Could not write the install password files. The old ones are back."; fi
  if ! out=$(nginx -t 2>&1); then
    restore
    printf '%s\n' "$out" >&2
    die "nginx -t failed with the new install password. The old files are back and nginx was not touched; the password was not changed."
  fi
  rm -f "$prev_file" "$prev_conf"
  NEW_INSTALL_PASSWORD="$pw"
  if [ "$FAMILY" = alpine ]; then
    rc-service nginx reload >/dev/null 2>&1 || rc-service nginx restart >/dev/null 2>&1 || rc-service nginx start
  else
    systemctl reload nginx || systemctl restart nginx
  fi || reset_die "nginx did not reload. The new install password is in $file but nginx may still use the old one: restart nginx by hand."
}

reset_run() { # the step after the install: only if asked; the user is checked first, so a wrong name changes nothing
  [ "$RESET_INSTALL" = yes ] || [ "$RESET_ADMIN" = yes ] || return 0
  say "Resetting"
  if [ "$RESET_ADMIN" = yes ]; then reset_admin_check; fi
  if [ "$RESET_INSTALL" = yes ]; then reset_install_password; fi
  if [ "$RESET_ADMIN" = yes ]; then reset_admin_password; fi
}

reset_finish() { # the last lines of the run
  [ -n "$NEW_INSTALL_PASSWORD$NEW_ADMIN_PASSWORD" ] || return 0
  echo
  show_reset_passwords
}
# ---- reset functions: end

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
  if [ -z "${SITE_ADDRESS:-}" ] && [ -f /etc/super-engineer/caddy.env ]; then
    . /etc/super-engineer/caddy.env
  fi
  reset_choose
else
  KEEP=no
  echo "Where is the box reached from outside? /mcp, the admin app (/admin/) and the main app (/) are public, over HTTPS;"
  echo "the Git copy (/git/) is not. Give a domain name whose DNS already points here, or this machine's public IP"
  echo "address. Enter alone: not public (reached through ssh -L only)."
  ask SITE_ADDRESS "Domain or public IP"
  case "${SITE_ADDRESS:-none}" in
    none) SITE_ADDRESS="" ;;
  esac
  ask_secret INSTALL_PASSWORD "Install password (guards the admin app and MCP clients using Basic auth)" 12
  ask ADMIN_USER "First application user, with the ADMIN role" "admin"
  [[ "$ADMIN_USER" =~ ^[a-z][a-z0-9._-]{1,49}$ ]] || die "The user name is 2 to 50 lower case letters, digits, dots, hyphens, underscores, starting with a letter."
  ask_secret ADMIN_PASSWORD "Password for $ADMIN_USER" 10
  [ "${#ADMIN_PASSWORD}" -le 200 ] || die "The password is at most 200 characters."
  for secret in INSTALL_PASSWORD ADMIN_PASSWORD; do
    [[ "${!secret}" != *[[:cntrl:]]* ]] || die "$secret has a control character."
  done
fi

if [ "$KEEP" = no ]; then reset_choose; fi

TLS_MODE=domain
SITE_ADDRESS="${SITE_ADDRESS:-}"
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
choose_mcp_auth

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
save_mcp_auth
SRC="$DIR" SITE_ADDRESS="${SITE_ADDRESS:-}" TLS_MODE="$TLS_MODE" INSTALL_PASSWORD_HASH="$hash" WITH_BROWSER="$WITH_BROWSER" bash "$DIR/box/native-install.sh"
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
  set_user_password "$ADMIN_USER" "$temporary" "$ADMIN_PASSWORD" || die "$SET_PW_ERROR"
fi

# ---------------------------------------------------------------- 5b. reset a password, only if asked
reset_run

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
  mcp_auth="install password"
  if grep -q 'X-Mcp-OAuth on;' "$NGINX_DIR/mcp-auth.conf"; then mcp_auth="OAuth"; fi
  echo
  echo "Public (HTTPS):"
  echo "  https://$SITE_ADDRESS/mcp     MCP ($mcp_auth)"
  echo "  https://$SITE_ADDRESS/admin/  admin app (install password, then the ADMIN user's sign-in)"
  echo "  https://$SITE_ADDRESS/        main app (its own sign-in only: no install password)"
  echo "Not public: /git/ (a clone needs the ssh tunnel). The tunnel still works for everything: ssh -L 8400:127.0.0.1:8400 <this machine>."
  echo
  echo "MCP, public:  https://$SITE_ADDRESS/mcp"
  if [ "$mcp_auth" = "OAuth" ]; then
    echo "OAuth client setup: docs/mcp-oauth.md"
  else
    echo "Claude Code:  claude mcp add --transport http box https://$SITE_ADDRESS/mcp \\"
    echo "                --header \"Authorization: Basic \$(printf 'install:<install password>' | base64 | tr -d '\\n')\""
  fi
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
reset_finish
