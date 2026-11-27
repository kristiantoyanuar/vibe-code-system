#!/usr/bin/env bash
# Runs the module swap experiment in throwaway containers. Does not touch the running box or its data.
# Needs images the box build already uses; downloads and builds no images.
# Usage: run.sh [repository root]
# With JAVA_EXTRA=-XX:SoftRefLRUPolicyMSPerMB=0 soft caches are emptied at every collection. Without it the memory
# check fails, because those caches still hold the old versions.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "${1:-$here/../../..}" && pwd)"
net="se-modules-$$"
db="$net-db"
work=$(mktemp -d)
trap 'docker rm -f -v "$net-run" "$db" >/dev/null 2>&1; docker network rm "$net" >/dev/null 2>&1; rm -rf "$work"' EXIT

# The application's classes and libraries, taken from the installed box image.
docker run --rm --entrypoint cat super-engineer-box:0.1.0 /opt/platform/platform.jar >"$work/platform.jar"
(cd "$work" && unzip -q platform.jar 'BOOT-INF/*' META-INF/spring.factories &&
  mkdir -p BOOT-INF/classes/META-INF && cp META-INF/spring.factories BOOT-INF/classes/META-INF/ && rm platform.jar)

docker network create "$net" >/dev/null
docker run -d --name "$db" --network "$net" --tmpfs /var/lib/postgresql/data -e POSTGRES_USER=platform \
  -e POSTGRES_DB=platform -e POSTGRES_HOST_AUTH_METHOD=trust postgres:17 >/dev/null
for _ in $(seq 60); do docker exec "$db" pg_isready -q -h 127.0.0.1 -U platform && break; sleep 1; done

docker run --rm --name "$net-run" --network "$net" -e JAVA_EXTRA="${JAVA_EXTRA-}" -v "$work/BOOT-INF:/app:ro" -v "$here:/exp:ro" \
  -v "$root/backend/src/test/resources:/res:ro" maven:3.9-eclipse-temurin-21 bash -c '
    set -e
    mkdir -p /tmp/host /tmp/work
    cp="/app/classes:/app/lib/*"
    javac -parameters -proc:none -d /tmp/host -cp "$cp" /exp/host/*.java
    timeout 420 java -Xmx512m $JAVA_EXTRA -Dlogging.level.root=OFF -cp "/tmp/host:$cp" dev.superengineer.platform.Experiment \
      "jdbc:postgresql://'"$db"':5432/platform" /exp/module/Config.java /res/journal-approval.bpmn /tmp/work'
