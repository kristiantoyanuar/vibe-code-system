#!/usr/bin/env bash
# Render the location-specific auth settings for either box installation.
set -euo pipefail

if [ -n "${MCP_BOX_OAUTH_ISSUER:-}${MCP_OAUTH_ISSUER:-}" ]; then
  printf '%s\n' 'auth_basic off;' 'proxy_set_header Authorization $http_authorization;' 'proxy_set_header X-Mcp-OAuth on;'
else
  printf '%s\n' 'proxy_set_header Authorization "";' 'proxy_set_header X-Mcp-OAuth "";'
fi
