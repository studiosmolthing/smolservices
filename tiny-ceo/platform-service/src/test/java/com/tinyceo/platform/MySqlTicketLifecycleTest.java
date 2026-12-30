package com.tinyceo.platform;

import com.tinyceo.contracts.*;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Integration tests against a disposable MySQL schema; force deadlines, do not sleep. */
@EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
final class MySqlTicketLifecycleTest {
    @Test void removeBirbTransfersActiveWorkFreesDeskAndPreservesHistory() throws Exception {
        Fixture f=fixture();
        Birb lulu=f.recruit("Lulu");
        lulu=f.office.edit(f.officeToken,EditBirbRequest.newBuilder().setBirbId(lulu.getId())
            .setName("Coco").setSpecies("cockatiel").setColour("grey").setExpectedVersion(lulu.getVersion()).build());
        Birb online=f.online(lulu);
        Ticket closed=f.accept(f.create("CHAT"));
        closed=f.birbReply(closed,"Seeds are ready");
        f.tickets.close(f.officeToken,command(closed));
        Ticket active=f.accept(f.create("CHAT"));
        active=f.birbReply(active,"I found the answer");
        active=f.tickets.changeStatus(f.officeToken,status(active,"PENDING"));
        Ticket inactive=f.accept(f.create("CHAT"));
        f.expireChat(inactive);
        Ticket pending=f.create("CHAT");
        f.routing.drain();
        assertEquals("OFFERED",f.ticket(pending).getRoutingPhase());
        assertFalse(f.ticket(inactive).getChatActive());
        assertEquals(3,f.bird(online.getId()).getChatUsed());

        RemoveBirbRequest remove=RemoveBirbRequest.newBuilder().setBirbId(online.getId())
            .setExpectedVersion(f.bird(online.getId()).getVersion()).build();
        Access.Session outsider=new Access(f.db).guest(null);
        assertEquals(Status.Code.NOT_FOUND,assertThrows(StatusRuntimeException.class,()->f.office.remove(outsider.token(),remove))
            .getStatus().getCode());
        BirbRemoval removed=f.office.remove(f.officeToken,remove);
        assertEquals(removed,f.office.remove(f.officeToken,remove));
        assertEquals(0,f.snapshot().getBirbsCount());
        assertEquals("OPEN",f.ticket(active).getStatus());
        assertEquals("QUEUED",f.ticket(active).getRoutingPhase());
        assertEquals("QUEUED",f.ticket(pending).getRoutingPhase());
        assertEquals("NONE",f.ticket(inactive).getRoutingPhase());
        assertEquals("",f.ticket(inactive).getBirbId());
        assertEquals("CLOSED",f.ticket(closed).getStatus());
        assertEquals(online.getId(),f.ticket(closed).getBirbId());
        assertEquals("Coco",f.ticket(closed).getAssigneeName());
        assertEquals("Coco",f.ticket(active).getMessages(1).getSenderName());
        Long remaining=f.db.tx(c->Database.one(c,"SELECT SUM(used) FROM channel_capacity WHERE workspace_id=? AND birb_id=?",
            row->row.getLong(1),f.workspace,UUID.fromString(online.getId())));
        assertEquals(0L,remaining.longValue());

        Birb replacement=f.online(f.recruit("Mochi"));
        assertEquals(online.getX(),replacement.getX());
        assertEquals(online.getY(),replacement.getY());
        f.routing.drain();
        assertEquals(replacement.getId(),f.ticket(active).getOfferedBirbId());
        assertEquals(replacement.getId(),f.ticket(pending).getOfferedBirbId());
        assertEquals("NONE",f.ticket(inactive).getRoutingPhase());
        Ticket reactivated=f.customerReply(inactive,id(),"Still need help");
        assertTrue(reactivated.getChatActive());
        assertEquals("QUEUED",reactivated.getRoutingPhase());
        f.routing.drain();
        assertEquals(replacement.getId(),f.ticket(inactive).getOfferedBirbId());
    }

