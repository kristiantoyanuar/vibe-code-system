#!/usr/bin/env bash
# Render the location-specific auth settings for either box installation.
# /mcp never asks for the install password and always passes Authorization on: the MCP server checks every request
# itself (an access token, or OAuth where an issuer is set) and refuses the rest (docs/mcp-access-design.md).
set -euo pipefail

oauth=""
if [ -n "${MCP_BOX_OAUTH_ISSUER:-}${MCP_OAUTH_ISSUER:-}" ]; then oauth=on; fi
printf '%s\n' 'auth_basic off;' 'proxy_set_header Authorization $http_authorization;' "proxy_set_header X-Mcp-OAuth ${oauth:-\"\"};"
