package com.tinyceo.platform;

import com.tinyceo.contracts.DomainEvent;
import io.grpc.Status;
import io.vertx.core.Vertx;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.tinyceo.platform.Database.*;

/** Records delivery evidence separately from immutable CDC payloads; deletes only acknowledged rows. */
final class OutboxRetention {
    static final int MAX_ACK_BATCH = 25;
    private static final int DELETE_BATCH = 500;
    private static final long PERIOD_MS = 15_000;
    private final Database db;
    private final boolean enabled;
    private final int graceHours;
    private final AtomicBoolean running = new AtomicBoolean();

    OutboxRetention(Database db, boolean enabled, int graceHours) {
        if (graceHours < 48 || graceHours > 168)
            throw new IllegalArgumentException("Outbox retention grace must be 48–168 hours");
        this.db = db;
        this.enabled = enabled;
        this.graceHours = graceHours;
    }

    static OutboxRetention configured(Database db) {
        return new OutboxRetention(db,
            Boolean.parseBoolean(System.getenv().getOrDefault("ENABLE_OUTBOX_RETENTION", "false")),
            Integer.parseInt(System.getenv().getOrDefault("OUTBOX_RETENTION_GRACE_HOURS", "48")));
    }

    void start(Vertx vertx, ExecutorService executor) {
        if (!enabled) return;
        vertx.setPeriodic(PERIOD_MS, ignored -> executor.submit(() -> {
            if (!running.compareAndSet(false, true)) return;
            try { cleanupOnce(); }
            catch (RuntimeException e) {
                System.err.println("Outbox cleanup deferred: " + e.getClass().getSimpleName());
            } finally { running.set(false); }
        }));
    }

    /** Only called by authenticated internal CDC worker, after successful routing drain. */
    static void acknowledge(Database db, List<DomainEvent> events) {
        if (events.isEmpty() || events.size() > MAX_ACK_BATCH)
            throw Status.INVALID_ARGUMENT.withDescription("Invalid outbox acknowledgement batch").asRuntimeException();

        // Stable order avoids opposing row locks with other workers. The outbox remains insert-only.
        var sorted = events.stream().sorted(Comparator.comparing(DomainEvent::getEventId)).toList();
        db.tx(c -> {
            for (DomainEvent event : sorted) {
                UUID id = parseId(event.getEventId());
                byte[] payload = one(c, "SELECT payload FROM event_outbox WHERE event_id=? FOR UPDATE",
                    r -> r.getBytes(1), id);
                // A record replayed after acknowledged retention is a harmless no-op.
                if (payload == null) continue;
                if (!Arrays.equals(payload, event.toByteArray()))
                    throw Status.FAILED_PRECONDITION.withDescription("Outbox acknowledgement payload mismatch").asRuntimeException();
                execute(c, """
                    INSERT INTO event_outbox_ack(event_id) VALUES (?)
                    ON DUPLICATE KEY UPDATE acknowledged_at=acknowledged_at
                    """, id);
            }
            return null;
        });
    }

    /** Bounded, transactional removal; no deletion of fresh or unacknowledged events. */
    int cleanupOnce() {
        if (!enabled) return 0;
        return db.tx(c -> {
            var eligible = list(c, """
                SELECT event_id FROM event_outbox_ack
                WHERE acknowledged_at<=TIMESTAMPADD(HOUR,?,UTC_TIMESTAMP(3))
                ORDER BY acknowledged_at,event_id LIMIT %d
                """.formatted(DELETE_BATCH), r -> uuid(r, "event_id"), -graceHours);
            // Lock outbox rows in the same stable UUID order as acknowledge().
            // Ack timestamps never change; ack rows only disappear when their parent is deleted.
            int deleted = 0;
            for (UUID id : eligible.stream().sorted(Comparator.comparing(UUID::toString)).toList())
                deleted += execute(c, """
                    DELETE FROM event_outbox WHERE event_id=? AND EXISTS(
                        SELECT 1 FROM event_outbox_ack WHERE event_id=?
                        AND acknowledged_at<=TIMESTAMPADD(HOUR,?,UTC_TIMESTAMP(3)))
                    """, id, id, -graceHours);
            return deleted;
        });
    }
}
