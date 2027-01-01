#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
if [[ ! -f .env.vm || -L .env.vm || "$(stat -c %a .env.vm)" != 600 ]]; then
  echo "Create the VM configuration first; .env.vm must be a regular file with mode 600." >&2
  exit 1
fi
# The separate file is the source of truth; do not inherit ordinary local demo secrets.
unset DB_PASSWORD DB_ROOT_PASSWORD WORKER_TOKEN TINY_CEO_HOST TINY_CEO_BASIC_HASH
compose=(docker compose --env-file .env.vm -p tiny-ceo-vm -f compose.yaml -f compose.vm.yaml)
action="${1:-check}"
case "$action" in
  up|ps|stop|guard|guard-stop)
    # Pin a verified local Unix daemon for every runtime operation, including
    # the stop switch. Do not trust the mutable current Docker context.
    vm_socket="$(python3 infra/compose/vm-guard.py docker-host)" || exit 3
    [[ "$vm_socket" == unix:///* && "$vm_socket" != *[[:space:]]* ]] || exit 3
    unset DOCKER_CONTEXT
    export DOCKER_HOST="$vm_socket"
    ;;
esac
case "$action" in
  stop) "${compose[@]}" stop; exit ;;
  ps) "${compose[@]}" ps; exit ;;
  guard|guard-stop)
    guard_status=0
    python3 infra/compose/vm-guard.py guard -- "${compose[@]}" || guard_status=$?
    if [[ "$1" == guard-stop && "$guard_status" == 2 ]]; then
      echo "Pausing only the isolated tiny-ceo-vm project; volumes remain."
      "${compose[@]}" stop
    fi
    exit "$guard_status"
    ;;
  check|up) ;;
  *) echo "Usage: bash run-vm.sh [check|up|ps|stop|guard|guard-stop]" >&2; exit 1 ;;
esac
# Resolve config to a pipe, never display it (contains credentials).
"${compose[@]}" config --format json | python3 infra/compose/check-vm-config.py
if [[ "$action" == up ]]; then
  # Fail before building/starting if the dedicated VM lacks disk headroom.
  python3 infra/compose/vm-guard.py disk
  # Validate the exact edge config before publishing any ports.
  "${compose[@]}" run --rm --no-deps caddy caddy validate --config /etc/caddy/Caddyfile --adapter caddyfile
  # Build sequentially on a small ARM VM.
  COMPOSE_PARALLEL_LIMIT=1 "${compose[@]}" build
  python3 infra/compose/vm-guard.py disk
  "${compose[@]}" up -d --no-build --wait --wait-timeout 180
  echo "Containers started. Verify public TLS, 401 without credentials and app readiness before playing."
fi
