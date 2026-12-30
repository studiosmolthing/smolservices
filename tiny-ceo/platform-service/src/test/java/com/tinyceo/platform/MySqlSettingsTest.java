package com.tinyceo.platform;

import com.tinyceo.contracts.*;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
final class MySqlSettingsTest {
    @Test void orderedCoreStatesAndCustomStateDeletionSafelyFallback() throws Exception {
        Fixture f=fixture();
        OfficeSettings initial=f.snapshot().getSettings();
        assertEquals(List.of("ONLINE","AWAY","OFFLINE"),initial.getStatesList().stream().map(StateDefinition::getName).toList());
        assertTrue(initial.getStatesList().stream().allMatch(StateDefinition::getCore));
        assertEquals(5,initial.getPolicies().getChatLimit());
        assertEquals(5,initial.getPolicies().getEmailLimit());

        StateDefinition offline=initial.getStates(2);
        assertEquals(Status.Code.FAILED_PRECONDITION,assertThrows(StatusRuntimeException.class,()->f.settings.delete(f.token,
            DeleteStateRequest.newBuilder().setStateId(offline.getId()).setExpectedVersion(offline.getVersion()).build())).getStatus().getCode());
        assertThrows(StatusRuntimeException.class,()->f.settings.update(f.token,UpdateStateRequest.newBuilder()
            .setStateId(initial.getStates(0).getId()).setExpectedVersion(1).setName("Online").setColour("#AABBCC")
            .setDestination("DESK").setEmailEligible(true).build()));

        CreateStateRequest request=custom("Sleeping","SOFA",false,true);
        StateDefinition sleeping=f.settings.create(f.token,request);
        assertEquals(sleeping,f.settings.create(f.token,request));
        assertFalse(sleeping.getCore());
        assertEquals("SLEEPING",sleeping.getName());
        assertEquals(Status.Code.ALREADY_EXISTS,assertThrows(StatusRuntimeException.class,()->f.settings.create(f.token,
            request.toBuilder().setStateId(id()).build())).getStatus().getCode());
        assertEquals("SLEEPING",f.snapshot().getSettings().getStates(3).getName());

        Birb bird=f.state("Sleeping");
        assertEquals("SLEEPING",bird.getState());
        assertFalse(bird.getAtDesk());
        assertTrue(bird.getConnected());
        assertEquals(12,bird.getY()); // HQ sofa arrival tile from the approved blueprint
        Ticket chat=f.createTicket("CHAT"),email=f.createTicket("EMAIL");
        f.routing.drain();
        assertEquals("QUEUED",f.ticket(chat).getRoutingPhase());
        assertEquals("OFFERED",f.ticket(email).getRoutingPhase());

        StateDefinition playing=f.settings.update(f.token,UpdateStateRequest.newBuilder().setStateId(sleeping.getId())
            .setExpectedVersion(sleeping.getVersion()).setName("Playing").setColour("#778899")
            .setChatEligible(true).setEmailEligible(false).setDestination("FOOSBALL").build());
        assertEquals("PLAYING",f.bird().getState());
        assertEquals(18,f.bird().getY());
        f.routing.drain();
        assertEquals("QUEUED",f.ticket(email).getRoutingPhase());
        Ticket offered=f.ticket(chat);
        assertEquals("OFFERED",offered.getRoutingPhase());
        f.tickets.accept(f.token,OfferRequest.newBuilder().setTicketId(offered.getId()).setOfferId(offered.getOfferId())
            .setExpectedVersion(offered.getVersion()).build());
        Ticket pending=f.createTicket("CHAT");
        f.routing.drain();
        assertEquals(2,f.bird().getChatUsed());

        f.policies(5,5,600,30,playing.getId(),playing.getId());
        OfficeSettings afterDelete=f.settings.delete(f.token,DeleteStateRequest.newBuilder().setStateId(playing.getId())
            .setExpectedVersion(playing.getVersion()).build());
        assertEquals(3,afterDelete.getStatesCount());
        assertEquals(offline.getId(),afterDelete.getPolicies().getIdleStateId());
        assertEquals(offline.getId(),afterDelete.getPolicies().getDisconnectStateId());
        assertEquals("OFFLINE",f.bird().getState());
        assertEquals(1,f.bird().getChatUsed()); // assigned chat survives, pending offer releases
        assertEquals("QUEUED",f.ticket(pending).getRoutingPhase());
        assertEquals("ASSIGNED",f.ticket(chat).getRoutingPhase());
        StateDefinition recreated=f.settings.create(f.token,custom("Playing","TABLE_TENNIS",false,true));
        assertNotEquals(playing.getId(),recreated.getId()); // active-name uniqueness permits recreation after soft delete
        assertEquals("PLAYING",recreated.getName());
    }

    @Test void capacityUpdatesRespectConsumedSlotsAndWorkspaceBoundaries() throws Exception {
        Fixture f=fixture();
        f.state("ONLINE");
        PolicySettings limited=f.policies(1,0,600,30,"","");
        assertEquals(1,f.bird().getChatMax());
        assertEquals(0,f.bird().getEmailMax());
        Ticket a=f.createTicket("CHAT"),b=f.createTicket("CHAT"),email=f.createTicket("EMAIL");
        f.routing.drain();
        assertEquals(1,f.bird().getChatUsed());
        assertEquals(0,f.bird().getEmailUsed());
        assertEquals("QUEUED",f.ticket(email).getRoutingPhase());
        assertEquals(Status.Code.FAILED_PRECONDITION,assertThrows(StatusRuntimeException.class,()->f.policies(0,0,600,30,"",""))
            .getStatus().getCode());
        assertEquals(limited,f.snapshot().getSettings().getPolicies());
        f.policies(2,0,600,30,"","");
        f.routing.drain();
        assertEquals(2,f.bird().getChatUsed());
        assertEquals("OFFERED",f.ticket(a).getRoutingPhase());
        assertEquals("OFFERED",f.ticket(b).getRoutingPhase());
        assertThrows(StatusRuntimeException.class,()->f.policies(-1,0,600,30,"",""));

        Access.Session outsider=new Access(f.db).guest(null);
        StateDefinition foreign=f.settings.create(outsider.token(),custom("Sleep","SOFA",false,false));
        assertEquals(Status.Code.NOT_FOUND,assertThrows(StatusRuntimeException.class,()->f.policies(2,0,600,30,foreign.getId(),""))
            .getStatus().getCode());
        assertEquals(3,f.snapshot().getSettings().getStatesCount());
    }

