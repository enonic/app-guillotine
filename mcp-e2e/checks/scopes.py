#!/usr/bin/env python3
"""The scope every group declares, read:content, for callers with an XP access token. Needs an XP that reads scopes from MCP
descriptors and checks them; the tokens come from the device flow as MCP_E2E_USER.
- The protected resource metadata of the MCP endpoint offers read:content.
- A token with read:content, or with a scope that includes it (content, read, admin), uses every group as its user.
- A token with read:repo only is refused with 403 insufficient_scope naming read:content.
- A session and an anonymous caller are not limited by scopes."""
import os
import sys

sys.dont_write_bytecode = True  # keep __pycache__ out of the source tree
from xpmcp import (GROUPS, PREFIX, TokenError, access_token, call, check, finish, info, jwt_claims, login, logout,  # noqa: E402
                   ok, post_rpc, protected_resource, sc, show)

USER = os.environ.get("MCP_E2E_USER", "mcp-alice")
CALLS = {
    "content": ("list-projects", {}),
    "graphql": ("query", {"query": "{ guillotine { queryDsl(query: {matchAll: {}}, first: 1) { _path } } }"}),
    "references": ("find-unreferenced", {"count": 1}),
}

offered = protected_resource().get("scopes_supported", [])
info("scopes_supported of the MCP endpoint: %s" % offered)
check("the MCP endpoint's resource metadata offers read:content", "read:content" in offered, offered)


def token(scope, resource=None):
    try:
        answer = access_token(USER, scope, resource)
    except TokenError as e:
        check("token with %s for %s" % (scope, USER), False, e)
        return None
    claims = jwt_claims(answer["access_token"])
    info("token with %s: scope %r, aud %s" % (scope, claims.get("scope"), claims.get("aud")))
    return answer["access_token"]


for scope in ("read:content", "content", "read", "admin"):
    bearer = token(scope)
    if not bearer:
        continue
    for group, (tool, arguments) in CALLS.items():
        r = call(group, tool, arguments, cookie="", token=bearer)
        check("token with %s: %s works" % (scope, tool), ok(r), show(r))
    caller = sc(call("content", "list-projects", {}, cookie="", token=bearer)).get("caller", {})
    check("token with %s: list-projects names %s" % (scope, USER), caller.get("key") == "user:system:" + USER, caller)

# A self-registered client may ask only for the scopes some API on the resource accepts, so a token without read:content comes
# from a request without resource: its audience is XP's issuer name, which the MCP endpoint's mapping accepts.
bearer = token("read:repo", resource="")
if bearer:
    for group, (tool, _) in CALLS.items():
        name = PREFIX + group + "__" + tool
        status, headers, raw = post_rpc("tools/call", {"name": name, "arguments": CALLS[group][1]}, name, cookie="", token=bearer)
        challenge = headers.get("WWW-Authenticate", "") if headers else ""
        check("token with read:repo only: %s -> 403 insufficient_scope naming read:content" % tool,
              status == 403 and 'error="insufficient_scope"' in challenge and "read:content" in challenge,
              "HTTP %d, WWW-Authenticate: %r, body: %s" % (status, challenge, raw[:200]))
info("not covered: a token without scopes; a self-registered client must ask for one where the resource offers scopes")

session = login(USER)
try:
    r = call("content", "list-projects", {}, cookie=session, token="")
    check("a session is not limited by scopes", ok(r) and sc(r).get("caller", {}).get("key") == "user:system:" + USER, show(r))
finally:
    logout(session)
r = call("content", "list-projects", {}, cookie="", token="")
check("an anonymous caller is not limited by scopes", ok(r), show(r))
check("all groups covered", sorted(CALLS) == sorted(GROUPS), sorted(CALLS))

finish("scopes")
