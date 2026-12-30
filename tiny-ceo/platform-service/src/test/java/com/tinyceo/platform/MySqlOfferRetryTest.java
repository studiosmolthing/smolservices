package com.tinyceo.platform;

import com.tinyceo.contracts.*;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.UUID;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

/** Durable deadline tests against disposable real MySQL; no sleeps. */
@EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
final class MySqlOfferRetryTest {
    @Test void exhaustedOfferRemainsQueuedAndOnlyRealCapacityWakeResumesIt() throws Exception {
        Fixture f=fixture();
        Ticket original=f.createEmail();
        f.drain();
        exhaust(f,original.getId());
        var parked=f.ticket(original.getId());
        assertEquals("NEW",parked.getStatus());
        assertEquals("QUEUED",parked.getRoutingPhase());
        assertTrue(parked.getRetryPaused());
        long events=f.offerEvents(original.getId());

        // Heartbeats and unrelated new tickets must never reset the exhausted budget.
        f.state("AWAY"); // Still email-eligible; no increase in this channel.
        f.heartbeatDue();
        f.drain();
        assertTrue(f.ticket(original.getId()).getRetryPaused());
        Ticket other=f.createEmail();
        f.drain();
        assertEquals("OFFERED",f.ticket(other.getId()).getRoutingPhase());
        assertEquals(events,f.offerEvents(original.getId()));
        var accepted=f.accept(other.getId());
        f.tickets.close(f.officeToken,CloseRequest.newBuilder().setTicketId(accepted.getId())
            .setExpectedVersion(accepted.getVersion()).build());
        f.drain(); // explicit close: real eligible capacity was released
        var resumed=f.ticket(original.getId());
        assertEquals("OFFERED",resumed.getRoutingPhase());
        assertFalse(resumed.getRetryPaused());
        assertEquals(1,f.attempts(original.getId()));
        assertEquals(4,f.offerCount(original.getId()));
        assertEquals(1,f.bird().getEmailUsed());
    }

    @Test void eligibilityIncreaseResumesParkedEmailButAutomaticReleaseAndLaptopHeartbeatDoNot() throws Exception {
        Fixture f=fixture();
        Ticket original=f.createEmail();
        f.drain();
        exhaust(f,original.getId());
        long events=f.offerEvents(original.getId());

        Ticket other=f.createEmail();
        f.drain();
        f.expireOffer(other.getId()); // automatic capacity release; NOT a fresh eligibility epoch
        f.drain();
        assertTrue(f.ticket(original.getId()).getRetryPaused());
        for(int i=0;i<5;i++) { f.heartbeatDue(); f.drain(); }
        assertEquals(events,f.offerEvents(original.getId()));

        f.state("OFFLINE");
        f.drain();
        assertTrue(f.ticket(original.getId()).getRetryPaused());
        f.state("ONLINE");
        f.drain();
        assertEquals("OFFERED",f.ticket(original.getId()).getRoutingPhase());
        assertEquals(1,f.attempts(original.getId()));
        assertEquals(4,f.offerCount(original.getId()));
    }

    @Test void dueBackoffIsConsumedOnceWhenNoCapacityIsAvailable() throws Exception {
        Fixture f=fixture();
        f.db.tx(c->Database.execute(c,"UPDATE channel_capacity SET max_slots=1 WHERE workspace_id=? AND channel='EMAIL'",f.workspace));
        Ticket first=f.createEmail();
        f.drain();
        f.expireOffer(first.getId());
        f.drain();
        Ticket occupying=f.createEmail();
        f.drain();
        var accepted=f.accept(occupying.getId());
        assertEquals(1,f.bird().getEmailUsed());

        f.retryDue(first.getId());
        f.drain();
        assertEquals("QUEUED",f.ticket(first.getId()).getRoutingPhase());
        assertFalse(f.hasRetryDeadline(first.getId()),"A due timer must not keep polling a full birb");
        int offers=f.offerCount(first.getId());
        for(int i=0;i<4;i++)f.drain();
        assertEquals(offers,f.offerCount(first.getId()));

        f.tickets.close(f.officeToken,CloseRequest.newBuilder().setTicketId(accepted.getId())
            .setExpectedVersion(accepted.getVersion()).build());
        f.drain();
        assertEquals("OFFERED",f.ticket(first.getId()).getRoutingPhase());
        assertEquals(1,f.bird().getEmailUsed());
    }

