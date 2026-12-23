#!/usr/bin/env bash
# Builds the box on your own computer (a Mac) into one archive, so that a small server only downloads and installs.
# Only what is committed goes in. Needs Java 21 or newer, Maven, Node, rustup, zig and cargo-zigbuild
# (brew install zig cargo-zigbuild).
#
#   box/build-release.sh             build into dist/
#   box/build-release.sh --publish   the same, then make the GitHub release build-<commit>; the commit must be pushed
set -euo pipefail

PUBLISH=no
case "${1:-}" in
  "") ;;
  --publish) PUBLISH=yes ;;
  *) echo "usage: box/build-release.sh [--publish]" >&2; exit 2 ;;
esac
root=$(cd "$(dirname "$0")/.." && pwd)
die() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }
for tool in git mvn java npm rustup cargo-zigbuild zig shasum; do
  command -v "$tool" >/dev/null || die "$tool is missing."
done

commit=$(git -C "$root" rev-parse HEAD)
tag="build-${commit:0:12}"
if [ -n "$(git -C "$root" status --porcelain --untracked-files=no)" ]; then
  echo "Note: uncommitted changes are NOT in this build."
fi
if [ "$PUBLISH" = yes ]; then
  command -v gh >/dev/null || die "gh is missing."
  git -C "$root" fetch -q origin
  [ -n "$(git -C "$root" branch -r --contains "$commit")" ] || die "Commit $commit is not pushed."
fi

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
src="$work/src" out="$work/out"
mkdir -p "$src" "$out"
git -C "$root" archive "$commit" | tar -x -C "$src"
# The same compiler version as the installer and box/Dockerfile.
rust=$(sed -n 's/^RUST_VERSION=//p' "$src/box/native-install.sh")

echo "--> Java"
mvn -B -q -f "$src/backend/pom.xml" package -DskipTests
java -Djarmode=tools -jar "$src/backend/target/platform.jar" extract --destination "$out/app"

echo "--> MCP server (x86_64 Linux, static)"
rustup toolchain install "$rust" --profile minimal >/dev/null
rustup target add --toolchain "$rust" x86_64-unknown-linux-musl >/dev/null
# Kept between runs, so that the libraries are compiled once.
target="$root/mcp-server-rs/target/release-build"
RUSTUP_TOOLCHAIN="$rust" CARGO_TARGET_DIR="$target" \
  cargo zigbuild --release --locked --target x86_64-unknown-linux-musl --manifest-path "$src/mcp-server-rs/Cargo.toml"
cp "$target/x86_64-unknown-linux-musl/release/mcp-server" "$out/mcp-server"

for web in frontend admin-frontend; do
  echo "--> $web"
  (cd "$src/$web" && IBM_TELEMETRY_DISABLED=true npm ci --no-audit --no-fund >/dev/null && npm run build >/dev/null)
  cp -r "$src/$web/dist" "$out/$web"
done

echo "$commit" > "$out/COMMIT"
mkdir -p "$root/dist"
archive="$root/dist/super-engineer-x86_64.tar.gz"
# Without the Mac's own file attributes, which tar on Linux warns about.
COPYFILE_DISABLE=1 tar --no-xattrs -czf "$archive" -C "$out" COMMIT app mcp-server frontend admin-frontend
(cd "$root/dist" && shasum -a 256 super-engineer-x86_64.tar.gz > super-engineer-x86_64.tar.gz.sha256)
ls -lh "$archive"

if [ "$PUBLISH" = yes ]; then
  gh release create "$tag" "$archive" "$archive.sha256" --repo "$(git -C "$root" remote get-url origin)" \
    --target "$commit" --title "$tag" --notes "Prebuilt box for commit $commit (x86_64 Linux)."
  echo "Published $tag."
else
  echo "Not published. Built from $commit."
fi
