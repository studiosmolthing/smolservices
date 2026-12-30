package com.tinyceo.platform;

import com.tinyceo.contracts.*;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Advance persisted deadlines directly in an isolated MySQL database; no sleeps or browser heartbeat. */
@EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
final class MySqlPresenceTest {
    @Test void laptopDisconnectAppliesConfiguredStateAndPreservesAssignedChat() throws Exception {
        Fixture f=fixture();
        f.db.tx(c->Database.execute(c,"UPDATE policies SET disconnect_state_id=? WHERE workspace_id=?",
            OfficeStore.stateId(c,f.workspace,"AWAY"),f.workspace));

        Ticket assigned=f.createChat();
        f.routing.drain();
        assigned=f.ticket(assigned.getId());
        assigned=f.tickets.accept(f.officeToken,OfferRequest.newBuilder().setTicketId(assigned.getId())
            .setOfferId(assigned.getOfferId()).setExpectedVersion(assigned.getVersion()).build());
        Ticket pending=f.createChat();
        f.routing.drain();
        assertEquals(2,f.bird().getChatUsed());

        Birb closed=f.laptop(false);
        assertFalse(closed.getConnected());
        assertEquals("ONLINE",closed.getState()); // grace period
        assertFalse(closed.getDisconnectDueAt().isEmpty());
        assertEquals(1,closed.getChatUsed());
        assertEquals("QUEUED",f.ticket(pending.getId()).getRoutingPhase());

        f.due("disconnect_due_at");
        f.due("last_heartbeat_at");
        LocalDateTime stoppedHeartbeat=f.heartbeat();
        f.routing.drain();
        Birb timedOut=f.bird();
        assertEquals("AWAY",timedOut.getState());
        assertFalse(timedOut.getConnected());
        assertEquals("",timedOut.getDisconnectDueAt());
        assertEquals(stoppedHeartbeat,f.heartbeat()); // a closed laptop never emits server heartbeats
        assertEquals(1,timedOut.getChatUsed());
        assertEquals("ASSIGNED",f.ticket(assigned.getId()).getRoutingPhase());

        Birb reopened=f.laptop(true);
        assertTrue(reopened.getConnected());
        assertEquals("AWAY",reopened.getState()); // reconnect must not restore previous Online state
        assertFalse(reopened.getAtDesk());
        assertFalse(reopened.getIdleDueAt().isEmpty()); // reopening away starts a fresh idle deadline
        f.routing.drain();
        assertEquals("QUEUED",f.ticket(pending.getId()).getRoutingPhase());
        Birb online=f.state("ONLINE");
        assertTrue(online.getAtDesk());
        assertEquals("",online.getIdleDueAt());
        f.routing.drain();
        assertEquals("OFFERED",f.ticket(pending.getId()).getRoutingPhase());
        assertEquals(2,f.bird().getChatUsed());
    }

    @Test void idleAndDisconnectCancellationAndServerHeartbeatAreIndependent() throws Exception {
        Fixture f=fixture();
        // Missing target is explicitly allowed to fall back to the core Offline state.
        f.db.tx(c->Database.execute(c,"UPDATE policies SET idle_state_id=NULL WHERE workspace_id=?",f.workspace));
        Birb away=f.desk(false);
        assertFalse(away.getAtDesk());
        assertTrue(away.getConnected());
        assertEquals("ONLINE",away.getState());
        assertFalse(away.getIdleDueAt().isEmpty());
        f.due("idle_due_at");
        Birb returned=f.desk(true); // return before worker claims deadline
        assertEquals("",returned.getIdleDueAt());
        f.routing.drain();
        assertEquals("ONLINE",f.bird().getState());

        f.laptop(false);
        f.due("disconnect_due_at");
        f.laptop(true); // cancel even if overdue before worker transaction takes lock
        f.routing.drain();
        assertEquals("ONLINE",f.bird().getState());
        f.laptop(false);
        Birb walkingDisconnected=f.desk(false);
        assertEquals("",walkingDisconnected.getIdleDueAt());
        Birb reopeningAway=f.laptop(true);
        assertFalse(reopeningAway.getIdleDueAt().isEmpty());
        assertEquals("",reopeningAway.getDisconnectDueAt());

        f.due("last_heartbeat_at");
        LocalDateTime old=f.heartbeat();
        f.routing.drain(); // only worker tick; no browser activity or requests are needed to heartbeat
        assertTrue(f.heartbeat().isAfter(old));
        f.due("idle_due_at");
        f.routing.drain();
        Birb idle=f.bird();
        assertEquals("OFFLINE",idle.getState());
        assertTrue(idle.getConnected()); // state timeout does not close the laptop
        assertEquals("",idle.getIdleDueAt());
        assertEquals("OFFLINE",f.desk(true).getState());

        Access.Session other=new Access(f.db).guest(null);
        assertEquals(Status.Code.NOT_FOUND,assertThrows(StatusRuntimeException.class,()->f.presence.setLaptop(other.token(),
            LaptopConnectionRequest.newBuilder().setBirbId(f.birbId).setConnected(false)
                .setExpectedVersion(f.bird().getVersion()).build())).getStatus().getCode());
    }

