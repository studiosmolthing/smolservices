#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
compose=(docker compose -f compose.yaml)
if [[ "${CODESPACES:-}" == true ]]; then
  if [[ ! "${CODESPACE_NAME:-}" =~ ^[a-z0-9]([a-z0-9-]{0,56}[a-z0-9])?$ || "${GITHUB_CODESPACES_PORT_FORWARDING_DOMAIN:-}" != app.github.dev ]]; then
    echo 'Invalid private Codespace configuration.' >&2
    exit 1
  fi
  export COOKIE_SECURE=true
  export PUBLIC_ORIGIN="https://${CODESPACE_NAME}-8080.app.github.dev"
fi
if [[ ! -e .env ]]; then
  umask 077
  # First run only; keep local secrets stable so the database volume remains usable.
  {
    echo "DB_PASSWORD=$(openssl rand -hex 32)"
    echo "DB_ROOT_PASSWORD=$(openssl rand -hex 32)"
    echo "WORKER_TOKEN=$(openssl rand -hex 32)"
    if [[ "${CODESPACES:-}" == true ]]; then
      echo "COOKIE_SECURE=true"
      echo "PUBLIC_ORIGIN=${PUBLIC_ORIGIN}"
    else
      echo "COOKIE_SECURE=false"
      echo "PUBLIC_ORIGIN=http://localhost:8080"
    fi
  } > .env
fi
if [[ "${CODESPACES:-}" == true ]]; then
  # Resolve .env defaults without printing database credentials.
  "${compose[@]}" config --format json | python3 -c 'import json,sys; sys.exit(0 if str(json.load(sys.stdin)["services"]["platform-service"]["environment"].get("PUBLIC_DEMO", "false")).lower() == "false" else "Private Codespaces override requires PUBLIC_DEMO=false.")'
  python3 infra/compose/render-codespace-nginx.py
  compose+=(-f compose.codespaces.yaml)
fi
"${compose[@]}" up -d --build
if [[ "${CODESPACES:-}" == true ]]; then
  echo "Private forwarded URL: ${PUBLIC_ORIGIN}"
else
  echo 'Office: http://localhost:8080'
fi
