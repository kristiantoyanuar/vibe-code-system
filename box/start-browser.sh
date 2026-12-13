#!/usr/bin/env bash
# The browser add-on's start: the runner first, then the normal box. The runner is optional: if it stops, the box goes
# on and /api/health says "browser": "DOWN".
set -euo pipefail
gosu nobody node /opt/screen-runner/runner.mjs &
exec start-box
