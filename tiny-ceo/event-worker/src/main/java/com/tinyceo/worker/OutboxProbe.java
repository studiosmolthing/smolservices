package com.tinyceo.worker;

import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;

import java.time.Duration;
import java.util.Set;

/** Private test utility: read raw CDC bytes and verify the actual routing consumer group acked them. */
public final class OutboxProbe {
    private OutboxProbe() {}

    public static void main(String[] args) {
        if (args.length != 2) throw new IllegalArgumentException("Usage: OutboxProbe <aggregate-id> <event-type>");
        String bootstrap = WorkerMain.env("KAFKA_BOOTSTRAP_SERVERS", "kafka:9092");
        String group = WorkerMain.env("KAFKA_CONSUMER_GROUP", WorkerMain.DEFAULT_GROUP);
        try (var reader = new KafkaConsumer<String, byte[]>(KafkaOutboxConsumer.properties(bootstrap, group))) {
            // Manual assignment does not join/rebalance the routing group; this probe never commits.
            var partitions = OutboxEvents.TOPICS.stream()
                .flatMap(topic -> reader.partitionsFor(topic, Duration.ofSeconds(10)).stream())
                .map(info -> new TopicPartition(info.topic(), info.partition())).toList();
            reader.assign(partitions);
            reader.seekToBeginning(partitions);
            long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
            while (System.nanoTime() < deadline) {
                for (var record : reader.poll(Duration.ofMillis(500))) {
                    var event = OutboxEvents.decode(record);
                    if (!event.getAggregateId().equals(args[0]) || !event.getType().equals(args[1])) continue;
                    awaitCommit(reader, new TopicPartition(record.topic(), record.partition()), record.offset(), deadline);
                    System.out.println("PASS: binary outbox event and routing consumer offset verified at "
                        + record.topic() + "/" + record.partition() + "/" + record.offset());
                    return;
                }
            }
            throw new IllegalStateException("Expected CDC record not found before timeout.");
        }
    }

    private static void awaitCommit(KafkaConsumer<String, byte[]> reader, TopicPartition partition, long offset, long deadline) {
        while (System.nanoTime() < deadline) {
            var committed = reader.committed(Set.of(partition), Duration.ofSeconds(5)).get(partition);
            if (committed != null && committed.offset() >= offset + 1) return;
            try { Thread.sleep(250); }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Probe interrupted");
            }
        }
        throw new IllegalStateException("Routing consumer did not acknowledge the CDC record.");
    }
}
