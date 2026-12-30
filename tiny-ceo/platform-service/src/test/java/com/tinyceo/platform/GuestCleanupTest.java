package com.tinyceo.platform;

import com.tinyceo.contracts.*;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** No destructive test runs without an explicit disposable MySQL test database. */
final class GuestCleanupTest {
    @Test void disabledModeDoesNotTouchDatabaseAndGraceCannotBeTooShort() {
        assertEquals(new GuestCleanup.Result(0,0),new GuestCleanup(null,false,48).cleanupOnce());
        assertThrows(IllegalArgumentException.class,()->new GuestCleanup(null,true,47));
        assertThrows(IllegalArgumentException.class,()->new GuestCleanup(null,true,169));
    }

    @Test
    @EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
    void cleanupOnlyMarkedLongExpiredPublicAccountAndRetainsEveryOutboxEvent() throws Exception {
        Database db=database();
        var expired=guest(db);
        seedTicketHistory(db,expired);
        List<String> businessTables=List.of("rooms","states","destinations","birbs","work_spots","birb_sessions",
            "policies","appearance","tickets","messages","offers","routing_cursor","channel_capacity");
        for(String table:businessTables)assertTrue(count(db,table,"workspace_id",expired.actor().workspace())>0,table);

        var active=guest(db);
        seedTicketHistory(db,active);
        long activeTickets=count(db,"tickets","workspace_id",active.actor().workspace());
        var recent=guest(db);expire(db,recent,1);
        var legacy=guest(db);expire(db,legacy,72);
        db.tx(c->Database.execute(c,"UPDATE accounts SET is_demo_guest=FALSE WHERE account_id=?",legacy.actor().account()));
        var owner=guest(db);expire(db,owner,72);
        // Even an incorrectly marked CEO row must survive. This is a synthetic test-only identity.
        db.tx(c->Database.execute(c,"UPDATE accounts SET type='CEO',google_sub=? WHERE account_id=?",
            "test-ceo-"+UUID.randomUUID(),owner.actor().account()));
        var identity=guest(db);expire(db,identity,72);
        db.tx(c->Database.execute(c,"UPDATE accounts SET google_sub=? WHERE account_id=?",
            "test-identity-"+UUID.randomUUID(),identity.actor().account()));
        var permanent=guest(db);
        db.tx(c->Database.execute(c,"UPDATE accounts SET expires_at=NULL WHERE account_id=?",permanent.actor().account()));

        expire(db,expired,72);
        long outbox=count(db,"event_outbox","workspace_id",expired.actor().workspace());
        assertTrue(outbox>0);
        assertEquals(1,count(db,"accounts","account_id",expired.actor().account()));
        assertEquals(new GuestCleanup.Result(0,0),new GuestCleanup(db,false,48).cleanupOnce());
        assertEquals(1,count(db,"accounts","account_id",expired.actor().account()));

        var result=new GuestCleanup(db,true,48).cleanupOnce();
        assertEquals(new GuestCleanup.Result(1,1),result);
        assertEquals(0,count(db,"accounts","account_id",expired.actor().account()));
        assertEquals(0,count(db,"workspaces","workspace_id",expired.actor().workspace()));
        assertEquals(0,count(db,"sessions","account_id",expired.actor().account()));
        for(String table:businessTables)assertEquals(0,count(db,table,"workspace_id",expired.actor().workspace()),table);
        assertEquals(outbox,count(db,"event_outbox","workspace_id",expired.actor().workspace()),
            "Outbox rows have not been acknowledged, so never delete them");
        assertEquals(Status.Code.UNAUTHENTICATED,assertThrows(StatusRuntimeException.class,()->new OfficeStore(db,new TicketStore(db))
            .snapshot(expired.token())).getStatus().getCode());
        for(var survivor:List.of(active,recent,legacy,owner,identity,permanent)) {
            assertEquals(1,count(db,"accounts","account_id",survivor.actor().account()));
            assertEquals(1,count(db,"workspaces","workspace_id",survivor.actor().workspace()));
            assertTrue(count(db,"sessions","account_id",survivor.actor().account())>=1);
        }
        assertEquals(activeTickets,count(db,"tickets","workspace_id",active.actor().workspace()));
        assertNotNull(db.tx(c->Access.lookup(c,active.token(),Access.OFFICE)));
        assertEquals(new GuestCleanup.Result(0,0),new GuestCleanup(db,true,48).cleanupOnce());
    }

    @Test
    @EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
    void cleanupIsBoundedByAccountsAndResumesMultiWorkspaceGuests() throws Exception {
        Database db=database();
        var guest=guest(db);
        UUID account=guest.actor().account();
        db.tx(c->{
            for(int generation=2;generation<=3;generation++)
                Database.execute(c,"INSERT INTO workspaces(workspace_id,account_id,generation,retired_at) VALUES (?,?,?,UTC_TIMESTAMP(3))",
                    UUID.randomUUID(),account,generation);
            return null;
        });
        expire(db,guest,72);
        var cleanup=new GuestCleanup(db,true,48);
        assertEquals(new GuestCleanup.Result(0,2),cleanup.cleanupOnce());
        assertEquals(1,count(db,"workspaces","account_id",account));
        assertEquals(1,count(db,"accounts","account_id",account));
        int pointerCleared=db.tx(c->Database.one(c,"SELECT active_workspace_id IS NULL FROM accounts WHERE account_id=?",r->r.getInt(1),account));
        assertEquals(1,pointerCleared);
        assertEquals(new GuestCleanup.Result(1,1),cleanup.cleanupOnce());
        assertEquals(0,count(db,"accounts","account_id",account));

        var expired=new ArrayList<Access.Session>();
        for(int i=0;i<6;i++) {var g=guest(db);expire(db,g,72);expired.add(g);}
        assertEquals(new GuestCleanup.Result(5,5),cleanup.cleanupOnce());
        assertEquals(1,expired.stream().mapToLong(g->count(db,"accounts","account_id",g.actor().account())).sum());
        assertEquals(new GuestCleanup.Result(1,1),cleanup.cleanupOnce());
        assertEquals(0,expired.stream().mapToLong(g->count(db,"accounts","account_id",g.actor().account())).sum());
    }

