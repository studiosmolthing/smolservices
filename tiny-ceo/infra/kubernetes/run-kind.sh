#!/usr/bin/env bash
# Create/update only the explicitly named local kind cluster.
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
app=$(cd "$here/../.." && pwd)
cluster=tiny-ceo
context=kind-tiny-ceo
namespace=tiny-ceo
k=(kubectl --context "$context")
for tool in docker kind kubectl openssl; do
  command -v "$tool" >/dev/null || { echo "Install $tool first (see README)." >&2; exit 1; }
done
if ! kind version | grep -q 'v0\.33\.0'; then
  echo "Use kind v0.33.0 with the pinned Kubernetes node image." >&2
  exit 1
fi

if ! kind get clusters | grep -Fxq "$cluster"; then
  kind create cluster --name "$cluster" --config "$here/kind.yaml" --wait 180s
fi
"${k[@]}" apply -f "$here/base/namespace.yaml"
redeploy=false
if "${k[@]}" -n "$namespace" get deployment/office-app >/dev/null 2>&1; then redeploy=true; fi

# Preserve credentials when reusing the MySQL PVC.
if ! "${k[@]}" -n "$namespace" get secret tiny-ceo-runtime >/dev/null 2>&1; then
  if "${k[@]}" -n "$namespace" get pvc mysql-data-mysql-0 >/dev/null 2>&1; then
    echo "Existing MySQL PVC has no matching Secret. Restore the original Secret; do not rotate credentials over existing data." >&2
    exit 1
  fi
  umask 077
  secret_file=$(mktemp)
  trap 'rm -f "$secret_file"' EXIT
  {
    echo "DB_PASSWORD=$(openssl rand -hex 32)"
    echo "DB_ROOT_PASSWORD=$(openssl rand -hex 32)"
    echo "WORKER_TOKEN=$(openssl rand -hex 32)"
  } > "$secret_file"
  "${k[@]}" -n "$namespace" create secret generic tiny-ceo-runtime --from-env-file="$secret_file"
  rm -f "$secret_file"
  trap - EXIT
fi

# Build sequentially to reduce memory pressure on a small Mac. No registry push.
cd "$app"
images=()
for module in platform-service graphql-service event-worker; do
  image="tinyceo/$module:local"
  docker build -f infra/compose/java.Dockerfile --build-arg "MODULE=$module" -t "$image" .
  images+=("$image")
done
docker build -t tinyceo/office-app:local office-app
images+=(tinyceo/office-app:local)
kind load docker-image --name "$cluster" "${images[@]}"

"${k[@]}" apply -k "$here/base"
if [[ "$redeploy" == true ]]; then
  # Local tags are intentionally mutable. Restart only app Deployments, not MySQL.
  "${k[@]}" -n "$namespace" rollout restart deployment/platform-service deployment/graphql-service deployment/event-worker deployment/office-app
fi
"${k[@]}" -n "$namespace" rollout status statefulset/mysql --timeout=300s
for module in platform-service graphql-service event-worker office-app; do
  "${k[@]}" -n "$namespace" rollout status "deployment/$module" --timeout=300s
done

echo "Private local cluster ready. Start a loopback port-forward in a separate terminal:"
echo "kubectl --context $context -n $namespace port-forward --address 127.0.0.1 service/office-app 8080:80"
echo "Open http://localhost:8080, then python3 tests/e2e/smoke.py from tiny-ceo."