    @Test void customerFollowupIsScopedIdempotentAndReopensPending() throws Exception {
        Fixture f=fixture();
        f.online(f.recruit("Lulu"));
        Ticket initial=f.create("CHAT");
        Ticket offered=f.accept(initial);
        Ticket pending=f.tickets.changeStatus(f.officeToken,status(offered,"PENDING"));
        String message=id();
        Ticket replied=f.customerReply(pending,message,"One more question");
        assertEquals("OPEN",replied.getStatus());
        assertEquals(2,replied.getMessagesCount());
        String stored=f.db.tx(c->Database.one(c,"SELECT created_at FROM messages WHERE workspace_id=? AND message_id=?",
            row->row.getObject(1,LocalDateTime.class).toInstant(ZoneOffset.UTC).toString(),f.workspace,UUID.fromString(message)));
        assertEquals(stored,replied.getMessages(1).getCreatedAt());
        assertEquals(initial.getMessages(0).getCreatedAt(),replied.getMessages(0).getCreatedAt());
        assertEquals("Guest",replied.getMessages(1).getSenderName());
        assertEquals(replied,f.customerReply(pending,message,"One more question"));
        assertEquals(Status.Code.ALREADY_EXISTS,assertThrows(StatusRuntimeException.class,()->
            f.customerReply(pending,message,"Changed content")).getStatus().getCode());

        Access outsiderAccess=new Access(f.db);
        Access.Session outsider=outsiderAccess.guest(null);
        String otherCustomer=outsiderAccess.customer(outsider.token(),null).token();
        assertEquals(Status.Code.NOT_FOUND,assertThrows(StatusRuntimeException.class,()->f.tickets.customerReply(otherCustomer,
            CustomerReplyRequest.newBuilder().setTicketId(pending.getId()).setMessageId(id()).setBody("No access").build())).getStatus().getCode());
        assertThrows(StatusRuntimeException.class,()->f.tickets.endChat(otherCustomer,endCommand(f,replied)));

        Ticket ended=f.tickets.endChat(f.customerToken,endCommand(f,replied));
        assertEquals("CLOSED",ended.getStatus());
        assertEquals(ended,f.tickets.endChat(f.customerToken,endCommand(f,replied)));
        assertEquals(ended,f.customerReply(ended,message,"One more question")); // exact retry safe after close
        assertThrows(StatusRuntimeException.class,()->f.customerReply(ended,id(),"Cannot reopen terminal ticket"));
    }

    @Test void customerTicketLookupRequiresBothCurrentRolesAndHidesOtherTickets() throws Exception {
        Fixture f=fixture();
        Ticket created=f.create("CHAT");
        var request=CustomerTicketRequest.newBuilder().setTicketId(created.getId()).build();
        assertEquals(created,f.tickets.getCustomerTicket(f.customerToken,f.officeToken,request).getTicket());
        var wrongId=CustomerTicketRequest.newBuilder().setTicketId(id()).build();
        assertFalse(f.tickets.getCustomerTicket(f.customerToken,f.officeToken,wrongId).hasTicket());
        Access access=new Access(f.db);
        Access.Session outsider=access.guest(null);
        String otherCustomer=access.customer(outsider.token(),null).token();
        assertFalse(f.tickets.getCustomerTicket(otherCustomer,outsider.token(),request).hasTicket());
        assertEquals(Status.Code.PERMISSION_DENIED,assertThrows(StatusRuntimeException.class,()->
            f.tickets.getCustomerTicket(f.customerToken,outsider.token(),request)).getStatus().getCode());
        assertEquals(Status.Code.UNAUTHENTICATED,assertThrows(StatusRuntimeException.class,()->
            f.tickets.getCustomerTicket(f.officeToken,f.officeToken,request)).getStatus().getCode());
        assertEquals(Status.Code.UNAUTHENTICATED,assertThrows(StatusRuntimeException.class,()->
            f.tickets.getCustomerTicket(f.customerToken,null,request)).getStatus().getCode());
        access.resetGuest(f.officeToken);
        assertEquals(Status.Code.UNAUTHENTICATED,assertThrows(StatusRuntimeException.class,()->
            f.tickets.getCustomerTicket(f.customerToken,f.officeToken,request)).getStatus().getCode());
    }

