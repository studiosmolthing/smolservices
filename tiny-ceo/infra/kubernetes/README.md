# Local Kubernetes (kind)

Deploy the same Tiny CEO containers to a **private, local cluster**, without a cloud VM or registry. Docker Compose remains the easiest and lowest-overhead way to play. Kubernetes is an optional engineering exercise; it is not the public demo host.

## Architecture

```mermaid
flowchart LR
  browser["Browser · localhost:8080"] -->|"kubectl port-forward"| office["office-app · Nginx :80"]
  office -->|GraphQL :8081| graphql["graphql-service"]
  office -->|REST :8080| platform["platform-service"]
  graphql -->|gRPC :9090| platform
  worker["event-worker"] -->|gRPC :9090| platform
  platform -->|SQL :3306| mysql[("mysql · StatefulSet")]
  mysql --- pvc[("5Gi PVC")]
```

All Services are internal. The worker only initiates connections, so it needs no Service. The app uses durable MySQL routing by default; Kafka/Connect remain the separate Compose CDC experiment and are not silently enabled here.

| Workload | Initial pods | CPU request / limit | Memory request / limit |
|---|---:|---|---|
| office-app | 1 | 50m / 250m | 64Mi / 128Mi |
| graphql-service | 1 | 100m / 500m | 320Mi / 512Mi |
| platform-service | 1 | 200m / 1 | 384Mi / 768Mi |
| event-worker | 1 | 100m / 500m | 256Mi / 512Mi |
| mysql | 1 | 200m / 1 | 512Mi / 1Gi |

These are starting estimates, not load-tested production sizing. MySQL's 5Gi local volume survives pod replacement but **not deletion of the kind cluster**. On an 8GB laptop, keep one replica each initially and build sequentially.

## Run

