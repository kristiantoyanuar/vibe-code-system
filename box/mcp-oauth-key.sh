#!/usr/bin/env bash
# Create the box's private signing key once. Keep it outside the Git copy and database export.
set -euo pipefail
umask 077

file="${1:?OAuth signing key file is required}"
owner="${2:?OAuth signing key owner is required}"
if [ -f "$file" ]; then exit 0; fi
install -d -m 755 "$(dirname "$file")"
temporary=$(mktemp "$(dirname "$file")/.signing-key.XXXXXX")
trap 'rm -f "$temporary"' EXIT
openssl genpkey -quiet -algorithm RSA -pkeyopt rsa_keygen_bits:3072 -out "$temporary"
chown "$owner" "$temporary"
if ! ln "$temporary" "$file" 2>/dev/null; then
  [ -f "$file" ]
fi