    @Test void conversionUsesPolicyReleasesOnceAndRetainsHistory() throws Exception {
        Fixture f=fixture();
        Birb birb=f.online(f.recruit("Lulu"));
        Ticket assigned=f.accept(f.create("CHAT"));
        assertEquals(Status.Code.FAILED_PRECONDITION,assertThrows(StatusRuntimeException.class,()->
            f.tickets.convert(f.officeToken,command(assigned))).getStatus().getCode());
        assertEquals(1,f.bird(birb.getId()).getChatUsed());
        Ticket reply=f.birbReply(assigned,"Try millet");
        Ticket pending=f.tickets.changeStatus(f.officeToken,status(reply,"PENDING"));
        f.expireChat(pending);
        f.routing.drain();
        Ticket inactive=f.ticket(pending);
        assertFalse(inactive.getChatActive());
        f.conversion(true,"CLOSE");
        Ticket converted=f.tickets.convert(f.officeToken,command(inactive));
        assertEquals("EMAIL",converted.getChannel());
        assertEquals("OPEN",converted.getStatus());
        assertEquals("QUEUED",converted.getRoutingPhase());
        assertEquals("",converted.getBirbId());
        assertEquals(inactive.getMessagesList(),converted.getMessagesList());
        assertEquals(converted,f.tickets.convert(f.officeToken,command(inactive)));
        assertEquals(0,f.bird(birb.getId()).getChatUsed());
        f.routing.drain();
        Ticket email=f.ticket(converted);
        assertEquals("OFFERED",email.getRoutingPhase());
        assertEquals(1,f.bird(birb.getId()).getEmailUsed());
        Ticket followUp=f.customerReply(email,id(),"Email follow-up");
        assertFalse(followUp.getChatActive());
        assertEquals("EMAIL",f.tickets.endChat(f.customerToken,endCommand(f,followUp)).getChannel());
        assertEquals("OFFERED",f.ticket(email).getRoutingPhase()); // repeated end-chat never closes converted Email

        f.conversion(true,"CONVERT");
        Ticket neverAccepted=f.create("CHAT");
        Ticket ended=f.tickets.endChat(f.customerToken,endCommand(f,neverAccepted));
        assertEquals("EMAIL",ended.getChannel());
        assertEquals("NEW",ended.getStatus());
        assertEquals("QUEUED",ended.getRoutingPhase());
        assertEquals(ended,f.tickets.endChat(f.customerToken,endCommand(f,neverAccepted)));
        assertThrows(StatusRuntimeException.class,()->f.conversion(false,"CONVERT"));
    }

    @Test void staleEndChatPolicyCannotTurnConfirmedConversionIntoClose() throws Exception {
        Fixture f=fixture();
        Birb bird=f.online(f.recruit("Lulu"));
        Ticket assigned=f.accept(f.create("CHAT"));
        f.conversion(true,"CONVERT");
        EndChatRequest confirmedConvert=endCommand(f,assigned);
        f.conversion(true,"CLOSE");

        assertEquals(Status.Code.ABORTED,assertThrows(StatusRuntimeException.class,
            ()->f.tickets.endChat(f.customerToken,confirmedConvert)).getStatus().getCode());
        Ticket unchanged=f.ticket(assigned);
        assertEquals(assigned,unchanged);
        assertEquals(1,f.bird(bird.getId()).getChatUsed());

        EndChatRequest confirmedClose=endCommand(f,unchanged);
        Ticket closed=f.tickets.endChat(f.customerToken,confirmedClose);
        assertEquals("CLOSED",closed.getStatus());
        assertEquals(0,f.bird(bird.getId()).getChatUsed());
        f.conversion(true,"CONVERT");
        assertEquals(closed,f.tickets.endChat(f.customerToken,confirmedClose)); // terminal replay never reopens or converts
    }

