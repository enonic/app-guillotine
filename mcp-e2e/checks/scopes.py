#!/usr/bin/env python3
"""The scope every tool declares, cms.read, for callers with an XP access token. Needs an XP that reads scopes on MCP tools
and checks them per call; the tokens come from the device flow as MCP_E2E_USER.
- The protected resource metadata of the MCP endpoint offers cms.read.
- A token with cms.read, or with a scope that includes it (cms, xp.read, global), uses every tool as its user.
- A call without a token is challenged with 401 pointing to that metadata.
- A token without cms.read calls no tool: XP either issues no such token for the endpoint, or lets it list the tools and
  refuses every call with 403 insufficient_scope naming cms.read."""
import os
import sys

sys.dont_write_bytecode = True  # keep __pycache__ out of the source tree
from xpmcp import (PREFIX, TOOLS, TokenError, access_token, call, check, finish, info, jwt_claims, ok, post_rpc,  # noqa: E402
                   protected_resource, sc, show)

USER = os.environ.get("MCP_E2E_USER", "mcp-alice")
CALLS = [
    ("list-projects", {}),
    ("describe-type", {}),
    ("query", {"query": "{ guillotine { queryDsl(query: {matchAll: {}}, first: 1) { _path } } }"}),
    ("find-unreferenced", {"count": 1}),
    ("find-broken-references", {"path": "/landings"}),
]

offered = protected_resource().get("scopes_supported", [])
info("scopes_supported of the MCP endpoint: %s" % offered)
check("the MCP endpoint's resource metadata offers cms.read", "cms.read" in offered, offered)

status, headers, raw = post_rpc("tools/list", {}, cookie="", token="")
challenge = headers.get("WWW-Authenticate", "") if headers else ""
info("challenge without a token: %r" % challenge)
check("a call without a token -> 401 Bearer challenge with resource_metadata",
      status == 401 and challenge.startswith("Bearer") and "resource_metadata=" in challenge,
      "HTTP %d, WWW-Authenticate: %r" % (status, challenge))


def token(scope, resource=None):
    try:
        answer = access_token(USER, scope, resource)
    except TokenError as e:
        check("token with %s for %s" % (scope, USER), False, e)
        return None
    claims = jwt_claims(answer["access_token"])
    info("token with %s: scope %r, aud %s" % (scope, claims.get("scope"), claims.get("aud")))
    return answer["access_token"]


for scope in ("cms.read", "cms", "xp.read", "global"):
    bearer = token(scope)
    if not bearer:
        continue
    for tool, arguments in CALLS:
        r = call(tool, arguments, cookie="", token=bearer)
        check("token with %s: %s works" % (scope, tool), ok(r), show(r))
    caller = sc(call("list-projects", {}, cookie="", token=bearer)).get("caller", {})
    check("token with %s: list-projects names %s" % (scope, USER), caller.get("key") == "user:system:" + USER, caller)

try:
    refused = access_token(USER, "app.read")["access_token"]
except TokenError as e:
    refused = None
    check("a token with app.read only is not issued for the MCP endpoint", "invalid_scope" in str(e), e)
if refused:
    status, _, raw = post_rpc("tools/list", {}, cookie="", token=refused)
    check("token with app.read only: tools/list -> 200 with Guillotine's tools", status == 200 and PREFIX in raw,
          "HTTP %d, body: %s" % (status, raw[:200]))
    for tool, arguments in CALLS:
        name = PREFIX + tool
        status, headers, raw = post_rpc("tools/call", {"name": name, "arguments": arguments}, name, cookie="", token=refused)
        challenge = headers.get("WWW-Authenticate", "") if headers else ""
        check("token with app.read only: %s -> 403 insufficient_scope naming cms.read" % tool,
              status == 403 and 'error="insufficient_scope"' in challenge and "cms.read" in challenge,
              "HTTP %d, WWW-Authenticate: %r, body: %s" % (status, challenge, raw[:200]))
info("not covered: a token without scopes; a self-registered client must ask for one where the resource offers scopes")
covered = {tool for tool, _ in CALLS}
check("all tools covered", covered == TOOLS, sorted(covered))

finish("scopes")