Prerequisites: Docker, [kind v0.33.0](https://github.com/kubernetes-sigs/kind/releases/tag/v0.33.0), kubectl within [one minor version](https://kubernetes.io/docs/tasks/tools/install-kubectl-linux/) of the pinned Kubernetes 1.37.0, and OpenSSL. The official kind node image is pinned by digest for amd64/arm64 in `kind.yaml`. The existing [MySQL 26.10.0.1 official image](https://github.com/docker-library/official-images/blob/master/library/mysql) also supports amd64 and arm64.

From the Tiny CEO directory:

```bash
./infra/kubernetes/run-kind.sh
kubectl --context kind-tiny-ceo -n tiny-ceo port-forward --address 127.0.0.1 service/office-app 8080:80
```

Open http://localhost:8080. Use the same hostname and port because session creation and GraphQL validate the exact browser origin. If Compose is already listening on 8080, stop the Compose preview yourself first. Do not forward the Kubernetes port publicly.

The script creates a named kind cluster if absent, generates secrets once, builds/loads four local image tags and applies the manifests. Re-running updates the app deployments without rotating MySQL credentials. If the PVC exists but its Secret is missing, the script refuses to create unrelated credentials. ConfigMap explicitly disables public-demo mode and guest cleanup and holds non-sensitive settings; `secret.example.yaml` is reference only, not deployed. No actual credentials are committed or printed. The Kubernetes Secret is not encrypted merely because it is base64-encoded.

## Verify and inspect

```bash
python3 tests/e2e/smoke.py
kubectl --context kind-tiny-ceo -n tiny-ceo get pods,svc,pvc
kubectl --context kind-tiny-ceo -n tiny-ceo logs deployment/platform-service --tail=80
kubectl --context kind-tiny-ceo -n tiny-ceo logs deployment/event-worker --tail=80
curl --fail http://localhost:8080/health/ready
```

- Platform readiness checks the database. TCP startup/liveness checks the running HTTP listener after database migration, so a DB outage does not repeatedly restart Java.
- GraphQL readiness currently checks its own HTTP service. The end-to-end smoke test also checks the platform path.
- Office readiness checks static HTML, allowing the cached PWA shell to remain independent of DB health.
- MySQL readiness uses a real authenticated SQL query. The local StatefulSet has a single writable PVC. The platform may restart while MySQL/DNS first becomes ready; the script waits for both rollouts.
- Worker has no inbound health endpoint today. Container exits restart; the durable recovery loop retries failures. A real worker progress metric/heartbeat is a future liveness improvement, not a fictitious endpoint.

Manifest CI uses a disposable kind cluster to perform Kubernetes API server **dry-run** validation; no application pods are deployed by that job. A real local run of the above smoke test is required before claiming Kubernetes runtime verification. Existing Compose CI remains the actual application test gate.

## CPU/memory autoscaling (optional)

Start with one replica each. On a disposable kind cluster only, install the version-pinned [Metrics Server](https://github.com/kubernetes-sigs/metrics-server/releases/tag/v0.9.2):

```bash
kubectl --context kind-tiny-ceo apply -f https://github.com/kubernetes-sigs/metrics-server/releases/download/v0.9.2/components.yaml
```

If local kind's kubelet serving certificate is not trusted, this **local-only** patch disables kubelet certificate verification. Never use it for a real cluster:

```bash
kubectl --context kind-tiny-ceo -n kube-system patch deployment metrics-server --type=json \
  -p='[{"op":"add","path":"/spec/template/spec/containers/0/args/-","value":"--kubelet-insecure-tls"}]'
kubectl --context kind-tiny-ceo -n kube-system rollout status deployment/metrics-server --timeout=180s
kubectl --context kind-tiny-ceo top pods -n tiny-ceo # retry after metrics collection begins
kubectl --context kind-tiny-ceo apply -f infra/kubernetes/optional/platform-hpa.yaml
kubectl --context kind-tiny-ceo -n tiny-ceo get hpa -w
```

The HPA requests 1–3 platform replicas targeting 70% CPU or 75% memory **of the requests**, not limits. It uses the larger recommendation from the available metrics. A JVM may retain heap after load falls, so verify whether memory tracks real pressure before using it in production. Load-test API latency and database connection budgets first.

**CEO sign-in:** If optional Google OIDC is configured, keep platform-service and graphql-service at one replica each and do not apply the platform HPA until login-attempt state is shared safely across replicas. The local base does not configure OIDC. Verify sign-in through replica changes before enabling autoscaling.

Worker scaling by Kafka lag is a separate conditional example: see [observability.md](observability.md). Kubernetes does not provide Kafka lag automatically. No lag-based HPA is deployed by default.

## Environments

| Environment | How to deploy | Safety / persistence |
|---|---|---|
| Local | Compose, or kind above | Synthetic data, private loopback, local volume |
| Staging | CI builds immutable image digests; deploy to authorized test cluster | Test DB, external secret manager, TLS, backups; verify schema and smoke tests |
| Production | Promote the same tested image digest; canary/rolling rollout and rollback | Public-demo safety gates, trusted ingress, managed DB/backups, private gRPC mTLS, network policies where CNI enforces them, alerts, explicit hosting approval |

Local images use `:local` and `imagePullPolicy: Never`; kind loads only locally built images. For real deployments, pin immutable registry digests and run migrations as a controlled release job. MySQL is single-replica here; do not scale it like the stateless services. ClusterIP Services are internal endpoints, not network-policy enforcement. Use CNI-supported NetworkPolicy and identity/TLS before production.

To pause, stop port-forwarding; the cluster stays local. Deleting the cluster is destructive to its local PVC and Secret; only do it when you deliberately want a fresh demo:

```bash
# DESTRUCTIVE: remove only this local demo cluster and its data.
kind delete cluster --name tiny-ceo
```

## References

- [kind quick start](https://kind.sigs.k8s.io/docs/user/quick-start/)
- [Kubernetes workloads and probes](https://kubernetes.io/docs/concepts/workloads/pods/probes/)
- [Kubernetes StatefulSets](https://kubernetes.io/docs/concepts/workloads/controllers/statefulset/)
- [Resource metrics pipeline and HPA](https://kubernetes.io/docs/tasks/debug/debug-cluster/resource-metrics-pipeline/)
- [Horizontal Pod Autoscaling](https://kubernetes.io/docs/concepts/workloads/autoscaling/horizontal-pod-autoscale/)
