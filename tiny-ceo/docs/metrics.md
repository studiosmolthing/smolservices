# Private local observability

**What it does:** Prometheus collects aggregate counters and HTTP latency from the three backend processes. No application metrics database, external analytics, customer data or per-person tracking.

## Run locally

- Start the existing private Compose stack (`./run-local.sh`) first, creating its local `.env`.
- Optional metrics: `docker compose -f compose.yaml -f compose.metrics.yaml up -d --build` (add `-f compose.cdc.yaml` between the files for CDC).
- Open [Prometheus](http://127.0.0.1:9091) locally. The exporter ports (9464) are container-network only; the app ingress never serves `/metrics`. Keep the Prometheus port bound to loopback, never publicly forward it.
- Inspect Status → Targets and Alerts. Dashboard queries below work in the built-in graph UI. Alert rules are local, not a notification service. Storage is bounded by 7 days / 256 MB retention; budget additional memory and WAL space. No Grafana or Alertmanager needed initially.
- Verify the opt-in stack with `python3 tests/e2e/metrics-smoke.py` against disposable local data (it creates one synthetic guest and ticket). Validate YAML/PromQL with `docker compose -f compose.yaml -f compose.metrics.yaml run --rm --entrypoint promtool prometheus check config /etc/prometheus/prometheus.yml`.
- Stop with `docker compose -f compose.yaml -f compose.metrics.yaml stop prometheus`; restart the application containers without metrics overlay to turn off exporters. Do not remove application volumes.

| Question | PromQL query | Meaning |
|---|---|---|
| Office accesses | `sum(increase(tinyceo_office_bootstraps_total[24h]))` | Successful bootstraps, including refreshes. Not page views or unique visitors. |
| Demo adoption | `sum(increase(tinyceo_guest_admissions_total[24h]))` | New synthetic accounts, not unique people or an adoption percentage. |
| New tickets | `sum(increase(tinyceo_tickets_created_total[24h]))` | New committed tickets; duplicate creation retries do not count. |
| Routing | `sum(increase(tinyceo_routing_offers_total[1h]))` | Offers returned by successful worker calls, includes reoffers. |
| HTTP traffic | `sum by(job)(rate(tinyceo_http_requests_total[5m]))` | Completed API responses per second; excludes static assets, ingress rejects and WebSocket frames. |
| HTTP 5xx rate | `sum by(job)(rate(tinyceo_http_requests_total{status_class="5xx"}[5m])) / clamp_min(sum by(job)(rate(tinyceo_http_requests_total[5m])),0.001)` | Server errors / completed responses. |
| GraphQL errors | `sum(rate(tinyceo_graphql_errors_total[5m])) / clamp_min(sum(rate(tinyceo_graphql_results_total[5m])),0.001)` | Executions with any GraphQL error, including HTTP 200 error responses. |
| p95 HTTP latency | `histogram_quantile(0.95,sum by(job,le)(rate(tinyceo_http_request_duration_seconds_bucket[5m])))` | Estimated completed HTTP response duration. |
| Worker errors | `sum(increase(tinyceo_routing_drains_failure_total[5m]))` | Failed routing RPC attempts. |
| Process uptime | `tinyceo_process_uptime_seconds` | JVM uptime; `up` tracks scrape reachability, not end-to-end customer availability. |

Counters live in memory and reset with process restart. Increments occur after database commit or completed RPC/HTTP; a crash immediately after commit may undercount. They are operational signals, not billing/audit data. Define adoption-rate denominator explicitly before reporting a percentage; browser visitor analytics and notifications are separate decisions. No names, UUIDs, paths, IPs, headers or payloads appear in metrics labels.

For a dedicated Linux HTTPS preview, the [VM guard](vm-operations.md) checks disk, CPU, memory, internal readiness and actual ingress HTTP 429/5xx counts; it runs on the host without exposing a metrics port or scraping customer messages. Use Prometheus separately in private environments for backend trends, including GraphQL error responses that may carry HTTP 200. Other production work: end-to-end availability/SLOs, Kafka lag, access controls, alert notifications and retention budget. No public exposure from this phase.

References: [Prometheus metrics types](https://prometheus.io/docs/concepts/metric_types/), [text exposition](https://prometheus.io/docs/instrumenting/exposition_formats/), [alerting rules](https://prometheus.io/docs/prometheus/latest/configuration/alerting_rules/), [container setup](https://prometheus.io/docs/prometheus/latest/installation/).