    @Test void configurableTimeoutTargetsAndDisabledRules() throws Exception {
        Fixture f=fixture();
        StateDefinition sleep=f.settings.create(f.token,custom("Sleeping","SOFA",false,true));
        f.policies(5,5,1,1,sleep.getId(),sleep.getId());
        f.state("ONLINE");
        Birb away=f.desk(false);
        assertFalse(away.getIdleDueAt().isEmpty());
        f.due("idle_due_at");
        f.routing.drain();
        assertEquals("SLEEPING",f.bird().getState());
        assertTrue(f.bird().getConnected());

        f.state("ONLINE");
        f.laptop(false);
        f.due("disconnect_due_at");
        f.routing.drain();
        assertEquals("SLEEPING",f.bird().getState());
        assertFalse(f.bird().getConnected());
        assertEquals("SLEEPING",f.laptop(true).getState());

        f.state("ONLINE");
        f.desk(false);
        assertFalse(f.bird().getIdleDueAt().isEmpty());
        f.policies(5,5,0,0,"","");
        assertEquals("",f.bird().getIdleDueAt());
        assertEquals("",f.laptop(false).getDisconnectDueAt());
        f.routing.drain();
        assertEquals("ONLINE",f.bird().getState()); // still disconnected, but disabled policy leaves availability unchanged
    }

    private static Fixture fixture() throws Exception {
        Database db=new Database(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USER"),System.getenv("DB_TEST_PASSWORD"));
        db.migrate();
        Access access=new Access(db);
        Access.Session guest=access.guest(null);
        TicketStore tickets=new TicketStore(db);
        OfficeStore office=new OfficeStore(db,tickets);
        String bird=id();
        office.recruit(guest.token(),RecruitRequest.newBuilder().setBirbId(bird).setName("Lulu")
            .setSpecies("cockatiel").setColour("lutino").build());
        return new Fixture(db,tickets,office,new SettingsStore(db,tickets),new RoutingStore(db,tickets),new PresenceStore(db,tickets),
            guest.token(),access.customer(guest.token(),null).token(),guest.actor().workspace(),bird);
    }

    private static CreateStateRequest custom(String name,String dest,boolean chat,boolean email) {
        return CreateStateRequest.newBuilder().setStateId(id()).setName(name).setColour("#829BB5")
            .setDestination(dest).setChatEligible(chat).setEmailEligible(email).build();
    }

    private record Fixture(Database db,TicketStore tickets,OfficeStore office,SettingsStore settings,RoutingStore routing,PresenceStore presence,
                           String token,String customer,UUID workspace,String birdId) {
        Snapshot snapshot(){return office.snapshot(token);}
        Birb bird(){return snapshot().getBirbs(0);}
        Birb state(String s){return office.changeState(token,StateRequest.newBuilder().setBirbId(birdId)
            .setExpectedVersion(bird().getVersion()).setState(s).build());}
        Birb desk(boolean atDesk){return presence.setAtDesk(token,DeskPresenceRequest.newBuilder().setBirbId(birdId)
            .setExpectedVersion(bird().getVersion()).setAtDesk(atDesk).build());}
        Birb laptop(boolean connected){return presence.setLaptop(token,LaptopConnectionRequest.newBuilder().setBirbId(birdId)
            .setExpectedVersion(bird().getVersion()).setConnected(connected).build());}
        Ticket createTicket(String channel){return tickets.create(customer,TicketRequest.newBuilder().setTicketId(id()).setFirstMessageId(id())
            .setChannel(channel).setCustomerEmail("guest@example.test").setCustomerName("Guest").setSubject("Seeds")
            .setMessage("Hi birb").build());}
        Ticket ticket(Ticket t){return snapshot().getTicketsList().stream().filter(x->x.getId().equals(t.getId())).findFirst().orElseThrow();}
        PolicySettings policies(int chat,int email,int idle,int disconnect,String idleState,String disconnectState){
            return settings.updatePolicies(token,UpdatePoliciesRequest.newBuilder().setChatLimit(chat).setEmailLimit(email)
                .setIdleSeconds(idle).setDisconnectSeconds(disconnect).setIdleStateId(idleState).setDisconnectStateId(disconnectState)
                .setExpectedVersion(snapshot().getSettings().getPolicies().getVersion()).build());
        }
        void due(String column){
            if(!List.of("idle_due_at","disconnect_due_at").contains(column))throw new IllegalArgumentException();
            db.tx(c->Database.execute(c,"UPDATE birb_sessions SET "+column+"=TIMESTAMPADD(SECOND,-1,UTC_TIMESTAMP(3)) WHERE workspace_id=? AND birb_id=?",
                workspace,UUID.fromString(birdId)));
        }
    }

    private static String id(){return UUID.randomUUID().toString();}
}
