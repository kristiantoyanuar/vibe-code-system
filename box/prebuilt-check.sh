#!/usr/bin/env bash
# Checks box/prebuilt.sh with releases in a folder instead of GitHub. Needs only Docker.
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
docker run -i --rm --platform linux/amd64 -v "$root/box/prebuilt.sh:/prebuilt.sh:ro" alpine:3.21 sh -c '
apk add -q bash curl git && exec bash -s' <<'IN'
set -u
failed=0
die() { echo "die: $*"; exit 9; }
. /prebuilt.sh
git init -q /repo && cd /repo && git -c user.name=t -c user.email=t@t commit -q --allow-empty -m one
commit=$(git rev-parse HEAD)
release=/releases/build-${commit:0:12}
mkdir -p $release /pack
echo "$commit" > /pack/COMMIT
make_release() { tar -czf $release/$PREBUILT_NAME -C /pack COMMIT; (cd $release && sha256sum $PREBUILT_NAME > $PREBUILT_NAME.sha256); }
try() { rm -rf /work; mkdir /work; (prebuilt_fetch /repo /work) >/dev/null; echo $?; }
is() { if [ "$2" = "$3" ]; then echo "ok   $1"; else echo "FAIL $1: $2, not $3"; failed=1; fi; }
export RELEASE_URL=file:///releases PREBUILT=

is "no release: build here" "$(try)" 1
make_release
is "release of this commit: used" "$(try)" 0
is "PREBUILT=no: build here" "$(PREBUILT=no try)" 1
is "archive by name: used" "$(PREBUILT=$release/$PREBUILT_NAME try)" 0
is "missing archive by name: stops" "$(PREBUILT=/nothing try)" 9
echo x >> $release/$PREBUILT_NAME
is "wrong checksum: stops" "$(try)" 9
echo other > /pack/COMMIT; make_release
is "another commit inside: stops" "$(try)" 9
echo "$commit" > /pack/COMMIT; make_release
touch f && git add f && git -c user.name=t -c user.email=t@t commit -q -m two
is "newer commit without release: build here" "$(try)" 1
git reset -q --hard "$commit"
git rm -q --cached f 2>/dev/null; echo 1 > g; git add g
is "local changes: build here" "$(try)" 1
exit $failed
IN
