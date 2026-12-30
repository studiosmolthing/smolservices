package com.tinyceo.platform;

import com.tinyceo.contracts.DomainEvent;
import io.grpc.Status;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import static com.tinyceo.platform.Database.execute;

final class Domain {
    private Domain() {}

    static String text(String text, String field, int maxLength) {
        String cleaned = text.strip();
        if (cleaned.isEmpty() || cleaned.length() > maxLength)
            throw Status.INVALID_ARGUMENT.withDescription(field + " must contain 1–" + maxLength + " characters").asRuntimeException();
        return cleaned;
    }

    static String choice(String input, Set<String> supported, String field) {
        String normalized = input.toUpperCase(Locale.ROOT);
        if (!supported.contains(normalized))
            throw Status.INVALID_ARGUMENT.withDescription("Invalid " + field).asRuntimeException();
        return normalized;
    }

    static void version(long given, long current) {
        if (given != current)
            throw Status.ABORTED.withDescription("Update conflict; refresh and retry").asRuntimeException();
    }

    static void require(boolean condition, String description) {
        if (!condition) throw Status.FAILED_PRECONDITION.withDescription(description).asRuntimeException();
    }

    static <T> T exists(T object, String description) {
        if (object == null) throw Status.NOT_FOUND.withDescription(description).asRuntimeException();
        return object;
    }

    /** Domain change and event are persisted in the same SQL transaction. CDC is a later stage. */
    static void event(Connection c, UUID workspace, UUID aggregate, String aggregateType,
                      long version, String type) throws SQLException {
        UUID eventId = UUID.randomUUID();
        DomainEvent payload = DomainEvent.newBuilder().setEventId(eventId.toString())
            .setWorkspaceId(workspace.toString()).setAggregateId(aggregate.toString())
            .setVersion(version).setType(type).build();
        execute(c, """
            INSERT INTO event_outbox(event_id,workspace_id,aggregate_type,aggregate_id,aggregate_version,event_type,topic,partition_key,payload)
            VALUES (?,?,?,?,?,?,?,?,?)
            """, eventId,workspace,aggregateType,aggregate,version,type,"tinyceo."+aggregateType.toLowerCase(Locale.ROOT),
            workspace+":"+aggregate,payload.toByteArray());
    }

    static void wakeRouting(Connection c, UUID workspace, String channel) throws SQLException {
        execute(c,"UPDATE routing_cursor SET wake_version=wake_version+1 WHERE workspace_id=? AND channel=?",
            workspace,channel);
    }

    static void wakeBoth(Connection c, UUID workspace) throws SQLException {
        execute(c,"UPDATE routing_cursor SET wake_version=wake_version+1 WHERE workspace_id=?",workspace);
    }
}
