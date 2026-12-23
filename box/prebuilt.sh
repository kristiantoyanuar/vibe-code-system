# Sourced by native-install.sh: gets the archive that box/build-release.sh made, so that a small machine does not have
# to compile. Kept apart so that box/prebuilt-check.sh can run it on its own.
#
# PREBUILT: empty  download the release of the commit that is checked out, and build here when there is none
#           no     always build here
#           <file> use this archive, with <file>.sha256 beside it
# RELEASE_URL: where the releases are (default: the releases of the repository's origin).

PREBUILT_NAME=super-engineer-x86_64.tar.gz

prebuilt_checksum() { # prebuilt_checksum archive
  [ -f "$1.sha256" ] && [ "$(sha256sum "$1" | awk '{print $1}')" = "$(awk '{print $1; exit}' "$1.sha256")" ]
}

# prebuilt_fetch repository folder: unpacks into the folder and answers 0, or answers 1 (build here). An archive that
# is there but does not match its checksum, or that was asked for by name and cannot be used, stops the installer.
prebuilt_fetch() {
  local src="$1" dir="$2" archive commit url
  [ "${PREBUILT:-}" != no ] || return 1
  if [ "$(uname -m)" != x86_64 ]; then
    [ -z "${PREBUILT:-}" ] || die "The prebuilt archive is for x86_64; this machine is $(uname -m)."
    return 1
  fi
  if [ -n "${PREBUILT:-}" ]; then
    archive="$PREBUILT"
    [ -f "$archive" ] || die "No such archive: $archive"
    prebuilt_checksum "$archive" || die "$archive does not match $archive.sha256."
  else
    commit=$(git -C "$src" rev-parse HEAD 2>/dev/null) || return 1
    # Changes made on this machine would be silently left out of a downloaded build.
    [ -z "$(git -C "$src" status --porcelain --untracked-files=no)" ] || return 1
    url=${RELEASE_URL:-}
    if [ -z "$url" ]; then
      url=$(git -C "$src" remote get-url origin 2>/dev/null) || return 1
      case "$url" in https://github.com/*) url="${url%.git}/releases/download" ;; *) return 1 ;; esac
    fi
    url="$url/build-${commit:0:12}/$PREBUILT_NAME"
    archive="$dir/$PREBUILT_NAME"
    curl -fsSL "$url" -o "$archive" 2>/dev/null && curl -fsSL "$url.sha256" -o "$archive.sha256" 2>/dev/null || return 1
    prebuilt_checksum "$archive" || die "The download of $url does not match its checksum. Run again, or PREBUILT=no."
  fi
  mkdir -p "$dir/unpacked"
  tar -xzf "$archive" -C "$dir/unpacked" || die "Could not unpack $archive."
  if [ -z "${PREBUILT:-}" ] && [ "$(cat "$dir/unpacked/COMMIT")" != "$commit" ]; then
    die "The archive was built from another commit than $commit. Run again with PREBUILT=no."
  fi
}
