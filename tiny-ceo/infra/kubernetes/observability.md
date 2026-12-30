# Observability checklist

The current private preview has readiness checks, process logs, test evidence and optional Kubernetes resource metrics. It does **not** expose a Prometheus application metrics endpoint or live dashboard yet. This is a concrete instrumentation plan, not a claim that monitors are deployed.

## Dashboard and alerts

| Signal | Suggested panel / starting alert | Source |
|---|---|---|
| Adoption | Unique synthetic visitor sessions, ticket creation/completion rate | Aggregate application events; GA4 only if explicitly enabled and disclosed |
| API traffic | Requests/s by logical operation, no raw IDs | Planned Micrometer counters |
| API errors | 5xx + gRPC internal errors > 1% for 5m, minimum request volume | Planned Micrometer counters |
| API latency | p50/p95/p99 by operation; p95 > 500ms for 5m | Planned Micrometer histogram |
| Availability | Successful `/health/ready` HTTP checks, 3 failures over 2m | Blackbox probe (not installed) |
| Pods | CPU/memory vs requests, replicas desired/ready, restart/OOM events | Metrics Server for HPA; Prometheus scraping kubelet/kube-state-metrics for history |
| Database | Active/admitted transactions, saturation, lock waits, query p95 and disk | MySQL exporter + application metrics (not installed) |
| Kafka CDC | Consumer lag by topic/partition, last successful drain, connector/task failure | Kafka exporter + Connect status/JMX (CDC only, not installed in Kubernetes) |
| Routing | Queued tickets, offer expiry/retry count, age of oldest pending wake | Planned platform gauges/counters, aggregate counts only |

Proposed thresholds are illustrative; tune from load tests and a baseline. Keep dashboards and logs private; never label a time series with workspace UUID, ticket ID, session token, customer name, email or message text. Use coarse operation/channel/status dimensions and synthetic data. A real SLO is an agreed target measured over time, not the sample threshold above.

## Current commands

```bash
kubectl --context kind-tiny-ceo -n tiny-ceo get pods
kubectl --context kind-tiny-ceo -n tiny-ceo describe deployment/platform-service
kubectl --context kind-tiny-ceo top pods -n tiny-ceo # requires Metrics Server
kubectl --context kind-tiny-ceo -n tiny-ceo logs deployment/event-worker --tail=100
```

When running the separate Compose CDC experiment, inspect the actual routing group:

```bash
docker compose -f compose.yaml -f compose.cdc.yaml exec -T kafka \
  /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server kafka:9092 \
  --group tinyceo-routing-v1 --describe
```

## Planned metrics and queries

After adding [Vert.x Micrometer metrics](https://vertx.io/docs/vertx-micrometer-metrics/java/) and a private Prometheus scrape endpoint, define names and verify actual output before installing rules. Example names below are **proposed**:

```promql
sum(rate(tinyceo_http_requests_total{status=~"5.."}[5m]))
  / clamp_min(sum(rate(tinyceo_http_requests_total[5m])), 0.001)
```

```promql
histogram_quantile(0.95,
  sum by (le, operation) (rate(tinyceo_request_duration_seconds_bucket[5m])))
```

Use [Prometheus alert rules](https://prometheus.io/docs/prometheus/latest/configuration/alerting_rules/) and [Grafana dashboards](https://grafana.com/docs/grafana/latest/dashboards/) after real series exist. Kubernetes Metrics Server supplies point-in-time resource metrics for HPA, not a history dashboard.

**OIDC prerequisite:** Keep platform-service and graphql-service at one replica each when CEO OIDC is enabled, until authentication attempt state is shared across replicas. Disable the optional platform HPA in that configuration.

## Future worker lag HPA (CDC only)

A Kafka consumer group can process multiple partitions in parallel. The current three aggregate topics have three partitions each; start with at most three workers and increase only after validating DB lock contention and consumer lag. No benefit comes from scaling beyond the available partitions. Each partition preserves key ordering; do not increase partitions blindly.

Prerequisites:

1. Deploy Kafka + CDC at a real cluster endpoint configured in the worker (not the default local DB-only manifest).
2. Install a compatible [Kafka exporter](https://github.com/danielqsj/kafka_exporter), scrape its `kafka_consumergroup_lag` series, and verify it for the actual routing group and topic set.
3. Configure a [Prometheus Adapter external metric rule](https://github.com/kubernetes-sigs/prometheus-adapter/blob/master/docs/externalmetrics.md). Example adapter configuration fragment, not a deployed adapter:

```yaml
externalRules:
  - seriesQuery: 'kafka_consumergroup_lag{consumergroup="tinyceo-routing-v1",topic=~"tinyceo\\.(birb|ticket|settings)"}'
    resources:
      namespaced: false
    name:
      matches: '^kafka_consumergroup_lag$'
      as: tinyceo_kafka_consumer_lag
    metricsQuery: 'sum(clamp_min(kafka_consumergroup_lag{<<.LabelMatchers>>,topic=~"tinyceo\\.(birb|ticket|settings)"}, 0))'
```

Run this only in a dedicated private monitoring scope: the non-namespaced rule intentionally reads cluster-level Kafka series. Restrict adapter access; use a namespace/tenant-aware mapping for shared infrastructure.

4. Verify the external metrics API actually returns a recent, valid sample for the selected group (compare with `kafka-consumer-groups.sh --describe`):

```bash
kubectl --context kind-tiny-ceo get --raw \
  '/apis/external.metrics.k8s.io/v1beta1/namespaces/tiny-ceo/tinyceo_kafka_consumer_lag?labelSelector=consumergroup%3Dtinyceo-routing-v1'
```

5. Only after passing those checks, use `optional/worker-kafka-hpa.example.yaml`. It targets an average backlog of 100 records per worker, min 1/max 3. Keep one worker because durable timeout/recovery processing must remain active even at zero lag. Tune with measured processing throughput; do not treat absent exporter metrics as zero.
