#!/usr/bin/env bash
# Builds the backend offline and runs its test programs. Touches neither the running box nor its data.
# Uses the same Maven cache as box/Dockerfile. Never add --no-cache here: it empties that cache.
set -euo pipefail
cd "$(dirname "$0")/.."
log=$(mktemp)
docker build --progress=plain -f box/check.Dockerfile --build-arg STAMP="$(date +%s)$RANDOM" -t se-check backend >"$log" 2>&1 \
  || { grep -E 'ERROR' "$log" | head -30; echo "full log: $log"; exit 1; }
for check in ConditionCheck ProcessCheck; do
  echo "== $check"
  docker run --rm se-check java -cp 'target/classes:target/test-classes:run/BOOT-INF/lib/*' -Dlogging.level.root=OFF \
    "dev.superengineer.platform.$check" >"$log" 2>&1 && ok=0 || ok=$?
  grep -E '^FAILED| checks, |^random' "$log" || tail -20 "$log"
  [ "$ok" = 0 ] || { echo "full log: $log"; exit "$ok"; }
done
docker rmi se-check >/dev/null
rm "$log"
