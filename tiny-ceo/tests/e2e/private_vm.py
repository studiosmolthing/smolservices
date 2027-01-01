"""Test the real private HTTPS edge against the actual Tiny CEO services."""
import base64
import concurrent.futures
import json
import os
import ssl
from http.cookies import SimpleCookie
from urllib.error import HTTPError
from urllib.request import Request, urlopen

BASE = "https://localhost"
TLS = ssl.create_default_context(cafile=os.environ["TINY_VM_CA"])
TOKEN = base64.b64encode(("ceo:" + os.environ["TINY_VM_TEST_PASSWORD"]).encode()).decode()

def request(path, body=None, headers=None, authorized=True):
    headers = dict(headers or {})
    if authorized:
        headers["Authorization"] = "Basic " + TOKEN
    try:
        with urlopen(Request(BASE + path, data=body, headers=headers), context=TLS, timeout=20) as result:
            return result.status, result.headers, result.read()
    except HTTPError as error:
        return error.code, error.headers, error.read()

for path in ("/", "/health/ready", "/manifest.webmanifest", "/sw.js", "/graphql",
             "/api/v1/guest-sessions", "/events"):
    assert request(path, authorized=False)[0] == 401, path

assert request("/")[0] == 200
assert request("/health/ready")[0] == 200
status, _, data = request("/manifest.webmanifest")
assert status == 200 and json.loads(data)["display"] == "standalone"
assert request("/sw.js")[0] == 200
assert request("/icon-192.png")[0] == 200

headers = {"Content-Type": "application/json", "Origin": BASE, "X-Tiny-Request": "1"}
status, result_headers, _ = request("/api/v1/guest-sessions", b"{}", headers)
assert status == 200, status
cookies = SimpleCookie()
for value in result_headers.get_all("Set-Cookie", []):
    cookies.load(value)
assert cookies and all(cookie["secure"] and cookie["httponly"]
                       for cookie in cookies.values()), "Expected Secure HttpOnly session cookie"
headers["Cookie"] = "; ".join(f"{key}={cookie.value}" for key, cookie in cookies.items())
query = b'{"query":"query { office { birbs { id } } }"}'
status, _, data = request("/graphql", query, headers)
payload = json.loads(data)
assert status == 200 and not payload.get("errors"), status
assert isinstance(payload["data"]["office"]["birbs"], list)

assert request("/graphql", query, headers | {"Origin": "https://not-the-office.example"})[0] == 403
assert request("/graphql", query, headers, authorized=False)[0] == 401
print("PASS private HTTPS, PWA assets, authentication, cookies, real API and CSRF checks")


# Exercise actual ingress throttling without creating more sessions (no CSRF marker).
# The VM is disposable; this is deliberately last to avoid starving other tests.
def flood(_):
    code, result_headers, _ = request("/api/v1/guest-sessions?check=TINYCEOGUARD_QUERY_CANARY",
        b'{"probe":"TINYCEOGUARD_BODY_CANARY"}', {
        "Content-Type": "application/json", "Origin": BASE,
        "X-Guard-Canary": "TINYCEOGUARD_HEADER_CANARY",
    })
    assert code in (403, 429), code
    if code == 429:
        assert result_headers.get("Retry-After") == "10"
    return code

with concurrent.futures.ThreadPoolExecutor(max_workers=8) as executor:
    statuses = list(executor.map(flood, range(30)))
assert 429 in statuses, "Expected ingress to rate-limit"
print("PASS rate-limited private HTTPS requests")
