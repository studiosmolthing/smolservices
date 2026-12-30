"""Normalize Codespaces' rewritten HTTP Origin only on private previews."""
import os
from pathlib import Path
import re

root = Path(__file__).resolve().parents[2]
name = os.getenv("CODESPACE_NAME", "")
if (os.getenv("CODESPACES") != "true"
        or not re.fullmatch(r"[a-z0-9](?:[a-z0-9-]{0,56}[a-z0-9])?", name)
        or os.getenv("GITHUB_CODESPACES_PORT_FORWARDING_DOMAIN") != "app.github.dev"
        or os.getenv("PUBLIC_DEMO", "false").lower() != "false"):
    raise SystemExit("Invalid private Codespace configuration.")
origin = f"https://{name}-8080.app.github.dev"
if os.getenv("PUBLIC_ORIGIN") != origin:
    raise SystemExit("Unexpected Codespace public origin.")

source = (root / "office-app/nginx.conf").read_text()
# GitHub's private proxy rewrites host and Origin but retains fetch-site/referrer.
# Match only the exact observed browser provenance; keep all other Origin values.
prefix = (f'map "$http_host/$http_origin/$http_sec_fetch_site/$http_referer" '
          f'$tiny_request_origin {{\n  default $http_origin;\n'
          f'  ~^localhost:8080/https://localhost:8080/same-origin/{re.escape(origin)}/ {origin};\n}}\n')
start = source.index("  location = /events {")
end = source.index("  location = /graphql {", start)

def normalize(section):
    return section.replace("proxy_set_header Origin $http_origin;", "proxy_set_header Origin $tiny_request_origin;")

# Leave the WebSocket validator unchanged; the client retains polling fallback.
rendered = prefix + normalize(source[:start]) + source[start:end] + normalize(source[end:])
output = root / ".codespace/nginx.conf"
output.parent.mkdir(mode=0o700, exist_ok=True)
output.write_text(rendered)
