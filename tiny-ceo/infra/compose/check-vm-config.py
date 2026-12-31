"""Fail closed on the resolved private VM Compose config without printing secrets."""
import json
import re
import sys

config = json.load(sys.stdin)
services = config["services"]

def require(condition, reason):
    if not condition:
        raise SystemExit(reason)

require(config["name"] == "tiny-ceo-vm", "Use the isolated tiny-ceo-vm project.")
require(set(services) == {
    "mysql", "platform-service", "graphql-service", "event-worker", "office-app", "caddy"
}, "Unexpected preview services.")
for name, service in services.items():
    require(service.get("restart") == "unless-stopped" and service.get("mem_limit")
            and service.get("cpus"), "Missing resource/restart limits: " + name)
    if name != "caddy":
        require(not service.get("ports"), "An internal service publishes a port: " + name)

ports = services["caddy"].get("ports", [])
require(len(ports) == 2 and
        {(str(port["published"]), int(port["target"])) for port in ports} ==
        {("80", 80), ("443", 443)}, "Only the HTTPS gateway may publish 80/443.")

require(set(services["caddy"].get("networks", {})) == {"edge"}
        and set(services["office-app"].get("networks", {})) == {"default", "edge"}
        and all("edge" not in services[name].get("networks", {}) for name in (
            "mysql", "platform-service", "graphql-service", "event-worker"
        )), "Only the office ingress may share the HTTPS gateway network.")

edge = services["caddy"]["environment"]
host = edge.get("TINY_CEO_HOST") or ""
labels = host.split(".")
require(len(host) <= 253 and len(labels) >= 2
        and all(re.fullmatch(r"[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?", label) for label in labels)
        and re.fullmatch(r"[a-z][a-z0-9-]*", labels[-1])
        and labels[-1] not in {"localhost", "local", "internal", "invalid", "test", "example", "arpa"},
        "Set a publicly resolvable lowercase hostname, without scheme, port, or path.")
# Compose config serializes literal dollar signs as pairs for re-interpolation.
# Accept only the original bcrypt format or exactly its fully escaped rendering;
# the original .env.vm is still used for runtime (never the rendered config).
password_hash = edge.get("TINY_CEO_BASIC_HASH") or ""
if password_hash.count("$$") == 3:
    password_hash = password_hash.replace("$$", "$")
require(re.fullmatch(r"\$2[aby]\$[0-9]{2}\$[./A-Za-z0-9]{53}", password_hash) is not None,
        "Use a bcrypt password hash, not a plaintext password.")
platform = services["platform-service"]["environment"]
gateway = services["graphql-service"]["environment"]
require(platform.get("PUBLIC_DEMO") == "false" and platform.get("COOKIE_SECURE") == "true"
        and platform.get("PUBLIC_ORIGIN") == gateway.get("PUBLIC_ORIGIN") == "https://" + host,
        "Expected private mode, secure cookies and exact HTTPS origin.")
require(not any(platform.get(key) for key in (
    "CEO_GOOGLE_CLIENT_ID", "CEO_GOOGLE_CLIENT_SECRET", "CEO_GOOGLE_SUBJECT"
)), "The synthetic preview must not use the CEO's identity.")

db = services["mysql"]["environment"]
worker = services["event-worker"]["environment"]
require(re.fullmatch(r"[a-f0-9]{64}", db.get("MYSQL_PASSWORD") or "") is not None
        and re.fullmatch(r"[a-f0-9]{64}", db.get("MYSQL_ROOT_PASSWORD") or "") is not None
        and re.fullmatch(r"[a-f0-9]{64}", platform.get("WORKER_TOKEN") or "") is not None
        and db["MYSQL_PASSWORD"] == platform.get("DB_PASSWORD")
        and platform["WORKER_TOKEN"] == worker.get("WORKER_TOKEN")
        and len({db["MYSQL_PASSWORD"], db["MYSQL_ROOT_PASSWORD"], platform["WORKER_TOKEN"]}) == 3,
        "Generate three distinct 32-byte hex secrets in .env.vm.")
require(config["volumes"]["mysql-data"].get("name") == "tiny-ceo-vm_mysql-data"
        and not config["volumes"]["mysql-data"].get("external"),
        "Use a separate named MySQL volume, never an existing owner database.")
print("Private VM configuration is valid.")
