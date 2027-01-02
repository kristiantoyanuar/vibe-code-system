#!/usr/bin/env bash
# Builds the backend offline and runs its test programs, some with a throwaway PostgreSQL.
# Touches neither the running box nor its data.
# Uses the same Maven cache as box/Dockerfile. Never add --no-cache here: it empties that cache.
set -euo pipefail
cd "$(dirname "$0")/.."
log=$(mktemp)
# The admin app's status rules need only Node (22.18 or later), no image. Skipped, and said so, where Node is missing.
if command -v node >/dev/null; then
  echo "== changes.check.ts"
  node admin-frontend/checks/changes.check.ts 2>&1 | grep -E '^FAILED| checks, ' || { echo "changes.check.ts failed"; exit 1; }
  echo "== coverage.check.ts"
  node admin-frontend/checks/coverage.check.ts 2>&1 | grep -E '^FAILED| checks, ' || { echo "coverage.check.ts failed"; exit 1; }
  echo "== markdown.check.ts"
  node admin-frontend/checks/markdown.check.ts 2>&1 | grep -E '^FAILED| checks, ' || { echo "markdown.check.ts failed"; exit 1; }
  echo "== tree.check.ts"
  node admin-frontend/checks/tree.check.ts 2>&1 | grep -E '^FAILED| checks, ' || { echo "tree.check.ts failed"; exit 1; }
  echo "== lifecycle.check.ts"
  node admin-frontend/checks/lifecycle.check.ts 2>&1 | grep -E '^FAILED| checks, ' || { echo "lifecycle.check.ts failed"; exit 1; }
  echo "== screens.check.ts"
  node admin-frontend/checks/screens.check.ts 2>&1 | grep -E '^FAILED| checks, ' || { echo "screens.check.ts failed"; exit 1; }
  echo "== releases.check.ts"
  node admin-frontend/checks/releases.check.ts 2>&1 | grep -E '^FAILED| checks, ' || { echo "releases.check.ts failed"; exit 1; }
  echo "== specification.check.ts"
  node admin-frontend/checks/specification.check.ts 2>&1 | grep -E '^FAILED| checks, ' || { echo "specification.check.ts failed"; exit 1; }
  echo "== tests.check.ts"
  node admin-frontend/checks/tests.check.ts 2>&1 | grep -E '^FAILED| checks, ' || { echo "tests.check.ts failed"; exit 1; }
  echo "== guide.check.ts"
  node admin-frontend/checks/guide.check.ts 2>&1 | grep -E '^FAILED| checks, ' || { echo "guide.check.ts failed"; exit 1; }
else
  echo "== coverage.check.ts skipped: node not found"
fi
echo "== nginx-check.sh"
box/nginx-check.sh
docker build --progress=plain -f box/check.Dockerfile --build-arg STAMP="$(date +%s)$RANDOM" -t se-check backend >"$log" 2>&1 \
  || { grep -E 'ERROR' "$log" | head -30; echo "full log: $log"; exit 1; }
for check in ConditionCheck ProcessCheck; do
  echo "== $check"
  docker run --rm se-check java -cp 'target/classes:target/test-classes:run/BOOT-INF/lib/*' -Dlogging.level.root=OFF \
    "dev.superengineer.platform.$check" >"$log" 2>&1 && ok=0 || ok=$?
  grep -E '^FAILED| checks, |^random' "$log" || tail -20 "$log"
  [ "$ok" = 0 ] || { echo "full log: $log"; exit "$ok"; }
done
# The registry, and the database logins and migrations, in the real application. Each with its own throwaway
# database on its own network, run twice to test a restart.
net="se-check-$$"
db="$net-db"
trap 'docker rm -f -v "$db" >/dev/null 2>&1; docker network rm "$net" >/dev/null 2>&1 || true' EXIT
docker network create "$net" >/dev/null
# A throwaway database whose logins are those of an installed box (box/db-roles.sql): the superuser is "postgres",
# and "platform" owns the database "platform" without being one.
start_db() { # start_db docker-options...
  docker run -d --name "$db" --network "$net" "$@" -e POSTGRES_PASSWORD=check-postgres \
    -v "$PWD/box/db-roles.sql:/docker-entrypoint-initdb.d/1-roles.sql:ro" \
    -v "$PWD/box/check-database.sql:/docker-entrypoint-initdb.d/2-database.sql:ro" postgres:17 >/dev/null
  # Over TCP it answers only once the set-up above is done.
  for _ in $(seq 60); do docker exec "$db" pg_isready -q -h 127.0.0.1 -U platform -d platform && break; sleep 1; done
}
for check in RegistryCheck DatabaseCheck RequirementExperienceCheck ServiceCheck AuthCheck UserApiCheck AdminSignInCheck PublicPortCheck McpAccessCheck McpOAuthCheck SshCheck BoxExportCheck BoxImportCheck MenuCheck AppearanceCheck DocumentCheck MailCheck ScreenCheck ScreenTestCheck TestSessionCheck GitCheck TestCoverageCheck TestManagementCheck; do
  docker rm -f -v "$db" >/dev/null 2>&1 || true
  start_db -e POSTGRES_HOST_AUTH_METHOD=trust
  for phase in first restarted; do
    echo "== $check $phase"
    docker run --rm --network "$net" se-check java -cp 'target/classes:target/test-classes:run/BOOT-INF/lib/*' \
      -Dlogging.level.root=OFF "dev.superengineer.platform.$check" "$phase" "jdbc:postgresql://$db:5432/platform" \
      >"$log" 2>&1 && ok=0 || ok=$?
    grep -E '^FAILED| checks, ' "$log" || tail -40 "$log"
    [ "$ok" = 0 ] || { echo "full log: $log"; exit "$ok"; }
  done
done
# The same application on a database that asks for passwords, as an installed box does. The second builder password
# has a quote in it, and replaces the first: a password is changed by a restart.
docker rm -f -v "$db" >/dev/null 2>&1 || true
start_db -e POSTGRES_HOST_AUTH_METHOD=scram-sha-256 -e POSTGRES_INITDB_ARGS=--auth-host=scram-sha-256
# The installer sets this one; the application sets the other two.
echo "alter role platform password 'check-platform'" | docker exec -i "$db" psql -q -U postgres -v ON_ERROR_STOP=1
for phase in "first check-builder" "restarted check-'quoted'"; do
  echo "== PasswordCheck ${phase%% *}"
  docker run --rm --network "$net" -e DB_PLATFORM_PASSWORD=check-platform -e DB_RUNTIME_PASSWORD=check-runtime \
    -e DB_BUILDER_PASSWORD="${phase#* }" se-check java -cp 'target/classes:target/test-classes:run/BOOT-INF/lib/*' \
    -Dlogging.level.root=OFF dev.superengineer.platform.PasswordCheck "${phase%% *}" \
    "jdbc:postgresql://$db:5432/platform" >"$log" 2>&1 && ok=0 || ok=$?
  grep -E '^FAILED| checks, ' "$log" || tail -40 "$log"
  [ "$ok" = 0 ] || { echo "full log: $log"; exit "$ok"; }
done
docker rmi se-check >/dev/null
rm "$log"
