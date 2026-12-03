"""Shared client for the suites: MCP calls to the local XP with an access token, from MCP_TOKEN or through the device flow as
MCP_E2E_USER with MCP_SCOPE, and PASS/FAIL output."""
import base64
import html.parser
import json
import os
import re
import sys
import urllib.error
import urllib.parse
import urllib.request

E2E_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
XP_URL = os.environ.get("XP_URL", "http://localhost:8080")
MCP_URL = os.environ.get("MCP_URL", XP_URL + "/api/system:mcp")
GQL_URL = XP_URL + "/api/com.enonic.app.guillotine:graphql"
USER = os.environ.get("MCP_E2E_USER", "mcp-alice")
SCOPE = os.environ.get("MCP_SCOPE", "read:content")
CALLER = os.environ.get("MCP_CALLER") or USER
PREFIX = "com.enonic.app.guillotine__"
GROUPS = {
    "content": ["list-projects", "describe-type"],
    "graphql": ["query"],
    "references": ["find-unreferenced", "find-broken-references"],
}
MAX_RESULT_CHARS = int(os.environ.get("MCP_MAX_RESULT_CHARS", "20000"))
JAVA_NAME = re.compile(r"\b[a-z]+(\.[a-z0-9_]+)+\.[A-Z]\w+|Exception\b|\bat [a-z]+\.")

failures = 0
sizes = []


def load_expected():
    with open(os.path.join(E2E_DIR, "fixtures/expected.json")) as f:
        return json.load(f)


def load_dataset():
    with open(os.path.join(E2E_DIR, "fixtures/dataset-app/src/main/resources/dataset/dataset.json")) as f:
        return json.load(f)


def passwords():
    """Passwords of the dataset users and su, with the same overrides the dataset app applies: password.<login>=... in its config
    file, then MCP_E2E_PASSWORD for MCP_E2E_USER."""
    result = {u["login"]: u["password"] for u in load_dataset()["users"]}
    dataset_cfg = os.path.join(os.environ.get("XP_HOME", ""), "config", "com.example.mcpdataset.cfg")
    if os.environ.get("XP_HOME") and os.path.isfile(dataset_cfg):
        with open(dataset_cfg) as f:
            for line in f:
                key, _, value = line.strip().partition("=")
                if key.strip().startswith("password.") and value:
                    result[key.strip()[len("password."):]] = value.strip()
    if os.environ.get("MCP_E2E_USER") and os.environ.get("MCP_E2E_PASSWORD"):
        result[os.environ["MCP_E2E_USER"]] = os.environ["MCP_E2E_PASSWORD"]
    result["su"] = os.environ.get("XP_SU_PASSWORD", "mcp-e2e-local")
    return result


def login(user, password=None):
    """Signs a user in to the system ID provider; returns the session cookie."""
    body = json.dumps({"action": "login", "user": user, "password": password or passwords()[user]}).encode()
    request = urllib.request.Request(XP_URL + "/_/idprovider/system", body, {"Content-Type": "application/json"})
    with urllib.request.urlopen(request) as response:
        answer = json.load(response)
        cookies = [v.split(";", 1)[0] for k, v in response.getheaders() if k.lower() == "set-cookie" and v.startswith("JSESSIONID=")]
    if not answer.get("authenticated") or not cookies:
        sys.exit("Sign-in as %s failed: %s" % (user, answer))
    return cookies[-1]


def logout(cookie):
    try:
        urllib.request.urlopen(urllib.request.Request(XP_URL + "/_/idprovider/system/logout", headers={"Cookie": cookie})).read()
    except urllib.error.HTTPError:
        pass  # the logout redirect lands on a page that needs a session; the session is ended either way


def check(name, ok, detail=""):
    global failures
    print(("PASS  " if ok else "FAIL  ") + "[" + CALLER + "] " + name +
          ("" if ok or detail == "" else "  -- " + str(detail)[:700]))
    if not ok:
        failures += 1
    return ok


def info(line):
    print("      " + line)


def finish(suite):
    print("%s [%s]: %d failure(s)" % (suite, CALLER, failures))
    sys.exit(1 if failures else 0)


def rpc(method, params, name="", cookie=None, token=None):
    """One JSON-RPC request to the MCP endpoint; returns (raw text, parsed JSON or None). HTTP errors return their body too."""
    _, _, raw = post_rpc(method, params, name, cookie, token)
    try:
        return raw, json.loads(raw)
    except ValueError:
        return raw, None