    private static Fixture fixture() throws Exception {
        Database db=new Database(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USER"),System.getenv("DB_TEST_PASSWORD"));
        db.migrate();
        Access access=new Access(db);
        Access.Session guest=access.guest(null);
        TicketStore tickets=new TicketStore(db);
        return new Fixture(db,tickets,new OfficeStore(db,tickets),new SettingsStore(db,tickets),new RoutingStore(db,tickets),
            guest.token(),access.customer(guest.token(),null).token(),guest.actor().workspace());
    }

    private record Fixture(Database db,TicketStore tickets,OfficeStore office,SettingsStore settings,RoutingStore routing,
                           String officeToken,String customerToken,UUID workspace) {
        Snapshot snapshot(){return office.snapshot(officeToken);}
        Birb bird(String id){return snapshot().getBirbsList().stream().filter(b->b.getId().equals(id)).findFirst().orElseThrow();}
        Birb recruit(String name){return office.recruit(officeToken,RecruitRequest.newBuilder().setBirbId(id()).setName(name)
            .setSpecies("cockatiel").setColour("lutino").build());}
        Birb online(Birb birb){return office.changeState(officeToken,StateRequest.newBuilder().setBirbId(birb.getId())
            .setState("ONLINE").setExpectedVersion(birb.getVersion()).build());}
        Ticket create(String channel){return tickets.create(customerToken,TicketRequest.newBuilder().setTicketId(id()).setFirstMessageId(id())
            .setChannel(channel).setCustomerName("Guest").setCustomerEmail("guest@example.test").setSubject("Seeds").setMessage("Hello").build());}
        Ticket ticket(Ticket t){return snapshot().getTicketsList().stream().filter(x->x.getId().equals(t.getId())).findFirst().orElseThrow();}
        Ticket accept(Ticket t){routing.drain();Ticket offered=ticket(t);return tickets.accept(officeToken,OfferRequest.newBuilder()
            .setTicketId(t.getId()).setOfferId(offered.getOfferId()).setExpectedVersion(offered.getVersion()).build());}
        Ticket birbReply(Ticket t,String body){return tickets.reply(officeToken,ReplyRequest.newBuilder().setTicketId(t.getId())
            .setMessageId(id()).setBirbId(t.getBirbId()).setBody(body).build());}
        Ticket customerReply(Ticket t,String message,String body){return tickets.customerReply(customerToken,CustomerReplyRequest.newBuilder()
            .setTicketId(t.getId()).setMessageId(message).setBody(body).build());}
        void expireChat(Ticket t){db.tx(c->Database.execute(c,"UPDATE tickets SET chat_inactive_at=TIMESTAMPADD(SECOND,-1,UTC_TIMESTAMP(3)) WHERE workspace_id=? AND ticket_id=?",
            workspace,UUID.fromString(t.getId())));}
        PolicySettings conversion(boolean enabled,String mode){PolicySettings p=snapshot().getSettings().getPolicies();
            return settings.updatePolicies(officeToken,UpdatePoliciesRequest.newBuilder().setChatLimit(p.getChatLimit())
                .setEmailLimit(p.getEmailLimit()).setIdleSeconds(p.getIdleSeconds()).setDisconnectSeconds(p.getDisconnectSeconds())
                .setIdleStateId(p.getIdleStateId()).setDisconnectStateId(p.getDisconnectStateId()).setExpectedVersion(p.getVersion())
                .setConvertEnabled(enabled).setEndChatMode(mode).build());}
    }

    private static EndChatRequest endCommand(Fixture f,Ticket t) {
        return EndChatRequest.newBuilder().setTicketId(t.getId()).setExpectedVersion(t.getVersion())
            .setExpectedPolicyVersion(f.snapshot().getSettings().getPolicies().getVersion()).build();
    }

    private static CloseRequest command(Ticket t){return CloseRequest.newBuilder().setTicketId(t.getId()).setExpectedVersion(t.getVersion()).build();}
    private static TicketStatusRequest status(Ticket t,String status){return TicketStatusRequest.newBuilder().setTicketId(t.getId())
        .setExpectedVersion(t.getVersion()).setStatus(status).build();}
    private static String id(){return UUID.randomUUID().toString();}
}
