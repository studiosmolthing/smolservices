package com.tinyceo.worker;

import com.google.protobuf.InvalidProtocolBufferException;
import com.tinyceo.contracts.DomainEvent;
import org.apache.kafka.clients.consumer.ConsumerRecord;

import java.util.Set;
import java.util.UUID;

/** The raw Kafka value matches contracts/proto DomainEvent, not a JSON envelope. */
final class OutboxEvents {
    static final Set<String> TOPICS = Set.of("tinyceo.birb", "tinyceo.ticket", "tinyceo.settings");

    private OutboxEvents() {}

    static DomainEvent decode(ConsumerRecord<String, byte[]> record) {
        try {
            if (!TOPICS.contains(record.topic()) || record.key() == null || record.value() == null
                || record.value().length > 4096) throw new IllegalArgumentException();
            DomainEvent event = DomainEvent.parseFrom(record.value());
            String workspace = uuid(event.getWorkspaceId());
            String aggregate = uuid(event.getAggregateId());
            uuid(event.getEventId());
            if (!record.key().equals(workspace + ":" + aggregate) || event.getVersion() < 1
                || !event.getType().matches("[A-Z][A-Z0-9_]{1,79}")
                || !matchesAggregateType(record.topic(), event.getType())) {
                throw new IllegalArgumentException();
            }
            return event;
        } catch (IllegalArgumentException | InvalidProtocolBufferException invalid) {
            // Never print event bytes or identifiers; retained offset allows investigation and replay.
            throw new InvalidOutboxRecord("Invalid outbox record at " + record.topic() + "/"
                + record.partition() + "/" + record.offset());
        }
    }

    static final class InvalidOutboxRecord extends IllegalArgumentException {
        InvalidOutboxRecord(String message) { super(message); }
    }

    private static String uuid(String value) {
        String canonical = UUID.fromString(value).toString();
        if (!canonical.equals(value)) throw new IllegalArgumentException();
        return canonical;
    }

    private static boolean matchesAggregateType(String topic, String type) {
        return switch (topic) {
            case "tinyceo.birb" -> type.startsWith("BIRB_");
            case "tinyceo.settings" -> type.startsWith("SETTINGS_");
            case "tinyceo.ticket" -> type.startsWith("TICKET_") || type.startsWith("OFFER_")
                || type.startsWith("MESSAGE_");
            default -> false;
        };
    }
}