def post_rpc(method, params, name="", cookie=None, token=None):
    """One JSON-RPC request to the MCP endpoint; returns (HTTP status, response headers, raw text). Without cookie and token it
    sends the default token (see default_token); with either, only what is passed, "" for none."""
    params = dict(params)
    params["_meta"] = {
        "io.modelcontextprotocol/protocolVersion": "2026-07-28",
        "io.modelcontextprotocol/clientInfo": {"name": "mcp-e2e", "version": "1.0"},
        "io.modelcontextprotocol/clientCapabilities": {},
    }
    headers = {"Content-Type": "application/json", "Accept": "application/json, text/event-stream",
               "MCP-Protocol-Version": "2026-07-28", "Mcp-Method": method}
    if name:
        headers["Mcp-Name"] = name
    if cookie is None and token is None:
        token = default_token()
    if cookie:
        headers["Cookie"] = cookie
    if token:
        headers["Authorization"] = "Bearer " + token
    body = json.dumps({"jsonrpc": "2.0", "id": 1, "method": method, "params": params}).encode()
    try:
        with urllib.request.urlopen(urllib.request.Request(MCP_URL, data=body, headers=headers)) as response:
            return response.status, response.headers, response.read().decode()
    except urllib.error.HTTPError as e:
        return e.code, e.headers, e.read().decode()


def tools_list(cookie=None, token=None):
    return {t["name"]: t for t in rpc("tools/list", {}, cookie=cookie, token=token)[1]["result"]["tools"]}


def call(group, tool, arguments, cookie=None, token=None):
    """Calls a Guillotine tool and returns its result object; a JSON-RPC error comes back as {"rpcError": ...}. Records the size of
    structuredContent (or of the error result) for the size check."""
    name = PREFIX + group + "__" + tool
    raw, response = rpc("tools/call", {"name": name, "arguments": arguments}, name, cookie, token)
    if not response or "result" not in response:
        return {"rpcError": (response or {}).get("error", raw[:300])}
    result = response["result"]
    measured = result.get("structuredContent", {k: result[k] for k in ("content", "isError") if k in result})
    sizes.append((tool, len(json.dumps(measured, separators=(",", ":"), ensure_ascii=False)), len(raw)))
    return result


def ok(result):
    return "structuredContent" in result and not result.get("isError")


def sc(result):
    return result.get("structuredContent", {}) if ok(result) else {}


def error_text(result):
    if result.get("isError") and result.get("content"):
        return result["content"][0].get("text", "")
    return ""


def show(result):
    """Short form of a result for failure details."""
    return error_text(result) or json.dumps(result.get("structuredContent", result), ensure_ascii=False)[:500]


def readable_error(result, *words):
    """isError with a plain-language text: no JSON, no Java class names or stack frames, and every given word in it."""
    text = error_text(result)
    return (result.get("isError") is True and bool(text) and not text.lstrip().startswith("{") and not JAVA_NAME.search(text)
            and all(w in text for w in words))


def walk(group, tool, arguments, list_key, max_pages=50):
    """Follows nextCursor to the end; returns (items, pages, structured results, error text)."""
    items, cursor, pages, results = [], None, 0, []
    while pages < max_pages:
        args = dict(arguments)
        if cursor:
            args["cursor"] = cursor
        r = call(group, tool, args)
        if not ok(r):
            return items, pages, results, show(r)
        s = r["structuredContent"]
        results.append(s)
        items += s.get(list_key, [])
        pages += 1
        cursor = s.get("nextCursor")
        if not cursor:
            break
    return items, pages, results, ""


def check_sizes():
    if not sizes:
        return
    biggest = max(sizes, key=lambda item: item[1])
    check("every result <= %d chars (%d calls; largest %s: %d, whole response %d)"
          % (MAX_RESULT_CHARS, len(sizes), biggest[0], biggest[1], biggest[2]),
          all(size <= MAX_RESULT_CHARS for _, size, _ in sizes))


def gql(query, variables=None, cookie=None):
    """Guillotine's HTTP GraphQL API, outside MCP."""
    headers = {"Content-Type": "application/json"}
    if cookie:
        headers["Cookie"] = cookie
    request = urllib.request.Request(GQL_URL, json.dumps({"query": query, "variables": variables or {}}).encode(), headers)
    with urllib.request.urlopen(request) as response:
        return json.load(response)


def leaf(path):
    return path.rsplit("/", 1)[-1]


def get_json(url):
    with urllib.request.urlopen(url) as response:
        return json.load(response)


def protected_resource():
    """The protected resource metadata (RFC 9728) of the MCP endpoint."""
    path = urllib.parse.urlsplit(MCP_URL).path
    return get_json(XP_URL + "/.well-known/oauth-protected-resource" + path)


def authorization_server():
    """The metadata (RFC 8414) of the first authorization server the MCP endpoint names."""
    issuer = urllib.parse.urlsplit(protected_resource()["authorization_servers"][0])
    return get_json("%s://%s/.well-known/oauth-authorization-server%s" % (issuer.scheme, issuer.netloc, issuer.path.rstrip("/")))


_tokens = {}


