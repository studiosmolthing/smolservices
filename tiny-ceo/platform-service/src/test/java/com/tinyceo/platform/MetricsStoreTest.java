package com.tinyceo.platform;

import com.tinyceo.contracts.TicketRequest;
import com.tinyceo.telemetry.Metrics;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class MetricsStoreTest {
    @Test @EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
    void countsCommittedGuestAndTicketOnce()throws Exception {
        var db=new Database(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USER"),System.getenv("DB_TEST_PASSWORD"));
        db.migrate();
        long admissions=counter("guest_admissions"),bootstraps=counter("office_bootstraps"),ticketsCreated=counter("tickets_created");
        var access=new Access(db);
        var guest=access.guest(null);
        assertEquals(guest,access.guest(guest.token()));
        assertEquals(admissions+1,counter("guest_admissions"));
        assertEquals(bootstraps+2,counter("office_bootstraps"));
        String customer=access.customer(guest.token(),null).token();
        var tickets=new TicketStore(db);
        var request=TicketRequest.newBuilder().setTicketId(UUID.randomUUID().toString()).setFirstMessageId(UUID.randomUUID().toString())
            .setCustomerName("PII_SENTINEL").setCustomerEmail("demo@example.test").setSubject("Demo")
            .setMessage("PII_SENTINEL").setChannel("EMAIL").build();
        assertEquals(tickets.create(customer,request),tickets.create(customer,request));
        assertEquals(ticketsCreated+1,counter("tickets_created"));
        assertThrows(RuntimeException.class,()->tickets.create(customer,request.toBuilder().setMessage("Different").build()));
        assertEquals(ticketsCreated+1,counter("tickets_created"));
        assertFalse(Metrics.INSTANCE.render().contains("PII_SENTINEL"));
        assertFalse(Metrics.INSTANCE.render().contains(guest.actor().account().toString()));
    }
    private static long counter(String name){
        String prefix="tinyceo_"+name+"_total ";
        return Metrics.INSTANCE.render().lines().filter(s->s.startsWith(prefix)).mapToLong(s->Long.parseLong(s.substring(prefix.length()))).findFirst().orElseThrow();
    }
}
