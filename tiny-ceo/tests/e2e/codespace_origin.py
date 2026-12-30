"""Test the private-preview exception against actual Nginx and Java services."""
import json
import os
from http.cookies import SimpleCookie
import urllib.error
import urllib.request

origin = f"https://{os.environ['CODESPACE_NAME']}-8080.app.github.dev"
base = {
    "Host": "localhost:8080",
    "Origin": "https://localhost:8080",
    "Sec-Fetch-Site": "same-origin",
    "Referer": origin + "/",
    "X-Tiny-Request": "1",
    "Content-Type": "application/json",
}

def request(path, body, overrides):
    headers = dict(base)
    for key, value in overrides.items():
        if value is None:
            headers.pop(key, None)
        else:
            headers[key] = value
    req = urllib.request.Request("http://127.0.0.1:8080" + path, data=body, headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=20) as response:
            return response.status, response.headers, response.read()
    except urllib.error.HTTPError as error:
        return error.code, error.headers, error.read()

# Each failed provenance check is independently rejected.
invalid = (
    {"Host": "other.local:8080"},
    {"Origin": "https://wrong.local"},
    {"Sec-Fetch-Site": "cross-site"},
    {"Sec-Fetch-Site": None},
    {"Referer": origin + ".evil.test/"},
    {"Referer": "https://evil.test/"},
    {"Referer": None},
    {"X-Tiny-Request": None},
)
for overrides in invalid:
    status, _, _ = request("/api/v1/guest-sessions", b"{}", overrides)
    assert status == 403, (overrides.keys(), status)

status, headers, _ = request("/api/v1/guest-sessions", b"{}", {})
assert status == 200, status
cookies = SimpleCookie()
for value in headers.get_all("Set-Cookie", []):
    cookies.load(value)
assert cookies, "Expected a session cookie"
cookie = "; ".join(f"{key}={value.value}" for key, value in cookies.items())
body = b'{"query":"query { office { birbs { id } } }"}'
status, _, data = request("/graphql", body, {"Cookie": cookie})
payload = json.loads(data)
assert status == 200 and not payload.get("errors"), (status, payload.get("errors"))
assert isinstance(payload["data"]["office"]["birbs"], list)
for overrides in (*invalid, {"Origin": None}, {"Referer": origin}):
    status, _, _ = request("/graphql", body, {"Cookie": cookie} | overrides)
    assert status == 403, (overrides.keys(), status)

# Exact canonical Origin continues to be accepted.
status, _, _ = request("/api/v1/guest-sessions", b"{}", {"Origin": origin})
assert status == 200, status
print("PASS private Codespaces origin and CSRF checks")
