#!/usr/bin/env bash
# Gets an XP access token for a dataset user through the device flow and prints it, for MCP_TOKEN or an Authorization header.
# usage: token.sh [scope [user [password]]]      default: no scope, MCP_E2E_USER / MCP_E2E_PASSWORD; the resource is MCP_URL
set -euo pipefail
source "$(dirname "$0")/xp-env.sh"
cd "$MCP_E2E_DIR/checks"
python3 -B - "${1:-}" "${2:-$MCP_E2E_USER}" "${3:-$MCP_E2E_PASSWORD}" <<'PY'
import sys
from xpmcp import TokenError, access_token
try:
    print(access_token(sys.argv[2], sys.argv[1], password=sys.argv[3])["access_token"])
except TokenError as e:
    sys.exit("No token: %s" % e)
PY
