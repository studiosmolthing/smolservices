package com.tinyceo.worker;

import com.tinyceo.contracts.DomainEvent;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.WakeupException;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Kafka is an at-least-once wake-up signal. The platform owns the durable wake version,
 * workspace lock and capacity reservation, so repeated drains are safe. Never commit after failure.
 */
final class KafkaOutboxConsumer {
    private final Properties configuration;
    private final Runnable drain;
    private final java.util.function.Consumer<List<DomainEvent>> acknowledge;
    private final AtomicBoolean stopping;
    private final AtomicReference<KafkaConsumer<String, byte[]>> active = new AtomicReference<>();

    KafkaOutboxConsumer(String bootstrapServers, String groupId, Runnable drain,
                        java.util.function.Consumer<List<DomainEvent>> acknowledge, AtomicBoolean stopping) {
        this.configuration = properties(bootstrapServers, groupId);
        this.drain = drain;
        this.acknowledge = acknowledge;
        this.stopping = stopping;
    }

    static Properties properties(String bootstrapServers, String groupId) {
        var p = new Properties();
        p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        p.put(ConsumerConfig.GROUP_ID_CONFIG, groupId);
        p.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        p.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        p.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        p.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        p.put(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, "false");
        p.put(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed");
        p.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, "25");
        p.put(ConsumerConfig.MAX_POLL_INTERVAL_MS_CONFIG, "120000");
        p.put(ConsumerConfig.FETCH_MAX_BYTES_CONFIG, "262144");
        p.put(ConsumerConfig.MAX_PARTITION_FETCH_BYTES_CONFIG, "65536");
        return p;
    }

    void run() throws InterruptedException {
        int failures = 0;
        while (!stopping.get()) {
            try (var consumer = new KafkaConsumer<String, byte[]>(configuration)) {
                active.set(consumer);
                consumer.subscribe(OutboxEvents.TOPICS);
                while (!stopping.get()) {
                    var batch = consumer.poll(Duration.ofMillis(500));
                    if (batch.isEmpty()) continue;
                    processBatch(consumer, batch, drain, acknowledge);
                    if (failures > 0) System.out.println("CDC consumer recovered");
                    failures = 0;
                }
            } catch (WakeupException shutdown) {
                if (!stopping.get()) throw shutdown;
            } catch (RuntimeException failure) {
                if (stopping.get()) break;
                // A malformed record or RPC failure is NOT acknowledged. Rejoin from committed offsets.
                if (failures == 0 || failures % 10 == 0) {
                    System.err.println(failure instanceof OutboxEvents.InvalidOutboxRecord
                        ? failure.getMessage()
                        : "CDC consumer retry: " + failure.getClass().getSimpleName());
                }
                failures = Math.min(100, failures + 1);
                Thread.sleep(Math.min(30_000, 500L * (1L << Math.min(failures, 6))));
            } finally {
                active.set(null);
            }
        }
    }

    void wakeup() {
        var consumer = active.get();
        if (consumer != null) consumer.wakeup();
    }

    /** Validate the full polled batch, coalesce a drain, and commit the next unread offset per partition. */
    static void processBatch(Consumer<String, byte[]> consumer, ConsumerRecords<String, byte[]> batch,
                             Runnable drain, java.util.function.Consumer<List<DomainEvent>> acknowledge) {
        if (batch.isEmpty()) return;
        Map<TopicPartition, OffsetAndMetadata> offsets = new HashMap<>();
        var events = new ArrayList<DomainEvent>();
        for (var record : batch) {
            events.add(OutboxEvents.decode(record));
            var partition = new TopicPartition(record.topic(), record.partition());
            offsets.compute(partition, (key, previous) -> new OffsetAndMetadata(
                Math.max(previous == null ? 0 : previous.offset(), record.offset() + 1)));
        }
        drain.run(); // Throws on failure. No offset commit before this succeeds.
        acknowledge.accept(List.copyOf(events)); // Durable delivery evidence before advancing offsets.
        consumer.commitSync(offsets, Duration.ofSeconds(10));
    }
}
