#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
if [[ ! -e .env ]]; then
  umask 077
  # First run only; keep local secrets stable so the database volume remains usable.
  {
    echo "DB_PASSWORD=$(openssl rand -hex 32)"
    echo "DB_ROOT_PASSWORD=$(openssl rand -hex 32)"
    echo "WORKER_TOKEN=$(openssl rand -hex 32)"
    if [[ -n "${CODESPACE_NAME:-}" && -n "${GITHUB_CODESPACES_PORT_FORWARDING_DOMAIN:-}" ]]; then
      echo "COOKIE_SECURE=true"
      echo "PUBLIC_ORIGIN=https://${CODESPACE_NAME}-8080.${GITHUB_CODESPACES_PORT_FORWARDING_DOMAIN}"
    else
      echo "COOKIE_SECURE=false"
      echo "PUBLIC_ORIGIN=http://localhost:8080"
    fi
  } > .env
fi
if [[ -n "${CODESPACE_NAME:-}" && -n "${GITHUB_CODESPACES_PORT_FORWARDING_DOMAIN:-}" ]]; then
  # Use the current forwarded HTTPS origin even if an earlier run created .env.
  export COOKIE_SECURE=true
  export PUBLIC_ORIGIN="https://${CODESPACE_NAME}-8080.${GITHUB_CODESPACES_PORT_FORWARDING_DOMAIN}"
fi
docker compose up -d --build
if [[ -n "${CODESPACE_NAME:-}" && -n "${GITHUB_CODESPACES_PORT_FORWARDING_DOMAIN:-}" ]]; then
  echo "Private forwarded URL: ${PUBLIC_ORIGIN}"
else
  echo "Office: http://localhost:8080"
fi