    private static void exhaust(Fixture f,String id)throws Exception {
        for(int attempt=1;attempt<=OfferRetry.MAX_ATTEMPTS;attempt++){
            var offered=f.ticket(id);
            assertEquals("OFFERED",offered.getRoutingPhase());
            assertEquals(attempt,f.attempts(id));
            assertEquals(1,f.bird().getEmailUsed());
            f.expireOffer(id);
            // Simulate two workers seeing the same due offer. Workspace lock protects release.
            try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
                var a=pool.submit(f.routing::drain);
                var b=pool.submit(f.routing::drain);
                a.get();b.get();
            }
            assertEquals("QUEUED",f.ticket(id).getRoutingPhase());
            assertEquals(0,f.bird().getEmailUsed());
            assertEquals(attempt,f.offerCount(id));
            assertEquals(attempt,f.releasedCount(id));
            assertEquals(attempt>=OfferRetry.MAX_ATTEMPTS,f.ticket(id).getRetryPaused());
            assertEquals(attempt<OfferRetry.MAX_ATTEMPTS,f.hasRetryDeadline(id));
            assertEquals(2L*attempt,f.offerEvents(id),"Exactly one offer and one expiry event per attempt");
            if(attempt<OfferRetry.MAX_ATTEMPTS)
                assertEquals(attempt==1?5:15,f.retryDelaySeconds(id));
            assertEquals(Status.Code.ABORTED,assertThrows(StatusRuntimeException.class,()->f.tickets.accept(f.officeToken,
                OfferRequest.newBuilder().setTicketId(id).setOfferId(offered.getOfferId())
                    .setExpectedVersion(offered.getVersion()).build())).getStatus().getCode());
            // An immediate drain cannot re-offer even though the slot was freed.
            f.drain();
            assertEquals(attempt,f.offerCount(id));
            if(attempt<OfferRetry.MAX_ATTEMPTS){f.retryDue(id);f.drain();}
        }
    }

    private static Fixture fixture() throws Exception {
        Database db=new Database(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USER"),System.getenv("DB_TEST_PASSWORD"));
        db.migrate();
        Access access=new Access(db);
        TicketStore tickets=new TicketStore(db);
        OfficeStore office=new OfficeStore(db,tickets);
        var guest=access.guest(null);
        String birb=id();
        Fixture f=new Fixture(db,tickets,office,new RoutingStore(db,tickets),
            guest.actor().workspace(),guest.token(),access.customer(guest.token(),null).token(),birb);
        office.recruit(f.officeToken,RecruitRequest.newBuilder().setBirbId(birb).setName("Lulu")
            .setSpecies("cockatiel").setColour("lutino").build());
        f.state("ONLINE");
        return f;
    }

    private record Fixture(Database db,TicketStore tickets,OfficeStore office,RoutingStore routing,
                           UUID workspace,String officeToken,String customerToken,String birbId) {
        void drain(){routing.drain();}
        Birb bird(){return office.snapshot(officeToken).getBirbs(0);}
        Ticket ticket(String id){return db.tx(c->tickets.ticket(c,workspace,UUID.fromString(id)));}
        Birb state(String state){return office.changeState(officeToken,StateRequest.newBuilder()
            .setBirbId(birbId).setExpectedVersion(bird().getVersion()).setState(state).build());}
        Ticket createEmail(){return tickets.create(customerToken,TicketRequest.newBuilder().setTicketId(id())
            .setFirstMessageId(id()).setChannel("EMAIL").setCustomerEmail("guest@example.test").setCustomerName("Guest")
            .setSubject("Question").setMessage("Hello birb").build());}
        Ticket accept(String id){var t=ticket(id);return tickets.accept(officeToken,OfferRequest.newBuilder()
            .setTicketId(id).setOfferId(t.getOfferId()).setExpectedVersion(t.getVersion()).build());}
        void expireOffer(String id){var t=ticket(id);db.tx(c->Database.execute(c,"""
            UPDATE offers SET expires_at=TIMESTAMPADD(SECOND,-1,UTC_TIMESTAMP(3))
            WHERE workspace_id=? AND offer_id=?
            """,workspace,UUID.fromString(t.getOfferId())));}
        void retryDue(String id){db.tx(c->Database.execute(c,"""
            UPDATE tickets SET offer_retry_at=TIMESTAMPADD(SECOND,-1,UTC_TIMESTAMP(3))
            WHERE workspace_id=? AND ticket_id=? AND offer_retry_at IS NOT NULL
            """,workspace,UUID.fromString(id)));}
        void heartbeatDue(){db.tx(c->Database.execute(c,"""
            UPDATE birb_sessions SET last_heartbeat_at=TIMESTAMPADD(SECOND,-60,UTC_TIMESTAMP(3))
            WHERE workspace_id=? AND birb_id=?
            """,workspace,UUID.fromString(birbId)));}
        int attempts(String id){return scalar("SELECT offer_attempts FROM tickets WHERE workspace_id=? AND ticket_id=?",id);}
        int offerCount(String id){return scalar("SELECT COUNT(*) FROM offers WHERE workspace_id=? AND ticket_id=?",id);}
        int releasedCount(String id){return scalar("SELECT COUNT(*) FROM offers WHERE workspace_id=? AND ticket_id=? AND released_at IS NOT NULL",id);}
        boolean hasRetryDeadline(String id){return scalar("SELECT offer_retry_at IS NOT NULL FROM tickets WHERE workspace_id=? AND ticket_id=?",id)==1;}
        int retryDelaySeconds(String id){return scalar("SELECT TIMESTAMPDIFF(SECOND,updated_at,offer_retry_at) FROM tickets WHERE workspace_id=? AND ticket_id=?",id);}
        long offerEvents(String id){return scalar("SELECT COUNT(*) FROM event_outbox WHERE workspace_id=? AND aggregate_id=? AND event_type IN ('TICKET_OFFERED','OFFER_EXPIRED')",id);}
        int scalar(String sql,String id){return db.tx(c->Database.one(c,sql,r->r.getInt(1),workspace,UUID.fromString(id)));}
    }
    private static String id(){return UUID.randomUUID().toString();}
}
