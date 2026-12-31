package com.tinyceo.platform;

import com.tinyceo.contracts.*;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.UUID;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

/** Run only against an isolated, disposable MySQL database using DB_TEST_* variables. */
@EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
class MySqlOfficeTest {
    @Test void recruitNewMotionVariantsWithoutChangingExistingVarieties() throws Exception {
        Database db=new Database(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USER"),System.getenv("DB_TEST_PASSWORD"));
        db.migrate();
        String token=new Access(db).guest(null).token();
        OfficeStore office=new OfficeStore(db,new TicketStore(db));
        for(String[] variant:new String[][]{{"Pigeon","pigeon","classic"},{"Bibi","cockatiel","light_grey"},{"Blue","lovebird","sky_blue"}}) {
            Birb created=office.recruit(token,RecruitRequest.newBuilder().setBirbId(id()).setName(variant[0])
                .setSpecies(variant[1]).setColour(variant[2]).build());
            assertEquals(variant[1],created.getSpecies());
            assertEquals(variant[2],created.getColour());
        }
        Birb pigeon=office.snapshot(token).getBirbsList().stream().filter(b->b.getSpecies().equals("pigeon")).findFirst().orElseThrow();
        Birb edited=office.edit(token,EditBirbRequest.newBuilder().setBirbId(pigeon.getId()).setName("Bibi")
            .setSpecies("cockatiel").setColour("light_grey").setExpectedVersion(pigeon.getVersion()).build());
        assertEquals("light_grey",edited.getColour());
        assertEquals(Status.Code.INVALID_ARGUMENT,assertThrows(StatusRuntimeException.class,()->office.recruit(token,
            RecruitRequest.newBuilder().setBirbId(id()).setName("Invalid").setSpecies("pigeon").setColour("lutino").build())).getStatus().getCode());
        assertEquals(3,office.snapshot(token).getBirbsCount());
    }

    @Test void routeCapacityAndIsolateGuests() throws Exception {
        Database db=new Database(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USER"),System.getenv("DB_TEST_PASSWORD"));
        db.migrate();
        Access access=new Access(db);
        TicketStore tickets=new TicketStore(db);
        OfficeStore office=new OfficeStore(db,tickets);
        RoutingStore routing=new RoutingStore(db,tickets);
        Access.Session guest=access.guest(null), visitor=access.guest(null);
        String token=guest.token(),customer=access.customer(token,null).token();

        assertEquals(guest.actor(),access.guest(token).actor());
        assertNotEquals(guest.actor(),visitor.actor());
        assertEquals(Status.Code.UNAUTHENTICATED,
            assertThrows(StatusRuntimeException.class,()->office.snapshot(customer)).getStatus().getCode());

        RecruitRequest recruit=RecruitRequest.newBuilder().setBirbId(id()).setName("Lulu")
            .setSpecies("cockatiel").setColour("lutino").build();
        Birb birb=office.recruit(token,recruit);
        assertEquals("OFFLINE",birb.getState());
        assertEquals(birb,office.recruit(token,recruit)); // stable retry
        office.changeState(token,StateRequest.newBuilder().setBirbId(birb.getId()).setState("ONLINE")
            .setExpectedVersion(birb.getVersion()).build());
        assertEquals(0,office.snapshot(visitor.token()).getBirbsCount());

        TicketRequest first=request("CHAT");
        assertEquals(tickets.create(customer,first),tickets.create(customer,first));
        TicketRequest collision=request("CHAT").toBuilder().setFirstMessageId(first.getFirstMessageId()).build();
        assertEquals(Status.Code.ALREADY_EXISTS,assertThrows(StatusRuntimeException.class,
            ()->tickets.create(customer,collision)).getStatus().getCode());
        assertEquals(1,office.snapshot(token).getTicketsCount());
        for(int i=0;i<5;i++) tickets.create(customer,request("CHAT"));
        tickets.create(customer,request("EMAIL"));
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var a=pool.submit(routing::drain);
            var b=pool.submit(routing::drain);
            a.get(); b.get();
        }
        Snapshot snapshot=office.snapshot(token);
        assertEquals(5,snapshot.getBirbs(0).getChatUsed());
        assertEquals(1,snapshot.getBirbs(0).getEmailUsed());
        assertEquals(5,snapshot.getTicketsList().stream()
            .filter(t->t.getChannel().equals("CHAT")&&t.getRoutingPhase().equals("OFFERED")).count());
        assertEquals(1,snapshot.getTicketsList().stream().filter(t->t.getRoutingPhase().equals("QUEUED")).count());

        Ticket offered=snapshot.getTicketsList().stream()
            .filter(t->t.getChannel().equals("CHAT")&&t.getRoutingPhase().equals("OFFERED")).findFirst().orElseThrow();
        OfferRequest accept=OfferRequest.newBuilder().setTicketId(offered.getId()).setOfferId(offered.getOfferId())
            .setExpectedVersion(offered.getVersion()).build();
        assertEquals(Status.Code.NOT_FOUND,
            assertThrows(StatusRuntimeException.class,()->tickets.accept(visitor.token(),accept)).getStatus().getCode());
        Ticket assigned=tickets.accept(token,accept);
        assertEquals("ASSIGNED",assigned.getRoutingPhase());
        ReplyRequest reply=ReplyRequest.newBuilder().setTicketId(assigned.getId()).setBirbId(birb.getId())
            .setMessageId(id()).setBody("Seeds are in the cupboard!").build();
        Ticket answered=tickets.reply(token,reply);
        assertEquals(answered,tickets.reply(token,reply));
        assertEquals(2,answered.getMessagesCount());
        CloseRequest close=CloseRequest.newBuilder().setTicketId(answered.getId()).setExpectedVersion(answered.getVersion()).build();
        Ticket closed=tickets.close(token,close);
        assertEquals("CLOSED",closed.getStatus());
        assertEquals(closed,tickets.close(token,close));
        assertEquals(4,office.snapshot(token).getBirbs(0).getChatUsed());
        routing.drain();
        assertEquals(5,office.snapshot(token).getBirbs(0).getChatUsed());
        assertEquals(0,office.snapshot(visitor.token()).getTicketsCount());
    }

    @Test void expireAndReleaseOfferWithoutDoubleCapacity() throws Exception {
        Database db=new Database(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USER"),System.getenv("DB_TEST_PASSWORD"));
        db.migrate();
        Access access=new Access(db);
        TicketStore tickets=new TicketStore(db);
        OfficeStore office=new OfficeStore(db,tickets);
        RoutingStore routing=new RoutingStore(db,tickets);
        Access.Session guest=access.guest(null);
        String token=guest.token(),customer=access.customer(token,null).token();
        Birb birb=office.recruit(token,RecruitRequest.newBuilder().setBirbId(id()).setName("Bibi")
            .setSpecies("lovebird").setColour("sky_blue").build());
        Birb online=office.changeState(token,StateRequest.newBuilder().setBirbId(birb.getId()).setState("ONLINE")
            .setExpectedVersion(birb.getVersion()).build());
        tickets.create(customer,request("CHAT"));
        routing.drain();
        Ticket offered=office.snapshot(token).getTickets(0);
        db.tx(c->Database.execute(c,"UPDATE offers SET expires_at=TIMESTAMPADD(SECOND,-1,UTC_TIMESTAMP(3)) WHERE workspace_id=? AND offer_id=?",
            guest.actor().workspace(),UUID.fromString(offered.getOfferId())));
        routing.drain();
        Snapshot waiting=office.snapshot(token);
        assertEquals("QUEUED",waiting.getTickets(0).getRoutingPhase());
        assertEquals(0,waiting.getBirbs(0).getChatUsed());
        // Advance the durable backoff instead of sleeping or bypassing the worker timer path.
        db.tx(c->Database.execute(c,"UPDATE tickets SET offer_retry_at=TIMESTAMPADD(SECOND,-1,UTC_TIMESTAMP(3)) WHERE workspace_id=? AND ticket_id=?",
            guest.actor().workspace(),UUID.fromString(offered.getId())));
        routing.drain();
        Snapshot retry=office.snapshot(token);
        Ticket reoffered=retry.getTickets(0);
        assertNotEquals(offered.getOfferId(),reoffered.getOfferId());
        assertEquals("OFFERED",reoffered.getRoutingPhase());
        assertEquals(1,retry.getBirbs(0).getChatUsed()); // expired reservation released exactly once
        assertThrows(StatusRuntimeException.class,()->tickets.accept(token,OfferRequest.newBuilder()
            .setTicketId(offered.getId()).setOfferId(offered.getOfferId()).setExpectedVersion(offered.getVersion()).build()));
        office.changeState(token,StateRequest.newBuilder().setBirbId(birb.getId()).setState("AWAY")
            .setExpectedVersion(online.getVersion()).build());
        tickets.create(customer,request("EMAIL"));
        routing.drain();
        Snapshot away=office.snapshot(token);
        assertEquals(0,away.getBirbs(0).getChatUsed());
        assertEquals(1,away.getBirbs(0).getEmailUsed());
        assertEquals("QUEUED",away.getTicketsList().stream().filter(t->t.getId().equals(reoffered.getId()))
            .findFirst().orElseThrow().getRoutingPhase());
    }

    @Test void boundedSnapshotRejectsExcessUtf8Messages() throws Exception {
        Database db=new Database(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USER"),System.getenv("DB_TEST_PASSWORD"));
        db.migrate();
        Access access=new Access(db);
        TicketStore tickets=new TicketStore(db);
        OfficeStore office=new OfficeStore(db,tickets);
        RoutingStore routing=new RoutingStore(db,tickets);
        Access.Session guest=access.guest(null);
        String token=guest.token(),customer=access.customer(token,null).token();
        Birb birb=office.recruit(token,RecruitRequest.newBuilder().setBirbId(id()).setName("Coco")
            .setSpecies("cockatiel").setColour("grey").build());
        office.changeState(token,StateRequest.newBuilder().setBirbId(birb.getId()).setState("ONLINE")
            .setExpectedVersion(birb.getVersion()).build());
        tickets.create(customer,request("CHAT"));
        tickets.create(customer,request("CHAT"));
        routing.drain();
        var assigned=office.snapshot(token).getTicketsList().stream()
            .map(t->tickets.accept(token,OfferRequest.newBuilder().setTicketId(t.getId()).setOfferId(t.getOfferId())
                .setExpectedVersion(t.getVersion()).build())).toList();
        assertEquals(2,assigned.size());
        String body="鳥".repeat(2000); // 6000 bytes in UTF-8, despite only 2000 UTF-16 characters.
        for(int i=0;i<124;i++) {
            int target=i/80;
            tickets.reply(token,ReplyRequest.newBuilder().setTicketId(assigned.get(target).getId()).setBirbId(birb.getId())
                .setMessageId(id()).setBody(body).build());
        }
        assertEquals(Status.Code.RESOURCE_EXHAUSTED,assertThrows(StatusRuntimeException.class,()->tickets.reply(token,
            ReplyRequest.newBuilder().setTicketId(assigned.get(1).getId()).setBirbId(birb.getId())
                .setMessageId(id()).setBody(body).build())).getStatus().getCode());
        Snapshot snapshot=office.snapshot(token);
        assertEquals(126,snapshot.getTicketsList().stream().mapToInt(Ticket::getMessagesCount).sum());
        assertTrue(snapshot.getSerializedSize()<1_000_000);
    }

    private static TicketRequest request(String channel) {
        return TicketRequest.newBuilder().setTicketId(id()).setFirstMessageId(id()).setChannel(channel)
            .setCustomerName("Guest").setCustomerEmail("guest@example.test").setSubject("Seed questions")
            .setMessage("Hello birb!").build();
    }

    private static String id(){ return UUID.randomUUID().toString(); }
}
