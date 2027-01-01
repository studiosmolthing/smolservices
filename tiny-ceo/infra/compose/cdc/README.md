# Transactional outbox + Debezium

A real CDC option for the private preview. The normal Compose stack remains usable without Kafka.

## How it works

1. Platform commits a ticket or birb change, its routing wake-up and a binary Protobuf outbox row together.
2. MySQL writes the committed transaction to its row-based binlog.
3. Debezium reads only `tinyceo.event_outbox` and converts each row into a Kafka record.
4. Event Worker validates the record, calls the existing idempotent `DrainPending` RPC, records matched delivery evidence through private `AcknowledgeOutbox`, then commits the next unread offset per partition.
5. A separate durable recovery scan still checks pending routing work and offer deadlines when Kafka or Connect is unavailable.

The captured outbox is immutable until retention deletes acknowledged rows. Kafka is a wake-up signal, not the source of truth: the platform transaction checks current routing state and capacity. Retrying a batch does not create a second offer or increment an already-reserved slot. This is **at-least-once delivery**, not exactly-once Kafka processing.

## Message contract

| Topic | Partitions | Replication (local) | Key | Value |
|---|---:|---:|---|---|
| `tinyceo.birb` | 3 | 1 | workspace UUID + `:` + birb UUID | Raw `DomainEvent` Protobuf |
| `tinyceo.ticket` | 3 | 1 | workspace UUID + `:` + ticket UUID | Raw `DomainEvent` Protobuf |
| `tinyceo.settings` | 3 | 1 | workspace UUID + `:` + state or policy aggregate UUID | Raw `DomainEvent` Protobuf |

The settings topic carries `SETTINGS_*` events (state definitions and routing policies) when the settings phase emits them. The topic name and key come from `event_outbox.topic` and `partition_key`. Debezium's EventRouter SMT and BinaryDataConverter preserve the original payload bytes. The ID, aggregate, type and version are in the shared [Protobuf contract](../../../contracts/proto/tinyceo.proto). No customer text, email, cookie or credential enters Kafka. Kafka timestamps describe CDC capture time; the original event creation time remains in the SQL outbox. Ordering is per key within its partition, not between topics.

Connect has three compacted config/offset/status topics plus one single-partition history topic; schema history has unlimited retention. The Kafka data volume preserves these topics and consumer offsets between restarts. The local domain topics retain up to seven days / configured per-partition size; MySQL binlogs retain seven days. 
## Retention and outages

- `event_outbox_ack` records the first validated consumption time only, after a successful durable drain. The worker authenticates with its private credential; the platform matches the exact immutable Protobuf payload. It never records SQL polling alone as Kafka delivery.
- Record evidence before committing offsets. If the evidence RPC fails, retry the batch from the previous committed offset. If the broker offset commit fails after SQL evidence is stored, repeated processing remains safe. This is delivery evidence, not a claim that every other consumer or the latest source offset has acknowledged the event.
- Keep acknowledgement separate from the captured outbox table: updating it would stop the Debezium EventRouter with the current fatal-update setting; the EventRouter drops DELETE changes. The child row cascades away with its event. This is retention bookkeeping, **not** a processed-event deduplication table.
- CDC Compose enables acknowledged-only cleanup by default; set `ENABLE_OUTBOX_RETENTION=false` to disable. Set `OUTBOX_RETENTION_GRACE_HOURS` to 48–168 (default 48). Cleanup selects at most 500 eligible rows every 15 seconds. An outage or legacy offset without delivery evidence never qualifies for cleanup just because a row is old.
- DB-only preview keeps outbox inserts for later CDC. New guests are blocked at `OUTBOX_ADMISSION_WATERMARK` (50,000 rows by default); existing sessions and durable work can finish. This is a soft admission watermark, not a guarantee of bounded disk usage.
- When upgrading from an older worker, already-committed offsets have no acknowledgement rows. They remain protected; an operator may replay the appropriate offsets or re-snapshot the retained outbox to collect evidence. Never infer acknowledgement from age or from an unrelated offset.
- Alert on binlog/connector lag long before the seven-day horizon and monitor disk headroom. If offsets expire, an operator must recover or re-snapshot from the retained outbox; do not delete old unacknowledged rows or volumes to force recovery.
- The worker batches at most 25 compact DomainEvent messages to fit the private 16 KiB RPC limit. Revisit the byte bound if the event contract grows.

## Run and test

```bash
./run-cdc.sh
python3 tests/e2e/cdc-smoke.py
```

From the Tiny CEO directory. The bootstrap starts the regular preview if needed, enables the CDC overlay, waits for Liquibase, provisions a dedicated replication user and registers the connector. Keep `.env` private; `CDC_PASSWORD` is generated locally and supplied via a restricted Connect environment provider. The connector config contains only the provider reference.

Use disposable demo data for the smoke test. It creates tickets and checks the real Kafka record, routing group's committed offset, and matched SQL delivery evidence. It stops Connect, creates another ticket, backdates the earlier synthetic event's acknowledgement to exercise retention, verifies the undelivered row survives, then resumes the connector and verifies delivery plus a fresh event after the DELETE. Unit tests cover failed drains, failed acknowledgement storage, replay and mismatch rejection.

```bash
docker compose -f compose.yaml -f compose.cdc.yaml ps
docker compose -f compose.yaml -f compose.cdc.yaml exec -T kafka \
  /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server kafka:9092 \
  --group tinyceo-routing-v1 --describe
```

Stop the stack without deleting databases or Kafka offsets:

```bash
docker compose -f compose.yaml -f compose.cdc.yaml stop
```

Codespaces postStart resumes the normal database-only stack. To re-enable the CDC overlay after a Codespace wake, rerun `./run-cdc.sh`; it keeps the existing database, Kafka offsets and credentials. Return to the DB-only preview by stopping the CDC stack, then running `./run-local.sh`. Do not delete volumes to recover from a transient outage. A malformed record stops acknowledgement and is retried; investigate its partition/offset before an authorized replay or correction. A dead-letter workflow is a separate feature, not silently enabled here.

## Limits and rollout

- Private preview only. Kafka and Connect are not published on host ports. Connector-to-MySQL TLS is required (local generated certificate, no identity verification). Kafka, platform SQL and gRPC stay on the Compose network without production TLS/auth.
- One local broker, one connector task. Production needs durable three-broker replication, TLS/ACLs, secret management, bounded queues, lag/error alerts, retention and maintenance procedures.
- Debezium 3.8.0.Final was tested by its publisher with Kafka 4.4.0. MySQL 26.10 is the existing app pin; the Debezium tested database matrix lists 8.4/9.7, so the actual MySQL 26.10 combination must pass CI rather than assuming support.
- The Compose integration test is required before calling CDC working; local static/unit checks alone are not sufficient.

## References

- [Debezium 3.8 release and compatibility](https://debezium.io/releases/3.8/release-notes.html)
- [MySQL connector and binlog setup](https://debezium.io/documentation/reference/stable/connectors/mysql.html)
- [Outbox EventRouter and binary payload](https://debezium.io/documentation/reference/transformations/outbox-event-router.html)
- [Kafka configuration providers](https://kafka.apache.org/44/configuration/configuration-providers/)
- [Kafka Docker](https://kafka.apache.org/44/getting-started/docker/)
