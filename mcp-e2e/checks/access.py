#!/usr/bin/env python3
"""Who may reach the tools: only a caller with an access token for the MCP endpoint. A call without a token, or with an XP session
cookie only, gets 401 with a Bearer challenge from XP before Guillotine runs. A token as MCP_E2E_USER uses every group as that user,
on draft by default."""
import sys

sys.dont_write_bytecode = True  # keep __pycache__ out of the source tree
from xpmcp import PREFIX, USER, call, check, finish, login, logout, ok, post_rpc, sc, show  # noqa: E402

CALLS = [
    ("content", "list-projects", {}),
    ("content", "describe-type", {}),
    ("graphql", "query", {"query": "{ guillotine { queryDsl(query: {matchAll: {}}, first: 1) { _path } } }"}),
    ("references", "find-unreferenced", {"count": 1}),
    ("references", "find-broken-references", {"path": "/landings"}),
]


def refused(label, **caller):
    status, headers, raw = post_rpc("tools/list", {}, **caller)
    challenge = headers.get("WWW-Authenticate", "") if headers else ""
    check("%s: tools/list -> 401 Bearer challenge" % label, status == 401 and challenge.startswith("Bearer"),
          "HTTP %d, WWW-Authenticate: %r, body: %s" % (status, challenge, raw[:200]))
    for group, tool, arguments in CALLS:
        name = PREFIX + group + "__" + tool
        status, _, raw = post_rpc("tools/call", {"name": name, "arguments": arguments}, name, **caller)
        check("%s: %s -> 401" % (label, tool), status == 401, "HTTP %d, body: %s" % (status, raw[:200]))


for group, tool, arguments in CALLS:
    r = call(group, tool, arguments)
    check("token: %s works" % tool, ok(r), show(r))

r = call("content", "list-projects", {})
check("token: list-projects names %s and defaults to draft" % USER,
      sc(r).get("caller", {}).get("key") == "user:system:" + USER and sc(r).get("defaultBranch") == "draft", show(r))

r = call("graphql", "query", {"query": '{ guillotine { queryDslConnection(query: {matchAll: {}}, first: 0, aggregations: '
                                       '[{name: "m", terms: {field: "modifier"}}]) { totalCount } } }'})
check("token: query aggregates on modifier", ok(r) and not sc(r).get("errors"), show(r))

refused("no token", cookie="", token="")
session = login(USER)
try:
    refused("a session cookie only", cookie=session, token="")
finally:
    logout(session)

finish("access")
