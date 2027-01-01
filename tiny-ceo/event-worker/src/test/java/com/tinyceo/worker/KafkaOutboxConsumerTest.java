package com.tinyceo.worker;

import com.tinyceo.contracts.DomainEvent;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class KafkaOutboxConsumerTest {
    private final TopicPartition tickets = new TopicPartition("tinyceo.ticket", 0);
    private final TopicPartition birbs = new TopicPartition("tinyceo.birb", 2);
    private final TopicPartition settings = new TopicPartition("tinyceo.settings", 1);

    @Test
    void commitsNextUnreadPerPartitionOnlyAfterOneSuccessfulDrain() {
        var calls = new ArrayList<String>();
        var consumer = consumer(calls, Map.of(tickets, 43L, birbs, 4L));
        var batch = new ConsumerRecords<>(Map.of(
            tickets, List.of(record(tickets, 41, "TICKET_CREATED"), record(tickets, 42, "TICKET_OFFERED")),
            birbs, List.of(record(birbs, 3, "BIRB_STATE_CHANGED"))), Map.of());
        KafkaOutboxConsumer.processBatch(consumer, batch, () -> calls.add("drain"), events -> {
            assertEquals(3, events.size());
            assertEquals(Set.of("TICKET_CREATED","TICKET_OFFERED","BIRB_STATE_CHANGED"),
                events.stream().map(DomainEvent::getType).collect(java.util.stream.Collectors.toSet()));
            calls.add("delivery evidence");
        });
        assertEquals(List.of("drain", "delivery evidence", "ack"), calls);
    }

    @Test
    void failureDoesNotAcknowledgeAndReplayCanSucceed() {
        var calls = new ArrayList<String>();
        var consumer = consumer(calls, Map.of(tickets, 43L));
        var batch = new ConsumerRecords<>(Map.of(tickets, List.of(record(tickets, 42, "TICKET_CREATED"))), Map.of());
        assertThrows(IllegalStateException.class,
            () -> KafkaOutboxConsumer.processBatch(consumer, batch, () -> { throw new IllegalStateException(); },
                events -> fail("Drain failed, cannot record delivery evidence")));
        assertTrue(calls.isEmpty());
        KafkaOutboxConsumer.processBatch(consumer, batch, () -> calls.add("replayed drain"), events -> calls.add("evidence"));
        assertEquals(List.of("replayed drain", "evidence", "ack"), calls);
    }

    @Test
    void acknowledgementStoreFailureDoesNotCommitOffsets() {
        var calls = new ArrayList<String>();
        var consumer = consumer(calls, Map.of(tickets, 43L));
        var batch = new ConsumerRecords<>(Map.of(tickets, List.of(record(tickets, 42, "TICKET_CREATED"))), Map.of());
        assertThrows(IllegalStateException.class, () -> KafkaOutboxConsumer.processBatch(consumer, batch,
            () -> calls.add("drain"), events -> { throw new IllegalStateException("DB unavailable"); }));
        assertEquals(List.of("drain"), calls);
        KafkaOutboxConsumer.processBatch(consumer, batch, () -> calls.add("replay"),
            events -> calls.add("evidence"));
        assertEquals(List.of("drain", "replay", "evidence", "ack"), calls);
    }

    @Test
    void malformedOrMismatchedRecordKeepsBatchUnacknowledged() {
        var calls = new ArrayList<String>();
        var consumer = consumer(calls, Map.of());
        var good = record(tickets, 41, "TICKET_CREATED");
        var wrongKey = new ConsumerRecord<String, byte[]>(tickets.topic(), 0, 42, "invalid", good.value());
        var batch = new ConsumerRecords<>(Map.of(tickets, List.of(good, wrongKey)), Map.of());
        assertThrows(OutboxEvents.InvalidOutboxRecord.class,
            () -> KafkaOutboxConsumer.processBatch(consumer, batch, () -> calls.add("must not drain"),
                events -> fail("Invalid batch cannot record delivery evidence")));
        assertThrows(OutboxEvents.InvalidOutboxRecord.class,
            () -> OutboxEvents.decode(new ConsumerRecord<>(tickets.topic(), 0, 42, "key", new byte[]{-1})));
        assertTrue(calls.isEmpty());
    }

    @Test
    void requiresManualCommitAndValidatesDomainTopic() {
        assertEquals("false", KafkaOutboxConsumer.properties("kafka:9092", "test").getProperty("enable.auto.commit"));
        assertThrows(OutboxEvents.InvalidOutboxRecord.class, () -> OutboxEvents.decode(record(tickets, 42, "BIRB_STATE_CHANGED")));
        assertEquals("BIRB_LAPTOP_CONNECTION_CHANGED", OutboxEvents.decode(record(birbs, 3, "BIRB_LAPTOP_CONNECTION_CHANGED")).getType());
    }

    @Test
    void acceptsSettingsEventsAndCommitsTheirPartitionWithoutCrossTopicTypes() {
        var calls = new ArrayList<String>();
        var consumer = consumer(calls, Map.of(settings, 8L));
        var changed = record(settings, 7, "SETTINGS_STATE_UPDATED");
        assertEquals("SETTINGS_STATE_UPDATED", OutboxEvents.decode(changed).getType());
        assertThrows(OutboxEvents.InvalidOutboxRecord.class,
            () -> OutboxEvents.decode(record(settings, 8, "BIRB_STATE_CHANGED")));
        assertThrows(OutboxEvents.InvalidOutboxRecord.class,
            () -> OutboxEvents.decode(record(tickets, 8, "SETTINGS_POLICIES_UPDATED")));
        KafkaOutboxConsumer.processBatch(consumer,
            new ConsumerRecords<>(Map.of(settings, List.of(changed)), Map.of()), () -> calls.add("drain"),
            events -> calls.add("evidence"));
        assertEquals(List.of("drain", "evidence", "ack"), calls);
        assertTrue(OutboxEvents.TOPICS.contains("tinyceo.settings"));
    }

    private static ConsumerRecord<String, byte[]> record(TopicPartition partition, long offset, String type) {
        String workspace = UUID.randomUUID().toString();
        String aggregate = UUID.randomUUID().toString();
        byte[] body = DomainEvent.newBuilder().setEventId(UUID.randomUUID().toString())
            .setWorkspaceId(workspace).setAggregateId(aggregate).setType(type).setVersion(1).build().toByteArray();
        return new ConsumerRecord<>(partition.topic(), partition.partition(), offset, workspace + ":" + aggregate, body);
    }

    @SuppressWarnings("unchecked")
    private static Consumer<String, byte[]> consumer(List<String> calls, Map<TopicPartition, Long> expected) {
        return (Consumer<String, byte[]>) Proxy.newProxyInstance(Consumer.class.getClassLoader(), new Class<?>[]{Consumer.class},
            (proxy, method, args) -> {
                if (!method.getName().equals("commitSync")) throw new AssertionError("Unexpected call " + method.getName());
                var offsets = (Map<TopicPartition, OffsetAndMetadata>) args[0];
                assertEquals(expected.keySet(), offsets.keySet());
                expected.forEach((partition, offset) -> assertEquals(offset.longValue(), offsets.get(partition).offset()));
                calls.add("ack");
                return null;
            });
    }
}
