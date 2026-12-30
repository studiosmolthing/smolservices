#!/usr/bin/env bash
# Add CDC to a private Tiny CEO preview. No ports are opened for Kafka, Connect or MySQL.
set -euo pipefail
cd "$(dirname "$0")"
[[ -e .env ]] || bash ./run-local.sh
umask 077
if ! grep -q '^CDC_PASSWORD=' .env; then
  echo "CDC_PASSWORD=$(openssl rand -hex 32)" >> .env
fi
chmod 600 .env
[[ "$(grep -c '^CDC_PASSWORD=' .env)" == 1 ]] || { echo "Duplicate CDC_PASSWORD in .env" >&2; exit 1; }
cdc_password=$(sed -n 's/^CDC_PASSWORD=\([0-9a-f]\{64\}\)$/\1/p' .env)
[[ "$cdc_password" =~ ^[0-9a-f]{64}$ ]] || { echo "Invalid or duplicate CDC_PASSWORD in .env" >&2; exit 1; }

compose=(docker compose -f compose.yaml -f compose.cdc.yaml)
"${compose[@]}" up -d --build
mysql_root() {
  "${compose[@]}" exec -T mysql sh -ec 'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; exec mysql --protocol=socket -uroot --batch --skip-column-names'
}

# Wait for Liquibase, not only the MySQL process.
ready=false
for _ in $(seq 1 60); do
  if [[ "$(printf '%s\n' "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='tinyceo' AND table_name='event_outbox';" | mysql_root 2>/dev/null)" == 1 ]]; then
    ready=true
    break
  fi
  sleep 2
done
[[ "$ready" == true ]] || { echo "Outbox migration is not ready." >&2; exit 1; }

# SQL is sent via stdin; the dedicated snapshot/replication account has no application writes.
mysql_root <<SQL
CREATE USER IF NOT EXISTS 'tinyceo_cdc'@'%' IDENTIFIED BY '$cdc_password';
ALTER USER 'tinyceo_cdc'@'%' IDENTIFIED BY '$cdc_password' REQUIRE SSL;
GRANT SELECT ON tinyceo.event_outbox TO 'tinyceo_cdc'@'%';
GRANT RELOAD, SHOW DATABASES, REPLICATION SLAVE, REPLICATION CLIENT ON *.* TO 'tinyceo_cdc'@'%';
SQL
unset cdc_password

# Connect is not exposed on the host. Configuration retains a restricted env-provider
# placeholder rather than a database password in the compacted Connect config topic.
ready=false
for _ in $(seq 1 60); do
  if "${compose[@]}" exec -T connect curl --max-time 5 -fsS http://localhost:8083/connectors >/dev/null 2>&1; then
    ready=true
    break
  fi
  sleep 2
done
[[ "$ready" == true ]] || { echo "Kafka Connect did not become ready." >&2; exit 1; }
ready=false
for _ in $(seq 1 15); do
  if "${compose[@]}" exec -T connect curl --max-time 5 -fsS -X PUT \
    -H 'Content-Type: application/json' --data-binary @- \
    http://localhost:8083/connectors/tinyceo-outbox/config < infra/compose/cdc/outbox-connector.json >/dev/null 2>&1; then
    ready=true
    break
  fi
  sleep 2
done
[[ "$ready" == true ]] || { echo "Could not register the outbox connector." >&2; exit 1; }

# The status API may return RUNNING before snapshot completion; the CDC smoke test
# verifies actual stream records and offsets, not just readiness.
ready=false
for _ in $(seq 1 60); do
  if "${compose[@]}" exec -T connect curl --max-time 5 -fsS http://localhost:8083/connectors/tinyceo-outbox/status 2>/dev/null |
    python3 -c 'import json, sys; s=json.load(sys.stdin); assert s["connector"]["state"] == "RUNNING" and s["tasks"] and all(t["state"] == "RUNNING" for t in s["tasks"])' 2>/dev/null; then
    ready=true
    break
  fi
  sleep 2
done
[[ "$ready" == true ]] || { echo "Outbox connector task did not become RUNNING." >&2; exit 1; }
echo "Tiny CEO CDC connector running. Test actual delivered events: python3 tests/e2e/cdc-smoke.py"
