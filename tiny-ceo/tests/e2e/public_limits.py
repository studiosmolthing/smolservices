"""Run last against disposable Compose, not production; intentionally triggers admission 429s.

Requests omit the CSRF marker on purpose, so no accounts/messages are created.
Vary spoofed forwarded IP headers to ensure they cannot bypass ingress peer budgets.
"""
import concurrent.futures
import os
import urllib.error
import urllib.request

ORIGIN = os.getenv("TINY_ORIGIN", "http://localhost:8080")

def denied_request(index, path):
    request = urllib.request.Request(ORIGIN + path, data=b"{}", headers={
        "Origin": ORIGIN,
        "Content-Type": "application/json",
        "X-Forwarded-For": f"192.0.2.{index % 250 + 1}",
    })
    try:
        with urllib.request.urlopen(request, timeout=20) as response:
            raise AssertionError(f"Unexpected response {response.status}")
    except urllib.error.HTTPError as error:
        assert error.code in (403, 429), (path, error.code)
        if error.code == 429:
            assert error.headers.get("Retry-After") == "10"
        return error.code

def flood(path, count):
    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as executor:
        results = list(executor.map(lambda i: denied_request(i, path), range(count)))
    assert 429 in results, (path, results)
    print(f"PASS {path}: bounded peer ingress ({results.count(429)} of {count} denied by rate/concurrency limit)")

if __name__ == "__main__":
    flood("/api/v1/guest-sessions", 30)
    flood("/graphql", 70)
