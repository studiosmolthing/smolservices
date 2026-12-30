#!/usr/bin/env bash
set -euo pipefail
topics=(/opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:9092 --create --if-not-exists)
for topic in tinyceo.birb tinyceo.ticket tinyceo.settings; do
  "${topics[@]}" --topic "$topic" --partitions 3 --replication-factor 1
done
for topic in tinyceo.connect.config tinyceo.connect.offset tinyceo.connect.status; do
  "${topics[@]}" --topic "$topic" --partitions 1 --replication-factor 1 \
    --config cleanup.policy=compact --config retention.ms=-1 --config retention.bytes=-1
done
# A single partition and infinite retention preserve the connector's DDL history.
"${topics[@]}" --topic tinyceo.connect.schema --partitions 1 --replication-factor 1 \
  --config cleanup.policy=delete --config retention.ms=-1 --config retention.bytes=-1
