package com.tinyceo.platform;

import com.tinyceo.contracts.RecruitRequest;
import com.tinyceo.contracts.StateRequest;
import com.tinyceo.contracts.TicketRequest;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
class CeoStoreTest {
    @Test void ownerWorkspacePersistsButGuestsGetOnlyTheReadOnlyProjection() throws Exception {
        Database db=new Database(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USER"),System.getenv("DB_TEST_PASSWORD"));
        db.migrate();
        String subject="synthetic-"+id();
        CeoStore ceo=new CeoStore(db,subject);
        Access access=new Access(db);
        TicketStore tickets=new TicketStore(db);
        OfficeStore office=new OfficeStore(db,tickets);
        var guest=access.guest(null);
        assertFalse(ceo.status(guest.token()).getBoolean("ceo"));
        assertFalse(ceo.publicOffice().getBoolean("available"));
        assertEquals(Status.Code.PERMISSION_DENIED,assertThrows(StatusRuntimeException.class,()->ceo.login("stranger")).getStatus().getCode());

        var first=ceo.login(subject);
        var second=ceo.login(subject);
        assertEquals(first.actor(),second.actor());
        assertNotEquals(first.token(),second.token());
        assertEquals(first.actor(),access.guest(first.token()).actor());
        assertTrue(ceo.status(second.token()).getBoolean("ceo"));
        assertFalse(ceo.status(guest.token()).getBoolean("ceo"));
        assertTrue(ceo.status(guest.token()).getBoolean("publicOfficeAvailable"));

        var bird=office.recruit(first.token(),RecruitRequest.newBuilder().setBirbId(id())
            .setName("Lulu").setSpecies("cockatiel").setColour("lutino").build());
        var customer=access.customer(first.token(),null);
        tickets.create(customer.token(),TicketRequest.newBuilder().setTicketId(id()).setFirstMessageId(id())
            .setChannel("EMAIL").setCustomerName("Fake guest").setCustomerEmail("demo@example.test")
            .setSubject("Private demo subject").setMessage("Private demo message").build());
        assertEquals(1,office.snapshot(second.token()).getTicketsCount());
        assertEquals(0,office.snapshot(guest.token()).getBirbsCount());
        assertEquals(0,office.snapshot(guest.token()).getTicketsCount());
        assertEquals(Status.Code.NOT_FOUND,assertThrows(StatusRuntimeException.class,()->office.changeState(guest.token(),
            StateRequest.newBuilder().setBirbId(bird.getId()).setExpectedVersion(bird.getVersion()).setState("ONLINE").build()))
            .getStatus().getCode());

        var view=ceo.publicOffice();
        assertEquals(Set.of("available","birbs"),view.fieldNames());
        var projected=view.getJsonArray("birbs").getJsonObject(0);
        assertEquals(Set.of("id","name","species","colour","state","connected","room","x","y"),projected.fieldNames());
        assertEquals("public-1",projected.getString("id"));
        assertNotEquals(bird.getId(),projected.getString("id"));
        assertFalse(view.encode().contains("Private demo"));
        assertFalse(view.encode().contains(subject));

        ceo.logout(first.token(),customer.token());
        assertFalse(ceo.status(first.token()).getBoolean("ceo"));
        assertTrue(ceo.status(second.token()).getBoolean("ceo"));
        assertEquals(Status.Code.UNAUTHENTICATED,assertThrows(StatusRuntimeException.class,()->office.snapshot(first.token())).getStatus().getCode());
        assertEquals(Status.Code.PERMISSION_DENIED,assertThrows(StatusRuntimeException.class,()->ceo.logout(guest.token(),null)).getStatus().getCode());
        // Disabling owner login invalidates old owner role sessions, but not guest sessions.
        CeoStore.revokeUnexpectedSubjects(db,null);
        assertEquals(Status.Code.UNAUTHENTICATED,assertThrows(StatusRuntimeException.class,()->office.snapshot(second.token())).getStatus().getCode());
        assertEquals(0,office.snapshot(guest.token()).getBirbsCount());
        assertEquals(first.actor(),ceo.login(subject).actor());
        for (int i=1;i<CeoStore.MAX_ACTIVE_SESSIONS;i++) ceo.login(subject);
        assertEquals(Status.Code.RESOURCE_EXHAUSTED,
            assertThrows(StatusRuntimeException.class,()->ceo.login(subject)).getStatus().getCode());
    }
    private static String id(){return UUID.randomUUID().toString();}
}