def token_for(user, scope=None):
    """An access token for the MCP endpoint as a dataset user (or su) from the device flow, with MCP_SCOPE unless scope is given;
    one per user and scope for the whole run. Exits when XP refuses it."""
    key = (user, SCOPE if scope is None else scope)
    if key not in _tokens:
        try:
            _tokens[key] = access_token(user, key[1])["access_token"]
        except TokenError as e:
            sys.exit("No token for %s with scope %r: %s" % (user, key[1], e))
    return _tokens[key]


def default_token():
    """MCP_TOKEN, else a token for MCP_E2E_USER."""
    return os.environ.get("MCP_TOKEN") or token_for(USER)


class TokenError(Exception):
    """XP refused a step of the device flow; the message holds its OAuth error."""


def _form(url, fields, cookie=None):
    headers = {"Content-Type": "application/x-www-form-urlencoded"}
    if cookie:
        headers["Cookie"] = cookie
    request = urllib.request.Request(url, urllib.parse.urlencode(fields, doseq=True).encode(), headers)
    try:
        with urllib.request.urlopen(request) as response:
            return response.status, response.read().decode()
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()


def _oauth(url, fields=None, body=None):
    """POSTs a form (or a JSON body) to an OAuth endpoint and returns the JSON answer; raises TokenError on an OAuth error."""
    if body is not None:
        request = urllib.request.Request(url, json.dumps(body).encode(), {"Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(request) as response:
                status, raw = response.status, response.read().decode()
        except urllib.error.HTTPError as e:
            status, raw = e.code, e.read().decode()
    else:
        status, raw = _form(url, fields)
    try:
        answer = json.loads(raw)
    except ValueError:
        raise TokenError("%s answered %d: %s" % (url, status, raw[:200]))
    if status >= 400 or "error" in answer:
        raise TokenError("%s: %s" % (answer.get("error", status), answer.get("error_description", raw[:200])))
    return answer


class _ApproveForm(html.parser.HTMLParser):
    """The fields the consent form posts when the user approves: hidden inputs and checked scope boxes, plus approve=true."""

    def __init__(self):
        super().__init__()
        self.forms, self._current = [], None

    def handle_starttag(self, tag, attrs):
        a = dict(attrs)
        if tag == "form":
            self._current = {"fields": [], "approve": False}
            self.forms.append(self._current)
        elif self._current is not None and tag == "input" and a.get("name"):
            if a.get("type") == "hidden" or (a.get("type") == "checkbox" and "checked" in a):
                self._current["fields"].append((a["name"], a.get("value", "")))
        elif self._current is not None and tag == "button" and a.get("name") == "approve" and a.get("value") == "true":
            self._current["approve"] = True

    def handle_endtag(self, tag):
        if tag == "form":
            self._current = None


def access_token(user, scope="", resource=None, password=None):
    """The token response (access_token, scope, ...) for a dataset user from the device flow, the way a CLI gets one: a
    self-registered client asks for a device code with scope and resource (MCP_URL by default, "" for none), the user approves on the
    consent page with a session, and the client exchanges the device code. Raises TokenError when XP refuses a step."""
    server = authorization_server()
    resource = MCP_URL if resource is None else resource
    grant = "urn:ietf:params:oauth:grant-type:device_code"
    registration = {"client_name": "mcp-e2e", "grant_types": [grant, "refresh_token"], "token_endpoint_auth_method": "none",
                    "redirect_uris": ["http://127.0.0.1:1/callback"]}
    if scope:
        registration["scope"] = scope
    client_id = _oauth(server["registration_endpoint"], body=registration)["client_id"]
    fields = {"client_id": client_id}
    if scope:
        fields["scope"] = scope
    if resource:
        fields["resource"] = resource
    device = _oauth(server["device_authorization_endpoint"], fields)

    cookie = login(user, password)
    try:
        status, page = _get(device["verification_uri_complete"], cookie)
        parser = _ApproveForm()
        parser.feed(page)
        form = next((f for f in parser.forms if f["approve"]), None)
        if status != 200 or form is None:
            raise TokenError("no consent form for %s at %s (HTTP %d)" % (user, device["verification_uri_complete"], status))
        status, page = _form(device["verification_uri"], form["fields"] + [("approve", "true")], cookie)
        if status != 200:
            raise TokenError("approving the device code as %s failed (HTTP %d): %s" % (user, status, page[:200]))
    finally:
        logout(cookie)
    return _oauth(server["token_endpoint"], {"grant_type": grant, "device_code": device["device_code"], "client_id": client_id})


def _get(url, cookie):
    try:
        with urllib.request.urlopen(urllib.request.Request(url, headers={"Cookie": cookie})) as response:
            return response.status, response.read().decode()
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()


def jwt_claims(token):
    """The claims of a JWT, unverified; for output only."""
    part = token.split(".")[1]
    return json.loads(base64.urlsafe_b64decode(part + "=" * (-len(part) % 4)))
