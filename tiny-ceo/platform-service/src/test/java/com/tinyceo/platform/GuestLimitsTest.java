package com.tinyceo.platform;

import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.ArrayList;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class GuestLimitsTest {
    @Test void publicModeRequiresExactHttpsAndSecureCookies() {
        assertDoesNotThrow(()->PlatformMain.requirePublicTls(false,false,null));
        assertDoesNotThrow(()->PlatformMain.requirePublicTls(true,true,"https://office.example.test"));
        assertThrows(IllegalStateException.class,()->PlatformMain.requirePublicTls(true,false,"https://office.example.test"));
        assertThrows(IllegalStateException.class,()->PlatformMain.requirePublicTls(true,true,"http://office.example.test"));
        assertThrows(IllegalStateException.class,()->PlatformMain.requirePublicTls(true,true,"https://office.example.test/path"));
        assertThrows(IllegalStateException.class,()->PlatformMain.requirePublicTls(true,true,null));
        assertThrows(IllegalArgumentException.class,()->new GuestLimits(10,5,1));
    }

    @Test
    @EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
    void concurrentGuestAndSessionAdmissionCannotExceedCaps() throws Exception {
        Database db=new Database(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USER"),System.getenv("DB_TEST_PASSWORD"));
        db.migrate();
        int active=db.tx(c->Database.one(c,"""
            SELECT COUNT(*) FROM accounts WHERE type='PUBLIC'
            AND (expires_at IS NULL OR expires_at>UTC_TIMESTAMP(3))
            """,r->r.getInt(1)));
        int retained=db.tx(c->Database.one(c,"SELECT COUNT(*) FROM accounts WHERE type='PUBLIC'",r->r.getInt(1)));
        Access access=new Access(db,new GuestLimits(active+1,retained+2,3));

        // Separate Access instances emulate separate admissions against the same DB.
        var others=new Access(db,new GuestLimits(active+1,retained+2,3));
        var guests=race(()->access.guest(null),()->others.guest(null));
        assertEquals(1,guests.size(),"One active guest slot remains");
        var guest=guests.getFirst();
        assertEquals(guest,access.guest(guest.token()),"Existing guest resumes at capacity");

        var customerSessions=race(()->access.customer(guest.token(),null),
            ()->others.customer(guest.token(),null),()->access.customer(guest.token(),null));
        assertEquals(2,customerSessions.size(),"One office + two customer sessions is the cap");
        assertEquals(customerSessions.getFirst(),access.customer(guest.token(),customerSessions.getFirst().token()));

        db.tx(c->Database.execute(c,"UPDATE accounts SET expires_at=TIMESTAMPADD(SECOND,-1,UTC_TIMESTAMP(3)) WHERE account_id=?",
            guest.actor().account()));
        assertNull(db.tx(c->Access.lookup(c,guest.token(),Access.OFFICE)));
        var second=access.guest(null);
        assertNotEquals(guest.actor(),second.actor());
        // Expiry frees an active slot, but stored records are still capped until safe cleanup lands.
        db.tx(c->Database.execute(c,"UPDATE accounts SET expires_at=TIMESTAMPADD(SECOND,-1,UTC_TIMESTAMP(3)) WHERE account_id=?",
            second.actor().account()));
        var blocked=assertThrows(StatusRuntimeException.class,()->access.guest(null));
        assertEquals(Status.Code.RESOURCE_EXHAUSTED,blocked.getStatus().getCode());
    }

    @Test
    @EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
    void outboxWatermarkRejectsOnlyNewGuestAdmission() throws Exception {
        var db=new Database(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USER"),System.getenv("DB_TEST_PASSWORD"));
        db.migrate();
        var access=new Access(db,new GuestLimits(1_000,1_000,8));
        var guest=access.guest(null);
        var office=new OfficeStore(db,new TicketStore(db));
        office.recruit(guest.token(),com.tinyceo.contracts.RecruitRequest.newBuilder()
            .setBirbId(java.util.UUID.randomUUID().toString()).setName("Lulu")
            .setSpecies("cockatiel").setColour("lutino").build());

        int watermark=db.tx(c->Database.one(c,"SELECT COUNT(*) FROM event_outbox",r->r.getInt(1)));
        var guarded=new Access(db,new GuestLimits(1_000,1_000,8,watermark));
        assertEquals(Status.Code.RESOURCE_EXHAUSTED,assertThrows(StatusRuntimeException.class,
            ()->guarded.guest(null)).getStatus().getCode());
        assertEquals(guest,guarded.guest(guest.token()));
        assertNotNull(guarded.customer(guest.token(),null));
        assertEquals(1,office.snapshot(guest.token()).getBirbsCount());
        // Existing office can still create work and the recovery worker is independent of admission.
        office.recruit(guest.token(),com.tinyceo.contracts.RecruitRequest.newBuilder()
            .setBirbId(java.util.UUID.randomUUID().toString()).setName("Dudu")
            .setSpecies("cockatiel").setColour("lutino").build());
        assertEquals(2,office.snapshot(guest.token()).getBirbsCount());
    }

    @SafeVarargs private static <T> ArrayList<T> race(Callable<T>... calls) throws Exception {
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks=new ArrayList<java.util.concurrent.Future<T>>();
            for(var call:calls)tasks.add(executor.submit(call));
            var accepted=new ArrayList<T>();
            for(var task:tasks) {
                try { accepted.add(task.get()); }
                catch(java.util.concurrent.ExecutionException e) {
                    assertInstanceOf(StatusRuntimeException.class,e.getCause());
                    assertEquals(Status.Code.RESOURCE_EXHAUSTED,((StatusRuntimeException)e.getCause()).getStatus().getCode());
                }
            }
            return accepted;
        }
    }
}
