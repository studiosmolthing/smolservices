package com.tinyceo.platform;

import com.tinyceo.contracts.DomainEvent;
import com.tinyceo.contracts.AcknowledgeOutboxRequest;
import com.tinyceo.contracts.Empty;
import com.tinyceo.contracts.RoutingRpcGrpc;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static com.tinyceo.platform.Database.*;
import static org.junit.jupiter.api.Assertions.*;

final class OutboxRetentionTest {
    @Test void disabledCleanupAndUnauthenticatedAcknowledgementDoNotTouchDatabase() {
        assertEquals(0, new OutboxRetention(null,false,48).cleanupOnce());
        assertThrows(IllegalArgumentException.class, () -> new OutboxRetention(null,true,47));
        var failure = new AtomicReference<Throwable>();
        var service = (RoutingRpcGrpc.RoutingRpcImplBase)new GrpcServices(null,"private-test-token").routing();
        service.acknowledgeOutbox(AcknowledgeOutboxRequest.getDefaultInstance(), new StreamObserver<Empty>() {
            @Override public void onNext(Empty result) { fail("Unauthorized worker"); }
            @Override public void onError(Throwable error) { failure.set(error); }
            @Override public void onCompleted() { fail("Unauthorized worker"); }
        });
        assertEquals(Status.Code.PERMISSION_DENIED, Status.fromThrowable(failure.get()).getCode());
        assertEquals(Status.Code.INVALID_ARGUMENT, assertThrows(StatusRuntimeException.class,
            () -> OutboxRetention.acknowledge(null,List.of())).getStatus().getCode());
    }

    @Test
    @EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
    void oldUnacknowledgedAndFreshAcknowledgedRowsSurviveWhileOldAcknowledgementIsDeleted() throws Exception {
        Database db = new Database(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USER"),System.getenv("DB_TEST_PASSWORD"));
        db.migrate();
        var unacknowledged = seed(db);
        var old = seed(db);
        var fresh = seed(db);
        var candidates = java.util.stream.Stream.of(seed(db),seed(db))
            .sorted(java.util.Comparator.comparing(DomainEvent::getEventId)).toList();
        var current = candidates.getFirst(); // Good event must be written before mismatch aborts.
        var mismatch = candidates.getLast();

        // Disposable unit-test database only: backdate creation, not the delivery proof.
        db.tx(c -> execute(c, "UPDATE event_outbox SET created_at=TIMESTAMPADD(HOUR,-72,UTC_TIMESTAMP(3)) WHERE event_id=?",
            parseId(unacknowledged.getEventId())));
        // A bad payload aborts the entire transaction, including any earlier matched row.
        var invalid = mismatch.toBuilder().setType("TICKET_WRONG").build();
        assertEquals(Status.Code.FAILED_PRECONDITION, assertThrows(StatusRuntimeException.class,
            () -> OutboxRetention.acknowledge(db, List.of(current,invalid))).getStatus().getCode());
        assertEquals(0, ackCount(db,current));
        assertEquals(0, ackCount(db,mismatch));

        OutboxRetention.acknowledge(db, List.of(old,fresh));
        db.tx(c -> execute(c, "UPDATE event_outbox_ack SET acknowledged_at=TIMESTAMPADD(HOUR,-72,UTC_TIMESTAMP(3)) WHERE event_id=?",
            parseId(old.getEventId())));
        OutboxRetention.acknowledge(db, List.of(old,fresh)); // Replay must not move the original proof time.
        assertEquals(1, ackCount(db,old));
        assertEquals(0, new OutboxRetention(db,false,48).cleanupOnce());
        assertEquals(1,new OutboxRetention(db,true,48).cleanupOnce());
        assertEquals(0,eventCount(db,old));
        assertEquals(0, ackCount(db,old),"Cascading delete bounds acknowledgement storage");
        assertEquals(1,eventCount(db,unacknowledged));
        assertEquals(0,ackCount(db,unacknowledged));
        assertEquals(1,eventCount(db,fresh));
        assertEquals(1,ackCount(db,fresh));
        OutboxRetention.acknowledge(db,List.of(old)); // Offset may be replayed after retention.
        assertEquals(0,ackCount(db,old));
        assertEquals(0,new OutboxRetention(db,true,48).cleanupOnce());
    }

    private static DomainEvent seed(Database db) {
        UUID id=UUID.randomUUID(), workspace=UUID.randomUUID(), aggregate=UUID.randomUUID();
        var event=DomainEvent.newBuilder().setEventId(id.toString()).setWorkspaceId(workspace.toString())
            .setAggregateId(aggregate.toString()).setType("TICKET_CREATED").setVersion(1).build();
        db.tx(c -> execute(c, """
            INSERT INTO event_outbox(event_id,workspace_id,aggregate_type,aggregate_id,aggregate_version,event_type,topic,partition_key,payload)
            VALUES (?,?,'ticket',?,1,'TICKET_CREATED','tinyceo.ticket',?,?)
            """, id, workspace, aggregate, workspace+":"+aggregate, event.toByteArray()));
        return event;
    }

    private static long ackCount(Database db,DomainEvent event) {
        return db.tx(c -> one(c,"SELECT COUNT(*) FROM event_outbox_ack WHERE event_id=?",r->r.getLong(1),parseId(event.getEventId())));
    }

    private static long eventCount(Database db,DomainEvent event) {
        return db.tx(c -> one(c,"SELECT COUNT(*) FROM event_outbox WHERE event_id=?",r->r.getLong(1),parseId(event.getEventId())));
    }
}