    @Test void inactiveChatStopsOffersButKeepsAssignedReservationUntilClose() throws Exception {
        Fixture f=fixture();
        Ticket assigned=f.createChat();
        f.routing.drain();
        assigned=f.ticket(assigned.getId());
        assigned=f.tickets.accept(f.officeToken,OfferRequest.newBuilder().setTicketId(assigned.getId())
            .setOfferId(assigned.getOfferId()).setExpectedVersion(assigned.getVersion()).build());
        Ticket offered=f.createChat();
        f.routing.drain();
        assertEquals(2,f.bird().getChatUsed());
        // Both tickets pass the inactivity deadline. Worker processes inactivity before regular offer expiry.
        f.db.tx(c->Database.execute(c,"""
            UPDATE tickets SET chat_inactive_at=TIMESTAMPADD(SECOND,-1,UTC_TIMESTAMP(3))
            WHERE workspace_id=? AND channel='CHAT'
            """,f.workspace));
        f.routing.drain();
        Ticket inactiveAssigned=f.ticket(assigned.getId()),inactiveUnassigned=f.ticket(offered.getId());
        assertFalse(inactiveAssigned.getChatActive());
        assertEquals("OPEN",inactiveAssigned.getStatus());
        assertEquals("ASSIGNED",inactiveAssigned.getRoutingPhase());
        assertFalse(inactiveUnassigned.getChatActive());
        assertEquals("NEW",inactiveUnassigned.getStatus());
        assertEquals("NONE",inactiveUnassigned.getRoutingPhase());
        assertEquals("",inactiveUnassigned.getOfferId());
        assertEquals(1,f.bird().getChatUsed());
        f.routing.drain();
        assertEquals(1,f.bird().getChatUsed());

        Ticket replied=f.tickets.reply(f.officeToken,ReplyRequest.newBuilder().setTicketId(inactiveAssigned.getId())
            .setBirbId(f.birbId).setMessageId(id()).setBody("Still here!").build());
        assertTrue(replied.getChatActive()); // a new interaction restarts chat inactivity timer
        f.tickets.close(f.officeToken,CloseRequest.newBuilder().setTicketId(replied.getId())
            .setExpectedVersion(replied.getVersion()).build());
        assertEquals(0,f.bird().getChatUsed());
    }

    private static Fixture fixture() throws Exception {
        Database db=new Database(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USER"),System.getenv("DB_TEST_PASSWORD"));
        db.migrate();
        Access access=new Access(db);
        TicketStore tickets=new TicketStore(db);
        OfficeStore office=new OfficeStore(db,tickets);
        Access.Session guest=access.guest(null);
        String birbId=id();
        Fixture f=new Fixture(db,tickets,office,new PresenceStore(db,tickets),new RoutingStore(db,tickets),
            guest.actor().workspace(),guest.token(),access.customer(guest.token(),null).token(),birbId);
        f.office.recruit(f.officeToken,RecruitRequest.newBuilder().setBirbId(birbId).setName("Lulu")
            .setSpecies("cockatiel").setColour("lutino").build());
        f.state("ONLINE");
        return f;
    }

    private record Fixture(Database db,TicketStore tickets,OfficeStore office,PresenceStore presence,RoutingStore routing,
                           UUID workspace,String officeToken,String customerToken,String birbId) {
        Birb bird(){return office.snapshot(officeToken).getBirbs(0);}
        Ticket ticket(String id){return office.snapshot(officeToken).getTicketsList().stream()
            .filter(t->t.getId().equals(id)).findFirst().orElseThrow();}
        Birb laptop(boolean connected){return presence.setLaptop(officeToken,LaptopConnectionRequest.newBuilder()
            .setBirbId(birbId).setExpectedVersion(bird().getVersion()).setConnected(connected).build());}
        Birb desk(boolean atDesk){return presence.setAtDesk(officeToken,DeskPresenceRequest.newBuilder()
            .setBirbId(birbId).setExpectedVersion(bird().getVersion()).setAtDesk(atDesk).build());}
        Birb state(String state){return office.changeState(officeToken,StateRequest.newBuilder()
            .setBirbId(birbId).setExpectedVersion(bird().getVersion()).setState(state).build());}
        Ticket createChat(){return tickets.create(customerToken,TicketRequest.newBuilder().setTicketId(id())
            .setFirstMessageId(id()).setChannel("CHAT").setCustomerEmail("guest@example.test").setCustomerName("Guest")
            .setSubject("Question").setMessage("Hello birb").build());}
        void due(String column){
            if(!java.util.Set.of("idle_due_at","disconnect_due_at","last_heartbeat_at").contains(column)) throw new IllegalArgumentException();
            db.tx(c->Database.execute(c,"UPDATE birb_sessions SET "+column+"=TIMESTAMPADD(SECOND,-60,UTC_TIMESTAMP(3)) "
                +"WHERE workspace_id=? AND birb_id=?",workspace,UUID.fromString(birbId)));
        }
        LocalDateTime heartbeat(){return db.tx(c->Database.one(c,"SELECT last_heartbeat_at FROM birb_sessions WHERE workspace_id=? AND birb_id=?",
            row->row.getObject("last_heartbeat_at",LocalDateTime.class),workspace,UUID.fromString(birbId)));}
    }

    private static String id(){return UUID.randomUUID().toString();}
}