    @Test
    @EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
    void staleWorkerAndConcurrentCleanupCannotMutateOrDoubleDeleteExpiredWorkspace() throws Exception {
        Database db=database();
        var guest=guest(db);
        seedTicketHistory(db,guest);
        UUID workspace=guest.actor().workspace();
        long events=count(db,"event_outbox","workspace_id",workspace);
        // Simulate a worker that selected a live workspace immediately before expiry.
        boolean initiallyLive=db.tx(c->Access.lockLiveWorkspace(c,workspace));
        assertTrue(initiallyLive);
        expire(db,guest,72);
        var guardEntered=new CountDownLatch(1);
        var finishGuard=new CountDownLatch(1);
        var cleanupStarted=new CountDownLatch(2);
        try(var workers=Executors.newVirtualThreadPerTaskExecutor()) {
            var stale=workers.submit(()->db.tx(c->{
                boolean live=Access.lockLiveWorkspace(c,workspace); // same guard used by RoutingStore
                guardEntered.countDown();
                try {
                    if(!finishGuard.await(5,TimeUnit.SECONDS))throw new IllegalStateException("guard timeout");
                } catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}
                return live;
            }));
            assertTrue(guardEntered.await(5,TimeUnit.SECONDS));
            var first=workers.submit(()->{
                cleanupStarted.countDown();
                return new GuestCleanup(db,true,48).cleanupOnce();
            });
            var second=workers.submit(()->{
                cleanupStarted.countDown();
                return new GuestCleanup(db,true,48).cleanupOnce();
            });
            assertTrue(cleanupStarted.await(5,TimeUnit.SECONDS));
            finishGuard.countDown();
            assertFalse(stale.get(20,TimeUnit.SECONDS));
            var a=first.get(20,TimeUnit.SECONDS);
            var b=second.get(20,TimeUnit.SECONDS);
            assertEquals(new GuestCleanup.Result(1,1),a.plus(b));
        } finally {finishGuard.countDown();}
        boolean stillLive=db.tx(c->Access.lockLiveWorkspace(c,workspace));
        assertFalse(stillLive);
        new RoutingStore(db,new TicketStore(db)).drain();
        assertEquals(events,count(db,"event_outbox","workspace_id",workspace));
        assertEquals(0,count(db,"workspaces","workspace_id",workspace));
    }

    private static Database database()throws Exception {
        var db=new Database(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USER"),System.getenv("DB_TEST_PASSWORD"));
        db.migrate();
        return db;
    }
    private static Access.Session guest(Database db){return new Access(db).guest(null);}
    private static void expire(Database db,Access.Session guest,int hours) {
        db.tx(c->Database.execute(c,"UPDATE accounts SET expires_at=TIMESTAMPADD(HOUR,?,UTC_TIMESTAMP(3)) WHERE account_id=?",
            -hours,guest.actor().account()));
    }
    private static void seedTicketHistory(Database db,Access.Session guest) {
        String customer=new Access(db).customer(guest.token(),null).token();
        var tickets=new TicketStore(db);
        var office=new OfficeStore(db,tickets);
        var routing=new RoutingStore(db,tickets);
        Birb birb=office.recruit(guest.token(),RecruitRequest.newBuilder().setBirbId(UUID.randomUUID().toString())
            .setName("Lulu").setSpecies("cockatiel").setColour("lutino").build());
        office.changeState(guest.token(),StateRequest.newBuilder().setBirbId(birb.getId())
            .setExpectedVersion(birb.getVersion()).setState("ONLINE").build());
        for(int i=0;i<2;i++)tickets.create(customer,TicketRequest.newBuilder().setTicketId(UUID.randomUUID().toString())
            .setFirstMessageId(UUID.randomUUID().toString()).setChannel("EMAIL").setCustomerEmail("guest@example.test")
            .setCustomerName("Guest").setSubject("Seeds").setMessage("Hello birb").build());
        routing.drain();
        Ticket offer=office.snapshot(guest.token()).getTickets(0);
        assertEquals("OFFERED",offer.getRoutingPhase());
        Ticket accepted=tickets.accept(guest.token(),OfferRequest.newBuilder().setTicketId(offer.getId())
            .setOfferId(offer.getOfferId()).setExpectedVersion(offer.getVersion()).build());
        tickets.reply(guest.token(),ReplyRequest.newBuilder().setTicketId(accepted.getId()).setBirbId(birb.getId())
            .setMessageId(UUID.randomUUID().toString()).setBody("Hello!").build());
    }
    // Table and column names are compile-time test constants, not input.
    private static long count(Database db,String table,String column,UUID id) {
        return db.tx(c->Database.one(c,"SELECT COUNT(*) FROM "+table+" WHERE "+column+"=?",r->r.getLong(1),id));
    }
}
